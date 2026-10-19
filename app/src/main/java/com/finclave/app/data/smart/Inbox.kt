package com.finclave.app.data.smart

import androidx.room.withTransaction
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.Totals
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountOwnership
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.CategoryType
import com.finclave.app.data.db.DismissedSuggestionEntity
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.Ingestor
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.SeedData
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Direction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext

/** One thing for the user to decide. Each card resolves one or more transactions in one tap. */
sealed interface InboxCard {
    /** Stable across rebuilds: the list key, and what a "no" is remembered under. */
    val key: String
    val transactionIds: List<Long>

    /**
     * Messages arrived for an account the user hasn't said is theirs (a parent's account linked
     * to the same phone number). Nothing is recorded for it until they answer.
     */
    data class AccountQuestion(
        override val key: String,
        val account: AccountEntity,
        val messageCount: Int,
        val lastAt: Long,
    ) : InboxCard {
        override val transactionIds get() = emptyList<Long>()
    }

    /**
     * Money from someone who owes the user ("Sumit owes you ₹2,000; ₹500 from Sumit: a repayment?"),
     * or to someone the user owes. [kind] is what "yes" makes it.
     */
    data class Repayment(
        override val key: String,
        val row: TxnRow,
        val balancePaise: Long,
        val kind: TxnKind,
    ) : InboxCard {
        override val transactionIds get() = listOf(row.txn.id)
    }

    /** The same amount left one account and reached another: a transfer between your own accounts? */
    data class Transfer(override val key: String, val debit: TxnRow, val credit: TxnRow) : InboxCard {
        override val transactionIds get() = listOf(debit.txn.id, credit.txn.id)
    }

    /** Looks like a credit card bill payment, which is a transfer, not spending. */
    data class CardBill(override val key: String, val row: TxnRow) : InboxCard {
        override val transactionIds get() = listOf(row.txn.id)
    }

    /** A payment with no payee that fits one regular payee's rhythm and amount. */
    data class PayeeGuess(override val key: String, val row: TxnRow, val payee: PayeeEntity, val recurrence: Recurrence) : InboxCard {
        override val transactionIds get() = listOf(row.txn.id)
    }

    /**
     * A repeating payment (same amount, same bank wording, steady rhythm) where one occurrence
     * has a known payee: are the nameless ones the same payee? [applyTo] also covers nameless
     * occurrences already reviewed, which still deserve the name.
     */
    data class SeriesPayee(
        override val key: String,
        val rows: List<TxnRow>,
        val applyTo: List<Long>,
        val payee: PayeeEntity,
        val series: Series,
    ) : InboxCard {
        override val transactionIds get() = rows.map { it.txn.id }
    }

    /** A repeating payment that nobody has named: naming it once names every occurrence. */
    data class NameSeries(
        override val key: String,
        val rows: List<TxnRow>,
        val applyTo: List<Long>,
        val series: Series,
    ) : InboxCard {
        override val transactionIds get() = rows.map { it.txn.id }
    }

    /**
     * Transactions that need a category. A business's payments are grouped, so a backlog of 30
     * electricity bills is one decision. A person can be paid for anything, so only payments of
     * the same amount are grouped (30 × ₹40 to the milkman, but not ₹100 and ₹1,000 to a brother).
     */
    data class NeedsCategory(
        override val key: String,
        val rows: List<TxnRow>,
        val payeeId: Long?,
        val payeeName: String?,
        val direction: Direction,
        val predicted: List<CategoryEntity>,
        val payeeType: PayeeType? = null,
    ) : InboxCard {
        override val transactionIds get() = rows.map { it.txn.id }
        val totalPaise: Long get() = rows.sumOf { it.txn.amountPaise }
    }
}

data class Inbox(val cards: List<InboxCard>) {
    val transactionCount: Int get() = cards.sumOf { it.transactionIds.size }
}

/**
 * Builds the Review Inbox and carries out its answers. Every answer marks the transactions as
 * reviewed; a "no" to a suggestion is remembered so the same question never comes back.
 */
