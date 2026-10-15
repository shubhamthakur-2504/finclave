package com.finclave.parsers

import java.math.BigDecimal
import java.math.RoundingMode

/** Money is always handled as whole paise in a Long. */
object Money {

    data class ParsedAmount(
        /** Absolute value in paise. */
        val paise: Long,
        /** True for "-500.00" or "(500.00)". */
        val negative: Boolean,
        /** Set when the cell itself says Dr/Cr, e.g. "500.00 Dr". */
        val marker: Direction?,
    )

    private val CURRENCY = Regex("""(?i)₹|\bINR\b|\bRs\b\.?""")
    private val DR_MARK = Regex("""(?i)(?<![a-z])(dr|debit)(?![a-z])\.?""")
    private val CR_MARK = Regex("""(?i)(?<![a-z])(cr|credit)(?![a-z])\.?""")
    private val NUMBER = Regex("""\d[\d,]*(?:\.\d+)?|\.\d+""")

    /** Parses a statement amount cell such as "1,23,456.78", "₹ 500", "500.00 Dr" or "(40.00)". */
    fun parse(raw: String?): ParsedAmount? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
        val marker = when {
            DR_MARK.containsMatchIn(s) -> Direction.DEBIT
            CR_MARK.containsMatchIn(s) -> Direction.CREDIT
            else -> null
        }
        s = CURRENCY.replace(s, " ")
        s = DR_MARK.replace(s, " ")
        s = CR_MARK.replace(s, " ")
        s = s.trim()
        val number = NUMBER.find(s) ?: return null
        // Anything other than sign/brackets around the number means this is not an amount cell.
        val rest = s.removeRange(number.range).filterNot { it.isWhitespace() }
        if (rest.any { it !in "-+()" }) return null
        val negative = rest.contains('-') || (rest.contains('(') && rest.contains(')'))
        val paise = toPaise(number.value) ?: return null
        return ParsedAmount(paise, negative, marker)
    }

    /** Converts a plain number like "1,23,456.78" or "40" to paise. */
    fun toPaise(number: String): Long? {
        val cleaned = number.replace(",", "").trim()
        if (cleaned.isEmpty()) return null
        return try {
            BigDecimal(cleaned).setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact()
        } catch (e: NumberFormatException) {
            null
        } catch (e: ArithmeticException) {
            null
        }
    }

    /** Formats paise with Indian digit grouping: 12345678 -> "₹1,23,456.78", 4000 -> "₹40". */
    fun formatInr(paise: Long, withSymbol: Boolean = true, alwaysShowPaise: Boolean = false): String {
        val abs = Math.abs(paise)
        val rupees = abs / 100
        val fraction = (abs % 100).toInt()
        val digits = rupees.toString()
        val grouped = if (digits.length <= 3) {
            digits
        } else {
            val head = digits.dropLast(3)
            val tail = digits.takeLast(3)
            head.reversed().chunked(2).joinToString(",").reversed() + "," + tail
        }
        val sb = StringBuilder()
        if (paise < 0) sb.append('-')
        if (withSymbol) sb.append('₹')
        sb.append(grouped)
        if (fraction != 0 || alwaysShowPaise) sb.append('.').append(fraction.toString().padStart(2, '0'))
        return sb.toString()
    }

    /** Plain decimal for editing: 4050 -> "40.50", 4000 -> "40". */
    fun toEditable(paise: Long): String {
        val rupees = paise / 100
        val fraction = (paise % 100).toInt()
        return if (fraction == 0) rupees.toString() else "$rupees.${fraction.toString().padStart(2, '0')}"
    }
}
