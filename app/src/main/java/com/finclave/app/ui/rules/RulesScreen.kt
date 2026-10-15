@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.RuleEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.RulesRepository
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.common.label
import com.finclave.app.ui.payees.payeeKindLabel
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Direction
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RulesViewModel(private val rules: RulesRepository, repository: Repository) : ViewModel() {
    val textRules = rules.observeRules().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val payeeRules = rules.observePayees()
        .map { all -> all.filter { it.payee.defaultCategoryId != null || it.payee.defaultKind != null }.sortedBy { it.payee.displayName.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var lastApplied by mutableStateOf<Int?>(null)
        private set

    fun save(rule: RuleEntity, apply: Boolean) = viewModelScope.launch { lastApplied = rules.saveRule(rule, apply).takeIf { apply } }
    fun delete(rule: RuleEntity) = viewModelScope.launch { rules.deleteRule(rule) }
    fun move(rule: RuleEntity, up: Boolean) = viewModelScope.launch { rules.moveRule(rule, up) }
    suspend fun countMatches(pattern: String, direction: Direction?): Int = rules.countMatches(pattern, direction)
    fun clearApplied() {
        lastApplied = null
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                RulesViewModel(container.rules, container.repository)
            }
        }
    }
}

/** Kinds a text rule can set. Null leaves the kind alone. */
private val RULE_KINDS: List<TxnKind?> = listOf(null, TxnKind.TRANSFER, TxnKind.INVESTMENT, TxnKind.LOAN_GIVEN, TxnKind.GIFT, TxnKind.REFUND)

private fun directionLabel(direction: Direction?) = when (direction) {
    null -> "Money in or out"
    Direction.DEBIT -> "Money out only"
    Direction.CREDIT -> "Money in only"
}

/**
 * Every source of automatic categorising in one place: what you said about payees, and text
 * rules for things without a payee.
 */
@Composable
fun RulesScreen(onBack: () -> Unit, onOpenPayee: (Long) -> Unit, viewModel: RulesViewModel = viewModel(factory = RulesViewModel.Factory)) {
    val textRules by viewModel.textRules.collectAsStateWithLifecycle()
    val payeeRules by viewModel.payeeRules.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<RuleEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    val byId = categories.associateBy { it.id }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Rules") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Text rule") })
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 96.dp)) {
            viewModel.lastApplied?.let { count ->
                item(key = "applied") {
                    Text(
                        "Rule saved and applied to $count waiting transactions.",
                        color = CreditGreen,
                        modifier = Modifier.padding(16.dp).clickable { viewModel.clearApplied() },
                    )
                }
            }
            item(key = "payee-title") { Section("Payee rules", "Set with \"Always for…\" anywhere in the app. Tap one to change it.") }
            if (payeeRules.isEmpty()) item(key = "payee-empty") { Empty("None yet.") }
            items(payeeRules, key = { "p${it.payee.id}" }) { summary ->
                val what = listOfNotNull(
                    summary.categoryName?.let { "${summary.categoryIcon} $it" },
                    summary.payee.defaultKind?.let { payeeKindLabel(it) },
                ).joinToString(" · ")
                RuleRow(title = summary.payee.displayName, detail = what, onClick = { onOpenPayee(summary.payee.id) })
            }

            item(key = "text-title") {
                Section("Text rules", "For things with no payee, like auto-debits and bank charges. Tried top to bottom; the first match decides.")
            }
            if (textRules.isEmpty()) item(key = "text-empty") { Empty("None yet. Example: description contains \"mutual fund\" → Investment.") }
            items(textRules, key = { "r${it.id}" }) { rule ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        RuleRow(
                            title = "Contains \"${rule.pattern}\"",
                            detail = listOfNotNull(
                                rule.setCategoryId?.let(byId::get)?.let { "${it.icon} ${it.name}" },
                                rule.setKind?.label,
                                directionLabel(rule.direction).takeIf { rule.direction != null },
                            ).joinToString(" · "),
                            onClick = { editing = rule },
                        )
                    }
                    IconButton(onClick = { viewModel.move(rule, up = true) }) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Try earlier") }
                    IconButton(onClick = { viewModel.move(rule, up = false) }) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Try later") }
                }
            }
        }
    }

    if (adding || editing != null) {
        RuleDialog(
            initial = editing,
            categories = categories,
            viewModel = viewModel,
            onDismiss = {
                adding = false
                editing = null
            },
        )
    }
}

@Composable
private fun Section(title: String, subtitle: String) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Empty(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun RuleRow(title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail.ifEmpty { "Does nothing yet" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RuleDialog(initial: RuleEntity?, categories: List<CategoryEntity>, viewModel: RulesViewModel, onDismiss: () -> Unit) {
    var pattern by remember { mutableStateOf(initial?.pattern.orEmpty()) }
    var direction by remember { mutableStateOf(initial?.direction) }
    var categoryId by remember { mutableStateOf(initial?.setCategoryId) }
    var kind by remember { mutableStateOf(initial?.setKind) }
    var apply by remember { mutableStateOf(true) }
    var matches by remember { mutableIntStateOf(0) }

    LaunchedEffect(pattern, direction) {
        delay(250)
        matches = if (pattern.isBlank()) 0 else viewModel.countMatches(pattern, direction)
    }

    val valid = pattern.isNotBlank() && (categoryId != null || kind != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New text rule" else "Edit rule") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text("Description contains") },
                    supportingText = { Text("Not case-sensitive. Checked against payee, UPI ID, bank description and note.") },
                    singleLine = true,
                )
                DropdownField(label = "Applies to", selected = direction, options = listOf(null, Direction.DEBIT, Direction.CREDIT), optionLabel = ::directionLabel, onSelect = { direction = it })
                DropdownField(
                    label = "Category",
                    selected = categories.firstOrNull { it.id == categoryId },
                    options = listOf<CategoryEntity?>(null) + categories,
                    optionLabel = { it?.let { c -> "${c.icon} ${c.name}" } ?: "Leave as is" },
                    onSelect = { categoryId = it?.id },
                )
                DropdownField(label = "Type", selected = kind, options = RULE_KINDS, optionLabel = { it?.label ?: "Leave as is" }, onSelect = { kind = it })
                if (matches > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = apply, onCheckedChange = { apply = it })
                        Text("Also apply to the $matches matching transactions waiting for review", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (initial != null) {
                    TextButton(onClick = {
                        viewModel.delete(initial)
                        onDismiss()
                    }) { Text("Delete rule", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val rule = (initial ?: RuleEntity(pattern = "", priority = 0, createdAt = 0))
                    .copy(pattern = pattern.trim(), direction = direction, setCategoryId = categoryId, setKind = kind)
                viewModel.save(rule, apply && matches > 0)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
