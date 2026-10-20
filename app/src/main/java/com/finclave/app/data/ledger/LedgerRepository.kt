package com.finclave.app.data.ledger

import androidx.room.withTransaction
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.EditorInput
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.LedgerEntryEntity
import com.finclave.app.data.db.LedgerEntryKind
import com.finclave.app.data.db.PersonBalance
import com.finclave.app.data.db.SplitEntity
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.KindRules
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlin.math.abs

/** One line of a person's history. [amountPaise] is signed: positive means they owe the user more. */
data class LedgerLine(
    val at: Long,
    val title: String,
    val detail: String?,
    val amountPaise: Long,
    /** Set for a line that comes from a transaction (open it to change it). */
    val transactionId: Long? = null,
    /** Set for a manual entry (it can be deleted). */
    val entryId: Long? = null,
)

/** What everyone owes together. */
data class LendingTotals(val owedToMePaise: Long, val iOwePaise: Long) {
    val isEmpty: Boolean get() = owedToMePaise == 0L && iOwePaise == 0L
}

/** A share of a payment someone else owes, as typed in the editor. */
data class SplitShare(val name: String, val amountPaise: Long)

/**
 * Who owes whom. A balance is never stored: it is worked out from loan transactions
 * (lent, repaid, borrowed, paid back), splits of the user's payments, and manual entries
 * (owed from before, forgiven, corrections), so it is always consistent with them.
 */
