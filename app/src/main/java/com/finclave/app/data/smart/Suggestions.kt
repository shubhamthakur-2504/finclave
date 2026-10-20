package com.finclave.app.data.smart

import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.HistoryRow
import com.finclave.app.data.db.RuleEntity
import com.finclave.app.data.db.SeriesRow
import com.finclave.app.data.db.TxnKind
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import kotlin.math.abs
import kotlin.math.max

/** How a remembered "what this payee means" applies to money in either direction. */
object KindRules {

    /** The kinds that change what someone owes. */
    val LOAN_KINDS: Set<TxnKind> = setOf(TxnKind.LOAN_GIVEN, TxnKind.LOAN_REPAID, TxnKind.BORROWED, TxnKind.REPAID_BY_ME)

    /**
     * How a transaction changes what its person owes the user: positive, they owe more. Must agree
     * with the balance query in LedgerDao.
     */
    fun ledgerEffect(kind: TxnKind, direction: Direction, amountPaise: Long): Long = when {
        kind == TxnKind.LOAN_GIVEN && direction == Direction.DEBIT -> amountPaise
        kind == TxnKind.LOAN_REPAID && direction == Direction.CREDIT -> -amountPaise
        kind == TxnKind.BORROWED && direction == Direction.CREDIT -> -amountPaise
        kind == TxnKind.REPAID_BY_ME && direction == Direction.DEBIT -> amountPaise
        else -> 0
    }

    /**
     * A payee's remembered kind, expressed for [direction]. Lending to someone means money back
     * from them is a repayment; a gift or transfer is the same either way. Null means "nothing
     * special: plain spending or income".
     */
    fun forDirection(kind: TxnKind?, direction: Direction): TxnKind? = when (kind) {
        null, TxnKind.SPEND, TxnKind.INCOME -> null
        TxnKind.LOAN_GIVEN, TxnKind.LOAN_REPAID -> if (direction == Direction.DEBIT) TxnKind.LOAN_GIVEN else TxnKind.LOAN_REPAID
        // Borrowing mirrors lending: money in from them is borrowed, money out to them pays it back.
        TxnKind.BORROWED, TxnKind.REPAID_BY_ME -> if (direction == Direction.CREDIT) TxnKind.BORROWED else TxnKind.REPAID_BY_ME
        TxnKind.GIFT, TxnKind.TRANSFER, TxnKind.REVERSED -> kind
        TxnKind.INVESTMENT -> kind.takeIf { direction == Direction.DEBIT }
        TxnKind.REFUND -> kind.takeIf { direction == Direction.CREDIT }
    }

    /** The form stored on a payee or rule: null for plain spend/income, the money-out form for loans. */
    fun toStored(kind: TxnKind): TxnKind? = when (kind) {
        TxnKind.SPEND, TxnKind.INCOME -> null
        TxnKind.LOAN_REPAID -> TxnKind.LOAN_GIVEN
        TxnKind.BORROWED -> TxnKind.REPAID_BY_ME
        else -> kind
    }
}

/** Text rules: "description contains X". Lower priority runs first; the first rule with an answer wins. */
object RuleMatcher {

    fun text(vararg parts: String?): String = parts.filterNotNull().joinToString(" ").lowercase()

    fun matches(rule: RuleEntity, text: String, direction: Direction): Boolean {
        val pattern = rule.pattern.trim().lowercase()
        return pattern.isNotEmpty() && (rule.direction == null || rule.direction == direction) && text.contains(pattern)
    }

    fun categoryFor(rules: List<RuleEntity>, text: String, direction: Direction): Long? =
        rules.firstOrNull { it.setCategoryId != null && matches(it, text, direction) }?.setCategoryId

    fun kindFor(rules: List<RuleEntity>, text: String, direction: Direction): TxnKind? =
        rules.asSequence()
            .filter { it.setKind != null && matches(it, text, direction) }
            .mapNotNull { KindRules.forDirection(it.setKind, direction) }
            .firstOrNull()
}

/** A payee paid at a steady rhythm for a steady amount: the milk vendor, the newspaper, rent. */
data class Recurrence(
    val payeeId: Long,
    val count: Int,
    val typicalAmountPaise: Long,
    val typicalGapDays: Double,
    val lastAt: Long,
)

/** One repeating payment found by [Suggestions.series], oldest first. */
data class Series(
    /** Stable for the same amount and wording, so a "no" can be remembered. */
    val key: String,
    val amountPaise: Long,
    val rowIds: List<Long>,
    /** The payments in it with no payee yet. */
    val namelessIds: List<Long>,
    /** The payees already known for some of its payments. */
    val payeeIds: Set<Long>,
    val gapDays: Double,
    val dates: List<Long>,
)

/**
 * Guesses that save the user typing. All are offered for one-tap confirmation, never applied
 * silently, and all learn only from the user's own history.
 */
object Suggestions {

    private const val DAY = 86_400_000.0

