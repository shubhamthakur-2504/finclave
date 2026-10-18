package com.finclave.parsers.text

import com.finclave.parsers.Channel
import com.finclave.parsers.Dates
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import com.finclave.parsers.Names
import com.finclave.parsers.NarrationParser
import com.finclave.parsers.ParsedTransaction
import java.time.LocalDateTime

/**
 * Parses a bank's own transaction alert: the text of a bank SMS (shared by hand today, read
 * from the SMS app's notification later) or of a bank app notification.
 *
 * It only accepts text that states a completed debit or credit. OTPs, payment requests,
 * reminders and failures return null so they can never become transactions.
 */
object BankAlertParser : TextParser {

    private val NOT_A_TRANSACTION = Regex(
        """(?i)\bOTP\b|one[- ]time password|verification code|\bhas requested\b|requested money|collect request|""" +
            """\bis due\b|\bdue on\b|\bdue date\b|will be debited|will be deducted|\bscheduled\b|\bupcoming\b|""" +
            """\bfailed\b|\bdeclined\b|\bunsuccessful\b|could not be|\bnot processed\b|\breminder\b|\bstatement is\b|""" +
            // Deposit renewals move no money. (TDS is read as a debit: whether it hit a tracked
            // account or only a fixed deposit is decided by the account it names.)
            """\bS?TDR\b|\brolled over\b""",
    )

    /** Banks end real alerts with "Never share OTP..."; drop that before looking for OTP messages. */
    private val SAFETY_FOOTER = Regex("""(?i)\b(never|do not|don't|dont)\s+share\b[^.\n]*""")

    private val DEBIT_VERB = Regex("""(?i)\b(debited|sent|paid|spent|withdrawn|deducted|purchase|transferred from)\b""")
    private val CREDIT_VERB = Regex("""(?i)\b(credited|received|deposited|refunded)\b""")

    private val AMOUNT = Regex("""(?i)(?:₹|(?<![A-Za-z])INR\.?|(?<![A-Za-z])Rs\.?)\s*(\d[\d,]*(?:\.\d{1,2})?)""")
    private val AMOUNT_AFTER_VERB = Regex(
        """(?i)\b(?:debited|credited)\s+(?:by|for|with)\s+(?:₹|INR\.?|Rs\.?)?\s*(\d[\d,]*(?:\.\d{1,2})?)""",
    )
    private val BALANCE_LABEL_BEFORE = Regex("""(?i)(bal|balance|lmt|limit)\s*(is|:|-|of)?\s*$""")

    private val BALANCE_AVAILABLE = Regex(
        """(?i)(?:avl\.?|avail(?:able)?\.?)\s*bal(?:ance)?\.?\s*(?:is|:|-)?\s*(?:₹|INR\.?|Rs\.?)?\s*(\d[\d,]*(?:\.\d{1,2})?)""",
    )
    private val BALANCE_ANY = Regex(
        """(?i)\bbal(?:ance)?\.?\s*(?:is|:|-)?\s*(?:₹|INR\.?|Rs\.?)?\s*(\d[\d,]*(?:\.\d{1,2})?)""",
    )

    private val ACCOUNT = Regex(
        """(?i)\b(?:a/c|acc|ac|acct|account|card)(?=[\s.:#\-]|[Xx*]+\d)\.?\s*(?:no\.?|number)?\s*[:\-]?\s*""" +
            """(?:ending\s*(?:with|in)?\s*)?\d{0,4}[Xx*.\s]*(\d{3,})""",
    )

    /** Central Bank writes dates without separators: "on 24082026". */
    private val COMPACT_DATE = Regex("""(?i)\bon\s+(\d{2})(\d{2})(20\d{2})\b""")

    /** NEFT/RTGS references are letters and digits: "Ref No./XUTR/AXISP00830752246". */
    private val TRANSFER_REF = Regex("""(?i)\bRef\.?\s*No[.:]*\s*/?(?:[A-Z]{4}/)?([A-Z]{4}[A-Z0-9]{8,20})\b""")

    private val REF_LABELLED = Regex(
        """(?i)\b(?:UPI\s*Ref(?:erence)?\.?\s*(?:No\.?|ID|Number)?|Ref(?:erence)?\.?\s*(?:No\.?|ID|Number)?|Refno|UTR|RRN|""" +
            """IMPS\s*Ref(?:\s*No\.?)?|Txn\s*(?:ID|No\.?)|UPI)\s*[:.\-#]?\s*(\d{9,16})(?!\d)""",
    )
    private val STRUCTURED_NARRATION = Regex(
        """(?im)\b(?:UPI|IMPS|NEFT)/[^\n?;]+?(?=\s+(?:not you|if not|call|sms|avl|bal)\b|[?;]|$)""",
    )

    private const val NAME = """([A-Za-z0-9][A-Za-z0-9 .&'*_-]{1,40}?)"""
    private const val NAME_END =
        """(?=\s+(?:on|ref|refno|upi|via|at|from|not|for|thru|through|using|avl|bal)\b|\s*[.,;()\n]|\s*-\s*[A-Za-z]{2,8}\s*$|\s*$)"""
    private val TO_NAME = Regex("""(?i)\b(?:trf to|transfer(?:red)? to|paid to|sent to|to)\s+$NAME$NAME_END""")
    private val FROM_NAME = Regex("""(?i)\b(?:transfer from|received from|from|by)(?:\.\s*|\s+)$NAME$NAME_END""")
    private val AT_MERCHANT = Regex("""(?i)\bat\s+$NAME$NAME_END""")
    private val THEN_CREDITED = Regex("""(?i);\s*([A-Za-z0-9][A-Za-z0-9 .&'_-]{1,40}?)\s+credited""")
    private val NOT_A_NAME = Regex("""(?i)^(a/c|ac|acct|account|your|vpa|card|upi|bank|the|a|an|linked|date|you|us|credit|debit|rs|inr|neft|imps|rtgs|cash|cheque|chq|transfer|atm|pos)\b""")
    private val MENTIONS_ACCOUNT = Regex("""(?i)\ba/c\b|\bacct\b|\baccount\b|\bcard\b""")

