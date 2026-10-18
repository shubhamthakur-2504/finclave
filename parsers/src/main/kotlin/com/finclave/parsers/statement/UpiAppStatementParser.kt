package com.finclave.parsers.statement

import com.finclave.parsers.Channel
import com.finclave.parsers.Dates
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import com.finclave.parsers.ParsedTransaction

/**
 * The transaction history a UPI app exports (PhonePe: History → Download statement, as CSV):
 *
 *   Date, Time, Transaction Details, Transaction ID, UTR, Transaction Type, Credit/debit instrument, Amount
 *   "Oct 13, 2026","08:54 pm","Paid to MYJIO","T2610...","792661989289","DEBIT","Paid by XXXX7272","299"
 *
 * Its value is the payee name: banks like Central Bank of India print only the sender's own name
 * on a UPI payment, while this file names who was paid (by the user's own contact name for
 * people: "Papa", "Di"). The UTR is the same number the bank prints as the RRN, so each row lands
 * on the bank's row for the same payment instead of duplicating it.
 */
internal object UpiAppStatementParser {

    private class Columns(
        val headerRow: Int,
        val date: Int,
        val time: Int?,
        val details: Int,
        val utr: Int,
        val txnId: Int?,
        val type: Int?,
        val instrument: Int?,
        val amount: Int,
    )

    private val DETAILS = Regex(
        """^(paid to|payment to|sent to|transfer to|received from|payment from|refund from|cashback from|reversal from)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val CREDIT_VERBS = setOf("received from", "payment from", "refund from", "cashback from", "reversal from")
    private val REVERSAL_VERBS = setOf("refund from", "reversal from")

    /** Null when [table] is not a UPI app's history (then it is read as a bank statement). */
    fun tryParse(table: List<List<String>>): StatementResult? {
        val cols = findColumns(table) ?: return null
        val everything = table.take(cols.headerRow + 1) + table.takeLast(15)
        val app = if (everything.flatten().any { it.contains("phonepe", ignoreCase = true) }) "PhonePe" else "UPI app"

        val transactions = ArrayList<ParsedTransaction>()
        var unreadable = 0
        for (index in cols.headerRow + 1 until table.size) {
            val cells = table[index]
            if (cells.all { it.isBlank() }) continue
            fun cell(i: Int?): String = i?.let { cells.getOrNull(it) }?.trim().orEmpty()

            val dateCell = cell(cols.date)
            if (dateCell.isEmpty()) continue
            val stamp = Dates.parseCell("$dateCell ${cell(cols.time)}".trim())
            val amount = Money.parse(cell(cols.amount))?.takeIf { it.paise > 0 }
            val details = cell(cols.details).replace(Regex("""\s+"""), " ")
            if (stamp == null || amount == null || details.isEmpty()) {
                // Footer lines ("This is an automatically generated statement...") start without a date.
                if (stamp != null) unreadable++
                continue
            }

            val match = DETAILS.find(details)
            val verb = match?.groupValues?.get(1)?.lowercase()
            val name = match?.groupValues?.get(2)?.trim()?.takeIf { it.count(Char::isLetter) >= 2 }
            val direction = when (cell(cols.type).uppercase()) {
                "DEBIT", "DR" -> Direction.DEBIT
                "CREDIT", "CR" -> Direction.CREDIT
                else -> if (verb in CREDIT_VERBS) Direction.CREDIT else Direction.DEBIT
            }
            transactions.add(
                ParsedTransaction(
                    amountPaise = amount.paise,
                    direction = direction,
                    channel = Channel.UPI,
                    date = stamp.date,
                    time = stamp.time,
                    payeeName = name,
                    refNo = cell(cols.utr).filter(Char::isDigit).takeIf { it.length >= 9 },
                    accountLast4 = cell(cols.instrument).filter(Char::isDigit).takeIf { it.length >= 4 }?.takeLast(4),
                    narration = details,
                    isReversal = verb in REVERSAL_VERBS,
                    // PhonePe words online merchant payments "Payment to Google" (ids starting OLEX), people "Paid to".
                    payeeIsBusiness = (verb == "payment to" || cell(cols.txnId).startsWith("OLEX", ignoreCase = true)).takeIf { it },
                ),
            )
        }
        transactions.sortBy { it.date!!.atTime(it.time ?: java.time.LocalTime.MIDNIGHT) }

        return StatementResult(
            bankName = null,
            accountLast4 = transactions.mapNotNull { it.accountLast4 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
            transactions = transactions,
            unreadableRows = unreadable,
            hasBalanceColumn = false,
            balanceChecks = 0,
            balanceMismatches = 0,
            closingBalancePaise = null,
            upiApp = app,
        )
    }

    private fun findColumns(table: List<List<String>>): Columns? {
        for (index in 0 until minOf(table.size, 40)) {
            val titles = table[index].map { it.trim().lowercase() }
            fun col(vararg names: String) = titles.indexOfFirst { it in names }.takeIf { it >= 0 }
            val details = col("transaction details", "details") ?: continue
            val utr = col("utr", "utr no.", "utr no", "upi ref no", "upi ref no.") ?: continue
            val date = col("date") ?: continue
            val amount = col("amount") ?: continue
            return Columns(
                headerRow = index,
                date = date,
                time = col("time"),
                details = details,
                utr = utr,
                txnId = col("transaction id"),
                type = col("transaction type", "type"),
                instrument = titles.indexOfFirst { it.contains("instrument") }.takeIf { it >= 0 },
                amount = amount,
            )
        }
        return null
    }
}
