@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.insights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.Repository
import com.finclave.app.data.insights.CategorySpend
import com.finclave.app.data.insights.Insights
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.data.insights.MonthInsights
import com.finclave.app.data.insights.WeekReview
import com.finclave.app.data.insights.Weeks
import com.finclave.app.insights.BudgetWatcher
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.monthLabel
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.AccentBlue
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Money
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModel(
    private val insights: InsightsRepository,
    repository: Repository,
    private val budgetWatcher: BudgetWatcher,
) : ViewModel() {

    private val month = MutableStateFlow(YearMonth.now())

    val state: StateFlow<MonthInsights?> = month.flatMapLatest { insights.observeMonth(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** This week so far, for the card that leads to the week in review. */
    val week: StateFlow<WeekReview?> = repository.observeTransactionCount()
        .mapLatest { insights.week(Weeks.startOf(LocalDate.now())) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // After importing an old statement the current month is empty; start on the latest month with data.
        viewModelScope.launch {
            val latest = repository.latestMonth()
            if (latest != null && latest < YearMonth.now()) month.value = latest
        }
    }

    fun previousMonth() { month.value = month.value.minusMonths(1) }
    fun nextMonth() { month.value = month.value.plusMonths(1) }

    fun setBudget(categoryId: Long, limitPaise: Long?) {
        viewModelScope.launch {
            insights.setBudget(categoryId, limitPaise)
            budgetWatcher.acknowledge()
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                InsightsViewModel(container.insights, container.repository, container.budgetWatcher)
            }
        }
    }
}

@Composable
fun InsightsScreen(
    onBack: () -> Unit,
    onWeek: () -> Unit,
    onPayee: (Long) -> Unit,
    viewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.Factory),
) {
    val insights by viewModel.state.collectAsStateWithLifecycle()
    val week by viewModel.week.collectAsStateWithLifecycle()
    var budgetFor by remember { mutableStateOf<CategorySpend?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Insights") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        val data = insights
        if (data == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "month") { MonthSwitcher(data.month, viewModel::previousMonth, viewModel::nextMonth) }
            item(key = "summary") { Summary(data) }
            week?.takeIf { it.transactionCount > 0 }?.let { item(key = "week") { WeekCard(it, onWeek) } }
            if (data.spentPaise <= 0) {
                item(key = "empty") {
                    Text(
                        "No spending recorded in ${monthLabel(data.month)}.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
            } else {
                item(key = "daily") { DailyCard(data) }
            }
            if (data.categories.isNotEmpty()) {
                item(key = "categories") { CategoriesCard(data, onBudget = { budgetFor = it }) }
            }
            if (data.spentPaise > 0) item(key = "regular") { RegularCard(data) }
            if (data.quiet.payees.isNotEmpty()) item(key = "quiet") { QuietCard(data, onPayee) }
            if (data.topPayees.isNotEmpty()) item(key = "payees") { TopPayeesCard(data, onPayee) }
        }
    }

    budgetFor?.let { category ->
        BudgetDialog(
            category = category,
            lastMonthPaise = category.categoryId?.let { insights?.previousByCategory?.get(it) },
            onSave = { limit ->
                category.categoryId?.let { viewModel.setBudget(it, limit) }
                budgetFor = null
            },
            onDismiss = { budgetFor = null },
        )
    }
}

@Composable
private fun MonthSwitcher(month: YearMonth, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month") }
        Text(monthLabel(month), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        IconButton(onClick = onNext, enabled = month < YearMonth.now()) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
        }
    }
}

@Composable
private fun InsightCard(title: String?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
    if (onClick != null) Card(onClick = onClick, modifier = modifier, colors = colors) { body() } else Card(modifier = modifier, colors = colors) { body() }
}

