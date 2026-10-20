package com.finclave.app

import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.app.data.insights.Budgets
import com.finclave.app.data.insights.CategorySpend
import com.finclave.app.data.insights.Insights
import com.finclave.app.data.insights.Weeks
import com.finclave.app.export.CsvExport
import com.finclave.app.insights.DigestSchedule
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

/** Month and week summaries, budgets, the digest's timing and CSV export. Amounts in paise. */
class InsightsTest {

    private var nextId = 1L
    private val october = YearMonth.of(2026, 10)
    private val september = YearMonth.of(2026, 9)

    private fun row(
        amount: Long,
        date: LocalDate,
        category: Pair<Long, String>? = null,
        payee: Pair<Long, String>? = null,
        kind: TxnKind = TxnKind.SPEND,
        direction: Direction = Direction.DEBIT,
        split: Long = 0,
    ): TxnRow {
        val at = Timestamps.of(date, LocalTime.NOON)
        return TxnRow(
            txn = TransactionEntity(
                id = nextId++, amountPaise = amount, occurredAt = at, hasTime = true, direction = direction, channel = Channel.UPI,
                payeeId = payee?.first, source = Source.STATEMENT, categoryId = category?.first, kind = kind,
                dedupKey = "k$nextId", createdAt = 0, updatedAt = 0, splitPaise = split,
            ),
            payeeName = payee?.second,
            categoryName = category?.second,
            categoryIcon = null,
            accountName = null,
        )
    }

    private val food = 1L to "Food"
    private val milk = 2L to "Milk"
    private val shopping = 3L to "Shopping"
    private val ramesh = 10L to "Ramesh"

    private fun oct(day: Int) = october.atDay(day)
    private fun sep(day: Int) = september.atDay(day)

    @Test
    fun theCurrentMonthIsComparedWithTheSameDaysLastMonth() {
        val current = listOf(row(100000, oct(3), food), row(50000, oct(9), food))
        val previous = listOf(row(80000, sep(5), food), row(500000, sep(25), shopping))
        val insights = Insights.month(october, oct(10), current, previous, emptySet(), emptyMap(), emptyList())

        assertEquals(150000L, insights.spentPaise)
        assertEquals(10, insights.pace.throughDay)
        assertEquals("only 1–10 Sep counts", 80000L, insights.pace.previousPaise)
        assertEquals(70000L, insights.pace.differencePaise)
        assertEquals(10, insights.daysElapsed)
        assertEquals(100000L, insights.dailyPaise[2])
    }

    @Test
    fun aPastMonthIsComparedWholeWithTheMonthBefore() {
        val insights = Insights.month(september, oct(10), listOf(row(10000, sep(29))), listOf(row(30000, LocalDate.of(2026, 8, 31))), emptySet(), emptyMap(), emptyList())
        assertNull(insights.pace.throughDay)
        assertEquals(30000L, insights.pace.previousPaise)
        assertEquals(30, insights.daysElapsed)
    }

    @Test
    fun onlyYourShareAndNetOfRefundsCounts() {
        val rows = listOf(
            row(90000, oct(1), food, split = 60000),
            row(20000, oct(2), food, kind = TxnKind.REFUND, direction = Direction.CREDIT),
            row(500000, oct(3), kind = TxnKind.LOAN_GIVEN),
        )
        val insights = Insights.month(october, oct(10), rows, emptyList(), emptySet(), emptyMap(), emptyList())
        assertEquals(10000L, insights.spentPaise)
        assertEquals(10000L, insights.categories.single().spentPaise)
    }

    @Test
    fun budgetsShowEvenBeforeAnythingIsSpent() {
        val categories = listOf(
            com.finclave.app.data.db.CategoryEntity(id = 1, name = "Food", type = com.finclave.app.data.db.CategoryType.DISCRETIONARY, icon = "🍔"),
            com.finclave.app.data.db.CategoryEntity(id = 3, name = "Shopping", type = com.finclave.app.data.db.CategoryType.DISCRETIONARY, icon = "🛍"),
        )
        val insights = Insights.month(october, oct(10), listOf(row(85000, oct(2), food)), emptyList(), emptySet(), mapOf(1L to 100000L, 3L to 200000L), categories)
        assertEquals(listOf("Food", "Shopping"), insights.categories.map { it.name })
        assertEquals(80, insights.categories[0].budgetLevel)
        assertEquals(0L, insights.categories[1].spentPaise)
    }

    @Test
    fun smallRepeatedPaymentsAreQuietSpending() {
        val rows = (1..20).map { row(4000, oct(it), milk, ramesh) } + listOf(row(250000, oct(4), shopping, 11L to "Croma"), row(250000, oct(5), shopping, 11L to "Croma"), row(250000, oct(6), shopping, 11L to "Croma"))
        val insights = Insights.month(october, oct(25), rows, emptyList(), setOf(ramesh.first), emptyMap(), emptyList())
        assertEquals(listOf("Ramesh"), insights.quiet.payees.map { it.name })
        assertEquals(80000L, insights.quiet.totalPaise)
        assertEquals(80000L, insights.regularPaise)
        assertEquals(750000L, insights.oneOffPaise)
        assertEquals("Croma", insights.topPayees.first().name)
    }

