package com.finclave.app.data.insights

import com.finclave.app.data.Timestamps
import com.finclave.app.data.Totals
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Money
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/** Spending in one category over a period. [categoryId] null: not categorised yet. */
data class CategorySpend(
    val categoryId: Long?,
    val name: String,
    val icon: String?,
    val spentPaise: Long,
    val count: Int,
    val budgetPaise: Long? = null,
) {
    /** 0, 80 or 100: how far through its budget this category is. */
    val budgetLevel: Int get() = budgetPaise?.let { Budgets.level(spentPaise, it) } ?: 0
}

data class PayeeSpend(val payeeId: Long?, val name: String, val spentPaise: Long, val count: Int)

/** Small payments to the same few payees, again and again: easy to miss one at a time. */
data class QuietSpend(val totalPaise: Long, val payees: List<PayeeSpend>)

/**
 * Spending against the month before. For the current month both sides stop at the same day
 * ([throughDay]), so the 10th is compared with the 10th; for a past month whole months are compared.
 */
data class Pace(val spentPaise: Long, val previousPaise: Long, val throughDay: Int?, val hasPrevious: Boolean) {
    val differencePaise: Long get() = spentPaise - previousPaise
}

data class MonthInsights(
    val month: YearMonth,
    val spentPaise: Long,
    val incomePaise: Long,
    val pace: Pace,
    /** Spending per day; index 0 is the 1st. */
    val dailyPaise: List<Long>,
    /** Days of the month that have happened (all of them for a past month). */
    val daysElapsed: Int,
    /** Last month's spending per day, for the line across the daily chart; null without data. */
    val previousDailyAveragePaise: Long?,
    /** Largest first; categories with a budget but no spending yet come last. */
    val categories: List<CategorySpend>,
    val topPayees: List<PayeeSpend>,
    /** Spending with payees paid on a rhythm (milk, rent, subscriptions) and everything else. */
    val regularPaise: Long,
    val oneOffPaise: Long,
    val quiet: QuietSpend,
    val uncategorizedCount: Int,
    /** Last month's spending per category, for "last month: ₹X" when setting a budget. */
    val previousByCategory: Map<Long, Long> = emptyMap(),
)

object Insights {

    /** A payment this small, made again and again, is "quiet" spending. */
    const val QUIET_MAX_PAISE = 30_000L
    const val QUIET_MIN_COUNT = 3
    const val UNCATEGORISED = "Not categorised"
    private const val TOP_PAYEES = 5

    fun month(
        month: YearMonth,
        today: LocalDate,
        rows: List<TxnRow>,
        previousRows: List<TxnRow>,
        regularPayeeIds: Set<Long>,
        budgets: Map<Long, Long>,
        categories: List<CategoryEntity>,
    ): MonthInsights {
        val spending = rows.filter { Totals.spentOf(it.txn) != 0L }
        val spent = Totals.spent(rows.map { it.txn })
        val throughDay = today.dayOfMonth.takeIf { YearMonth.from(today) == month }
        val comparable = previousRows.filter { throughDay == null || Timestamps.dateOf(it.txn.occurredAt).dayOfMonth <= throughDay }
        val pace = Pace(spent, Totals.spent(comparable.map { it.txn }), throughDay, hasPrevious = previousRows.isNotEmpty())

        val daily = LongArray(month.lengthOfMonth())
        spending.forEach { daily[Timestamps.dateOf(it.txn.occurredAt).dayOfMonth - 1] += Totals.spentOf(it.txn) }
        val previousMonth = month.minusMonths(1)
        val previousAverage = previousRows.takeIf { it.isNotEmpty() }?.let { Totals.spent(it.map { row -> row.txn }) / previousMonth.lengthOfMonth() }

        val regular = spending.filter { it.txn.payeeId in regularPayeeIds }.sumOf { Totals.spentOf(it.txn) }
        return MonthInsights(
            month = month,
            spentPaise = spent,
            incomePaise = Totals.income(rows.map { it.txn }),
            pace = pace,
            dailyPaise = daily.toList(),
            daysElapsed = throughDay ?: month.lengthOfMonth(),
            previousDailyAveragePaise = previousAverage,
            categories = byCategory(spending, budgets, categories),
            topPayees = byPayee(spending).filter { it.spentPaise > 0 }.take(TOP_PAYEES),
            regularPaise = regular,
            oneOffPaise = spent - regular,
            quiet = quiet(spending),
            uncategorizedCount = rows.count { Totals.needsCategory(it.txn) },
            previousByCategory = previousRows.filter { it.txn.categoryId != null }
                .groupBy { it.txn.categoryId!! }
                .mapValues { (_, list) -> list.sumOf { Totals.spentOf(it.txn) } }
                .filterValues { it > 0 },
        )
    }

