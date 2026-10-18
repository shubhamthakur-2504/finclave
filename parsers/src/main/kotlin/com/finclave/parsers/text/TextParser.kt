package com.finclave.parsers.text

import com.finclave.parsers.ParsedTransaction
import java.time.LocalDateTime

/**
 * Turns one piece of free text into a transaction, or null if the text is not a completed
 * transaction. Implementations are pure: the same parser serves shared text today and
 * notification text later.
 */
interface TextParser {
    /** [receivedAt] is when the text reached the app, used when the text carries no date of its own. */
    fun parse(text: String, receivedAt: LocalDateTime): ParsedTransaction?
}

/** Entry point for any free text: runs the parsers and keeps the reading that explains more of the text. */
object TextParsers {

    private val BANK_VERB = Regex("""(?i)\b(debited|credited|spent|withdrawn|sent|received|paid|deposited)\b""")
    private val BANK_NOUN = Regex("""(?i)\ba/c|\bacct\b|\bacc\b|\baccount\b|\bcard\b|\bac\b""")

    fun parse(text: String, receivedAt: LocalDateTime): ParsedTransaction? {
        val cleaned = text.replace(' ', ' ').trim()
        if (cleaned.isEmpty()) return null
        val looksLikeBankAlert = BANK_VERB.containsMatchIn(cleaned) && BANK_NOUN.containsMatchIn(cleaned)
        // On a tie the first parser wins, so order by which shape the text has.
        val ordered = if (looksLikeBankAlert) {
            listOf(BankAlertParser, UpiReceiptParser)
        } else {
            listOf(UpiReceiptParser, BankAlertParser)
        }
        return ordered.mapNotNull { it.parse(cleaned, receivedAt) }.maxByOrNull(::detail)
    }

    /** How many identifying fields a reading filled in. */
    private fun detail(txn: ParsedTransaction): Int =
        listOf(txn.payeeName, txn.vpa, txn.refNo, txn.accountLast4, txn.balanceAfterPaise, txn.time).count { it != null }
}