    override fun parse(text: String, receivedAt: LocalDateTime): ParsedTransaction? {
        if (NOT_A_TRANSACTION.containsMatchIn(SAFETY_FOOTER.replace(text, " "))) return null

        val debitAt = DEBIT_VERB.find(text)?.range?.first
        val creditAt = CREDIT_VERB.find(text)?.range?.first
        // "A/c debited ... and credited to a/c ..." names both sides; the first verb is about your account.
        val direction = when {
            debitAt == null && creditAt == null -> return null
            creditAt == null -> Direction.DEBIT
            debitAt == null -> Direction.CREDIT
            debitAt < creditAt -> Direction.DEBIT
            else -> Direction.CREDIT
        }

        val amountPaise = findAmount(text) ?: return null
        if (amountPaise <= 0) return null

        val structured = STRUCTURED_NARRATION.find(text)?.value?.let(NarrationParser::parse)
        val vpa = Names.findVpa(text)
        val numericRef = REF_LABELLED.find(text)?.groupValues?.get(1) ?: structured?.refNo
        val payee = structured?.payeeName ?: findPayee(text, direction)
        val lower = text.lowercase()
        val channel = when {
            // Tax deducted at source: a deduction by the bank, like a charge.
            Regex("""(?i)\bTDS\b""").containsMatchIn(text) -> Channel.CHARGES
            Regex("""(?i)\bIMPS\b""").containsMatchIn(text) -> Channel.IMPS
            Regex("""(?i)\bNEFT\b""").containsMatchIn(text) -> Channel.NEFT
            Regex("""(?i)\bRTGS\b""").containsMatchIn(text) -> Channel.RTGS
            Regex("""(?i)\bUPI\b""").containsMatchIn(text) || vpa != null -> Channel.UPI
            Regex("""(?i)\bATM\b|\bwithdrawn\b""").containsMatchIn(text) -> Channel.ATM
            Regex("""(?i)\bPOS\b""").containsMatchIn(text) ||
                (lower.contains("card") && Regex("""(?i)\b(spent|purchase)\b""").containsMatchIn(text)) -> Channel.POS
            else -> Channel.OTHER
        }
        val refNo = numericRef
            ?: TRANSFER_REF.find(text)?.groupValues?.get(1)?.uppercase()?.takeIf { channel == Channel.NEFT || channel == Channel.RTGS }

        val compact = COMPACT_DATE.find(text)?.let { m ->
            runCatching { java.time.LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()
        }
        val found = compact?.let { com.finclave.parsers.ParsedDateTime(it, null) } ?: Dates.find(text, receivedAt.toLocalDate())
        // A time printed in the message wins; otherwise the arrival time is right for a message from today.
        val date = found?.date ?: receivedAt.toLocalDate()
        val time = found?.time ?: receivedAt.toLocalTime().takeIf { date == receivedAt.toLocalDate() }

        return ParsedTransaction(
            amountPaise = amountPaise,
            direction = direction,
            channel = channel,
            date = date,
            time = time,
            // "withdrawn at SBI ATM" names a machine, not a payee.
            payeeName = payee?.let(Names::stripHonorific)?.takeUnless { channel == Channel.ATM },
            vpa = vpa,
            refNo = refNo,
            accountLast4 = ACCOUNT.find(text)?.groupValues?.get(1)?.takeLast(4),
            balanceAfterPaise = findBalance(text),
            narration = text.replace(Regex("""\s+"""), " ").trim(),
            isReversal = Regex("""(?i)\b(reversed|reversal|refund(ed)?)\b""").containsMatchIn(text),
        )
    }

    private fun findAmount(text: String): Long? {
        for (m in AMOUNT.findAll(text)) {
            val before = text.substring(0, m.range.first)
            if (BALANCE_LABEL_BEFORE.containsMatchIn(before)) continue
            return Money.toPaise(m.groupValues[1])
        }
        return AMOUNT_AFTER_VERB.find(text)?.let { Money.toPaise(it.groupValues[1]) }
    }

    private fun findBalance(text: String): Long? {
        val match = BALANCE_AVAILABLE.find(text) ?: BALANCE_ANY.find(text) ?: return null
        return Money.toPaise(match.groupValues[1])
    }

    private fun findPayee(text: String, direction: Direction): String? {
        val patterns = if (direction == Direction.DEBIT) {
            listOf(THEN_CREDITED, TO_NAME, AT_MERCHANT)
        } else {
            listOf(FROM_NAME)
        }
        for (pattern in patterns) {
            for (m in pattern.findAll(text)) {
                val name = m.groupValues[1].trim().trim('-', '.', '*').trim()
                if (name.length < 2 || name.none { it.isLetter() }) continue
                // Names are written in capitals or Title Case; lower-case hits are prose ("to report").
                if (pattern !== THEN_CREDITED && name.first().isLowerCase()) continue
                if (NOT_A_NAME.containsMatchIn(name) || MENTIONS_ACCOUNT.containsMatchIn(name)) continue
                if (name.contains('@')) continue
                return name
            }
        }
        return null
    }
}
