@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.finclave.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.finclave.app.data.Totals
import com.finclave.app.quickadd.QuickAddActivity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.PayeeType
import com.finclave.app.ui.capture.CapturePrompt
import com.finclave.app.ui.insights.paceText
import com.finclave.app.data.db.TxnRow
import com.finclave.app.ui.common.CategoryAvatar
import com.finclave.app.ui.common.CategoryPickerSheet
import com.finclave.app.ui.common.categoriesFor
import com.finclave.app.ui.common.clock
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.label
import com.finclave.app.ui.common.monthLabel
import com.finclave.app.ui.common.title
import com.finclave.app.data.Timestamps
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Direction

@Composable
fun HomeScreen(
    onAdd: () -> Unit,
    onOpen: (Long) -> Unit,
    onImport: () -> Unit,
    onCategories: () -> Unit,
    onSettings: () -> Unit,
    onInbox: () -> Unit,
    onPayees: () -> Unit,
    onRules: () -> Unit,
    onCaptureSetup: () -> Unit,
    onLending: () -> Unit,
    onInsights: () -> Unit,
    viewModel: HomeViewModel = viewModel(factory = HomeViewModel.Factory),
) {
    val lending by viewModel.lending.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val cash by viewModel.cash.collectAsStateWithLifecycle()
    val reviewCount by viewModel.reviewCount.collectAsStateWithLifecycle()
    val monthInsights by viewModel.monthInsights.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf<TxnRow?>(null) }
    var counting by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    Scaffold(
        topBar = {
            if (state.searching) {
                SearchBar(query = state.query, onQuery = viewModel::setQuery, onClose = { viewModel.setSearching(false) })
            } else {
                HomeTopBar(
                    reviewCount = reviewCount,
                    onReview = onInbox,
                    onSearch = { viewModel.setSearching(true) },
                    onImport = onImport,
                    onCategories = onCategories,
                    onPayees = onPayees,
                    onRules = onRules,
                    onLending = onLending,
                    onInsights = onInsights,
                    onSettings = onSettings,
                )
            }
        },
        floatingActionButton = {
            if (state.hasAnyData) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("Add") },
                )
            }
        },
    ) { padding ->
        when {
            state.loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            !state.hasAnyData -> Column(Modifier.fillMaxSize().padding(padding)) {
                CapturePrompt(onSetUp = onCaptureSetup)
                FirstRun(onImport = onImport, onAdd = onAdd)
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                if (!state.searching) {
                    item(key = "capture") { CapturePrompt(onSetUp = onCaptureSetup) }
                    item(key = "month") {
                        MonthSummary(
                            state,
                            pace = monthInsights?.takeIf { it.month == state.month }?.let(::paceText),
                            onPrevious = viewModel::previousMonth,
                            onNext = viewModel::nextMonth,
                            onInsights = onInsights,
                        )
                    }
                    item(key = "cash") {
                        CashCard(
                            cash = cash,
                            onQuickAdd = { context.startActivity(QuickAddActivity.intent(context)) },
                            onCount = { counting = true },
                        )
                    }
                    if (!lending.isEmpty) {
                        item(key = "lending") { LendingCard(lending, onClick = onLending) }
                    }
                }
                item(key = "filters") {
                    FilterRow(state, onFilter = viewModel::setFilter)
                }
                if (state.days.isEmpty()) {
                    item(key = "empty") { EmptyList(state) }
                }
                state.days.forEach { day ->
                    stickyHeader(key = "day-${day.date}") { DayHeader(day) }
                    items(day.rows, key = { it.txn.id }) { row ->
                        TransactionItem(
                            row = row,
                            onClick = { onOpen(row.txn.id) },
                            onCategoryClick = { picking = row },
                        )
                    }
                }
            }
        }
    }

    if (counting) {
        CountCashDialog(
            cash = cash,
            onSave = { counted, logShortfall ->
                viewModel.countCash(counted, logShortfall)
                counting = false
            },
            onDismiss = { counting = false },
        )
    }

    picking?.let { row ->
        CategoryPickerSheet(
            title = "Category for ${row.title()}",
            payeeName = row.payeeName,
            categories = categoriesFor(row.txn.direction, categories),
            selectedId = row.txn.categoryId,
            onPick = { categoryId, rememberForPayee ->
                viewModel.setCategory(row.txn.id, categoryId, rememberForPayee)
                picking = null
            },
            onDismiss = { picking = null },
            rememberByDefault = row.payeeType == PayeeType.BUSINESS,
        )
    }
}

