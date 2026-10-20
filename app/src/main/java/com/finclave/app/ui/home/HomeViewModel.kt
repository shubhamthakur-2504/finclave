package com.finclave.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.CashInHand
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.Totals
import com.finclave.app.data.smart.InboxRepository
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.data.insights.MonthInsights
import com.finclave.app.data.ledger.LedgerRepository
import com.finclave.app.data.ledger.LendingTotals
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Direction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

enum class HomeFilter(val label: String) { ALL("All"), SPENT("Money out"), RECEIVED("Money in"), UNCATEGORIZED("Needs a category") }

data class DayGroup(val date: LocalDate, val rows: List<TxnRow>, val spentPaise: Long)

data class HomeState(
    val loading: Boolean = true,
    val month: YearMonth = YearMonth.now(),
    val searching: Boolean = false,
    val query: String = "",
    val filter: HomeFilter = HomeFilter.ALL,
    val days: List<DayGroup> = emptyList(),
    /** Totals for the whole month (or search result), regardless of the chip filter. */
    val spentPaise: Long = 0,
    val incomePaise: Long = 0,
    val uncategorized: Int = 0,
    val shownCount: Int = 0,
    /** False until the first transaction exists anywhere: drives the first-run screen. */
    val hasAnyData: Boolean = true,
)

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class HomeViewModel(
    private val repository: Repository,
    inbox: InboxRepository,
    ledger: LedgerRepository,
    insights: InsightsRepository,
) : ViewModel() {

    /** Owed to the user and owed by them, across everyone. */
    val lending: StateFlow<LendingTotals> =
        ledger.observeTotals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LendingTotals(0, 0))

    private val month = MutableStateFlow(YearMonth.now())
    private val searching = MutableStateFlow(false)
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(HomeFilter.ALL)

    val categories: StateFlow<List<CategoryEntity>> =
        repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Decisions waiting in the Review Inbox. */
    val reviewCount: StateFlow<Int> =
        inbox.observe().map { it.cards.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** The shown month against the one before, for the line under the totals. */
    val monthInsights: StateFlow<MonthInsights?> = month.flatMapLatest { insights.observeMonth(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val cash: StateFlow<CashInHand?> =
        repository.observeCashInHand().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val searchTerm = combine(searching, query.debounce(200)) { on, q -> if (on) q.trim() else "" }.distinctUntilChanged()

    private val rows = combine(month, searchTerm) { m, q -> m to q }.flatMapLatest { (m, q) ->
        if (q.length >= 2) repository.observeSearch(q) else repository.observeMonth(m)
    }

    private val view = combine(month, searching, query, filter) { m, s, q, f -> ViewParams(m, s, q, f) }

    val state: StateFlow<HomeState> = combine(rows, view, repository.observeTransactionCount()) { rows, params, total ->
        val shown = rows.filter { params.filter.accepts(it) }
        val days = shown.groupBy { Timestamps.dateOf(it.txn.occurredAt) }.map { (date, dayRows) ->
            DayGroup(date, dayRows, Totals.spent(dayRows.map { it.txn }))
        }
        val all = rows.map { it.txn }
        HomeState(
            loading = false,
            month = params.month,
            searching = params.searching,
            query = params.query,
            filter = params.filter,
            days = days,
            spentPaise = Totals.spent(all),
            incomePaise = Totals.income(all),
            uncategorized = all.count(Totals::needsCategory),
            shownCount = shown.size,
            hasAnyData = total > 0,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())

    init {
        // After importing an old statement the current month is empty; open on the latest month with data.
        viewModelScope.launch {
            val latest = repository.latestMonth()
            if (latest != null && latest < YearMonth.now()) month.value = latest
        }
    }

    fun previousMonth() = month.value.minusMonths(1).let { month.value = it }
    fun nextMonth() = month.value.plusMonths(1).let { month.value = it }
    fun setFilter(value: HomeFilter) { filter.value = value }
    fun setQuery(value: String) { query.value = value }

    fun setSearching(on: Boolean) {
        searching.value = on
        if (!on) query.value = ""
    }

    fun countCash(countedPaise: Long, logShortfall: Boolean) {
        viewModelScope.launch { repository.countCash(countedPaise, logShortfall) }
    }

    fun setCategory(transactionId: Long, categoryId: Long?, rememberForPayee: Boolean) {
        viewModelScope.launch { repository.setCategory(transactionId, categoryId, rememberForPayee) }
    }

    private data class ViewParams(val month: YearMonth, val searching: Boolean, val query: String, val filter: HomeFilter)

    private fun HomeFilter.accepts(row: TxnRow): Boolean = when (this) {
        HomeFilter.ALL -> true
        HomeFilter.SPENT -> row.txn.direction == Direction.DEBIT
        HomeFilter.RECEIVED -> row.txn.direction == Direction.CREDIT
        HomeFilter.UNCATEGORIZED -> Totals.needsCategory(row.txn)
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                HomeViewModel(container.repository, container.inbox, container.ledger, container.insights)
            }
        }
    }
}
