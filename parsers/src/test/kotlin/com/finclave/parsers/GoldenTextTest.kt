package com.finclave.parsers

import com.finclave.parsers.text.TextParsers
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/**
 * Runs every sample in src/test/resources/golden/text through [TextParsers].
 *
 * A sample is the raw text, a line containing only "---", then "key=value" expectations.
 * Only the keys listed are checked; an empty value means the field must be null.
 * "expect=null" means the text must not produce a transaction at all.
 *
 * To cover a new real-world message, drop a file in that folder. No code change needed.
 */
class GoldenTextTest {

    private val receivedAt = LocalDateTime.of(2026, 10, 9, 18, 0)

    @Test
    fun everySampleParsesAsExpected() {
        val dir = File(javaClass.getResource("/golden/text")!!.toURI())
        val samples = dir.listFiles { f -> f.extension == "txt" }!!.sortedBy { it.name }
        assertTrue("no golden text samples found", samples.isNotEmpty())

        val failures = ArrayList<String>()
        for (sample in samples) {
            val content = sample.readText().replace("\r\n", "\n")
            val split = content.lastIndexOf("\n---\n")
            require(split >= 0) { "${sample.name} has no --- separator" }
            val text = content.substring(0, split)
            val expected = content.substring(split + 5).lines().filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=') }

            val actual = TextParsers.parse(text, receivedAt)
            if (expected["expect"] == "null") {
                if (actual != null) failures.add("${sample.name}: expected no transaction, got $actual")
                continue
            }
            if (actual == null) {
                failures.add("${sample.name}: expected a transaction, got null")
                continue
            }
            for ((key, want) in expected) {
                val got = field(actual, key)
                if (got != want) failures.add("${sample.name}: $key expected <$want> but was <$got>")
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n", prefix = "\n"))
    }

    private fun field(txn: ParsedTransaction, key: String): String = when (key) {
        "amount" -> Money.formatInr(txn.amountPaise, withSymbol = false, alwaysShowPaise = true).replace(",", "")
        "direction" -> txn.direction.name
        "channel" -> txn.channel.name
        "payee" -> txn.payeeName.orEmpty()
        "vpa" -> txn.vpa.orEmpty()
        "ref" -> txn.refNo.orEmpty()
        "last4" -> txn.accountLast4.orEmpty()
        "balance" -> txn.balanceAfterPaise?.let { Money.formatInr(it, withSymbol = false, alwaysShowPaise = true).replace(",", "") }.orEmpty()
        "date" -> txn.date?.toString().orEmpty()
        "time" -> txn.time?.toString().orEmpty()
        "warnings" -> txn.warnings.joinToString(",") { it.name }
        else -> error("unknown expectation key '$key'")
    }
}
