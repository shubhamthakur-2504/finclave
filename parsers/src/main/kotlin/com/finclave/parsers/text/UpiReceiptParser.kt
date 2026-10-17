package com.finclave.parsers.text

import com.finclave.parsers.Channel
import com.finclave.parsers.Dates
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import com.finclave.parsers.Names
import com.finclave.parsers.ParseWarning
import com.finclave.parsers.ParsedTransaction
import java.time.LocalDateTime

/**
 * Parses a UPI app's payment receipt: either text the app shared, or the OCR of the receipt
 * screenshot it shared (which is what GPay and PhonePe actually send).
 *
 * Receipts are label/value layouts, so the text is read line by line. A value can follow its
 * label on the same line or sit on the next one. OCR input uses a tab between fragments that
 * were side by side on screen (see [OcrLayout]), so a tab always ends a value.
 *
 * This parser is deliberately tolerant: its result is shown to the user for confirmation
 * before anything is saved, and uncertain reads are flagged in [ParsedTransaction.warnings].
 */
object UpiReceiptParser : TextParser {

    private const val CURRENCY = """(?:₹|(?<![A-Za-z])Rs\.?|(?<![A-Za-z])INR\.?)"""
    private const val NUMBER = """(\d[\d,]*(?:\.\d{1,2})?)"""

    private val AMOUNT_MARKED = Regex("""(?i)$CURRENCY\s*$NUMBER""")
    private val AMOUNT_LABEL = Regex("""(?i)^(?:total\s+)?amount(?:\s+paid)?\s*[:\-]?\s*$""")
    private val AMOUNT_LABEL_INLINE = Regex("""(?i)^(?:total\s+)?amount(?:\s+paid)?\s*[:\-]?\s*$NUMBER\s*$""")
    /** A line that is nothing but a number, optionally led by one stray glyph (how OCR renders ₹). */
    private val BARE_NUMBER_LINE = Regex("""^[^\d\s]?\s?$NUMBER$""")
    /** The same, but the stray glyph is required: "F299", "Z 1,250". */
    private val GLYPH_NUMBER = Regex("""^[^\d\s]\s?$NUMBER$""")
    private val BALANCE_BEFORE = Regex("""(?i)(bal|balance|limit|cashback|reward|rewards|won|earned)\s*(is|:|-|of)?\s*$""")

    private val DEBIT_SIGNAL = Regex(
        """(?i)\bpaid to\b|\bsent to\b|\bpayment to\b|\bpaid successfully\b|\bpayment successful\b|\bdebited from\b|""" +
            """\btransfer(?:red)? to\b|\bmoney sent\b|\byou paid\b|\bpaid\s+$CURRENCY|\bsent\s+$CURRENCY|\bpaying\b""",
    )
    private val CREDIT_SIGNAL = Regex(
        """(?i)\breceived from\b|\bpayment received\b|\bmoney received\b|\bcredited to\b|\byou received\b|""" +
            """\breceived\s+$CURRENCY|\bpaid you\b""",
    )
    private val FAILED = Regex("""(?i)\b(failed|declined|unsuccessful|cancelled|canceled)\b""")
    private val PENDING = Regex("""(?i)\b(pending|processing|in progress)\b""")

    private val DEBIT_LABEL = Regex("""(?i)^(paid to|sent to|payment to|transfer(?:red)? to|paying|banking name|to)\b\s*[:\-]?\s*(.*)$""")
    private val CREDIT_LABEL = Regex("""(?i)^(received from|payment from|paid by|sender|from)\b\s*[:\-]?\s*(.*)$""")
    private val BARE_LABELS = setOf("to", "from")
    private val FIRST_PARTY_LINE = Regex("""(?i)^(to|from)\b\s*:?\s*\S""")
    private val PROSE_DEBIT = Regex("""(?i)\b(?:paid|sent)\s+$CURRENCY\s*[\d,.]+\s+to\s+([^\t\n]+?)(?=\s+(?:via|on|using|from|at|through)\b|[.,\t\n]|$)""")
    private val PROSE_CREDIT = Regex("""(?i)\breceived\s+$CURRENCY\s*[\d,.]+\s+from\s+([^\t\n]+?)(?=\s+(?:via|on|using|in|at|through)\b|[.,\t\n]|$)""")

