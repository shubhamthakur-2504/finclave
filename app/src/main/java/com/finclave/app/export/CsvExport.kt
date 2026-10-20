package com.finclave.app.export

import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.app.ui.common.label
import com.finclave.parsers.Direction

/** Every transaction as a spreadsheet: one row each, oldest first, amounts in rupees. */
object CsvExport {

    val HEADER = listOf(
        "Date", "Time", "Direction", "Amount", "Payee", "Category", "Type", "Counts as", "Account",
        "Paid via", "Reference", "UPI ID", "Note", "Bank description", "Others' share", "Source",
    )

    fun write(rows: List<TxnRow>, out: Appendable) {
        out.append(line(HEADER))
        for (row in rows) {
            val txn = row.txn
            val at = Timestamps.dateTime(txn.occurredAt)
            out.append(
                line(
                    listOf(
                        at.toLocalDate().toString(),
                        if (txn.hasTime) at.toLocalTime().withSecond(0).withNano(0).toString() else "",
                        if (txn.direction == Direction.DEBIT) "Out" else "In",
                        rupees(txn.amountPaise),
                        row.payeeName ?: txn.rawPayeeName.orEmpty(),
                        row.categoryName.orEmpty(),
                        txn.kind.label,
                        countsAs(txn.kind, txn.direction),
                        row.accountName.orEmpty(),
                        txn.channel.label,
                        txn.refNo.orEmpty(),
                        txn.vpa.orEmpty(),
                        txn.notes.orEmpty(),
                        txn.narration.orEmpty(),
                        if (txn.splitPaise > 0) rupees(txn.splitPaise) else "",
                        txn.source.label,
                    ),
                ),
            )
        }
    }

    /** Which total a transaction is part of, so a spreadsheet can add up the same numbers as the app. */
    private fun countsAs(kind: TxnKind, direction: Direction): String = when {
        kind == TxnKind.SPEND && direction == Direction.DEBIT -> "Spending"
        kind == TxnKind.REFUND && direction == Direction.CREDIT -> "Refund"
        kind == TxnKind.INCOME && direction == Direction.CREDIT -> "Income"
        else -> ""
    }

    fun rupees(paise: Long): String = "%d.%02d".format(paise / 100, paise % 100)

    private fun line(fields: List<String>): String = fields.joinToString(",", postfix = "\r\n", transform = ::field)

    /**
     * Quoted when needed. Text that a spreadsheet would run as a formula (=, +, -, @) gets a
     * leading apostrophe: a payee name or bank description must never become a formula.
     */
    fun field(value: String): String {
        val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }
}
