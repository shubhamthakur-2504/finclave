package com.finclave.app.data.smart

import androidx.room.withTransaction
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.db.AliasType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.PayeeAliasEntity
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.PayeeSummary
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.RuleEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Direction
import com.finclave.parsers.Names
import kotlinx.coroutines.flow.Flow

/**
 * Everything that makes categorising automatic and visible: payees (their defaults, spellings,
 * merging) and text rules. The Rules screen shows both, so every auto-filled category can be
 * traced to something the user can see and change.
 */
class RulesRepository(private val db: FinClaveDatabase, private val onChange: ChangeListener = ChangeListener {}) {

    private val transactions = db.transactionDao()
    private val payees = db.payeeDao()
    private val rules = db.ruleDao()

    // ---- payees

    fun observePayees(): Flow<List<PayeeSummary>> = payees.observeSummaries()
    fun observePayee(id: Long): Flow<PayeeEntity?> = payees.observeById(id)
    fun observeAliases(payeeId: Long): Flow<List<PayeeAliasEntity>> = payees.observeAliases(payeeId)
    fun observePayeeTransactions(payeeId: Long): Flow<List<TxnRow>> = transactions.observeForPayee(payeeId, 30)
    fun observeGroups(): Flow<List<String>> = payees.observeGroups()

    suspend fun setPayeeType(id: Long, type: PayeeType) {
        payees.setType(id, type)
        onChange.onDataChanged()
    }

    /** Null or blank clears the group. */
    suspend fun setPayeeGroup(id: Long, group: String?) {
        payees.setGroup(id, group?.trim()?.ifEmpty { null })
        onChange.onDataChanged()
    }

    /** Regular payees by id, from the last 90 days. */
    suspend fun recurrences(): Map<Long, Recurrence> {
        val since = System.currentTimeMillis() - 90L * DAY_MILLIS
        return Suggestions.recurrences(transactions.history(since)).associateBy { it.payeeId }
    }

    suspend fun renamePayee(id: Long, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        payees.rename(id, trimmed)
        payees.insertAlias(PayeeAliasEntity(payeeId = id, type = AliasType.NAME, value = Names.normalize(trimmed)))
        onChange.onDataChanged()
    }

    /**
     * Sets what this payee's payments mean. With [applyToUnreviewed], their transactions the user
     * hasn't reviewed yet get it too (reviewed ones were decided by hand and are left alone).
     */
    suspend fun setPayeeDefaults(id: Long, categoryId: Long?, kind: TxnKind?, applyToUnreviewed: Boolean) = db.withTransaction {
        val stored = kind?.let(KindRules::toStored)
        payees.setDefaults(id, categoryId, stored)
        if (applyToUnreviewed) {
            val now = System.currentTimeMillis()
            categoryId?.let { transactions.categorizeUncategorizedForPayee(id, it, now) }
            if (stored != null) {
                for (direction in Direction.entries) {
                    KindRules.forDirection(stored, direction)?.let { transactions.setKindForUnreviewedOfPayee(id, direction, it, now) }
                }
            }
        }
    }.also { onChange.onDataChanged() }

    /**
     * Folds [sourceId] into [targetId]: its transactions and every UPI ID and spelling it was seen
     * under now belong to the target, so future payments land there too. The target keeps its
     * own defaults, taking the source's only where it has none.
     */
    suspend fun mergePayees(sourceId: Long, targetId: Long) = db.withTransaction {
        if (sourceId == targetId) return@withTransaction
        val source = payees.getById(sourceId) ?: return@withTransaction
        val target = payees.getById(targetId) ?: return@withTransaction
        val now = System.currentTimeMillis()
        transactions.movePayee(sourceId, targetId, now)
        payees.moveAliases(sourceId, targetId)
        // What they owe, or are owed, moves with them.
        db.ledgerDao().moveSplits(sourceId, targetId)
        db.ledgerDao().moveEntries(sourceId, targetId)
        db.ledgerDao().moveLedgerPerson(sourceId, targetId)
        payees.setDefaults(targetId, target.defaultCategoryId ?: source.defaultCategoryId, target.defaultKind ?: source.defaultKind)
        if (target.group == null && source.group != null) payees.setGroup(targetId, source.group)
        payees.delete(sourceId)
    }.also { onChange.onDataChanged() }

    // ---- text rules

    fun observeRules(): Flow<List<RuleEntity>> = rules.observeAll()

    /** How many not-yet-reviewed transactions a rule would fill in right now. */
    suspend fun countMatches(pattern: String, direction: Direction?): Int {
        val probe = RuleEntity(pattern = pattern, direction = direction, priority = 0, createdAt = 0)
        return transactions.getUnreviewed().count { RuleMatcher.matches(probe, rowText(it), it.txn.direction) }
    }

    suspend fun saveRule(rule: RuleEntity, applyToUnreviewed: Boolean): Int = db.withTransaction {
        val saved = if (rule.id == 0L) {
            val priority = rules.maxPriority() + PRIORITY_STEP
            rule.copy(id = rules.insert(rule.copy(priority = priority, createdAt = System.currentTimeMillis())), priority = priority)
        } else {
            rules.update(listOf(rule))
            rule
        }
        if (applyToUnreviewed) apply(saved) else 0
    }.also { onChange.onDataChanged() }

    suspend fun deleteRule(rule: RuleEntity) = rules.delete(rule)

    /** Moves a rule one place earlier ([up]) or later in the order rules are tried. */
    suspend fun moveRule(rule: RuleEntity, up: Boolean) = db.withTransaction {
        val ordered = rules.getAll().toMutableList()
        val index = ordered.indexOfFirst { it.id == rule.id }
        val target = if (up) index - 1 else index + 1
        if (index < 0 || target !in ordered.indices) return@withTransaction
        java.util.Collections.swap(ordered, index, target)
        // Renumber everything so equal priorities can't make the swap a no-op.
        rules.update(ordered.mapIndexed { i, r -> r.copy(priority = (i + 1) * PRIORITY_STEP) })
    }

    /** Fills in what [rule] decides on unreviewed transactions, without overriding anything already set. */
    private suspend fun apply(rule: RuleEntity): Int {
        val now = System.currentTimeMillis()
        var changed = 0
        for (row in transactions.getUnreviewed()) {
            val txn = row.txn
            if (!RuleMatcher.matches(rule, rowText(row), txn.direction)) continue
            val defaultMeaning = txn.kind == TxnKind.SPEND || txn.kind == TxnKind.INCOME
            val kind = KindRules.forDirection(rule.setKind, txn.direction)?.takeIf { defaultMeaning } ?: txn.kind
            val category = txn.categoryId ?: rule.setCategoryId
            if (kind == txn.kind && category == txn.categoryId) continue
            transactions.autoClassify(txn.id, category, kind, now)
            changed++
        }
        return changed
    }

    private fun rowText(row: TxnRow) = RuleMatcher.text(row.payeeName, row.txn.rawPayeeName, row.txn.vpa, row.txn.narration, row.txn.notes)

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val PRIORITY_STEP = 10
    }
}