    private val REF_LABEL = Regex(
        """(?i)UPI\s*transaction\s*ID|UPI\s*Ref(?:erence)?\.?\s*(?:No\.?|ID|Number)?|\bUTR\b(?:\s*No\.?)?|\bRRN\b|""" +
            """Bank\s*Ref(?:erence)?\.?\s*(?:No\.?|ID)?|Reference\s*(?:No\.?|Number|ID)""",
    )
    private val TWELVE_DIGITS = Regex("""(?<![A-Za-z0-9])\d{12}(?![A-Za-z0-9])""")
    private val MASKED_ACCOUNT = Regex("""[Xx*•·.]{2,}\s?(\d{4})(?!\d)""")
    private val BRACKETED_TAIL = Regex("""\s*\([^)]*\)\s*$""")

    override fun parse(text: String, receivedAt: LocalDateTime): ParsedTransaction? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val whole = lines.joinToString("\n")

        val debitAt = DEBIT_SIGNAL.find(whole)?.range?.first
        val creditAt = CREDIT_SIGNAL.find(whole)?.range?.first
        val refNo = findRef(lines, whole)
        val anyVpa = Names.findVpa(whole)
        // Without any of these the text is not a payment receipt, whatever numbers it contains.
        if (debitAt == null && creditAt == null && refNo == null && anyVpa == null) return null

        val direction = when {
            creditAt != null && (debitAt == null || creditAt < debitAt) -> Direction.CREDIT
            debitAt != null -> Direction.DEBIT
            // No verb at all: a receipt headed "From <name>" is money coming in.
            lines.firstOrNull { FIRST_PARTY_LINE.containsMatchIn(it) }?.startsWith("from", ignoreCase = true) == true -> Direction.CREDIT
            else -> Direction.DEBIT
        }

        val warnings = ArrayList<ParseWarning>()
        val amountPaise = findAmount(lines, warnings) ?: return null
        if (amountPaise <= 0) return null
        when {
            FAILED.containsMatchIn(whole) -> warnings.add(ParseWarning.STATUS_FAILED)
            PENDING.containsMatchIn(whole) -> warnings.add(ParseWarning.STATUS_PENDING)
        }

        val label = if (direction == Direction.DEBIT) DEBIT_LABEL else CREDIT_LABEL
        val labelled = findLabelled(lines, label)
        val prose = (if (direction == Direction.DEBIT) PROSE_DEBIT else PROSE_CREDIT).find(whole)?.groupValues?.get(1)
        val rawPayee = labelled?.value ?: prose
        val payeeIsVpa = rawPayee?.contains('@') == true
        val payeeName = rawPayee?.takeUnless { payeeIsVpa }?.let(::cleanName)

        // A receipt shows two UPI IDs, the payee's and the user's own. The payee's sits on or
        // right under a line carrying the payee's label.
        val vpa = when {
            payeeIsVpa -> Names.findVpa(rawPayee!!)
            else -> vpaNearLabel(lines, label) ?: anyVpa
        }

        val found = Dates.find(whole, receivedAt.toLocalDate())
        val date = found?.date ?: receivedAt.toLocalDate()
        val time = if (found != null) found.time else receivedAt.toLocalTime()

        val channel = when {
            Regex("""(?i)\bIMPS\b""").containsMatchIn(whole) -> Channel.IMPS
            Regex("""(?i)\bNEFT\b""").containsMatchIn(whole) -> Channel.NEFT
            else -> Channel.UPI
        }