@Composable
private fun Summary(data: MonthInsights) {
    InsightCard(title = null) {
        Row {
            Column(Modifier.weight(1f)) {
                Text("Spent", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(inr(data.spentPaise), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Income", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(inr(data.incomePaise), style = MaterialTheme.typography.titleLarge, color = CreditGreen)
            }
        }
        paceText(data)?.let { (text, more) ->
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (more) AccentAmber else CreditGreen)
        }
        if (data.uncategorizedCount > 0) {
            Text(
                "${data.uncategorizedCount} payments still need a category, so the breakdown below isn't complete.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "₹2,100 less than by this day last month", and whether it's more (worth a warning colour). */
fun paceText(data: MonthInsights): Pair<String, Boolean>? {
    val pace = data.pace
    if (!pace.hasPrevious) return null
    val difference = pace.differencePaise
    val previousMonth = monthLabel(data.month.minusMonths(1)).substringBefore(' ')
    val against = if (pace.throughDay != null) "by this day in $previousMonth" else "in $previousMonth"
    return when {
        pace.previousPaise > 0 && kotlin.math.abs(difference) * 20 < pace.previousPaise -> "About the same as $against" to false
        difference > 0 -> "${inr(difference)} more than $against" to true
        else -> "${inr(-difference)} less than $against" to false
    }
}

@Composable
private fun WeekCard(week: WeekReview, onClick: () -> Unit) {
    InsightCard(title = "This week", onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${inr(week.spentPaise)} spent so far", style = MaterialTheme.typography.bodyLarge)
                Text("See the week in review", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DailyCard(data: MonthInsights) {
    val length = data.dailyPaise.size
    InsightCard(title = "Day by day") {
        BarChart(
            values = data.dailyPaise,
            elapsed = data.daysElapsed,
            reference = data.previousDailyAveragePaise,
            labels = listOf("1", "8", "15", "22", length.toString()),
            description = "Spending per day in ${monthLabel(data.month)}. Highest day ${inr(data.dailyPaise.maxOrNull() ?: 0)}.",
        )
        val days = data.dailyPaise.take(data.daysElapsed)
        val noSpend = days.count { it <= 0 }
        val average = if (data.daysElapsed > 0) data.spentPaise / data.daysElapsed else 0
        Text(
            listOfNotNull(
                "${inr(average)} a day on average",
                noSpend.takeIf { it > 0 }?.let { "$it days with no spending" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        data.previousDailyAveragePaise?.let {
            Text("Dashed line: last month's ${inr(it)} a day", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CategoriesCard(data: MonthInsights, onBudget: (CategorySpend) -> Unit) {
    InsightCard(title = "Where it went") {
        data.categories.forEach { category ->
            CategoryRow(category, total = data.spentPaise, onClick = category.categoryId?.let { { onBudget(category) } })
        }
        Text(
            "Tap a category to set a monthly budget. You're told at 80% and when it's used up; nothing is blocked.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CategoryRow(category: CategorySpend, total: Long, onClick: (() -> Unit)?) {
    val budget = category.budgetPaise
    Column(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(category.icon, category.name).joinToString("  "),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(inr(category.spentPaise), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        }
        if (budget != null) {
            Meter(category.spentPaise.toFloat() / budget, budgetColor(category.budgetLevel))
            val left = budget - category.spentPaise
            Text(
                if (left >= 0) "${inr(left)} left of ${inr(budget)}" else "${inr(-left)} over the ${inr(budget)} budget",
                style = MaterialTheme.typography.bodySmall,
                color = if (left < 0) budgetColor(100) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Meter(if (total > 0) category.spentPaise.toFloat() / total else 0f, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
            Text(
                "${percent(category.spentPaise, total)} · ${category.count} payment${if (category.count == 1) "" else "s"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun percent(part: Long, total: Long): String = if (total <= 0) "0%" else "${(part * 100 / total).coerceIn(0, 100)}%"

@Composable
private fun RegularCard(data: MonthInsights) {
    InsightCard(title = "Regular and one-off") {
        SplitMeter(data.regularPaise, data.oneOffPaise, AccentBlue, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        Legend(AccentBlue, "Regular", data.regularPaise, "paid on a rhythm: milk, rent, subscriptions")
        Legend(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), "One-off", data.oneOffPaise, "everything else")
    }
}

@Composable
private fun Legend(color: androidx.compose.ui.graphics.Color, label: String, paise: Long, hint: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = color, modifier = Modifier.size(10.dp)) {}
        Spacer(Modifier.width(8.dp))
        Text("$label ${inr(paise)}", style = MaterialTheme.typography.bodyMedium)
        Text(" · $hint", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun QuietCard(data: MonthInsights, onPayee: (Long) -> Unit) {
    InsightCard(title = "Quiet spending") {
        Text(
            "${inr(data.quiet.totalPaise)} in small payments you make again and again (each under ${inr(Insights.QUIET_MAX_PAISE)}).",
            style = MaterialTheme.typography.bodyMedium,
        )
        data.quiet.payees.take(5).forEach { payee ->
            PayeeLine(payee.name, "${payee.count} times", payee.spentPaise, onClick = payee.payeeId?.let { { onPayee(it) } })
        }
    }
}

@Composable
private fun TopPayeesCard(data: MonthInsights, onPayee: (Long) -> Unit) {
    InsightCard(title = "Top payees") {
        data.topPayees.forEach { payee ->
            PayeeLine(payee.name, "${payee.count} payment${if (payee.count == 1) "" else "s"}", payee.spentPaise, onClick = payee.payeeId?.let { { onPayee(it) } })
        }
    }
}

@Composable
private fun PayeeLine(name: String, detail: String, paise: Long, onClick: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(inr(paise), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun BudgetDialog(category: CategorySpend, lastMonthPaise: Long?, onSave: (Long?) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(category.budgetPaise?.let(Money::toEditable).orEmpty()) }
    val amount = Money.toPaise(text.trim())?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Budget for ${category.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { value -> text = value.filter { it.isDigit() || it == '.' } },
                    label = { Text("Each month") },
                    prefix = { Text("₹ ") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                Text(
                    listOfNotNull(
                        "This month so far: ${inr(category.spentPaise)}",
                        lastMonthPaise?.let { "Last month: ${inr(it)}" },
                    ).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(enabled = amount != null, onClick = { onSave(amount) }) { Text("Save") } },
        dismissButton = {
            Row {
                if (category.budgetPaise != null) TextButton(onClick = { onSave(null) }) { Text("Remove") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
