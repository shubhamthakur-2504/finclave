package com.finclave.app.data

import androidx.room.withTransaction
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.AliasType
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.CategoryType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.PayeeAliasEntity
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Channel
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.Direction
import com.finclave.parsers.Names
import com.finclave.parsers.ParsedTransaction
import kotlinx.coroutines.flow.Flow
import java.time.YearMonth
import java.util.UUID

/** What the user confirmed or typed on the editor screen. */
data class EditorInput(
    val amountPaise: Long,
    val direction: Direction,
    val occurredAt: Long,
    val hasTime: Boolean,
    val payeeName: String?,
    val categoryId: Long?,
    val kind: TxnKind,
    val accountId: Long?,
    val notes: String?,
    /** Make [categoryId] this payee's default and apply it to the payee's uncategorised transactions. */
    val rememberCategoryForPayee: Boolean,
)

class Repository(private val db: FinClaveDatabase, private val ingestor: Ingestor) {

    private val transactions = db.transactionDao()
    private val payees = db.payeeDao()
    private val categories = db.categoryDao()
    private val accounts = db.accountDao()

    // ---- reading

    fun observeMonth(month: YearMonth): Flow<List<TxnRow>> =
        transactions.observeRange(Timestamps.startOf(month), Timestamps.startOf(month.plusMonths(1)))

    fun observeSearch(query: String): Flow<List<TxnRow>> {
        val escaped = query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return transactions.observeSearch("%$escaped%", SEARCH_LIMIT)
    }

    fun observeTransactionCount(): Flow<Int> = transactions.observeCount()
    fun observeCategories(): Flow<List<CategoryEntity>> = categories.observeAll()
    fun observeAccounts(): Flow<List<AccountEntity>> = accounts.observeAll()

    suspend fun getTransaction(id: Long): TransactionEntity? = transactions.getById(id)
    suspend fun getPayee(id: Long): PayeeEntity? = payees.getById(id)
    suspend fun getAccounts(): List<AccountEntity> = accounts.getAll()
    suspend fun latestMonth(): YearMonth? = transactions.latestOccurredAt()?.let(Timestamps::monthOf)

    suspend fun findByReference(refNo: String, direction: Direction): TransactionEntity? =
        transactions.findByDedupKey(DedupKeys.forReference(refNo, direction))?.takeUnless { it.isDeleted }

