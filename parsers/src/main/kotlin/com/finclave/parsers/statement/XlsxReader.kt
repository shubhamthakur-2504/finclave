package com.finclave.parsers.statement

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Minimal .xlsx reader: just enough of the format to get a grid of cell text out of the first
 * worksheet. Avoids pulling a full spreadsheet library into the app.
 */
internal object XlsxReader {

    private const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

    fun read(bytes: ByteArray): List<List<String>> {
        val entries = try {
            unzip(bytes)
        } catch (e: Exception) {
            throw unreadable()
        }
        val sheetName = entries.keys.filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
            .minWithOrNull(compareBy<String> { it.length }.thenBy { it })
            ?: throw unreadable()
        return try {
            val shared = entries["xl/sharedStrings.xml"]?.let(::readSharedStrings) ?: emptyList()
            val dateStyles = entries["xl/styles.xml"]?.let(::readDateStyles) ?: emptySet()
            readSheet(entries.getValue(sheetName), shared, dateStyles)
        } catch (e: StatementException) {
            throw e
        } catch (e: Exception) {
            throw unreadable()
        }
    }

    private fun unreadable() = StatementException(
        StatementException.Reason.UNREADABLE_FILE,
        "This Excel file couldn't be opened. If it is password-protected, remove the password and try again.",
    )

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || !entry.name.startsWith("xl/")) continue
                val data = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    data.write(buffer, 0, n)
                    // A sheet that inflates past this is not a bank statement.
                    if (data.size() > MAX_ENTRY_BYTES) throw unreadable()
                }
                out[entry.name] = data.toByteArray()
            }
        }
        return out
    }

    private fun parse(xml: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance()
        // Statement files come from outside the app: never resolve DTDs or external entities.
        for (feature in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )) {
            try {
                factory.setFeature(feature.first, feature.second)
            } catch (e: Exception) {
                // Not every platform parser knows every feature; the others still apply.
            }
        }
        factory.newSAXParser().parse(InputSource(ByteArrayInputStream(xml)), handler)
    }

    private fun name(localName: String?, qName: String?): String =
        (if (qName.isNullOrEmpty()) localName.orEmpty() else qName).substringAfter(':')

    private fun readSharedStrings(xml: ByteArray): List<String> {
        val strings = ArrayList<String>()
        parse(xml, object : DefaultHandler() {
            val current = StringBuilder()
            var inText = false
            var phonetic = 0
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (name(localName, qName)) {
                    "si" -> current.clear()
                    "rPh" -> phonetic++
                    "t" -> inText = phonetic == 0
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (name(localName, qName)) {
                    "si" -> strings.add(current.toString())
                    "rPh" -> phonetic--
                    "t" -> inText = false
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) current.append(ch, start, length)
            }
        })
        return strings
    }

    private val BUILTIN_DATE_FORMATS = (14..22).toSet() + (27..36).toSet() + (45..47).toSet() + (50..58).toSet()

    /** Indexes into cellXfs whose number format displays a date or time. */
    private fun readDateStyles(xml: ByteArray): Set<Int> {
        val customDateFormats = HashSet<Int>()
        val styleFormats = ArrayList<Int>()
        parse(xml, object : DefaultHandler() {
            var inCellXfs = false
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (name(localName, qName)) {
                    "numFmt" -> {
                        val id = attributes?.getValue("numFmtId")?.toIntOrNull()
                        val code = attributes?.getValue("formatCode").orEmpty()
                        if (id != null && isDateFormat(code)) customDateFormats.add(id)
                    }
                    "cellXfs" -> inCellXfs = true
                    "xf" -> if (inCellXfs) styleFormats.add(attributes?.getValue("numFmtId")?.toIntOrNull() ?: 0)
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                if (name(localName, qName) == "cellXfs") inCellXfs = false
            }
        })
        return styleFormats.indices.filter { styleFormats[it] in BUILTIN_DATE_FORMATS || styleFormats[it] in customDateFormats }.toSet()
    }

    private fun isDateFormat(formatCode: String): Boolean {
        // Ignore quoted literals and [colour]/[locale] sections, then look for date/time letters.
        val bare = formatCode.replace(Regex("\"[^\"]*\""), "").replace(Regex("""\[[^\]]*]"""), "")
        return bare.any { it in "dmyhsDMYHS" }
    }

    private fun readSheet(xml: ByteArray, shared: List<String>, dateStyles: Set<Int>): List<List<String>> {
        val rows = ArrayList<List<String>>()
        parse(xml, object : DefaultHandler() {
            var row = ArrayList<String>()
            var column = 0
            var type = ""
            var style = -1
            var inValue = false
            var inInlineText = false
            val value = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (name(localName, qName)) {
                    "row" -> row = ArrayList()
                    "c" -> {
                        val ref = attributes?.getValue("r")
                        column = if (ref != null) columnIndex(ref) else row.size
                        type = attributes?.getValue("t").orEmpty()
                        style = attributes?.getValue("s")?.toIntOrNull() ?: -1
                        value.clear()
                    }
                    "v" -> inValue = true
                    "t" -> inInlineText = true
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (name(localName, qName)) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "c" -> {
                        while (row.size < column) row.add("")
                        val text = cellText(value.toString(), type, style)
                        if (row.size == column) row.add(text) else row[column] = text
                    }
                    "row" -> rows.add(row)
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inValue || inInlineText) value.append(ch, start, length)
            }

            fun cellText(raw: String, type: String, style: Int): String = when (type) {
                "s" -> StatementFiles.cleanCell(raw.trim().toIntOrNull()?.let(shared::getOrNull).orEmpty())
                "inlineStr", "str", "e" -> StatementFiles.cleanCell(raw)
                "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                else -> {
                    val number = raw.trim().toDoubleOrNull()
                    when {
                        number == null -> StatementFiles.cleanCell(raw)
                        style in dateStyles -> SpreadsheetDates.format(SpreadsheetDates.fromSerial(number))
                        else -> SpreadsheetDates.plainNumber(number)
                    }
                }
            }
        })
        return rows
    }

    /** "C7" -> 2, "AA1" -> 26. */
    private fun columnIndex(cellRef: String): Int {
        var index = 0
        for (c in cellRef) {
            if (!c.isLetter()) break
            index = index * 26 + (c.uppercaseChar() - 'A' + 1)
        }
        return (index - 1).coerceAtLeast(0)
    }
}
