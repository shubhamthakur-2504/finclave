@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.ledger

import android.content.Intent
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.LedgerEntryKind
import com.finclave.app.data.db.PersonBalance
import com.finclave.app.data.ledger.LedgerLine
import com.finclave.app.data.ledger.LedgerRepository
import com.finclave.app.data.ledger.LendingTotals
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Money
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs

/** "Sumit owes you ₹2,000" / "You owe Rahul ₹500". */
fun owesText(balance: PersonBalance): String =
    if (balance.balancePaise > 0) "${balance.displayName} owes you ${inr(balance.balancePaise)}" else "You owe ${balance.displayName} ${inr(-balance.balancePaise)}"

// ------------------------------------------------------------------- list

class LendingViewModel(private val ledger: LedgerRepository) : ViewModel() {
    val balances = ledger.observeBalances().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val totals = ledger.observeTotals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LendingTotals(0, 0))

    fun addOpening(name: String, amountPaise: Long, note: String?, onDone: (Long?) -> Unit) =
        viewModelScope.launch { onDone(ledger.addOpening(name, amountPaise, note)) }

    companion object {
        val Factory = viewModelFactory {
            initializer { LendingViewModel((this[APPLICATION_KEY] as FinClaveApp).container.ledger) }
        }
    }
}

@Composable
fun LendingScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, viewModel: LendingViewModel = viewModel(factory = LendingViewModel.Factory)) {
    val balances by viewModel.balances.collectAsStateWithLifecycle()
    val totals by viewModel.totals.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Lending") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = { TextButton(onClick = { adding = true }) { Text("Add") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "totals") { TotalsCard(totals) }
            val list = balances
            if (list != null && list.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Nobody owes anything. Mark a payment as Lent or Borrowed, split a payment with others, or tap Add " +
                            "for money owed from before. Balances show up here, and loans never count as spending or income.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(list.orEmpty(), key = { it.payeeId }) { balance -> PersonRow(balance) { onOpen(balance.payeeId) } }
        }
    }

    if (adding) {
        AmountDialog(
            title = "Money owed from before",
            askName = true,
            onSave = { name, amount, theyOwe, note ->
                viewModel.addOpening(name, if (theyOwe) amount else -amount, note) { id -> id?.let(onOpen) }
                adding = false
            },
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun TotalsCard(totals: LendingTotals) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Owed to you", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(inr(totals.owedToMePaise), style = MaterialTheme.typography.headlineSmall, color = CreditGreen, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.weight(1f)) {
                Text("You owe", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(inr(totals.iOwePaise), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PersonRow(balance: PersonBalance, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(balance.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(balance.group, balance.lastAt?.takeIf { it > 0 }?.let { "last ${dayHeader(Timestamps.dateOf(it))}" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                inr(abs(balance.balancePaise)),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (balance.balancePaise > 0) CreditGreen else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                if (balance.balancePaise > 0) "owes you" else "you owe",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ------------------------------------------------------------------- one person

class PersonLedgerViewModel(private val ledger: LedgerRepository, savedState: SavedStateHandle) : ViewModel() {
    val payeeId: Long = checkNotNull(savedState.get<Long>(ARG_ID))
    val balance = ledger.observeBalance(payeeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val history = ledger.observeHistory(payeeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun forgive() = viewModelScope.launch { ledger.forgive(payeeId) }
    fun settleInCash(amountPaise: Long) = viewModelScope.launch { ledger.settleInCash(payeeId, amountPaise) }
    fun adjust(amountPaise: Long, note: String?) = viewModelScope.launch { ledger.addEntry(payeeId, amountPaise, LedgerEntryKind.ADJUSTMENT, note) }
    fun deleteEntry(id: Long) = viewModelScope.launch { ledger.deleteEntry(id) }

    companion object {
        const val ARG_ID = "payeeId"

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                PersonLedgerViewModel(container.ledger, createSavedStateHandle())
            }
        }
    }
}

private enum class PersonDialog { CASH, FORGIVE, ADJUST }

@Composable
fun PersonLedgerScreen(
    onBack: () -> Unit,
    onOpenTransaction: (Long) -> Unit,
    onOpenPayee: (Long) -> Unit,
    viewModel: PersonLedgerViewModel = viewModel(factory = PersonLedgerViewModel.Factory),
) {
    val balance by viewModel.balance.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<PersonDialog?>(null) }
    val context = LocalContext.current
    val current = balance

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current?.displayName ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = { TextButton(onClick = { onOpenPayee(viewModel.payeeId) }) { Text("Payee") } },
            )
        },
    ) { padding ->
        if (current == null) return@Scaffold
        val owed = current.balancePaise
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "balance") {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            when {
                                owed > 0 -> "Owes you ${inr(owed)}"
                                owed < 0 -> "You owe ${inr(-owed)}"
                                else -> "All settled"
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (owed > 0) CreditGreen else MaterialTheme.colorScheme.onSurface,
                        )
                        if (owed != 0L) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (owed > 0) {
                                    FilledTonalButton(onClick = {
                                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, LedgerRepository.reminderText(current))
                                        context.startActivity(Intent.createChooser(send, "Send reminder"))
                                    }) { Text("Remind") }
                                }
                                OutlinedButton(onClick = { dialog = PersonDialog.CASH }) { Text("Settled in cash") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { dialog = PersonDialog.FORGIVE }) { Text(if (owed > 0) "Forgive the rest" else "They let it go") }
                                TextButton(onClick = { dialog = PersonDialog.ADJUST }) { Text("Adjust") }
                            }
                        }
                    }
                }
            }
            item(key = "historyTitle") { Text("History", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            items(history, key = { "${it.transactionId}-${it.entryId}-${it.at}-${it.title}" }) { line ->
                HistoryRow(line, onOpenTransaction = onOpenTransaction, onDelete = viewModel::deleteEntry)
            }
        }
    }

    when (dialog) {
        PersonDialog.CASH -> current?.let { b ->
            AmountDialog(
                title = if (b.balancePaise > 0) "${b.displayName} paid you in cash" else "You paid ${b.displayName} in cash",
                initialPaise = abs(b.balancePaise),
                askDirection = false,
                note = "Recorded on your cash account, so cash in hand stays right.",
                onSave = { _, amount, _, _ ->
                    viewModel.settleInCash(amount)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }
        PersonDialog.FORGIVE -> current?.let { b ->
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(if (b.balancePaise > 0) "Forgive ${inr(b.balancePaise)}?" else "${b.displayName} let it go?") },
                text = {
                    Text(
                        if (b.balancePaise > 0) {
                            "${b.displayName} won't owe you anything. It becomes a gift; your spending totals don't change."
                        } else {
                            "You won't owe ${b.displayName} anything. Your totals don't change."
                        },
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.forgive()
                        dialog = null
                    }) { Text("Yes") }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
            )
        }
        PersonDialog.ADJUST -> AmountDialog(
            title = "Adjust what's owed",
            onSave = { _, amount, theyOwe, note ->
                viewModel.adjust(if (theyOwe) amount else -amount, note)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
}

@Composable
private fun HistoryRow(line: LedgerLine, onOpenTransaction: (Long) -> Unit, onDelete: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled = line.transactionId != null) { line.transactionId?.let(onOpenTransaction) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(line.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOfNotNull(dayHeader(Timestamps.dateOf(line.at)), line.detail).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                (if (line.amountPaise > 0) "+" else "−") + inr(abs(line.amountPaise)),
                color = if (line.amountPaise > 0) CreditGreen else MaterialTheme.colorScheme.onSurface,
            )
            line.entryId?.let { id -> TextButton(onClick = { onDelete(id) }) { Text("✕") } }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

/**
 * Amount, optional name and note, and which way it goes. [onSave] gets the name, the amount in
 * paise and true when it's money they owe the user.
 */
@Composable
private fun AmountDialog(
    title: String,
    onSave: (name: String, amountPaise: Long, theyOwe: Boolean, note: String?) -> Unit,
    onDismiss: () -> Unit,
    askName: Boolean = false,
    askDirection: Boolean = true,
    initialPaise: Long? = null,
    note: String? = null,
) {
    var name by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf(initialPaise?.let(Money::toEditable).orEmpty()) }
    var theyOwe by remember { mutableStateOf(true) }
    var memo by remember { mutableStateOf("") }
    val paise = Money.toPaise(amount.trim())?.takeIf { it > 0 }
    val valid = paise != null && (!askName || name.isNotBlank())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (askName) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    )
                }
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    label = { Text("Amount (₹)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                if (askDirection) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = theyOwe, onClick = { theyOwe = true }, label = { Text("They owe me") })
                        FilterChip(selected = !theyOwe, onClick = { theyOwe = false }, label = { Text("I owe them") })
                    }
                    OutlinedTextField(value = memo, onValueChange = { memo = it }, label = { Text("Note (optional)") }, singleLine = true)
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, paise!!, theyOwe, memo.ifBlank { null }) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
