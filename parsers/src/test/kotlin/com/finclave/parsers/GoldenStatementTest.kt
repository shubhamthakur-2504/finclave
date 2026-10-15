package com.finclave.parsers

import com.finclave.parsers.statement.StatementFiles
import com.finclave.parsers.statement.StatementParser
import com.finclave.parsers.statement.StatementResult
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Runs every statement in src/test/resources/golden/statements through the file reader and
 * [StatementParser], and compares against the ".expect" file of the same name.
 *
 * Expectation keys: bank, last4, count, unreadable, checks, mismatches, closing, and
 * "<row index>=date|direction|amount|channel|payee|vpa|ref|note" for individual rows.
 * Only the keys listed are checked. To cover a real statement, drop it here with its numbers
 * anonymised and write an .expect next to it.
 */
class GoldenStatementTest {

    @Test
    fun everyStatementParsesAsExpected() {
        val dir = File(javaClass.getResource("/golden/statements")!!.toURI())
        val expectations = dir.listFiles { f -> f.extension == "expect" }!!.sortedBy { it.name }
        assertTrue("no golden statements found", expectations.isNotEmpty())

        val failures = ArrayList<String>()
        for (expectFile in expectations) {
            val statement = dir.listFiles { f -> f.nameWithoutExtension == expectFile.nameWithoutExtension && f.extension != "expect" }!!.single()
            val result = StatementParser.parse(StatementFiles.readTable(statement.readBytes()), statement.name)
            for (line in expectFile.readLines().filter { it.contains('=') }) {
                val key = line.substringBefore('=')
                val want = line.substringAfter('=')
                val got = field(result, key)
                if (got != want) failures.add("${statement.name}: $key expected <$want> but was <$got>")
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n", prefix = "\n"))
    }

    private fun plain(paise: Long) = Money.formatInr(paise, withSymbol = false, alwaysShowPaise = true).replace(",", "")

    private fun field(result: StatementResult, key: String): String = when (key) {
        "bank" -> result.bankName.orEmpty()
        "last4" -> result.accountLast4.orEmpty()
        "count" -> result.transactions.size.toString()
        "unreadable" -> result.unreadableRows.toString()
        "checks" -> result.balanceChecks.toString()
        "mismatches" -> result.balanceMismatches.toString()
        "closing" -> result.closingBalancePaise?.let(::plain).orEmpty()
        else -> {
            val txn = result.transactions.getOrNull(key.toInt()) ?: return "<no row $key>"
            listOf(
                txn.date.toString(), txn.direction.name, plain(txn.amountPaise), txn.channel.name,
                txn.payeeName.orEmpty(), txn.vpa.orEmpty(), txn.refNo.orEmpty(), txn.note.orEmpty(),
            ).joinToString("|")
        }
    }
}