    fun byCategory(spending: List<TxnRow>, budgets: Map<Long, Long> = emptyMap(), categories: List<CategoryEntity> = emptyList()): List<CategorySpend> {
        val spent = spending.groupBy { it.txn.categoryId }.map { (categoryId, rows) ->
            val first = rows.first()
            CategorySpend(
                categoryId = categoryId,
                name = first.categoryName ?: UNCATEGORISED,
                icon = first.categoryIcon,
                spentPaise = rows.sumOf { Totals.spentOf(it.txn) },
                count = rows.size,
                budgetPaise = categoryId?.let(budgets::get),
            )
        }.filter { it.spentPaise != 0L }.sortedByDescending { it.spentPaise }
        val shown = spent.mapNotNull { it.categoryId }.toSet()
        val budgetedOnly = categories.filter { it.id in budgets && it.id !in shown }.map {
            CategorySpend(it.id, it.name, it.icon, 0, 0, budgets.getValue(it.id))
        }
        return spent + budgetedOnly
    }

    /** Spending per payee, largest first. Payments with no payee at all are left out. */
    fun byPayee(spending: List<TxnRow>): List<PayeeSpend> =
        spending.filter { it.payeeName != null || it.txn.rawPayeeName != null }
            .groupBy { it.txn.payeeId?.toString() ?: "name:${it.txn.rawPayeeName}" }
            .map { (_, rows) ->
                val first = rows.first()
                PayeeSpend(first.txn.payeeId, first.payeeName ?: first.txn.rawPayeeName!!, rows.sumOf { Totals.spentOf(it.txn) }, rows.size)
            }
            .sortedByDescending { it.spentPaise }

    fun quiet(spending: List<TxnRow>): QuietSpend {
        val payees = spending.filter { it.txn.payeeId != null && Totals.spentOf(it.txn) > 0 }
            .groupBy { it.txn.payeeId!! }
            .filter { (_, rows) -> rows.size >= QUIET_MIN_COUNT && median(rows.map { Totals.spentOf(it.txn) }) <= QUIET_MAX_PAISE }
            .map { (payeeId, rows) -> PayeeSpend(payeeId, rows.first().payeeName ?: "?", rows.sumOf { Totals.spentOf(it.txn) }, rows.size) }
            .sortedByDescending { it.spentPaise }
        return QuietSpend(payees.sumOf { it.spentPaise }, payees)
    }

    private fun median(values: List<Long>): Long = values.sorted()[values.size / 2]
}

/** How a category's spending this week compares with a usual week. */
data class CategoryChange(val categoryId: Long?, val name: String, val icon: String?, val thisWeekPaise: Long, val usualPaise: Long) {
    val differencePaise: Long get() = thisWeekPaise - usualPaise
}

/** A Monday-to-Sunday week, against the weeks before it. */
data class WeekReview(
    val start: LocalDate,
    val spentPaise: Long,
    val incomePaise: Long,
    /** A usual week: the average of the earlier weeks that have any data. Null with fewer than two such weeks. */
    val usualPaise: Long?,
    /** Monday first. */
    val dailyPaise: List<Long>,
    val categories: List<CategorySpend>,
    /** The categories furthest from usual, biggest change first. */
    val changes: List<CategoryChange>,
    val biggest: TxnRow?,
    val quiet: QuietSpend,
    val transactionCount: Int,
) {
    val end: LocalDate get() = start.plusDays(6)

    /** "₹8,450 spent this week, ₹1,200 more than usual." */
    fun headline(): String {
        val base = "${Money.formatInr(spentPaise)} spent this week"
        val usual = usualPaise ?: return "$base."
        val difference = spentPaise - usual
        return when {
            usual > 0 && abs(difference) * 10 < usual -> "$base, about the same as usual."
            difference > 0 -> "$base, ${Money.formatInr(difference)} more than usual."
            else -> "$base, ${Money.formatInr(-difference)} less than usual."
        }
    }

    /** The one thing most worth knowing about the week, or null for a quiet one. */
    fun highlight(): String? {
        changes.firstOrNull()?.let { change ->
            val direction = if (change.differencePaise > 0) "up" else "down"
            return "${change.name}: ${Money.formatInr(change.thisWeekPaise)}, $direction from about ${Money.formatInr(change.usualPaise)} a week."
        }
        if (quiet.payees.isNotEmpty() && quiet.totalPaise >= Weeks.NOTABLE_PAISE) {
            return "Small regular payments added up to ${Money.formatInr(quiet.totalPaise)}."
        }
        return biggest?.let { "Biggest payment: ${Money.formatInr(Totals.spentOf(it.txn))}" + (it.payeeName?.let { name -> " to $name." } ?: ".") }
    }
}

