package com.finclave.app.data.insights

import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.BudgetEntity
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.TxnRow
import com.finclave.app.data.smart.Suggestions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

/** Where the money went: month and week summaries, and budgets. Reads only; nothing here changes a transaction. */
class InsightsRepository(private val db: FinClaveDatabase) {

    private val transactions = db.transactionDao()
    private val budgets = db.budgetDao()

    /** Recomputed whenever a transaction, category or budget changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeMonth(month: YearMonth, today: () -> LocalDate = { LocalDate.now() }): Flow<MonthInsights> =
        combine(
            transactions.observeRange(Timestamps.startOf(month.minusMonths(1)), Timestamps.startOf(month.plusMonths(1))),
            budgets.observeAll(),
            db.categoryDao().observeAll(),
        ) { rows, budgetList, categories -> Triple(rows, budgetList, categories) }
            .mapLatest { (rows, budgetList, categories) ->
                val start = Timestamps.startOf(month)
                val (current, previous) = rows.partition { it.txn.occurredAt >= start }
                Insights.month(month, today(), current, previous, regularPayees(month), budgetList.limits(), categories)
            }

    suspend fun month(month: YearMonth, today: LocalDate = LocalDate.now()): MonthInsights {
        val start = Timestamps.startOf(month)
        val (current, previous) = transactions.getRange(Timestamps.startOf(month.minusMonths(1)), Timestamps.startOf(month.plusMonths(1)))
            .partition { it.txn.occurredAt >= start }
        return Insights.month(month, today, current, previous, regularPayees(month), budgets.getAll().limits(), db.categoryDao().getAll())
    }

    /** The Monday-to-Sunday week starting [start], against the weeks before it. */
    suspend fun week(start: LocalDate): WeekReview {
        val from = Timestamps.of(start.minusWeeks(Weeks.HISTORY_WEEKS.toLong()), LocalTime.MIDNIGHT)
        val to = Timestamps.of(start.plusDays(7), LocalTime.MIDNIGHT)
        return Weeks.review(start, transactions.getRange(from, to))
    }

    /** Whether anything at all was recorded in the week starting [start]; an empty week isn't worth a digest. */
    suspend fun hasActivity(start: LocalDate): Boolean =
        transactions.getRange(Timestamps.of(start, LocalTime.MIDNIGHT), Timestamps.of(start.plusDays(7), LocalTime.MIDNIGHT)).isNotEmpty()

    // ---- budgets

    fun observeBudgets(): Flow<List<BudgetEntity>> = budgets.observeAll()

    /** A limit of null or zero removes the category's budget. */
    suspend fun setBudget(categoryId: Long, monthlyLimitPaise: Long?) {
        if (monthlyLimitPaise == null || monthlyLimitPaise <= 0) {
            budgets.delete(categoryId)
        } else {
            budgets.upsert(BudgetEntity(categoryId, monthlyLimitPaise, System.currentTimeMillis()))
        }
    }

    /** Categories in [month] that reached 80% or 100% of their budget since the user was last told ([told]). */
    suspend fun budgetAlerts(month: YearMonth, told: Set<String>): List<CategorySpend> {
        val limits = budgets.getAll().limits()
        if (limits.isEmpty()) return emptyList()
        val rows: List<TxnRow> = transactions.getRange(Timestamps.startOf(month), Timestamps.startOf(month.plusMonths(1)))
        val spending = rows.filter { com.finclave.app.data.Totals.spentOf(it.txn) != 0L }
        return Budgets.newAlerts(Insights.byCategory(spending, limits), told)
    }

    /** Payees paid on a rhythm over the three months up to [month]'s end. */
    private suspend fun regularPayees(month: YearMonth): Set<Long> {
        val end = Timestamps.startOf(month.plusMonths(1))
        val history = transactions.history(Timestamps.startOf(month.minusMonths(REGULAR_MONTHS))).filter { it.occurredAt < end }
        return Suggestions.recurrences(history).map { it.payeeId }.toSet()
    }

    private fun List<BudgetEntity>.limits(): Map<Long, Long> = associate { it.categoryId to it.monthlyLimitPaise }

    private companion object {
        const val REGULAR_MONTHS = 3L
    }
}
