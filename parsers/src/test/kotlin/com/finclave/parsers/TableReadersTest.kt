package com.finclave.parsers

import com.finclave.parsers.statement.StatementException
import com.finclave.parsers.statement.StatementFiles
import com.finclave.parsers.statement.StatementParser
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TableReadersTest {

    @Test
    fun csvQuotingAndExcelTextWrappers() {
        val csv = "Date,Narration,Amount\r\n" +
            "01/10/2026,\"UPI, with a comma and a \"\"quote\"\"\",\"1,250.00\"\r\n" +
            "02/10/2026,=\"0012345\",\"=\"\"0067890\"\"\"\r\n" +
            "03/10/2026,\"two\nlines\",40\r\n"
        val rows = StatementFiles.readTable(csv.toByteArray())
        assertEquals(listOf("Date", "Narration", "Amount"), rows[0])
        assertEquals(listOf("01/10/2026", "UPI, with a comma and a \"quote\"", "1,250.00"), rows[1])
        assertEquals(listOf("02/10/2026", "0012345", "0067890"), rows[2])
        assertEquals(listOf("03/10/2026", "two lines", "40"), rows[3])
    }

    @Test
    fun delimiterIsDetected() {
        assertEquals(listOf("a", "b", "c"), StatementFiles.readTable("a;b;c\n1;2;3\n".toByteArray())[0])
        assertEquals(listOf("a", "b", "c"), StatementFiles.readTable("a|b|c\n1|2|3\n".toByteArray())[0])
        assertEquals(listOf("a", "b, still b", "c"), StatementFiles.readTable("a\tb, still b\tc\n1\t2\t3\n".toByteArray())[0])
    }

    @Test
    fun utf8BomIsStripped() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Date,Amount\n".toByteArray()
        assertEquals("Date", StatementFiles.readTable(bytes)[0][0])
    }

    @Test
    fun htmlTableSavedAsXls() {
        val html = """
            <html><body><table>
            <tr><th>Txn Date</th><th>Description</th><th>Debit</th><th>Credit</th><th>Balance</th></tr>
            <TR><TD align="right">01/10/2026</TD><td>UPI/RAMESH KUMAR/427412345601/milk &amp; curd</td><td>40.00</td><td>&nbsp;</td><td><b>9,960.00</b></td></TR>
            </table></body></html>
        """.trimIndent()
        val result = StatementParser.parse(StatementFiles.readTable(html.toByteArray()))
        val txn = result.transactions.single()
        assertEquals(4000L, txn.amountPaise)
        assertEquals(Direction.DEBIT, txn.direction)
        assertEquals("RAMESH KUMAR", txn.payeeName)
        assertEquals("milk & curd", txn.note)
        assertEquals(996000L, txn.balanceAfterPaise)
    }

    @Test
    fun xlsxWithSharedStringsNumbersAndDateCells() {
        val shared = listOf("Date", "Narration", "Withdrawal", "Deposit", "Balance", "UPI/RAMESH KUMAR/427412345601/milk")
        val sharedXml = """<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            shared.joinToString("") { "<si><t>$it</t></si>" } + "</sst>"
        // Style 1 is a date format; 46296 is 2026-10-01 as an Excel serial.
        val stylesXml = """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<numFmts count="1"><numFmt numFmtId="164" formatCode="dd\-mmm\-yyyy"/></numFmts>""" +
            """<cellXfs count="2"><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>"""
        val sheetXml = """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""" +
            """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c><c r="E1" t="s"><v>4</v></c></row>""" +
            // D2 is absent on purpose: empty cells are simply left out of the file.
            """<row r="2"><c r="A2" s="1"><v>46296</v></c><c r="B2" t="s"><v>5</v></c><c r="C2"><v>40</v></c><c r="E2"><v>9960.5</v></c></row>""" +
            """</sheetData></worksheet>"""
        val xlsx = zip(
            "xl/sharedStrings.xml" to sharedXml,
            "xl/styles.xml" to stylesXml,
            "xl/worksheets/sheet1.xml" to sheetXml,
        )

        val table = StatementFiles.readTable(xlsx)
        assertEquals(listOf("01/10/2026", "UPI/RAMESH KUMAR/427412345601/milk", "40", "", "9960.5"), table[1])

        val txn = StatementParser.parse(table).transactions.single()
        assertEquals("2026-10-01", txn.date.toString())
        assertEquals(4000L, txn.amountPaise)
        assertEquals(996050L, txn.balanceAfterPaise)
    }

    @Test
    fun legacyXlsWorkbook() {
        val out = ByteArrayOutputStream()
        val workbook = jxl.Workbook.createWorkbook(out)
        val sheet = workbook.createSheet("Statement", 0)
        listOf("Date", "Narration", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance").forEachIndexed { c, title ->
            sheet.addCell(jxl.write.Label(c, 0, title))
        }
        sheet.addCell(jxl.write.Label(0, 1, "01/10/26"))
        sheet.addCell(jxl.write.Label(1, 1, "UPI-RAMESH KUMAR-ramesh@okaxis-UTIB0000123-427412345601-milk"))
        sheet.addCell(jxl.write.Number(2, 1, 40.0))
        sheet.addCell(jxl.write.Number(4, 1, 9960.0))
        workbook.write()
        workbook.close()

        val txn = StatementParser.parse(StatementFiles.readTable(out.toByteArray())).transactions.single()
        assertEquals(4000L, txn.amountPaise)
        assertEquals(Direction.DEBIT, txn.direction)
        assertEquals("ramesh@okaxis", txn.vpa)
        assertEquals(996000L, txn.balanceAfterPaise)
    }

    @Test
    fun pdfIsRefusedWithAReason() {
        try {
            StatementFiles.readTable("%PDF-1.7 ...".toByteArray())
            fail("expected a StatementException")
        } catch (e: StatementException) {
            assertEquals(StatementException.Reason.PDF_NOT_SUPPORTED, e.reason)
        }
    }

    @Test
    fun fileWithoutATransactionTableIsRefused() {
        try {
            StatementParser.parse(StatementFiles.readTable("name,phone\nRamesh,9999999999\n".toByteArray()))
            fail("expected a StatementException")
        } catch (e: StatementException) {
            assertEquals(StatementException.Reason.NO_TRANSACTION_TABLE, e.reason)
        }
    }

    @Test
    fun wrappedNarrationRowsAreJoined() {
        val csv = "Date,Narration,Debit,Credit,Balance\n" +
            "01/10/2026,UPI/RAMESH KUMAR/427412345601,40.00,,9960.00\n" +
            ",/milk for october,,,\n" +
            "02/10/2026,UPI/AMIT SHARMA/427612345603/UPI,,500.00,10460.00\n"
        val result = StatementParser.parse(StatementFiles.readTable(csv.toByteArray()))
        assertEquals(2, result.transactions.size)
        assertEquals("milk for october", result.transactions[0].note)
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