class InboxRepository(private val db: FinClaveDatabase, private val onChange: ChangeListener = ChangeListener {}) {

    private val transactions = db.transactionDao()
    private val payees = db.payeeDao()
    private val categories = db.categoryDao()
    private val rules = db.ruleDao()
    private val ingestor = Ingestor(db)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<Inbox> =
        combine(transactions.observeUnreviewed(), categories.observeAll(), db.rawEventDao().observeHeldSummaries()) { rows, all, _ ->
            rows to all
        }.mapLatest { (rows, all) -> build(rows, all) }

    suspend fun build(unreviewed: List<TxnRow>, allCategories: List<CategoryEntity>): Inbox {
        val now = System.currentTimeMillis()
        val dismissed = rules.dismissedKeys().toSet()
        val history = transactions.history(now - HISTORY_MILLIS)
        val pairs = transactions.transferCandidates(TRANSFER_WINDOW_MILLIS)
        val pairRows = transactions.getRows(pairs.flatMap { listOf(it.debitId, it.creditId) }.distinct()).associateBy { it.txn.id }
        val recurrences = Suggestions.recurrences(history.filter { it.occurredAt >= now - RECURRENCE_MILLIS })
        val guessPayees = HashMap<Long, PayeeEntity?>()
        val allSeries = Suggestions.series(transactions.seriesRows(now - HISTORY_MILLIS))
        val balances = db.ledgerDao().balances().associate { it.payeeId to it.balancePaise }
        val heldSummaries = db.rawEventDao().heldSummaries()
        val heldAccounts = heldSummaries.mapNotNull { db.accountDao().getById(it.accountId) }.associateBy { it.id }

        return withContext(Dispatchers.Default) {
            val cards = ArrayList<InboxCard>()
            val used = HashSet<Long>()

            // Whose account is it: asked first, since nothing from it is recorded until answered.
            for (summary in heldSummaries) {
                val account = heldAccounts[summary.accountId] ?: continue
                if (account.ownership != AccountOwnership.UNKNOWN) continue
                cards.add(InboxCard.AccountQuestion("account:${account.id}", account, summary.count, summary.lastAt))
            }

            for (pair in pairs) {
                val key = "transfer:${pair.debitId}:${pair.creditId}"
                if (key in dismissed || pair.debitId in used || pair.creditId in used) continue
                val debit = pairRows[pair.debitId] ?: continue
                val credit = pairRows[pair.creditId] ?: continue
                cards.add(InboxCard.Transfer(key, debit, credit))
                used += pair.debitId
                used += pair.creditId
            }

            val unreviewedById = unreviewed.associateBy { it.txn.id }
            for (series in allSeries) {
                val waiting = series.rowIds.mapNotNull(unreviewedById::get)
                    .filter { it.txn.payeeId == null && it.txn.id !in used && Totals.needsCategory(it.txn) }
                if (waiting.isEmpty() || series.payeeIds.size > 1) continue
                val known = series.payeeIds.singleOrNull()
                val key = "series:${series.key}:${known ?: "new"}"
                if (key in dismissed) continue
                val applyTo = series.namelessIds
                if (known != null) {
                    val payee = guessPayees.getOrPut(known) { payees.getById(known) } ?: continue
                    cards.add(InboxCard.SeriesPayee(key, waiting, applyTo, payee, series))
                } else {
                    cards.add(InboxCard.NameSeries(key, waiting, applyTo, series))
                }
                used += waiting.map { it.txn.id }
            }

            // Money with someone who has an open balance is most likely settling it.
            for (row in unreviewed) {
                val txn = row.txn
                if (txn.id in used || !Totals.needsCategory(txn)) continue
                val balance = txn.payeeId?.let(balances::get) ?: continue
                val kind = when {
                    txn.direction == Direction.CREDIT && balance > 0 -> TxnKind.LOAN_REPAID
                    txn.direction == Direction.DEBIT && balance < 0 -> TxnKind.REPAID_BY_ME
                    else -> continue
                }
                val key = "repay:${txn.id}"
                if (key in dismissed) continue
                cards.add(InboxCard.Repayment(key, row, balance, kind))
                used += txn.id
            }

            val groups = LinkedHashMap<String, MutableList<TxnRow>>()
            for (row in unreviewed) {
                val txn = row.txn
                if (txn.id in used) continue
                val text = RuleMatcher.text(row.payeeName, txn.rawPayeeName, txn.vpa, txn.narration, txn.notes)
                val billKey = "bill:${txn.id}"
                if (txn.direction == Direction.DEBIT && txn.kind == TxnKind.SPEND && billKey !in dismissed && Suggestions.looksLikeCardBill(text)) {
                    cards.add(InboxCard.CardBill(billKey, row))
                    continue
                }
                if (!Totals.needsCategory(txn)) continue // filled in automatically; nothing to ask
                if (txn.payeeId == null && txn.direction == Direction.DEBIT) {
                    val guess = Suggestions.guessPayee(txn.amountPaise, txn.occurredAt, recurrences)
                    val guessKey = guess?.let { "guess:${txn.id}:${it.payeeId}" }
                    val payee = guess?.let { g -> guessPayees.getOrPut(g.payeeId) { payees.getById(g.payeeId) } }
                    if (guess != null && payee != null && guessKey !in dismissed) {
                        cards.add(InboxCard.PayeeGuess(guessKey!!, row, payee, guess))
                        continue
                    }
                }
                val groupKey = when {
                    txn.payeeId == null -> "row:${txn.id}"
                    row.payeeType == PayeeType.BUSINESS -> "payee:${txn.payeeId}:${txn.direction}"
                    else -> "payee:${txn.payeeId}:${txn.direction}:${txn.amountPaise}"
                }
                groups.getOrPut(groupKey) { ArrayList() }.add(row)
            }

            val byId = allCategories.associateBy { it.id }
            groups.entries
                .sortedWith(compareByDescending<Map.Entry<String, MutableList<TxnRow>>> { it.value.size }.thenByDescending { it.value.first().txn.occurredAt })
                .forEach { (key, rows) ->
                    val first = rows.first().txn
                    val fitting = { c: CategoryEntity -> (c.type == CategoryType.INCOME) == (first.direction == Direction.CREDIT) }
                    val predicted = Suggestions.predictCategories(first.amountPaise, first.direction, first.payeeId, first.occurredAt, history, limit = 6)
                        .mapNotNull(byId::get).filter(fitting).take(3)
                    cards.add(InboxCard.NeedsCategory(key, rows, first.payeeId, rows.first().payeeName, first.direction, predicted, rows.first().payeeType))
                }
            Inbox(cards)
        }
    }

