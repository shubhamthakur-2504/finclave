@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.finclave.app.ui.payees

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AliasType
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.PayeeSummary
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.Recurrence
import com.finclave.app.data.smart.RulesRepository
import com.finclave.app.ui.common.CategoryAvatar
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.label
import com.finclave.app.ui.inbox.rhythm
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Direction
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val FILTER_ALL = "All"
private const val FILTER_PEOPLE = "People"
private const val FILTER_BUSINESSES = "Businesses"
private val DEFAULT_GROUPS = listOf("Family", "Friends", "Work")

/** What a payee's payments can be set to mean, in their money-out form (see KindRules). */
val PAYEE_KINDS: List<TxnKind?> = listOf(null, TxnKind.LOAN_GIVEN, TxnKind.GIFT, TxnKind.TRANSFER, TxnKind.INVESTMENT)

fun payeeKindLabel(kind: TxnKind?): String = when (kind) {
    null -> "Spending or income"
    TxnKind.LOAN_GIVEN -> "Lending (and their repayments)"
    TxnKind.TRANSFER -> "My own money (transfer)"
    else -> kind.label
}

class PayeesViewModel(private val rules: RulesRepository) : ViewModel() {
    val payees = rules.observePayees().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val groups = rules.observeGroups().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    var recurrences by mutableStateOf<Map<Long, Recurrence>>(emptyMap())
        private set

    init {
        viewModelScope.launch { recurrences = rules.recurrences() }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { PayeesViewModel((this[APPLICATION_KEY] as FinClaveApp).container.rules) }
        }
    }
}

@Composable
fun PayeesScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, viewModel: PayeesViewModel = viewModel(factory = PayeesViewModel.Factory)) {
    val payees by viewModel.payees.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(FILTER_ALL) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Payees") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search payees") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (listOf(FILTER_ALL, FILTER_PEOPLE, FILTER_BUSINESSES) + groups).forEach { option ->
                    FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
                }
            }
            val shown = payees.orEmpty()
                .filter { query.isBlank() || it.payee.displayName.contains(query.trim(), ignoreCase = true) }
                .filter {
                    when (filter) {
                        FILTER_ALL -> true
                        FILTER_PEOPLE -> it.payee.type == PayeeType.PERSON
                        FILTER_BUSINESSES -> it.payee.type == PayeeType.BUSINESS
                        else -> it.payee.group == filter
                    }
                }
            if (filter != FILTER_ALL && shown.isNotEmpty()) {
                // Who the money went to, whatever it was for: "₹8,400 out" for Family.
                Text(
                    listOfNotNull(
                        "${shown.size} payees",
                        shown.sumOf { it.spentPaise }.takeIf { it > 0 }?.let { "${inr(it)} out" },
                        shown.sumOf { it.receivedPaise }.takeIf { it > 0 }?.let { "${inr(it)} in" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.payee.id }) { summary ->
                    PayeeRow(summary, viewModel.recurrences[summary.payee.id]) { onOpen(summary.payee.id) }
                }
            }
        }
    }
}