    /**
     * The categories a transaction most likely belongs to, best first. Past transactions vote:
     * same payee counts most, then a similar amount, then a similar time of day.
     */
    fun predictCategories(
        amountPaise: Long,
        direction: Direction,
        payeeId: Long?,
        occurredAt: Long,
        history: List<HistoryRow>,
        limit: Int = 3,
    ): List<Long> {
        val hour = Timestamps.dateTime(occurredAt).hour
        val scores = HashMap<Long, Double>()
        for (row in history) {
            val category = row.categoryId ?: continue
            if (row.direction != direction) continue
            var score = 0.2
            if (payeeId != null && row.payeeId == payeeId) score += 3.0
            if (closeAmount(row.amountPaise, amountPaise)) score += 1.5
            val rowHour = Timestamps.dateTime(row.occurredAt).hour
            if (abs(rowHour - hour).let { minOf(it, 24 - it) } <= 2) score += 0.5
            scores[category] = (scores[category] ?: 0.0) + score
        }
        return scores.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    /** Within 10%, or ₹5 for small amounts. */
    fun closeAmount(a: Long, b: Long): Boolean = abs(a - b) <= max(minOf(a, b) / 10, 500)

    /** Payees paid regularly (at least [minCount] times at a steady interval and amount). */
    fun recurrences(history: List<HistoryRow>, minCount: Int = 3): List<Recurrence> =
        history.filter { it.payeeId != null && it.direction == Direction.DEBIT }
            .groupBy { it.payeeId!! }
            .mapNotNull { (payeeId, rows) -> recurrenceOf(payeeId, rows, minCount) }

    private fun recurrenceOf(payeeId: Long, rows: List<HistoryRow>, minCount: Int): Recurrence? {
        if (rows.size < minCount) return null
        val sorted = rows.sortedBy { it.occurredAt }
        // Two payments within a few hours are one purchase split in two, not a rhythm.
        val gaps = sorted.zipWithNext { a, b -> (b.occurredAt - a.occurredAt) / DAY }.filter { it >= 0.25 }
        if (gaps.size < minCount - 1) return null
        val typicalGap = median(gaps)
        if (typicalGap < 0.75 || typicalGap > 45) return null
        val regular = gaps.count { abs(it - typicalGap) <= typicalGap * 0.5 } >= gaps.size * 0.6
        val amounts = sorted.map { it.amountPaise }
        val typicalAmount = median(amounts.map { it.toDouble() }).toLong()
        val steady = amounts.count { abs(it - typicalAmount) <= typicalAmount / 5 } >= amounts.size * 0.6
        if (!regular || !steady) return null
        return Recurrence(payeeId, rows.size, typicalAmount, typicalGap, sorted.last().occurredAt)
    }

    /**
     * For a payment with no known payee: the single recurring payee it fits, by amount and by
     * being due. Two equally good fits (milk and newspaper both ₹40) is no answer at all.
     */
    fun guessPayee(amountPaise: Long, occurredAt: Long, recurrences: List<Recurrence>): Recurrence? =
        recurrences.filter {
            closeAmount(it.typicalAmountPaise, amountPaise) && occurredAt - it.lastAt >= it.typicalGapDays * DAY * 0.5
        }.singleOrNull()

    /**
     * Payments that repeat: the exact same amount, worded the same way by the bank, at a steady
     * rhythm. Some banks (Central Bank of India) never name who was paid, so this is the only way
     * to see that the ₹299 on the 16th and the ₹299 on the 13th are the same phone recharge.
     *
     * Deliberately strict, because round amounts (₹100, ₹1,000) go to many different people:
     * two payments must be a month apart, and three or more must keep to one rhythm (a skipped
     * period is allowed).
     */
    fun series(rows: List<SeriesRow>): List<Series> =
        rows.groupBy { it.amountPaise to shapeOf(it.narration, it.channel) }
            .mapNotNull { (key, group) -> seriesOf(key.first, key.second, group) }

    /** The bank's wording with everything that changes per payment (numbers, punctuation) taken out. */
    fun shapeOf(narration: String?, channel: Channel): String =
        narration?.uppercase()?.replace(Regex("""[^A-Z]+"""), " ")?.trim()?.ifEmpty { null } ?: channel.name

    private fun seriesOf(amountPaise: Long, shape: String, rows: List<SeriesRow>): Series? {
        if (rows.size < 2) return null
        val sorted = rows.sortedBy { it.occurredAt }
        val gaps = sorted.zipWithNext { a, b -> (b.occurredAt - a.occurredAt) / DAY }
        val gap = if (gaps.size == 1) {
            gaps.single().takeIf { it in 26.0..35.0 } ?: return null
        } else {
            val typical = median(gaps)
            if (typical < 6.0 || typical > 45.0) return null
            fun near(g: Double, target: Double) = abs(g - target) <= target * 0.2
            val fits = gaps.all { near(it, typical) || near(it, typical * 2) }
            if (!fits || gaps.count { near(it, typical) } < 2) return null
            typical
        }
        return Series(
            key = "$amountPaise:${Integer.toHexString(shape.hashCode())}",
            amountPaise = amountPaise,
            rowIds = sorted.map { it.id },
            namelessIds = sorted.filter { it.payeeId == null }.map { it.id },
            payeeIds = sorted.mapNotNull { it.payeeId }.toSet(),
            gapDays = gap,
            dates = sorted.map { it.occurredAt },
        )
    }

    private val CARD_BILL = Regex(
        """(?i)credit ?card|\bcc ?(bill|payment|pmt)\b|card ?bill|cred\.club|\bcred\b(?!it)|\bcard\s*(dues|outstanding)\b""",
    )

    /** Paying a credit card bill moves money between your own accounts; the purchases were the spending. */
    fun looksLikeCardBill(text: String): Boolean = CARD_BILL.containsMatchIn(text)

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}