    suspend fun suggestPayees(prefix: String): List<PayeeEntity> {
        val cleaned = prefix.trim()
        if (cleaned.length < 2) return emptyList()
        return payees.suggest(cleaned.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"), 6)
    }

    /** How many other uncategorised transactions "remember for this payee" would also fill in. */
    suspend fun countOtherUncategorized(payeeId: Long, exceptTransactionId: Long): Int =
        transactions.countUncategorizedForPayee(payeeId, exceptTransactionId)

    // ---- writing transactions

    /**
     * Stores a transaction the user confirmed. [context] is what a parser read from shared
     * text (null for a hand-typed entry); the user's edits in [input] take precedence over it.
     */
    suspend fun saveNew(input: EditorInput, source: Source, origin: String, rawText: String?, context: ParsedTransaction?): Long {
        val isCash = input.accountId?.let { accounts.getById(it) }?.type == AccountType.CASH
        val parsed = (context ?: ParsedTransaction(amountPaise = input.amountPaise, direction = input.direction)).copy(
            amountPaise = input.amountPaise,
            direction = input.direction,
            payeeName = input.payeeName,
            channel = context?.channel ?: if (isCash) Channel.CASH else Channel.OTHER,
        )
        val dedupKey = if (DedupKeys.hasNetworkReference(parsed)) {
            DedupKeys.forReference(parsed.refNo!!, parsed.direction)
        } else {
            "${source.name.lowercase()}:${UUID.randomUUID()}"
        }
        val summary = ingestor.ingest(
            listOf(
                Candidate(
                    parsed = parsed,
                    source = source,
                    origin = origin,
                    rawText = rawText,
                    dedupKey = dedupKey,
                    occurredAt = input.occurredAt,
                    hasTime = input.hasTime,
                    accountId = input.accountId,
                    categoryId = input.categoryId,
                    kind = input.kind,
                    notes = input.notes,
                ),
            ),
        )
        val id = checkNotNull(summary.lastTransactionId)
        rememberCategory(id, input)
        return id
    }

    suspend fun updateExisting(id: Long, input: EditorInput) = db.withTransaction {
        val existing = transactions.getById(id) ?: return@withTransaction
        val now = System.currentTimeMillis()
        val payeeId = payeeAfterEdit(existing, input.payeeName, now)
        transactions.update(
            existing.copy(
                amountPaise = input.amountPaise,
                direction = input.direction,
                occurredAt = input.occurredAt,
                hasTime = input.hasTime,
                payeeId = payeeId,
                categoryId = input.categoryId,
                kind = input.kind,
                accountId = input.accountId,
                notes = input.notes,
                updatedAt = now,
            ),
        )
        rememberCategory(id, input)
    }

    /**
     * Typing over the payee name of a saved transaction renames that payee everywhere, unless
     * the new name already belongs to another payee, in which case only this transaction moves.
     */
    private suspend fun payeeAfterEdit(existing: TransactionEntity, newName: String?, now: Long): Long? {
        val name = newName?.trim().orEmpty()
        if (name.isEmpty()) return null
        val current = existing.payeeId?.let { payees.getById(it) }
            ?: return ingestor.resolvePayee(name, existing.vpa, now)?.id
        if (current.displayName == name) return current.id

        val other = payees.findByAlias(AliasType.NAME, Names.normalize(name))
        if (other != null && other.id != current.id) return other.id

        payees.rename(current.id, name)
        payees.insertAlias(PayeeAliasEntity(payeeId = current.id, type = AliasType.NAME, value = Names.normalize(name)))
        return current.id
    }

    private suspend fun rememberCategory(transactionId: Long, input: EditorInput) {
        if (!input.rememberCategoryForPayee || input.categoryId == null) return
        val payeeId = transactions.getById(transactionId)?.payeeId ?: return
        payees.setDefaultCategory(payeeId, input.categoryId)
        transactions.categorizeUncategorizedForPayee(payeeId, input.categoryId, System.currentTimeMillis())
    }

    /** One-tap categorising from the list. */
    suspend fun setCategory(transactionId: Long, categoryId: Long?, rememberForPayee: Boolean) = db.withTransaction {
        val now = System.currentTimeMillis()
        transactions.setCategory(transactionId, categoryId, now)
        val payeeId = transactions.getById(transactionId)?.payeeId
        if (rememberForPayee && categoryId != null && payeeId != null) {
            payees.setDefaultCategory(payeeId, categoryId)
            transactions.categorizeUncategorizedForPayee(payeeId, categoryId, now)
        }
    }

    suspend fun deleteTransaction(id: Long) = transactions.softDelete(id, System.currentTimeMillis())

    // ---- categories and accounts

    suspend fun addCategory(name: String, icon: String, type: CategoryType): Long =
        categories.insert(CategoryEntity(name = name.trim(), icon = icon.trim(), type = type, sortOrder = categories.maxSortOrder() + 1))

    suspend fun updateCategory(category: CategoryEntity) = categories.update(category.copy(name = category.name.trim(), icon = category.icon.trim()))

    suspend fun countTransactionsIn(categoryId: Long): Int = transactions.countForCategory(categoryId)

    /** Transactions in the category become uncategorised (the foreign key nulls them); none are deleted. */
    suspend fun deleteCategory(category: CategoryEntity) = categories.delete(category)

    suspend fun addAccount(name: String, type: AccountType, bankName: String? = null, last4: String? = null): Long =
        accounts.insert(
            AccountEntity(name = name.trim(), type = type, bankName = bankName, last4 = last4, createdAt = System.currentTimeMillis()),
        )

    suspend fun renameAccount(account: AccountEntity, name: String) = accounts.update(account.copy(name = name.trim()))

    suspend fun updateAccountBalance(accountId: Long, balancePaise: Long, asOf: Long) {
        val account = accounts.getById(accountId) ?: return
        // An older statement imported later must not roll the balance back.
        if (account.balanceAsOf != null && account.balanceAsOf > asOf) return
        accounts.update(account.copy(balancePaise = balancePaise, balanceAsOf = asOf))
    }

    private companion object {
        const val SEARCH_LIMIT = 300
    }
}
