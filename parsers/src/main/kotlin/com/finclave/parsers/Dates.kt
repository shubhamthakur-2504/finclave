package com.finclave.parsers

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime

data class ParsedDateTime(val date: LocalDate, val time: LocalTime?)

/**
 * Finds dates the way Indian banks and UPI apps write them. Numeric dates are always read
 * day-first (09/10/26 is 9 October), which is what every Indian bank uses.
 */
object Dates {

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private val ISO = Regex("""(?<!\d)(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?!\d)""")
    private val DMY = Regex("""(?<!\d)(\d{1,2})[-/.](\d{1,2})[-/.](\d{4}|\d{2})(?!\d)""")
    private val D_MON_Y = Regex("""(?<!\d)(\d{1,2})(?:st|nd|rd|th)?[\s\-/.]*([A-Za-z]{3,9})[\s\-/.,']*(\d{4}|\d{2})(?![\d:])""")
    private val MON_D_Y = Regex("""(?<![A-Za-z])([A-Za-z]{3,9})\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})(?!\d)""")
    private val D_MON = Regex("""(?<!\d)(\d{1,2})(?:st|nd|rd|th)?[\s\-]*([A-Za-z]{3,9})(?![A-Za-z])""")
    private val TIME = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\s*([AaPp])\.?\s?[Mm](?![A-Za-z])\.?)?""")

    /** How far (in characters) a time may sit from its date and still be taken as belonging to it. */
    private const val TIME_WINDOW = 25

    private class Hit(val date: LocalDate, val start: Int, val end: Int)

    /**
     * Returns the first date in [text], plus a time if one sits right next to it.
     * [reference] is only used for dates written without a year ("9 Oct"): the most recent
     * such date that is not after the reference day is chosen.
     */
    fun find(text: String, reference: LocalDate? = null): ParsedDateTime? {
        val hit = firstHit(text, reference) ?: return null
        return ParsedDateTime(hit.date, timeNear(text, hit.start, hit.end))
    }

    /** Like [find], but the date must be the first thing in the cell. Used for statement date columns. */
    fun parseCell(cell: String): ParsedDateTime? {
        val trimmed = cell.trim()
        val hit = firstHit(trimmed, null) ?: return null
        if (hit.start != 0) return null
        return ParsedDateTime(hit.date, timeNear(trimmed, hit.start, hit.end))
    }

    private fun firstHit(text: String, reference: LocalDate?): Hit? {
        val hits = ArrayList<Hit>(4)
        ISO.findAll(text).firstNotNullOfOrNull { m ->
            date(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3])?.let { Hit(it, m.range.first, m.range.last + 1) }
        }?.let(hits::add)
        DMY.findAll(text).firstNotNullOfOrNull { m ->
            date(m.groupValues[3], m.groupValues[2].toInt(), m.groupValues[1])?.let { Hit(it, m.range.first, m.range.last + 1) }
        }?.let(hits::add)
        D_MON_Y.findAll(text).firstNotNullOfOrNull { m ->
            val month = month(m.groupValues[2]) ?: return@firstNotNullOfOrNull null
            date(m.groupValues[3], month, m.groupValues[1])?.let { Hit(it, m.range.first, m.range.last + 1) }
        }?.let(hits::add)
        MON_D_Y.findAll(text).firstNotNullOfOrNull { m ->
            val month = month(m.groupValues[1]) ?: return@firstNotNullOfOrNull null
            date(m.groupValues[3], month, m.groupValues[2])?.let { Hit(it, m.range.first, m.range.last + 1) }
        }?.let(hits::add)

        val best = hits.minByOrNull { it.start }
        if (best != null || reference == null) return best

        // No full date anywhere: accept a year-less "9 Oct" and infer the year.
        return D_MON.findAll(text).firstNotNullOfOrNull { m ->
            val month = month(m.groupValues[2]) ?: return@firstNotNullOfOrNull null
            val day = m.groupValues[1].toInt()
            val candidate = safeDate(reference.year, month, day) ?: return@firstNotNullOfOrNull null
            val resolved = if (candidate.isAfter(reference.plusDays(1))) {
                safeDate(reference.year - 1, month, day) ?: return@firstNotNullOfOrNull null
            } else {
                candidate
            }
            Hit(resolved, m.range.first, m.range.last + 1)
        }
    }

    private fun timeNear(text: String, dateStart: Int, dateEnd: Int): LocalTime? {
        // Search outside the date itself, otherwise "2026-10-09:10:32:11" yields "09:10:32".
        val after = TIME.findAll(text, dateEnd).firstNotNullOfOrNull { m ->
            if (m.range.first - dateEnd > TIME_WINDOW) null else time(m)
        }
        if (after != null) return after
        return TIME.findAll(text.substring(0, dateStart)).toList().asReversed().firstNotNullOfOrNull { m ->
            if (dateStart - (m.range.last + 1) > TIME_WINDOW) null else time(m)
        }
    }

    private fun time(m: MatchResult): LocalTime? {
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toInt()
        val second = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        val meridiem = m.groupValues[4].lowercase()
        if (meridiem.isNotEmpty()) {
            if (hour < 1 || hour > 12) return null
            if (meridiem == "p" && hour != 12) hour += 12
            if (meridiem == "a" && hour == 12) hour = 0
        }
        if (hour > 23 || minute > 59 || second > 59) return null
        return LocalTime.of(hour, minute, second)
    }

    private fun month(name: String): Int? {
        val lower = name.lowercase()
        if (lower.length < 3) return null
        val index = MONTHS.indexOf(lower.take(3))
        if (index < 0) return null
        // "sept" and full names are fine; "octopus" is not.
        val full = FULL_MONTHS[index]
        val ok = lower.length == 3 || full.startsWith(lower) || (index == 8 && lower == "sept")
        return if (ok) index + 1 else null
    }

    private val FULL_MONTHS = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )

    private fun date(yearText: String, month: Int, dayText: String): LocalDate? {
        var year = yearText.toInt()
        if (yearText.length == 2) year += 2000
        if (year < 2000 || year > 2099) return null
        return safeDate(year, month, dayText.toInt())
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? = try {
        LocalDate.of(year, month, day)
    } catch (e: DateTimeException) {
        null
    }
}
