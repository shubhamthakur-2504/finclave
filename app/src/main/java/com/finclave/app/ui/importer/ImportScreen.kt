@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.importer

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.data.IngestSummary
import com.finclave.app.importer.AccountTarget
import com.finclave.app.importer.Reconciliation
import com.finclave.app.data.Timestamps
import androidx.compose.foundation.clickable
import kotlinx.coroutines.Job
import com.finclave.app.importer.StatementImporter
import com.finclave.app.importer.StatementPreview
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.fullDate
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Direction
import com.finclave.parsers.Names
import com.finclave.parsers.statement.StatementException
import kotlinx.coroutines.launch

sealed interface ImportState {
    data object Idle : ImportState
    data object Reading : ImportState
    data class Preview(
        val preview: StatementPreview,
        val target: TargetChoice,
        /** The statement against what's saved for the chosen account; null for a new account or while working it out. */
        val reconciliation: Reconciliation? = null,
        val reconciling: Boolean = false,
    ) : ImportState
    data object Importing : ImportState
    data class Done(val summary: IngestSummary) : ImportState
    data class Failed(val message: String) : ImportState
}

/** Which account the rows go into: an existing one, or a new one with an editable name. */
data class TargetChoice(val existingId: Long?, val newName: String)

class ImportViewModel(private val importer: StatementImporter) : ViewModel() {

    var state by mutableStateOf<ImportState>(ImportState.Idle)
        private set

    private var reconcileJob: Job? = null

    /** Compares the statement with the chosen account, so the user sees what's missing before importing. */
    private fun reconcile() {
        val current = state as? ImportState.Preview ?: return
        reconcileJob?.cancel()
        val accountId = current.target.existingId
        if (accountId == null) {
            state = current.copy(reconciliation = null, reconciling = false)
            return
        }
        state = current.copy(reconciliation = null, reconciling = true)
        reconcileJob = viewModelScope.launch {
            val result = runCatching { importer.reconcile(current.preview, accountId) }.getOrNull()
            val latest = state as? ImportState.Preview ?: return@launch
            if (latest.target.existingId == accountId) state = latest.copy(reconciliation = result, reconciling = false)
        }
    }

    fun read(uri: Uri) {
        state = ImportState.Reading
        viewModelScope.launch {
            state = try {
                val preview = importer.preview(uri)
                ImportState.Preview(preview, TargetChoice(preview.matchedAccountId, preview.suggestedAccountName))
                    .also { viewModelScope.launch { reconcile() } }
            } catch (e: StatementException) {
                ImportState.Failed(e.message ?: "This file couldn't be read.")
            } catch (e: Exception) {
                ImportState.Failed("This file couldn't be read (${e.javaClass.simpleName}).")
            }
        }
    }

    fun choose(target: TargetChoice) {
        val current = state as? ImportState.Preview ?: return
        val accountChanged = current.target.existingId != target.existingId
        state = current.copy(target = target)
        if (accountChanged) reconcile()
    }

    fun import() {
        val current = state as? ImportState.Preview ?: return
        val target = current.target.existingId?.let { AccountTarget.Existing(it) }
            ?: AccountTarget.New(current.target.newName.trim().ifEmpty { current.preview.suggestedAccountName })
        state = ImportState.Importing
        viewModelScope.launch {
            state = try {
                ImportState.Done(importer.import(current.preview, target))
            } catch (e: Exception) {
                ImportState.Failed("Import failed (${e.javaClass.simpleName}). Nothing was half-saved: it either all went in or none of it did.")
            }
        }
    }

    fun reset() {
        state = ImportState.Idle
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { ImportViewModel((this[APPLICATION_KEY] as FinClaveApp).container.statementImporter) }
        }
    }
}

@Composable
fun ImportScreen(onDone: () -> Unit, onOpen: (Long) -> Unit = {}, viewModel: ImportViewModel = viewModel(factory = ImportViewModel.Factory)) {
    // Bank sites label files inconsistently, so accept anything and let the reader sniff the format.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::read) }
    val pick = { picker.launch(arrayOf("*/*")) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import statement") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val state = viewModel.state) {
                ImportState.Idle -> Intro(onPick = pick)
                ImportState.Reading, ImportState.Importing -> Busy(if (state == ImportState.Reading) "Reading the statement…" else "Saving transactions…")
                is ImportState.Preview -> PreviewContent(state, onChoose = viewModel::choose, onImport = viewModel::import, onPickAnother = pick, onOpen = onOpen)
                is ImportState.Done -> DoneContent(state.summary, onDone = onDone, onAnother = { viewModel.reset(); pick() })
                is ImportState.Failed -> FailedContent(state.message, onTryAgain = { viewModel.reset(); pick() })
            }
        }
    }
}