    @Test
    fun lastMonthPerCategoryHelpsPickABudget() {
        val insights = Insights.month(october, oct(10), emptyList(), listOf(row(30000, sep(2), food), row(20000, sep(20), food)), emptySet(), emptyMap(), emptyList())
        assertEquals(mapOf(1L to 50000L), insights.previousByCategory)
    }

    // ---- week in review

    private val monday = LocalDate.of(2026, 10, 12)

    @Test
    fun aWeekIsComparedWithAUsualWeekAndTheBiggestChangeIsTheHighlight() {
        val history = (1..4).flatMap { week ->
            val start = monday.minusWeeks(week.toLong())
            listOf(row(100000, start, food), row(50000, start.plusDays(2), shopping))
        }
        val week = listOf(row(250000, monday, food), row(50000, monday.plusDays(1), shopping))
        val review = Weeks.review(monday, history + week)

        assertEquals(300000L, review.spentPaise)
        assertEquals(150000L, review.usualPaise)
        assertEquals("₹3,000 spent this week, ₹1,500 more than usual.", review.headline())
        assertEquals(listOf("Food"), review.changes.map { it.name })
        assertEquals("Food: ₹2,500, up from about ₹1,000 a week.", review.highlight())
        assertEquals(250000L, review.dailyPaise[0])
    }

    @Test
    fun withoutTwoEarlierWeeksThereIsNoUsual() {
        val review = Weeks.review(monday, listOf(row(100000, monday.minusWeeks(1), food), row(40000, monday, food, ramesh)))
        assertNull(review.usualPaise)
        assertEquals("₹400 spent this week.", review.headline())
        assertEquals("Biggest payment: ₹400 to Ramesh.", review.highlight())
    }

    @Test
    fun smallChangesAreNotNews() {
        val history = (1..3).map { row(100000, monday.minusWeeks(it.toLong()), food) }
        val review = Weeks.review(monday, history + row(108000, monday, food))
        assertTrue(review.changes.isEmpty())
        assertEquals("₹1,080 spent this week, about the same as usual.", review.headline())
    }

    // ---- budgets and the digest

    @Test
    fun budgetLevelsAreToldOncePerMonth() {
        assertEquals(0, Budgets.level(79, 100))
        assertEquals(80, Budgets.level(80, 100))
        assertEquals(100, Budgets.level(100, 100))
        val food = CategorySpend(1, "Food", null, 90000, 3, budgetPaise = 100000)
        assertEquals(1, Budgets.newAlerts(listOf(food), emptySet()).size)
        assertTrue(Budgets.newAlerts(listOf(food), Budgets.keysFor(1, 80).toSet()).isEmpty())
        val over = food.copy(spentPaise = 120000)
        assertEquals("reaching 100% is news after 80%", 1, Budgets.newAlerts(listOf(over), Budgets.keysFor(1, 80).toSet()).size)
        assertEquals(listOf("1:80", "1:100"), Budgets.keysFor(1, 100))
    }

    @Test
    fun theDigestIsDueSundayEveningOrJustAfter() {
        val sunday = LocalDate.of(2026, 10, 18)
        val week = Weeks.startOf(sunday)
        assertNull("not before 6 pm", DigestSchedule.weekDue(LocalDateTime.of(sunday, LocalTime.of(17, 59)), 0))
        assertEquals(week, DigestSchedule.weekDue(LocalDateTime.of(sunday, LocalTime.of(18, 0)), 0))
        assertNull("already sent", DigestSchedule.weekDue(LocalDateTime.of(sunday, LocalTime.of(21, 0)), week.toEpochDay()))
        assertEquals("a phone that slept through Sunday", week, DigestSchedule.weekDue(LocalDateTime.of(sunday.plusDays(1), LocalTime.of(9, 0)), 0))
        assertNull("by Wednesday it's old news", DigestSchedule.weekDue(LocalDateTime.of(sunday.plusDays(3), LocalTime.of(9, 0)), 0))
    }

    // ---- search and export

    @Test
    fun anAmountCanBeSearchedFor() {
        assertEquals(4000L, Repository.searchAmount("40"))
        assertEquals(125050L, Repository.searchAmount("₹1,250.50"))
        assertNull(Repository.searchAmount("ramesh"))
        assertNull(Repository.searchAmount("UPI123"))
    }

    @Test
    fun csvQuotesTextAndNeverWritesAFormula() {
        assertEquals("\"Ramesh, milk\"", CsvExport.field("Ramesh, milk"))
        assertEquals("\"say \"\"hi\"\"\"", CsvExport.field("say \"hi\""))
        assertEquals("'=HYPERLINK(1)", CsvExport.field("=HYPERLINK(1)"))
        assertEquals("'-5", CsvExport.field("-5"))
        assertEquals("1250.50", CsvExport.rupees(125050))
        assertEquals("0.05", CsvExport.rupees(5))

        val out = StringBuilder()
        CsvExport.write(listOf(row(9000, oct(1), food, ramesh, split = 3000)), out)
        val lines = out.lines().filter { it.isNotEmpty() }
        assertEquals(2, lines.size)
        assertTrue(lines[1], lines[1].startsWith("2026-10-01,12:00,Out,90.00,Ramesh,Food,"))
        assertTrue(lines[1].contains(",Spending,"))
        assertTrue(lines[1].contains(",30.00,"))
        assertFalse(lines[1].contains("\n"))
    }
}
