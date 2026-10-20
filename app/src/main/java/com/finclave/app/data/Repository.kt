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
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.SeedData
import com.finclave.app.data.smart.KindRules
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Channel
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.Direction
import com.finclave.parsers.Names
import com.finclave.parsers.PayeeTypes
import com.finclave.parsers.ParsedTransaction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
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
    /**
     * Remember [categoryId] and [kind] as this payee's defaults, and apply them to the payee's
     * transactions that the user hasn't reviewed yet.
     */
    val rememberForPayee: Boolean,
    /**
     * For a loan or repayment: whose it is, when that isn't the payee ("paid to Jio" but lent to
     * Sumit). Blank or the payee's own name means the payee. Ignored for other kinds.
     */
    val ledgerPersonName: String? = null,
)

/**
 * Cash in hand, anchored on the last time the user counted their cash.
 * [balancePaise] = what was counted + every cash movement since.
 */
data class CashInHand(val balancePaise: Long, val countedPaise: Long, val countedAt: Long)

class Repository(
    private val db: FinClaveDatabase,
    private val ingestor: Ingestor,
    private val onChange: ChangeListener = ChangeListener {},
) {

    private val transactions = db.transactionDao()
    private val payees = db.payeeDao()
    private val categories = db.categoryDao()
    private val accounts = db.accountDao()

    // ---- reading

    fun observeMonth(month: YearMonth): Flow<List<TxnRow>> =
        transactions.observeRange(Timestamps.startOf(month), Timestamps.startOf(month.plusMonths(1)))

    fun observeSearch(query: String): Flow<List<TxnRow>> {
        val escaped = query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return transactions.observeSearch("%$escaped%", searchAmount(query) ?: -1, SEARCH_LIMIT)
    }

    fun observeTransactionCount(): Flow<Int> = transactions.observeCount()
    fun observeCategories(): Flow<List<CategoryEntity>> = categories.observeAll()
    fun observeAccounts(): Flow<List<AccountEntity>> = accounts.observeAll()

    suspend fun getTransaction(id: Long): TransactionEntity? = transactions.getById(id)
    suspend fun getPayee(id: Long): PayeeEntity? = payees.getById(id)

    /** An existing payee by name or spelling, without creating one. */
    suspend fun findPayeeByName(name: String): PayeeEntity? =
        Names.normalize(name).takeIf { it.length >= 2 }?.let { payees.findByAlias(AliasType.NAME, it) }
    suspend fun getCategory(id: Long): CategoryEntity? = categories.getById(id)
    suspend fun getAccounts(): List<AccountEntity> = accounts.getAll()
    suspend fun latestMonth(): YearMonth? = transactions.latestOccurredAt()?.let(Timestamps::monthOf)

    suspend fun findByReference(refNo: String, direction: Direction): TransactionEntity? =
        transactions.findByDedupKey(DedupKeys.forReference(refNo, direction))?.takeUnless { it.isDeleted }

    suspend fun suggestPayees(prefix: String): List<PayeeEntity> {
        val cleaned = prefix.trim()
        if (cleaned.length < 2) return emptyList()
        return payees.suggest(cleaned.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"), 6)
    }

    /**
     * Whether payments to this payee are always for the same thing: a known payee's type, or a
     * guess from the name and UPI ID for one not seen before.
     */
    suspend fun isBusiness(name: String?, vpa: String?): Boolean {
        val known = vpa?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { payees.findByAlias(AliasType.VPA, it) }
            ?: name?.let(Names::normalize)?.takeIf { it.length >= 2 }?.let { payees.findByAlias(AliasType.NAME, it) }
        return if (known != null) known.type == PayeeType.BUSINESS else PayeeTypes.isLikelyBusiness(name, vpa)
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
                    reviewed = true,
                ),
            ),
        )
        val id = checkNotNull(summary.lastTransactionId)
        val now = System.currentTimeMillis()
        ledgerPersonFor(input, transactions.getById(id)?.payeeId, now)?.let { db.ledgerDao().setLedgerPerson(id, it, now) }
        rememberForPayee(id, input)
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
                ledgerPayeeId = ledgerPersonFor(input, payeeId, now),
                categoryId = input.categoryId,
                kind = input.kind,
                accountId = input.accountId,
                notes = input.notes,
                updatedAt = now,
                reviewed = true,
            ),
        )
        rememberForPayee(id, input)
        onChange.onDataChanged()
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

    /** The person a loan or repayment is with, when it isn't [payeeId]. Creates them if they're new. */
    private suspend fun ledgerPersonFor(input: EditorInput, payeeId: Long?, now: Long): Long? {
        if (input.kind !in KindRules.LOAN_KINDS) return null
        val name = input.ledgerPersonName?.trim().orEmpty()
        if (name.isEmpty()) return null
        val person = ingestor.resolvePayee(name, null, now) ?: return null
        return person.id.takeIf { it != payeeId }
    }

    private suspend fun rememberForPayee(transactionId: Long, input: EditorInput) {
        if (!input.rememberForPayee) return
        val txn = transactions.getById(transactionId) ?: return
        // A recharge paid to Jio as a loan to Sumit says nothing about what Jio payments mean.
        val storedKind = if (txn.ledgerPayeeId != null) null else KindRules.toStored(input.kind)
        if (input.categoryId == null && storedKind == null) return
        val payeeId = txn.payeeId ?: return
        val now = System.currentTimeMillis()
        if (txn.ledgerPayeeId != null) {
            // Keep whatever the payee's own payments usually mean; only the category is learned.
            payees.setDefaultCategory(payeeId, input.categoryId)
        } else {
            payees.setDefaults(payeeId, input.categoryId, storedKind)
        }
        input.categoryId?.let { transactions.categorizeUncategorizedForPayee(payeeId, it, now) }
        if (storedKind != null) {
            for (direction in Direction.entries) {
                KindRules.forDirection(storedKind, direction)?.let { transactions.setKindForUnreviewedOfPayee(payeeId, direction, it, now) }
            }
        }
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

    suspend fun deleteTransaction(id: Long) {
        transactions.softDelete(id, System.currentTimeMillis())
        onChange.onDataChanged()
    }

    // ---- categories and accounts

    suspend fun addCategory(name: String, icon: String, type: CategoryType): Long =
        categories.insert(CategoryEntity(name = name.trim(), icon = icon.trim(), type = type, sortOrder = categories.maxSortOrder() + 1))
            .also { onChange.onDataChanged() }

    suspend fun updateCategory(category: CategoryEntity) {
        categories.update(category.copy(name = category.name.trim(), icon = category.icon.trim()))
        onChange.onDataChanged()
    }

    suspend fun countTransactionsIn(categoryId: Long): Int = transactions.countForCategory(categoryId)

    /** Transactions in the category become uncategorised (the foreign key nulls them); none are deleted. */
    suspend fun deleteCategory(category: CategoryEntity) {
        categories.delete(category)
        onChange.onDataChanged()
    }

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

    // ---- quick cash entry

    /** One-tap entry from the quick-add screen or a widget: now, no payee, default kind for the direction. */
    suspend fun saveQuick(amountPaise: Long, direction: Direction, categoryId: Long?, accountId: Long?, note: String?): Long =
        saveNew(
            EditorInput(
                amountPaise = amountPaise,
                direction = direction,
                occurredAt = System.currentTimeMillis(),
                hasTime = true,
                payeeName = null,
                categoryId = categoryId,
                kind = if (direction == Direction.DEBIT) TxnKind.SPEND else TxnKind.INCOME,
                accountId = accountId,
                notes = note?.trim()?.ifEmpty { null },
                rememberForPayee = false,
            ),
            Source.MANUAL,
            "quick-add",
            null,
            null,
        )

    suspend fun cashAccount(): AccountEntity? = accounts.getAll().firstOrNull { it.type == AccountType.CASH }

    /** Categories for one-tap cash entry: the user's most used for cash in the last 90 days, then defaults. */
    suspend fun quickCategories(limit: Int): List<CategoryEntity> {
        val all = categories.getAll()
        val byId = all.associateBy { it.id }
        val since = System.currentTimeMillis() - QUICK_HISTORY_MILLIS
        val used = cashAccount()?.let { transactions.mostUsedCategoryIds(it.id, since, limit) }.orEmpty().mapNotNull(byId::get)
        val defaults = SeedData.quickDefaults.mapNotNull { name -> all.firstOrNull { it.name.equals(name, ignoreCase = true) } }
        val rest = all.filter { it.type != CategoryType.INCOME }
        return (used + defaults + rest).distinctBy { it.id }.take(limit)
    }

    /** Re-ranks whenever a category or a transaction changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeQuickCategories(limit: Int): Flow<List<CategoryEntity>> =
        combine(categories.observeAll(), transactions.observeCount()) { _, _ -> Unit }.mapLatest { quickCategories(limit) }

    // ---- cash in hand

    /** Null until the user has counted their cash once: before that there is nothing honest to start from. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeCashInHand(): Flow<CashInHand?> = accounts.observeAll()
        .map { all -> all.firstOrNull { it.type == AccountType.CASH } }
        .distinctUntilChanged()
        .flatMapLatest { cash ->
            val counted = cash?.balancePaise
            val countedAt = cash?.balanceAsOf
            if (cash == null || counted == null || countedAt == null) {
                flowOf(null)
            } else {
                transactions.observeCashMovementSince(cash.id, countedAt).map { CashInHand(counted + it, counted, countedAt) }
            }
        }

    suspend fun cashInHand(): CashInHand? {
        val cash = cashAccount() ?: return null
        val counted = cash.balancePaise ?: return null
        val countedAt = cash.balanceAsOf ?: return null
        return CashInHand(counted + transactions.cashMovementSince(cash.id, countedAt), counted, countedAt)
    }

    /**
     * Records what the user actually counted in their wallet. When it's less than expected and
     * [logShortfall] is set, the gap is saved as one "unaccounted" cash spend just before the
     * count, so spending totals stay honest without logging every chai.
     */
    suspend fun countCash(countedPaise: Long, logShortfall: Boolean) {
        val cash = cashAccount() ?: return
        val now = System.currentTimeMillis()
        val expected = cashInHand()?.balancePaise
        if (logShortfall && expected != null && expected > countedPaise) {
            saveNew(
                EditorInput(
                    amountPaise = expected - countedPaise,
                    direction = Direction.DEBIT,
                    // Just before the count, so it closes the old period instead of opening the new one.
                    occurredAt = now - 1,
                    hasTime = true,
                    payeeName = null,
                    categoryId = categories.findByName(SeedData.MISC)?.id,
                    kind = TxnKind.SPEND,
                    accountId = cash.id,
                    notes = UNACCOUNTED_NOTE,
                    rememberForPayee = false,
                ),
                Source.MANUAL,
                "cash-count",
                null,
                null,
            )
        }
        accounts.update(cash.copy(balancePaise = countedPaise, balanceAsOf = now))
        onChange.onDataChanged()
    }

    companion object {
        const val UNACCOUNTED_NOTE = "Unaccounted cash"

        /** "40", "₹40", "1,250.50" as an amount to search for; null when the query isn't one. */
        fun searchAmount(query: String): Long? {
            val cleaned = query.trim().removePrefix("₹").removePrefix("Rs").removePrefix("rs").trim().replace(",", "")
            if (cleaned.isEmpty() || !cleaned.all { it.isDigit() || it == '.' }) return null
            return com.finclave.parsers.Money.toPaise(cleaned)?.takeIf { it > 0 }
        }
        private const val SEARCH_LIMIT = 300
        private const val QUICK_HISTORY_MILLIS = 90L * 24 * 60 * 60 * 1000
    }
}