@Composable
private fun Intro(onPick: () -> Unit) {
    Text("Bring in your history", style = MaterialTheme.typography.titleLarge)
    Text(
        "In your bank's net banking, open Account statement, pick a date range (6 months is a good start) and " +
            "download it as Excel (.xls or .xlsx) or CSV. Then choose the file here.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "Importing the same or an overlapping statement again is safe: transactions already in FinClave are recognised, not duplicated.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onPick, modifier = Modifier.fillMaxWidth()) { Text("Choose statement file") }
    Text(
        "PDF statements aren't supported yet. The file never leaves your phone.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 32.dp)) {
        CircularProgressIndicator()
        Spacer(Modifier.width(16.dp))
        Text(text)
    }
}

@Composable
private fun PreviewContent(
    state: ImportState.Preview,
    onChoose: (TargetChoice) -> Unit,
    onImport: () -> Unit,
    onPickAnother: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val preview = state.preview
    val result = preview.result
    val txns = result.transactions
    val debits = txns.filter { it.direction == Direction.DEBIT }.sumOf { it.amountPaise }
    val credits = txns.filter { it.direction == Direction.CREDIT }.sumOf { it.amountPaise }

    Text(preview.fileName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${txns.size} transactions", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            val first = txns.first().date
            val last = txns.last().date
            if (first != null && last != null) Text("${fullDate(first)} to ${fullDate(last)}", style = MaterialTheme.typography.bodyMedium)
            Text("Money out ${inr(debits)}", style = MaterialTheme.typography.bodyMedium)
            Text("Money in ${inr(credits)}", style = MaterialTheme.typography.bodyMedium, color = CreditGreen)
            listOfNotNull(result.upiApp?.let { "$it history" }, result.bankName, result.accountLast4?.let { "account ending $it" })
                .takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(", ").replaceFirstChar(Char::uppercase), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
        }
    }
    result.upiApp?.let { app ->
        Text(
            "$app names who each payment went to. Payments already here from your bank statement get those names " +
                "(matched by UTR); payments not imported yet are added, and your bank statement will fill in the rest later. " +
                "Save it into the bank account the payments came from.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    CheckLine(result.balanceChecks, result.balanceMismatches, result.hasBalanceColumn, result.unreadableRows)

    Text("Save into", style = MaterialTheme.typography.titleMedium)
    preview.accounts.forEach { account ->
        ChoiceRow(
            selected = state.target.existingId == account.id,
            onClick = { onChoose(state.target.copy(existingId = account.id)) },
        ) {
            Text(account.name)
            account.last4?.let { Text("ending $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    ChoiceRow(selected = state.target.existingId == null, onClick = { onChoose(state.target.copy(existingId = null)) }) {
        Text("A new account")
    }
    if (state.target.existingId == null) {
        OutlinedTextField(
            value = state.target.newName,
            onValueChange = { onChoose(state.target.copy(newName = it)) },
            label = { Text("Account name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    when {
        state.reconciling -> Busy("Comparing with what's in FinClave…")
        state.reconciliation != null -> ReconciliationCard(state.reconciliation, onOpen)
    }

    Text("Latest rows", style = MaterialTheme.typography.titleMedium)
    txns.takeLast(5).asReversed().forEach { txn ->
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(
                    txn.payeeName?.let(Names::display) ?: txn.vpa ?: txn.narration.orEmpty(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                txn.date?.let { Text(dayHeader(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(
                (if (txn.direction == Direction.CREDIT) "+" else "") + inr(txn.amountPaise),
                color = if (txn.direction == Direction.CREDIT) CreditGreen else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    val missing = state.reconciliation?.missing?.size
    Button(onClick = onImport, enabled = !state.reconciling, modifier = Modifier.fillMaxWidth()) {
        Text(
            when {
                missing == null -> "Import ${txns.size} transactions"
                missing > 0 -> "Add the $missing missing transaction${if (missing == 1) "" else "s"}"
                else -> "Import (nothing new to add)"
            },
        )
    }
    OutlinedButton(onClick = onPickAnother, modifier = Modifier.fillMaxWidth()) { Text("Choose a different file") }
}

/**
 * The monthly check that makes automatic capture add up: what the bank recorded that FinClave
 * never saw, and what FinClave has that the bank doesn't.
 */
@Composable
private fun ReconciliationCard(rec: Reconciliation, onOpen: (Long) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Compared with FinClave", style = MaterialTheme.typography.titleMedium)
            if (rec.missing.isEmpty() && rec.extra.isEmpty()) {
                Text("Everything in this statement is already in FinClave.", color = CreditGreen, style = MaterialTheme.typography.bodyMedium)
            }
            val known = rec.alreadySaved + rec.matched.size
            if (known > 0) Text("$known of ${rec.statementCount} already in FinClave", style = MaterialTheme.typography.bodyMedium)
            if (rec.matched.isNotEmpty()) {
                Text(
                    "${rec.matched.size} of those were captured automatically or shared; the statement fills in their details.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (rec.missing.isNotEmpty()) {
                Text(
                    "${rec.missing.size} never captured" + listOfNotNull(
                        rec.missingOutPaise.takeIf { it > 0 }?.let { "${inr(it)} out" },
                        rec.missingInPaise.takeIf { it > 0 }?.let { "${inr(it)} in" },
                    ).joinToString(", ", prefix = ": "),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = AccentAmber,
                )
                rec.missing.takeLast(MAX_LISTED).asReversed().forEach { row ->
                    RowLine(
                        title = row.parsed.payeeName?.let(Names::display) ?: row.parsed.vpa ?: row.parsed.narration.orEmpty(),
                        date = row.date,
                        paise = row.parsed.amountPaise,
                        credit = row.parsed.direction == Direction.CREDIT,
                    )
                }
                if (rec.missing.size > MAX_LISTED) {
                    Text("and ${rec.missing.size - MAX_LISTED} more", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (rec.extra.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "${rec.extra.size} in FinClave for these dates aren't in the statement",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Possibly a duplicate, or saved to the wrong account. Tap one to check it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rec.extra.take(MAX_LISTED).forEach { txn ->
                    RowLine(
                        title = txn.rawPayeeName ?: txn.vpa ?: txn.notes ?: txn.narration ?: "Transaction",
                        date = Timestamps.dateOf(txn.occurredAt),
                        paise = txn.amountPaise,
                        credit = txn.direction == Direction.CREDIT,
                        onClick = { onOpen(txn.id) },
                    )
                }
            }
        }
    }
}

private const val MAX_LISTED = 8

@Composable
private fun RowLine(title: String, date: java.time.LocalDate, paise: Long, credit: Boolean, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 2.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title.ifBlank { "Transaction" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(dayHeader(date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            (if (credit) "+" else "") + inr(paise),
            color = if (credit) CreditGreen else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** The running-balance check is what tells you the importer read the file correctly. */
@Composable
private fun CheckLine(checks: Int, mismatches: Int, hasBalance: Boolean, unreadable: Int) {
    val lines = buildList {
        when {
            !hasBalance -> add(false to "This file has no balance column, so the rows couldn't be cross-checked.")
            mismatches == 0 && checks > 0 -> add(true to "Every row adds up against the running balance.")
            mismatches > 0 -> add(false to "$mismatches of $checks rows don't add up against the running balance. Check a few amounts after importing.")
        }
        if (unreadable > 0) add(false to "$unreadable rows couldn't be read and will be skipped.")
    }
    lines.forEach { (good, text) ->
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (good) CreditGreen else AccentAmber)
    }
}

@Composable
private fun ChoiceRow(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column { content() }
    }
}

@Composable
private fun DoneContent(summary: IngestSummary, onDone: () -> Unit, onAnother: () -> Unit) {
    Text("Imported", style = MaterialTheme.typography.titleLarge)
    Text("${summary.added} new transactions added.", style = MaterialTheme.typography.bodyLarge)
    if (summary.namesAdded > 0) Text("${summary.namesAdded} payments now show who they went to.")
    if (summary.updated > 0) Text("${summary.updated} already-saved transactions were filled in with details from the statement.")
    if (summary.unchanged > 0) {
        Text("${summary.unchanged} were already in FinClave and were left alone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "Tip: tap the circle next to a transaction to give it a category. Choose \"Always use\" and every other " +
            "payment to that payee is filled in too.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("See transactions") }
    OutlinedButton(onClick = onAnother, modifier = Modifier.fillMaxWidth()) { Text("Import another statement") }
}

@Composable
private fun FailedContent(message: String, onTryAgain: () -> Unit) {
    Text("Couldn't import this file", style = MaterialTheme.typography.titleLarge)
    Text(message, style = MaterialTheme.typography.bodyMedium)
    Button(onClick = onTryAgain, modifier = Modifier.fillMaxWidth()) { Text("Choose another file") }
}
