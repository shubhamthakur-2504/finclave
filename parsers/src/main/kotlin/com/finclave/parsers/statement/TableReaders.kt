package com.finclave.parsers.statement

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

class StatementException(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { PDF_NOT_SUPPORTED, UNREADABLE_FILE, NO_TRANSACTION_TABLE }
}

/**
 * Turns a downloaded statement file into a plain grid of text cells, whatever the bank called
 * the file. The format is decided by the file's first bytes, not its extension: banks routinely
 * serve HTML or tab-separated text under an ".xls" name.
 */
object StatementFiles {

    fun readTable(bytes: ByteArray): List<List<String>> {
        if (bytes.isEmpty()) throw StatementException(StatementException.Reason.UNREADABLE_FILE, "The file is empty.")
        return when {
            startsWith(bytes, "%PDF".toByteArray()) -> throw StatementException(
                StatementException.Reason.PDF_NOT_SUPPORTED,
                "PDF statements can't be read yet. Download the statement as Excel or CSV from net banking instead.",
            )
            startsWith(bytes, byteArrayOf(0x50, 0x4B)) -> XlsxReader.read(bytes)
            startsWith(bytes, byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())) -> XlsReader.read(bytes)
            else -> {
                val text = decode(bytes)
                if (Regex("""(?i)<\s*(table|tr)\b""").containsMatchIn(text)) HtmlTableReader.read(text) else DelimitedReader.read(text)
            }
        }
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean =
        bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it] }

    private fun decode(bytes: ByteArray): String {
        if (startsWith(bytes, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (startsWith(bytes, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (startsWith(bytes, byteArrayOf(0xFE.toByte(), 0xFF.toByte()))) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    internal fun cleanCell(raw: String): String {
        var s = raw.replace(' ', ' ').trim()
        // Excel "force text" wrappers: ="0012345" and a leading apostrophe.
        if (s.startsWith("=\"") && s.endsWith("\"") && s.length >= 3) s = s.substring(2, s.length - 1)
        if (s.startsWith("'") && s.length > 1 && s[1].isLetterOrDigit()) s = s.substring(1)
        return s.replace(Regex("""\s+"""), " ").trim()
    }
}

/** CSV and its relatives: comma, tab, semicolon or pipe separated, with optional quoting. */
internal object DelimitedReader {

    fun read(text: String): List<List<String>> = parse(text, detectDelimiter(text))

    internal fun detectDelimiter(text: String): Char {
        val candidates = charArrayOf(',', '\t', ';', '|')
        val counts = IntArray(candidates.size)
        var inQuotes = false
        var lines = 0
        for (c in text) {
            if (c == '"') inQuotes = !inQuotes
            if (inQuotes) continue
            if (c == '\n' && ++lines >= 60) break
            val i = candidates.indexOf(c)
            if (i >= 0) counts[i]++
        }
        val best = counts.indices.maxByOrNull { counts[it] } ?: 0
        return if (counts[best] == 0) ',' else candidates[best]
    }

    internal fun parse(text: String, delimiter: Char): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var inWrapper = false
        var i = 0
        fun endCell() {
            row.add(StatementFiles.cleanCell(cell.toString()))
            cell.clear()
        }
        fun endRow() {
            endCell()
            rows.add(row)
            row = ArrayList()
        }
        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"')
                    i++
                }
                c == '"' -> {
                    // Keep the quotes of an unquoted ="..." wrapper so cleanCell can recognise it.
                    if (!inQuotes && cell.toString() == "=") {
                        inWrapper = true
                        cell.append('"')
                    } else if (inQuotes && inWrapper) {
                        inWrapper = false
                        cell.append('"')
                    }
                    inQuotes = !inQuotes
                }
                inQuotes -> cell.append(c)
                c == delimiter -> endCell()
                c == '\r' -> Unit
                c == '\n' -> endRow()
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}

/** Statements that are really an HTML table saved with a spreadsheet extension. */
internal object HtmlTableReader {

    private val ROW = Regex("""(?is)<tr\b[^>]*>(.*?)</tr\s*>""")
    private val CELL = Regex("""(?is)<t[dh]\b[^>]*>(.*?)</t[dh]\s*>""")
    private val TAG = Regex("""(?s)<[^>]+>""")
    private val NUMERIC_ENTITY = Regex("""&#(x?)([0-9A-Fa-f]+);""")

    fun read(html: String): List<List<String>> =
        ROW.findAll(html).map { row ->
            CELL.findAll(row.groupValues[1]).map { StatementFiles.cleanCell(unescape(TAG.replace(it.groupValues[1], " "))) }.toList()
        }.filter { it.isNotEmpty() }.toList()

    private fun unescape(s: String): String {
        val named = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        return NUMERIC_ENTITY.replace(named) { m ->
            val code = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
    }
}

/** Legacy binary Excel (.xls), which is what most Indian net-banking sites export. */
internal object XlsReader {

    fun read(bytes: ByteArray): List<List<String>> {
        // jxl picks its logger from this property; without it, it tries to load log4j.
        System.setProperty("logger", "jxl.common.log.SimpleLogger")
        val settings = jxl.WorkbookSettings()
        settings.setSuppressWarnings(true)
        settings.setGCDisabled(true)
        val workbook = try {
            jxl.Workbook.getWorkbook(ByteArrayInputStream(bytes), settings)
        } catch (e: Exception) {
            throw StatementException(
                StatementException.Reason.UNREADABLE_FILE,
                "This Excel file couldn't be opened. If it is password-protected, remove the password and try again.",
            )
        }
        try {
            val sheet = (0 until workbook.numberOfSheets).map { workbook.getSheet(it) }.maxByOrNull { it.rows }
                ?: return emptyList()
            return (0 until sheet.rows).map { r -> sheet.getRow(r).map(::cellText) }
        } finally {
            workbook.close()
        }
    }

    private fun cellText(cell: jxl.Cell): String = when (cell) {
        is jxl.DateCell -> {
            // jxl reports the wall-clock value as if it were UTC.
            val utc = java.time.Instant.ofEpochMilli(cell.date.time).atZone(java.time.ZoneOffset.UTC).toLocalDateTime()
            SpreadsheetDates.format(utc, cell.isTime)
        }
        is jxl.NumberCell -> SpreadsheetDates.plainNumber(cell.value)
        else -> StatementFiles.cleanCell(cell.contents ?: "")
    }
}

internal object SpreadsheetDates {
    private val DATE = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val DATE_TIME = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")

    fun format(value: java.time.LocalDateTime, timeOnly: Boolean = false): String = when {
        timeOnly -> value.toLocalTime().toString()
        value.toLocalTime() == java.time.LocalTime.MIDNIGHT -> value.format(DATE)
        else -> value.format(DATE_TIME)
    }

    /** Excel serial day number (1900 date system) to a date-time. */
    fun fromSerial(serial: Double): java.time.LocalDateTime {
        val days = Math.floor(serial).toLong()
        val seconds = Math.round((serial - days) * 86_400)
        return java.time.LocalDate.of(1899, 12, 30).plusDays(days).atStartOfDay().plusSeconds(seconds)
    }

    /** 12345678.5 -> "12345678.5", never "1.23456785E7". */
    fun plainNumber(value: Double): String =
        java.math.BigDecimal.valueOf(value).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}