object Weeks {

    /** How many earlier weeks make "usual". */
    const val HISTORY_WEEKS = 4

    /** A change smaller than this (or than a quarter of usual) isn't worth a mention. */
    const val NOTABLE_PAISE = 50_000L

    fun startOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** [rows] must cover [HISTORY_WEEKS] weeks before [start] as well as the week itself. */
    fun review(start: LocalDate, rows: List<TxnRow>): WeekReview {
        val byWeek = rows.groupBy { startOf(Timestamps.dateOf(it.txn.occurredAt)) }
        val week = byWeek[start].orEmpty()
        val spending = week.filter { Totals.spentOf(it.txn) != 0L }
        val history = (1..HISTORY_WEEKS).map { start.minusWeeks(it.toLong()) }.mapNotNull { byWeek[it] }.filter { it.isNotEmpty() }

        val daily = LongArray(7)
        spending.forEach { daily[Timestamps.dateOf(it.txn.occurredAt).dayOfWeek.value - 1] += Totals.spentOf(it.txn) }
        val categories = Insights.byCategory(spending)
        val usual = history.takeIf { it.size >= 2 }?.let { weeks -> weeks.sumOf { Totals.spent(it.map { row -> row.txn }) } / weeks.size }
        return WeekReview(
            start = start,
            spentPaise = Totals.spent(week.map { it.txn }),
            incomePaise = Totals.income(week.map { it.txn }),
            usualPaise = usual,
            dailyPaise = daily.toList(),
            categories = categories,
            changes = if (usual == null) emptyList() else changes(categories, history),
            biggest = spending.maxByOrNull { Totals.spentOf(it.txn) },
            quiet = Insights.quiet(spending),
            transactionCount = week.size,
        )
    }

    private fun changes(thisWeek: List<CategorySpend>, history: List<List<TxnRow>>): List<CategoryChange> {
        val usualByCategory = history.flatten()
            .filter { Totals.spentOf(it.txn) != 0L }
            .groupBy { it.txn.categoryId }
            .mapValues { (_, rows) -> rows.sumOf { Totals.spentOf(it.txn) } / history.size }
        val spentNow = thisWeek.associate { it.categoryId to it.spentPaise }
        val labels = history.flatten().associate { it.txn.categoryId to ((it.categoryName ?: Insights.UNCATEGORISED) to it.categoryIcon) } +
            thisWeek.associate { it.categoryId to (it.name to it.icon) }
        return (spentNow.keys + usualByCategory.keys)
            // "Not categorised" changing says nothing about where money went.
            .filterNotNull()
            .map { id ->
                val (name, icon) = labels[id] ?: (Insights.UNCATEGORISED to null)
                CategoryChange(id, name, icon, spentNow[id] ?: 0L, usualByCategory[id] ?: 0L)
            }
            .filter { abs(it.differencePaise) >= NOTABLE_PAISE && abs(it.differencePaise) * 4 >= it.usualPaise }
            .sortedByDescending { abs(it.differencePaise) }
            .take(3)
    }
}

object Budgets {

    /** 100 once the limit is reached, 80 from 80% of it, otherwise 0. */
    fun level(spentPaise: Long, limitPaise: Long): Int = when {
        limitPaise <= 0 -> 0
        spentPaise >= limitPaise -> 100
        spentPaise * 100 >= limitPaise * 80 -> 80
        else -> 0
    }

    /** "categoryId:level" for a level already told about this month. Reaching 100 also covers 80. */
    fun keysFor(categoryId: Long, level: Int): List<String> = listOf(80, 100).filter { it <= level }.map { "$categoryId:$it" }

    /** Categories that have reached a level the user hasn't been told about this month. */
    fun newAlerts(spends: List<CategorySpend>, told: Set<String>): List<CategorySpend> =
        spends.filter { it.categoryId != null && it.budgetLevel > 0 && "${it.categoryId}:${it.budgetLevel}" !in told }
}