        return ParsedTransaction(
            amountPaise = amountPaise,
            direction = direction,
            channel = channel,
            date = date,
            time = time,
            payeeName = payeeName,
            vpa = vpa,
            refNo = refNo,
            accountLast4 = MASKED_ACCOUNT.find(whole)?.groupValues?.get(1),
            narration = null,
            warnings = warnings,
        )
    }

    private fun findAmount(lines: List<String>, warnings: MutableList<ParseWarning>): Long? {
        for (line in lines) {
            for (m in AMOUNT_MARKED.findAll(line)) {
                if (BALANCE_BEFORE.containsMatchIn(line.substring(0, m.range.first))) continue
                return Money.toPaise(m.groupValues[1])
            }
        }
        for ((i, line) in lines.withIndex()) {
            AMOUNT_LABEL_INLINE.find(line.replace('\t', ' '))?.let { return Money.toPaise(it.groupValues[1]) }
            if (AMOUNT_LABEL.matches(line) && i + 1 < lines.size) {
                BARE_NUMBER_LINE.find(lines[i + 1])?.let { return Money.toPaise(it.groupValues[1]) }
            }
        }
        // Last resort: OCR dropped or mangled the rupee sign.
        // First a number led by the glyph OCR made of the ₹ ("F299"), alone on its line or in its
        // own screen column. This beats a bare number, because OCR also reads ₹ as a digit
        // (PhonePe's "₹299" came out as both "F299" and "7299").
        val pieces = lines.flatMap { it.split('\t') }.map { it.trim() }
        for (piece in pieces) {
            val m = GLYPH_NUMBER.find(piece) ?: continue
            amountOrNull(m.groupValues[1])?.let { warnings.add(ParseWarning.AMOUNT_UNCERTAIN); return it }
        }
        // Then a line that is just a number, then a screen column that is just a number.
        for (candidate in lines + pieces) {
            val m = BARE_NUMBER_LINE.find(candidate) ?: continue
            amountOrNull(m.groupValues[1])?.let { warnings.add(ParseWarning.AMOUNT_UNCERTAIN); return it }
        }
        return null
    }

    /** Null for numbers that are ids or phone numbers rather than money. */
    private fun amountOrNull(number: String): Long? {
        val plainDigits = number.none { it == ',' || it == '.' }
        if (plainDigits && number.length >= 7) return null
        return Money.toPaise(number)
    }

    private class Labelled(val value: String, val lineIndex: Int)

    private fun findLabelled(lines: List<String>, label: Regex): Labelled? {
        for ((i, line) in lines.withIndex()) {
            val m = label.find(line) ?: continue
            val labelText = m.groupValues[1].lowercase()
            val sameLine = m.groupValues[2].substringBefore('\t').trim()
            val hasColon = line.substring(m.groupValues[1].length).trimStart().startsWith(":")
            if (labelText in BARE_LABELS) {
                // "To" / "From" also start ordinary sentences; only trust them as labels.
                val looksLikeLabel = hasColon || sameLine.isEmpty() || sameLine.first().isUpperCase() || sameLine.first().isDigit()
                if (!looksLikeLabel || sameLine.split(' ').size > 6) continue
            }
            val value = sameLine.ifEmpty { lines.getOrNull(i + 1)?.substringBefore('\t')?.trim().orEmpty() }
            if (value.isEmpty()) continue
            if (value.contains('@') || value.count { it.isLetter() } >= 2) return Labelled(value, i)
        }
        return null
    }

    private fun vpaNearLabel(lines: List<String>, label: Regex): String? {
        for ((i, line) in lines.withIndex()) {
            if (!label.containsMatchIn(line)) continue
            Names.findVpa(line)?.let { return it }
            lines.getOrNull(i + 1)?.let(Names::findVpa)?.let { return it }
        }
        return null
    }

    private fun cleanName(raw: String): String? {
        var name = AMOUNT_MARKED.replace(raw, " ")
        name = BRACKETED_TAIL.replace(name, "")
        name = name.replace(Regex("""\s+"""), " ").trim().trim('-', ':', '.', ',').trim()
        return name.takeIf { it.count { c -> c.isLetter() } >= 2 }
    }

    private fun findRef(lines: List<String>, whole: String): String? {
        for ((i, line) in lines.withIndex()) {
            val label = REF_LABEL.find(line) ?: continue
            TWELVE_DIGITS.find(line, label.range.last + 1)?.let { return it.value }
            lines.getOrNull(i + 1)?.let { next -> TWELVE_DIGITS.find(next)?.let { return it.value } }
        }
        return TWELVE_DIGITS.find(whole)?.value
    }
}