    // ---- answers

    suspend fun confirmTransfer(card: InboxCard.Transfer) = db.withTransaction {
        val now = System.currentTimeMillis()
        transactions.linkAsTransfer(card.debit.txn.id, card.credit.txn.id, now)
        transactions.linkAsTransfer(card.credit.txn.id, card.debit.txn.id, now)
    }.also { onChange.onDataChanged() }

    /** "No" to a suggestion: never ask it again. The transactions themselves stay in the inbox if they still need a category. */
    suspend fun dismiss(card: InboxCard) = rules.dismiss(DismissedSuggestionEntity(card.key, System.currentTimeMillis()))

    suspend fun confirmRepayment(card: InboxCard.Repayment) {
        transactions.classify(listOf(card.row.txn.id), null, card.kind, System.currentTimeMillis())
        onChange.onDataChanged()
    }

    suspend fun markCardBillAsTransfer(card: InboxCard.CardBill) {
        transactions.classify(listOf(card.row.txn.id), null, TxnKind.TRANSFER, System.currentTimeMillis())
        onChange.onDataChanged()
    }

    /** Puts the payment on the guessed payee, and gives it that payee's usual category and meaning. */
    suspend fun confirmPayee(card: InboxCard.PayeeGuess) = db.withTransaction {
        assignPayee(listOf(card.row.txn.id), listOf(card.row), card.payee)
    }.also { onChange.onDataChanged() }