class LedgerRepository(
    private val db: FinClaveDatabase,
    private val repository: Repository,
    private val ingestor: Ingestor,
    private val onChange: ChangeListener = ChangeListener {},
) {

    private val ledger = db.ledgerDao()

    fun observeBalances(): Flow<List<PersonBalance>> = ledger.observeBalances()

    fun observeTotals(): Flow<LendingTotals> = ledger.observeBalances().map { balances ->
        LendingTotals(
            owedToMePaise = balances.filter { it.balancePaise > 0 }.sumOf { it.balancePaise },
            iOwePaise = balances.filter { it.balancePaise < 0 }.sumOf { -it.balancePaise },
        )
    }

    fun observeBalance(payeeId: Long): Flow<PersonBalance?> = ledger.observeBalance(payeeId)

    fun observeHistory(payeeId: Long): Flow<List<LedgerLine>> =
        combine(ledger.observeLoanRows(payeeId), ledger.observeSplitLines(payeeId), ledger.observeEntries(payeeId)) { loans, splits, entries ->
            val lines = ArrayList<LedgerLine>()
            loans.forEach { row ->
                val txn = row.txn
                val signed = when (txn.kind) {
                    TxnKind.LOAN_GIVEN, TxnKind.REPAID_BY_ME -> txn.amountPaise
                    else -> -txn.amountPaise
                }
                // Paid to or received from someone else on this person's behalf.
                val via = row.payeeName?.takeIf { txn.ledgerPayeeId != null }
                    ?.let { if (txn.direction == Direction.DEBIT) "Paid to $it" else "From $it" }
                lines += LedgerLine(
                    at = txn.occurredAt,
                    title = when (txn.kind) {
                        TxnKind.LOAN_GIVEN -> "You lent"
                        TxnKind.LOAN_REPAID -> "They paid you back"
                        TxnKind.BORROWED -> "You borrowed"
                        else -> "You paid back"
                    },
                    detail = listOfNotNull(via, row.accountName, txn.notes).joinToString(" · ").ifEmpty { null },
                    amountPaise = signed,
                    transactionId = txn.id,
                )
            }
            splits.forEach { split ->
                lines += LedgerLine(
                    at = split.occurredAt,
                    title = "Their share" + (split.paidTo?.let { " at $it" } ?: ""),
                    detail = split.notes,
                    amountPaise = split.amountPaise,
                    transactionId = split.transactionId,
                )
            }
            entries.forEach { entry ->
                lines += LedgerLine(
                    at = entry.occurredAt,
                    title = when (entry.kind) {
                        LedgerEntryKind.OPENING -> "From before"
                        LedgerEntryKind.FORGIVEN -> if (entry.amountPaise < 0) "You let it go" else "They let it go"
                        LedgerEntryKind.ADJUSTMENT -> "Adjusted"
                    },
                    detail = entry.note,
                    amountPaise = entry.amountPaise,
                    entryId = entry.id,
                )
            }
            lines.sortedByDescending { it.at }
        }

    /**
     * What [personId] owes the user (positive) leaving out [excluding], the transaction being
     * edited, so the editor can show the balance before and after it.
     */
    suspend fun balanceWithout(personId: Long, excluding: TransactionEntity?): Long {
        val balance = ledger.balance(personId)?.balancePaise ?: 0L
        if (excluding == null || excluding.isDeleted) return balance
        val own = if ((excluding.ledgerPayeeId ?: excluding.payeeId) == personId) {
            KindRules.ledgerEffect(excluding.kind, excluding.direction, excluding.amountPaise)
        } else {
            0L
        }
        val split = ledger.splitsOf(excluding.id).filter { it.payeeId == personId }.sumOf { it.amountPaise }
        return balance - own - split
    }

    /** Someone who owed (or was owed) before FinClave knew: "Rahul owes me ₹500". [amountPaise] positive = they owe the user. */
    suspend fun addOpening(name: String, amountPaise: Long, note: String?): Long? {
        val payee = ingestor.resolvePayee(name.trim(), null, System.currentTimeMillis()) ?: return null
        addEntry(payee.id, amountPaise, LedgerEntryKind.OPENING, note)
        return payee.id
    }

    suspend fun addEntry(payeeId: Long, amountPaise: Long, kind: LedgerEntryKind, note: String?) {
        if (amountPaise == 0L) return
        val now = System.currentTimeMillis()
        ledger.insertEntry(
            LedgerEntryEntity(payeeId = payeeId, amountPaise = amountPaise, kind = kind, note = note?.trim()?.ifEmpty { null }, occurredAt = now, createdAt = now),
        )
        onChange.onDataChanged()
    }

    suspend fun deleteEntry(id: Long) {
        ledger.deleteEntry(id)
        onChange.onDataChanged()
    }

    /**
     * Lets the whole balance go. What they still owed becomes a gift from the user (it was never
     * counted as spending, so totals don't change); what the user owed, a gift to the user.
     */
    suspend fun forgive(payeeId: Long) {
        val balance = ledger.balance(payeeId)?.balancePaise ?: return
        addEntry(payeeId, -balance, LedgerEntryKind.FORGIVEN, null)
    }

    /**
     * Settled in cash: recorded as a cash transaction (repaid to the user, or paid back by them),
     * so cash in hand stays right too.
     */
    suspend fun settleInCash(payeeId: Long, amountPaise: Long) {
        val balance = ledger.balance(payeeId) ?: return
        if (amountPaise <= 0 || balance.balancePaise == 0L) return
        val theyPay = balance.balancePaise > 0
        val cash = repository.cashAccount()
        val id = repository.saveNew(
            EditorInput(
                amountPaise = amountPaise,
                direction = if (theyPay) Direction.CREDIT else Direction.DEBIT,
                occurredAt = System.currentTimeMillis(),
                hasTime = true,
                // Attached to the person below by id; looking them up by name could pick someone else.
                payeeName = null,
                categoryId = null,
                kind = if (theyPay) TxnKind.LOAN_REPAID else TxnKind.REPAID_BY_ME,
                accountId = cash?.id,
                notes = "Settled in cash",
                rememberForPayee = false,
            ),
            Source.MANUAL,
            "ledger:cash",
            null,
            null,
        )
        db.transactionDao().setPayee(id, payeeId, System.currentTimeMillis())
        onChange.onDataChanged()
    }

    suspend fun splitsOf(transactionId: Long): List<SplitShare> =
        ledger.splitsOf(transactionId).mapNotNull { split ->
            repository.getPayee(split.payeeId)?.let { SplitShare(it.displayName, split.amountPaise) }
        }

    /**
     * Replaces who owes what of a payment. Names find existing payees, or create people.
     * The payment's own spending becomes what's left: the user's share.
     */
    suspend fun setSplits(transactionId: Long, shares: List<SplitShare>) = db.withTransaction {
        val now = System.currentTimeMillis()
        ledger.deleteSplitsOf(transactionId)
        var total = 0L
        for (share in shares) {
            if (share.amountPaise <= 0 || share.name.isBlank()) continue
            val payee = ingestor.resolvePayee(share.name.trim(), null, now) ?: continue
            ledger.insertSplit(SplitEntity(transactionId = transactionId, payeeId = payee.id, amountPaise = share.amountPaise, createdAt = now))
            total += share.amountPaise
        }
        ledger.setSplitTotal(transactionId, total, now)
    }.also { onChange.onDataChanged() }

    companion object {
        /** A friendly nudge to send: "Hi Sumit, just a reminder about the ₹2,000 from 5 Sep 🙂". */
        fun reminderText(balance: PersonBalance): String {
            val first = balance.displayName.trim().split(' ').first()
            val since = balance.lastAt?.takeIf { it > 0 }?.let { " (last on ${Timestamps.dateOf(it).let { d -> "${d.dayOfMonth} ${d.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase)}" }})" }.orEmpty()
            return "Hi $first, just a reminder: ${Money.formatInr(abs(balance.balancePaise))} is pending$since. No rush 🙂"
        }
    }
}
