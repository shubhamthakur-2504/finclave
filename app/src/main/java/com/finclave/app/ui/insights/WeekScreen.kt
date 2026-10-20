@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.Repository
import com.finclave.app.data.Totals
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.data.insights.WeekReview
import com.finclave.app.data.insights.Weeks
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.title
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.CreditGreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class WeekViewModel(private val insights: InsightsRepository, repository: Repository, handle: SavedStateHandle) : ViewModel() {

    private val thisWeek = Weeks.startOf(LocalDate.now())

    /** The Monday shown: from the digest's link, else this week. */
    val start = MutableStateFlow(handle.get<Long>(ARG_START)?.takeIf { it >= 0 }?.let(LocalDate::ofEpochDay) ?: thisWeek)

    val review: StateFlow<WeekReview?> = combine(start, repository.observeTransactionCount()) { monday, _ -> monday }
        .mapLatest { insights.week(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val isThisWeek: Boolean get() = start.value >= thisWeek

    fun previous() { start.value = start.value.minusWeeks(1) }
    fun next() { if (start.value < thisWeek) start.value = start.value.plusWeeks(1) }

    companion object {
        const val ARG_START = "start"

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                WeekViewModel(container.insights, container.repository, createSavedStateHandle())
            }
        }
    }
}

private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

@Composable
fun WeekScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, viewModel: WeekViewModel = viewModel(factory = WeekViewModel.Factory)) {
    val review by viewModel.review.collectAsStateWithLifecycle()
    val start by viewModel.start.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Week in review") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "switcher") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = viewModel::previous) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous week") }
                    Text(
                        "${start.format(SHORT)} – ${start.plusDays(6).format(SHORT)}",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = viewModel::next, enabled = !viewModel.isThisWeek) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next week")
                    }
                }
            }
            val data = review
            when {
                data == null -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                data.transactionCount == 0 -> item(key = "empty") {
                    Text(
                        "Nothing was recorded this week.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
                else -> {
                    item(key = "headline") { Headline(data) }
                    item(key = "days") { DaysCard(data) }
                    if (data.changes.isNotEmpty()) item(key = "changes") { ChangesCard(data) }
                    if (data.categories.isNotEmpty()) item(key = "categories") { WeekCategoriesCard(data) }
                    data.biggest?.let { biggest ->
                        item(key = "biggest") {
                            WeekCard("Biggest payment", onClick = { onOpen(biggest.txn.id) }) {
                                Row {
                                    Text(biggest.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(inr(Totals.spentOf(biggest.txn)), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                }
                                biggest.categoryName?.let { Text(listOfNotNull(biggest.categoryIcon, it).joinToString(" "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                    if (data.quiet.payees.isNotEmpty()) {
                        item(key = "quiet") {
                            WeekCard("Small regular payments") {
                                Text("${inr(data.quiet.totalPaise)} across ${data.quiet.payees.size} payee${if (data.quiet.payees.size == 1) "" else "s"}", style = MaterialTheme.typography.bodyLarge)
                                data.quiet.payees.take(3).forEach {
                                    Text("${it.name} · ${it.count} times · ${inr(it.spentPaise)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekCard(title: String?, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
    if (onClick != null) Card(onClick = onClick, colors = colors) { body() } else Card(colors = colors) { body() }
}

@Composable
private fun Headline(data: WeekReview) {
    WeekCard(title = null) {
        Text(inr(data.spentPaise), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(data.headline(), style = MaterialTheme.typography.bodyMedium)
        data.highlight()?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        if (data.incomePaise > 0) Text("Money in: ${inr(data.incomePaise)}", style = MaterialTheme.typography.bodySmall, color = CreditGreen)
    }
}

@Composable
private fun DaysCard(data: WeekReview) {
    val today = LocalDate.now()
    val elapsed = if (today < data.end) (today.toEpochDay() - data.start.toEpochDay() + 1).toInt().coerceIn(0, 7) else 7
    WeekCard("Day by day") {
        BarChart(
            values = data.dailyPaise,
            elapsed = elapsed,
            reference = data.usualPaise?.let { it / 7 },
            labels = listOf("M", "T", "W", "T", "F", "S", "S"),
            description = "Spending per day from Monday to Sunday.",
        )
        data.usualPaise?.let {
            Text("Dashed line: a usual day, ${inr(it / 7)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChangesCard(data: WeekReview) {
    WeekCard("Compared with a usual week") {
        data.changes.forEach { change ->
            val up = change.differencePaise > 0
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull(change.icon, change.name).joinToString("  "), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    (if (up) "+" else "−") + inr(kotlin.math.abs(change.differencePaise)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (up) AccentAmber else CreditGreen,
                )
            }
            Text(
                "${inr(change.thisWeekPaise)} this week, usually about ${inr(change.usualPaise)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WeekCategoriesCard(data: WeekReview) {
    WeekCard("Where it went") {
        data.categories.take(6).forEach { category ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(listOfNotNull(category.icon, category.name).joinToString("  "), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(inr(category.spentPaise), style = MaterialTheme.typography.bodyMedium)
                }
                Meter(if (data.spentPaise > 0) category.spentPaise.toFloat() / data.spentPaise else 0f, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
            }
        }
    }
}