@Composable
private fun HomeTopBar(
    reviewCount: Int,
    onReview: () -> Unit,
    onSearch: () -> Unit,
    onImport: () -> Unit,
    onCategories: () -> Unit,
    onPayees: () -> Unit,
    onRules: () -> Unit,
    onLending: () -> Unit,
    onInsights: () -> Unit,
    onSettings: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text("FinClave", fontWeight = FontWeight.SemiBold) },
        actions = {
            TextButton(onClick = onReview) {
                if (reviewCount > 0) {
                    BadgedBox(badge = { Badge { Text(if (reviewCount > 99) "99+" else reviewCount.toString()) } }) { Text("Review") }
                } else {
                    Text("Review")
                }
            }
            IconButton(onClick = onSearch) { Icon(Icons.Default.Search, contentDescription = "Search") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Insights") }, onClick = { menu = false; onInsights() })
                    DropdownMenuItem(text = { Text("Import statement") }, onClick = { menu = false; onImport() })
                    DropdownMenuItem(text = { Text("Payees") }, onClick = { menu = false; onPayees() })
                    DropdownMenuItem(text = { Text("Lending") }, onClick = { menu = false; onLending() })
                    DropdownMenuItem(text = { Text("Rules") }, onClick = { menu = false; onRules() })
                    DropdownMenuItem(text = { Text("Categories") }, onClick = { menu = false; onCategories() })
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
                }
            }
        },
    )
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") } },
        title = {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Search payee, note, UPI ID or reference") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, contentDescription = "Clear") }
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
    )
}

@Composable
private fun MonthSummary(state: HomeState, pace: Pair<String, Boolean>?, onPrevious: () -> Unit, onNext: () -> Unit, onInsights: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrevious) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month") }
            Text(
                monthLabel(state.month),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onNext) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month") }
        }
        // Searching shows totals across all months, which the month's insights don't describe.
        Card(
            onClick = onInsights,
            enabled = !state.searching,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("Spent", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(inr(state.spentPaise), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text("Income", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(inr(state.incomePaise), style = MaterialTheme.typography.headlineSmall, color = CreditGreen)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pace?.first ?: "Where it went",
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            pace == null -> MaterialTheme.colorScheme.onSurfaceVariant
                            pace.second -> AccentAmber
                            else -> CreditGreen
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("Insights ›", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun FilterRow(state: HomeState, onFilter: (HomeFilter) -> Unit) {
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HomeFilter.entries.forEach { filter ->
            val text = if (filter == HomeFilter.UNCATEGORIZED && state.uncategorized > 0) "${filter.label} · ${state.uncategorized}" else filter.label
            FilterChip(selected = state.filter == filter, onClick = { onFilter(filter) }, label = { Text(text) })
        }
    }
}

@Composable
private fun DayHeader(day: DayGroup) {
    Row(
        Modifier
            .fillMaxWidth()
            // Sticky headers sit over the rows scrolling beneath them, so they need a solid background.
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(dayHeader(day.date), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        if (day.spentPaise > 0) {
            Text("${inr(day.spentPaise)} spent", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TransactionItem(row: TxnRow, onClick: () -> Unit, onCategoryClick: () -> Unit) {
    val txn = row.txn
    val credit = txn.direction == Direction.CREDIT
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryAvatar(icon = row.categoryIcon, categoryId = txn.categoryId, onClick = onCategoryClick)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val needsCategory = Totals.needsCategory(txn)
            val subtitle = listOfNotNull(
                row.categoryName ?: if (needsCategory) "Tap the circle to categorise" else null,
                txn.kind.takeUnless { it == TxnKind.SPEND || it == TxnKind.INCOME }?.label,
                if (txn.hasTime) clock(Timestamps.dateTime(txn.occurredAt).toLocalTime()) else null,
                row.accountName,
            ).joinToString(" · ")
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (row.categoryName == null && needsCategory) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        val countsInTotals = txn.kind == TxnKind.SPEND || txn.kind == TxnKind.INCOME || txn.kind == TxnKind.REFUND
        Text(
            (if (credit) "+" else "") + inr(txn.amountPaise),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = when {
                !countsInTotals -> MaterialTheme.colorScheme.onSurfaceVariant
                credit -> CreditGreen
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
private fun EmptyList(state: HomeState) {
    val text = when {
        state.searching && state.query.trim().length < 2 -> "Type at least two letters to search all your transactions."
        state.searching -> "Nothing matches \"${state.query.trim()}\"."
        state.filter == HomeFilter.UNCATEGORIZED -> "Everything this month has a category."
        else -> "No transactions in ${monthLabel(state.month)}."
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(32.dp),
    )
}

@Composable
private fun FirstRun(onImport: () -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Start with your history", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            "Download a statement from net banking as Excel or CSV and import it. " +
                "You'll get months of transactions, with payee names, in one go.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Text("Import a statement") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { Text("Add a transaction by hand") }
        Spacer(Modifier.height(32.dp))
        Text(
            "After a UPI payment, tap Share on the receipt in GPay, PhonePe or Paytm and choose \"Add to FinClave\".",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** "Owed to you ₹2,000 · You owe ₹500", shown only when something is outstanding. */
@Composable
private fun LendingCard(totals: com.finclave.app.data.ledger.LendingTotals, onClick: () -> Unit) {
    androidx.compose.material3.Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Lending", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    listOfNotNull(
                        totals.owedToMePaise.takeIf { it > 0 }?.let { "Owed to you ${inr(it)}" },
                        totals.iOwePaise.takeIf { it > 0 }?.let { "You owe ${inr(it)}" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