    /** "Yes, these are MyJio too." */
    suspend fun confirmSeriesPayee(card: InboxCard.SeriesPayee) = db.withTransaction {
        assignPayee(card.applyTo, card.rows, card.payee)
    }.also { onChange.onDataChanged() }

    /** Names every payment in a repeating series at once; an existing payee of that name is reused. */
    suspend fun nameSeries(card: InboxCard.NameSeries, name: String) = db.withTransaction {
        val payee = ingestor.resolvePayee(name.trim(), null, System.currentTimeMillis()) ?: return@withTransaction
        assignPayee(card.applyTo, card.rows, payee)
    }.also { onChange.onDataChanged() }

    /**
     * Sets [payee] on [ids]. Where the payee has a remembered category or meaning, the waiting
     * [rows] get it and are done; otherwise they stay in the inbox, now asked under the payee's name.
     */
    private suspend fun assignPayee(ids: List<Long>, rows: List<TxnRow>, payee: PayeeEntity) {
        val now = System.currentTimeMillis()
        transactions.setPayeeFor(ids, payee.id, now)
        for (row in rows) {
            val txn = row.txn
            val kind = KindRules.forDirection(payee.defaultKind, txn.direction)
            if (payee.defaultCategoryId == null && kind == null) continue
            transactions.classify(listOf(txn.id), payee.defaultCategoryId ?: txn.categoryId, kind ?: txn.kind, now)
        }
    }

    /**
     * Answers a [InboxCard.NeedsCategory] for all its transactions. With [rememberForPayee], the
     * answer also becomes the payee's default for everything that arrives later.
     */
    suspend fun classify(card: InboxCard.NeedsCategory, categoryId: Long?, kind: TxnKind, rememberForPayee: Boolean) = db.withTransaction {
        val now = System.currentTimeMillis()
        transactions.classify(card.transactionIds, categoryId, kind, now)
        if (rememberForPayee && card.payeeId != null) {
            val current = payees.getById(card.payeeId)
            payees.setDefaults(card.payeeId, categoryId ?: current?.defaultCategoryId, KindRules.toStored(kind) ?: current?.defaultKind)
        }
    }.also { onChange.onDataChanged() }

    suspend fun skip(card: InboxCard) {
        transactions.markReviewed(card.transactionIds, System.currentTimeMillis())
    }

    /**
     * Clears an old backlog in one go: everything still uncategorised and older than [days]
     * becomes Misc (money out) or Other Income (money in). Returns how many were filed.
     */
    suspend fun fileOlderThan(days: Int): Int = db.withTransaction {
        val cutoff = System.currentTimeMillis() - days * DAY_MILLIS
        val old = transactions.getUnreviewed().filter { it.txn.occurredAt < cutoff && Totals.needsCategory(it.txn) }
        val now = System.currentTimeMillis()
        val misc = categories.findByName(SeedData.MISC)?.id
        val otherIncome = categories.findByName(SeedData.OTHER_INCOME)?.id
        val (debits, credits) = old.partition { it.txn.direction == Direction.DEBIT }
        if (debits.isNotEmpty()) transactions.classify(debits.map { it.txn.id }, misc, TxnKind.SPEND, now)
        if (credits.isNotEmpty()) transactions.classify(credits.map { it.txn.id }, otherIncome, TxnKind.INCOME, now)
        old.size
    }.also { if (it > 0) onChange.onDataChanged() }

    suspend fun countOlderThan(days: Int): Int {
        val cutoff = System.currentTimeMillis() - days * DAY_MILLIS
        return transactions.getUnreviewed().count { it.txn.occurredAt < cutoff && Totals.needsCategory(it.txn) }
    }

    companion object {
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000
        private const val HISTORY_MILLIS = 180 * DAY_MILLIS
        private const val RECURRENCE_MILLIS = 90 * DAY_MILLIS
        /** Bank-to-bank money usually lands the same day; statement rows only carry dates, so allow a little slack. */
        private const val TRANSFER_WINDOW_MILLIS = 3 * DAY_MILLIS
    }
}
