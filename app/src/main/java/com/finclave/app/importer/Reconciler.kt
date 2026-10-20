package com.finclave.app.importer

import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.TransactionEntity
import com.finclave.parsers.Direction
import com.finclave.parsers.ParsedTransaction
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** One statement row and the key it would be saved under. */
data class StatementRow(val index: Int, val parsed: ParsedTransaction, val key: String, val date: LocalDate)

/** A statement compared with what FinClave already has for that account. */
data class Reconciliation(
    val statementCount: Int,
    /** Rows already saved under their own key (an earlier import, or a capture that had the reference). */
    val alreadySaved: Int,
    /**
     * Rows that match a captured or shared transaction saved under another key: same amount and
     * direction within a day. By row index; importing fills those in instead of adding them again.
     */
    val matched: Map<Int, TransactionEntity>,
    /** In the statement but never captured. Importing adds these. */
    val missing: List<StatementRow>,
    /** Saved in FinClave for this account and these dates, but not in the statement: a duplicate, or a wrong account. */
    val extra: List<TransactionEntity>,
) {
    val missingOutPaise: Long get() = missing.filter { it.parsed.direction == Direction.DEBIT }.sumOf { it.parsed.amountPaise }
    val missingInPaise: Long get() = missing.filter { it.parsed.direction == Direction.CREDIT }.sumOf { it.parsed.amountPaise }
}

object Reconciler {

    /**
     * [existing] is everything saved for the account (or for no account) around the statement's
     * dates, deleted rows included; [savedKeys] is which of the statement's keys exist at all.
     */
    fun compare(rows: List<StatementRow>, existing: List<TransactionEntity>, savedKeys: Set<String>, accountId: Long): Reconciliation {
        val statementKeys = rows.map { it.key }.toSet()
        // Anything saved under a statement key is that row; the rest can still be a capture of one.
        val pool = existing.filter { !it.isDeleted && it.dedupKey !in statementKeys }.toMutableList()
        val matched = LinkedHashMap<Int, TransactionEntity>()
        val missing = ArrayList<StatementRow>()
        var alreadySaved = 0
        for (row in rows) {
            if (row.key in savedKeys) {
                alreadySaved++
                continue
            }
            val match = pool.filter { isSamePayment(row, it) }.minByOrNull { abs(daysApart(row.date, it)) }
            if (match != null) {
                matched[row.index] = match
                pool.remove(match)
            } else {
                missing += row
            }
        }
        val first = rows.minOfOrNull { it.date }
        val last = rows.maxOfOrNull { it.date }
        val extra = if (first == null || last == null) {
            emptyList()
        } else {
            // A cash entry or a share with no account isn't this account's; only its own rows can be extra.
            pool.filter { it.accountId == accountId && Timestamps.dateOf(it.occurredAt) in first..last }
        }
        return Reconciliation(rows.size, alreadySaved, matched, missing, extra)
    }

    private fun isSamePayment(row: StatementRow, txn: TransactionEntity): Boolean {
        val parsed = row.parsed
        if (txn.amountPaise != parsed.amountPaise || txn.direction != parsed.direction) return false
        if (abs(daysApart(row.date, txn)) > 1) return false
        // Different references, or different UPI IDs, are different payments however alike they look.
        if (differ(normalRef(parsed.refNo), normalRef(txn.refNo))) return false
        if (differ(parsed.vpa?.lowercase(), txn.vpa?.lowercase())) return false
        return true
    }

    private fun daysApart(date: LocalDate, txn: TransactionEntity): Long = ChronoUnit.DAYS.between(date, Timestamps.dateOf(txn.occurredAt))

    private fun normalRef(ref: String?): String? = ref?.trim()?.uppercase()?.trimStart('0')?.takeIf { it.length >= 6 }

    private fun differ(a: String?, b: String?): Boolean = a != null && b != null && a != b
}