@Composable
private fun PayeeRow(summary: PayeeSummary, recurrence: Recurrence?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryAvatar(icon = summary.categoryIcon, categoryId = summary.payee.defaultCategoryId)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(summary.payee.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val facts = listOfNotNull(
                summary.payee.group,
                "${summary.txnCount} payments",
                summary.spentPaise.takeIf { it > 0 }?.let { "${inr(it)} out" },
                summary.receivedPaise.takeIf { it > 0 }?.let { "${inr(it)} in" },
                summary.lastAt?.let { "last ${dayHeader(Timestamps.dateOf(it))}" },
            )
            Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val rules = listOfNotNull(
                summary.categoryName?.let { "Always ${summary.categoryIcon} $it" },
                summary.payee.defaultKind?.let { "Always ${it.label.lowercase()}" },
                recurrence?.let { "≈ ${inr(it.typicalAmountPaise)} ${rhythm(it.typicalGapDays)}" },
            )
            if (rules.isNotEmpty()) {
                Text(rules.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = CreditGreen, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ------------------------------------------------------------------- detail

class PayeeDetailViewModel(
    private val rules: RulesRepository,
    repository: Repository,
    savedState: SavedStateHandle,
) : ViewModel() {
    val payeeId: Long = checkNotNull(savedState.get<Long>(ARG_ID))
    val payee = rules.observePayee(payeeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val aliases = rules.observeAliases(payeeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val transactions = rules.observePayeeTransactions(payeeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allPayees = rules.observePayees().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val groups = rules.observeGroups().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    var recurrence by mutableStateOf<Recurrence?>(null)
        private set

    init {
        viewModelScope.launch { recurrence = rules.recurrences()[payeeId] }
    }

    fun rename(name: String) = viewModelScope.launch { rules.renamePayee(payeeId, name) }
    fun setType(type: PayeeType) = viewModelScope.launch { rules.setPayeeType(payeeId, type) }
    fun setGroup(group: String?) = viewModelScope.launch { rules.setPayeeGroup(payeeId, group) }

    fun saveDefaults(categoryId: Long?, kind: TxnKind?, applyToUnreviewed: Boolean) =
        viewModelScope.launch { rules.setPayeeDefaults(payeeId, categoryId, kind, applyToUnreviewed) }

    fun mergeInto(targetId: Long, onDone: (Long) -> Unit) = viewModelScope.launch {
        rules.mergePayees(payeeId, targetId)
        onDone(targetId)
    }

    companion object {
        const val ARG_ID = "payeeId"

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                PayeeDetailViewModel(container.rules, container.repository, createSavedStateHandle())
            }
        }
    }
}

@Composable
fun PayeeDetailScreen(
    onBack: () -> Unit,
    onOpenTransaction: (Long) -> Unit,
    onMerged: (targetId: Long) -> Unit,
    onOpenLending: (Long) -> Unit,
    viewModel: PayeeDetailViewModel = viewModel(factory = PayeeDetailViewModel.Factory),
) {
    val payee by viewModel.payee.collectAsStateWithLifecycle()
    val aliases by viewModel.aliases.collectAsStateWithLifecycle()
    val transactions by viewModel.transactions.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    var merging by remember { mutableStateOf(false) }
    val current = payee

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current?.displayName ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    TextButton(onClick = { onOpenLending(viewModel.payeeId) }) { Text("Lending") }
                    TextButton(onClick = { merging = true }) { Text("Merge") }
                },
            )
        },
    ) { padding ->
        if (current == null) return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "name") { NameEditor(current.displayName, viewModel::rename) }
            item(key = "who") { WhoEditor(current.displayName, current.type, current.group, groups, viewModel::setType, viewModel::setGroup) }
            item(key = "defaults") {
                DefaultsEditor(
                    name = current.displayName,
                    categoryId = current.defaultCategoryId,
                    kind = current.defaultKind,
                    categories = categories,
                    onSave = viewModel::saveDefaults,
                )
            }
            viewModel.recurrence?.let { r ->
                item(key = "rhythm") {
                    Text(
                        "Regular payee: about ${inr(r.typicalAmountPaise)} ${rhythm(r.typicalGapDays)} (${r.count} times in 90 days).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CreditGreen,
                    )
                }
            }
            if (aliases.isNotEmpty()) {
                item(key = "aliases") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Recognised by", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        aliases.forEach { alias ->
                            Text(
                                (if (alias.type == AliasType.VPA) "UPI ID  " else "Name  ") + alias.value,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            item(key = "recent") { Text("Recent", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            items(transactions, key = { it.txn.id }) { row ->
                Row(Modifier.fillMaxWidth().clickable { onOpenTransaction(row.txn.id) }.padding(vertical = 6.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(dayHeader(Timestamps.dateOf(row.txn.occurredAt)), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(row.categoryName, row.txn.kind.takeUnless { it == TxnKind.SPEND || it == TxnKind.INCOME }?.label).joinToString(" · ")
                                .ifEmpty { "No category" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        (if (row.txn.direction == Direction.CREDIT) "+" else "") + inr(row.txn.amountPaise),
                        color = if (row.txn.direction == Direction.CREDIT) CreditGreen else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }

    if (merging && current != null) {
        val all by viewModel.allPayees.collectAsStateWithLifecycle()
        MergeDialog(
            sourceName = current.displayName,
            candidates = all.filter { it.payee.id != current.id },
            onMerge = { targetId -> viewModel.mergeInto(targetId, onMerged) },
            onDismiss = { merging = false },
        )
    }
}

@Composable
private fun NameEditor(name: String, onRename: (String) -> Unit) {
    var text by rememberSaveable(name) { mutableStateOf(name) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
        if (text.trim() != name && text.isNotBlank()) TextButton(onClick = { onRename(text) }) { Text("Rename") }
    }
}

/** Person or business, and which group they belong to. */
@Composable
private fun WhoEditor(
    name: String,
    type: PayeeType,
    group: String?,
    knownGroups: List<String>,
    onType: (PayeeType) -> Unit,
    onGroup: (String?) -> Unit,
) {
    var custom by rememberSaveable(group) { mutableStateOf("") }
    val options = (DEFAULT_GROUPS + knownGroups + listOfNotNull(group)).distinctBy { it.lowercase() }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$name is a", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = type == PayeeType.PERSON, onClick = { onType(PayeeType.PERSON) }, label = { Text("Person") })
                FilterChip(selected = type == PayeeType.BUSINESS, onClick = { onType(PayeeType.BUSINESS) }, label = { Text("Business") })
            }
            Text(
                if (type == PayeeType.PERSON) {
                    "A person can be paid for anything, so you're asked what each payment was for."
                } else {
                    "A business is paid for the same thing every time, so its category is remembered."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Group", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = group == null, onClick = { onGroup(null) }, label = { Text("None") })
                options.forEach { option ->
                    FilterChip(selected = group.equals(option, ignoreCase = true), onClick = { onGroup(option) }, label = { Text(option) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it },
                    placeholder = { Text("New group") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (custom.isNotBlank()) TextButton(onClick = { onGroup(custom) }) { Text("Add") }
            }
            Text(
                "The group says who they are; the category still says what a payment was for. Groceries bought through " +
                    "a brother count as Groceries, and also show under Family on the Payees screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DefaultsEditor(
    name: String,
    categoryId: Long?,
    kind: TxnKind?,
    categories: List<CategoryEntity>,
    onSave: (Long?, TxnKind?, Boolean) -> Unit,
) {
    var chosenCategory by remember(categoryId) { mutableStateOf(categoryId) }
    var chosenKind by remember(kind) { mutableStateOf(kind) }
    var apply by remember { mutableStateOf(true) }
    val changed = chosenCategory != categoryId || chosenKind != kind

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Payments with $name", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            DropdownField(
                label = "Always this category",
                selected = categories.firstOrNull { it.id == chosenCategory },
                options = listOf<CategoryEntity?>(null) + categories,
                optionLabel = { it?.let { c -> "${c.icon} ${c.name}" } ?: "No default" },
                onSelect = { chosenCategory = it?.id },
            )
            DropdownField(label = "They are", selected = chosenKind, options = PAYEE_KINDS, optionLabel = ::payeeKindLabel, onSelect = { chosenKind = it })
            if (changed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = apply, onCheckedChange = { apply = it })
                    Text("Also apply to their transactions waiting for review", style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = { onSave(chosenCategory, chosenKind, apply) }) { Text("Save") }
            }
        }
    }
}

@Composable
private fun MergeDialog(sourceName: String, candidates: List<PayeeSummary>, onMerge: (Long) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<PayeeSummary?>(null) }
    val chosen = target
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (chosen == null) "Merge $sourceName into…" else "Merge into ${chosen.payee.displayName}?") },
        text = {
            if (chosen == null) {
                Column {
                    OutlinedTextField(value = query, onValueChange = { query = it }, placeholder = { Text("Search") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(candidates.filter { query.isBlank() || it.payee.displayName.contains(query.trim(), ignoreCase = true) }, key = { it.payee.id }) { candidate ->
                            Text(
                                "${candidate.payee.displayName}  (${candidate.txnCount})",
                                modifier = Modifier.fillMaxWidth().clickable { target = candidate }.padding(vertical = 10.dp),
                            )
                            HorizontalDivider()
                        }
                    }
                }
            } else {
                Text(
                    "$sourceName's payments, UPI IDs and spellings move to ${chosen.payee.displayName}, and future payments to " +
                        "either land there. $sourceName is removed.",
                )
            }
        },
        confirmButton = { if (chosen != null) TextButton(onClick = { onMerge(chosen.payee.id) }) { Text("Merge") } },
        dismissButton = { TextButton(onClick = { if (chosen != null) target = null else onDismiss() }) { Text(if (chosen != null) "Back" else "Cancel") } },
    )
}
