@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.settings

import android.app.StatusBarManager
import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.R
import com.finclave.app.quickadd.QuickAddTileService
import com.finclave.app.widget.CashChipsWidgetReceiver
import com.finclave.app.widget.CashKeypadWidgetReceiver
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountType
import com.finclave.app.security.AppLock
import com.finclave.app.security.Prefs
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.export.CsvExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.common.fullDate
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.label
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val repository: Repository,
    private val appLock: AppLock,
    private val prefs: Prefs,
    private val db: FinClaveDatabase,
) : ViewModel() {
    val accounts = repository.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var weeklyDigest by mutableStateOf(prefs.weeklyDigest)
        private set
    var budgetAlerts by mutableStateOf(prefs.budgetAlerts)
        private set

    fun changeWeeklyDigest(on: Boolean) {
        prefs.weeklyDigest = on
        weeklyDigest = on
    }

    fun changeBudgetAlerts(on: Boolean) {
        prefs.budgetAlerts = on
        budgetAlerts = on
    }

    /** Writes every transaction to [uri]; returns how many, or null if the file couldn't be written. */
    suspend fun export(resolver: ContentResolver, uri: Uri): Int? = withContext(Dispatchers.IO) {
        val rows = db.transactionDao().getAllRows()
        runCatching {
            resolver.openOutputStream(uri, "wt")!!.bufferedWriter(Charsets.UTF_8).use { writer ->
                // A byte-order mark so Excel reads ₹ and Indian names as UTF-8.
                writer.write("\uFEFF")
                CsvExport.write(rows, writer)
            }
            rows.size
        }.getOrNull()
    }

    var lockEnabled by mutableStateOf(appLock.isEnabled)
        private set
    val deviceSecure: Boolean get() = appLock.isDeviceSecure()

    fun setLock(enabled: Boolean) {
        appLock.setEnabled(enabled)
        lockEnabled = enabled
    }

    fun addAccount(name: String, type: AccountType, last4: String?) = viewModelScope.launch {
        repository.addAccount(name, type, last4 = last4)
    }

    fun rename(account: AccountEntity, name: String) = viewModelScope.launch { repository.renameAccount(account, name) }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                SettingsViewModel(container.repository, container.appLock, container.prefs, container.database)
            }
        }
    }
}

private data class AccountDialog(val account: AccountEntity?)

@Composable
fun SettingsScreen(onBack: () -> Unit, onCapture: () -> Unit, viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory)) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<AccountDialog?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionTitle("Privacy")
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("App lock", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (viewModel.deviceSecure) {
                            "Ask for your fingerprint, face or screen lock when opening FinClave."
                        } else {
                            "Set a screen lock on your phone to use this."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = viewModel.lockEnabled && viewModel.deviceSecure,
                    enabled = viewModel.deviceSecure,
                    onCheckedChange = viewModel::setLock,
                )
            }
            Text(
                "Your data is stored only on this phone, in an encrypted database. Nothing is sent anywhere.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SectionTitle("Automatic capture")
            Column(Modifier.fillMaxWidth().clickable(onClick = onCapture).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Record bank SMS and UPI payments automatically", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Set up, check it's working, and choose which accounts are yours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            QuickCaptureSection()

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            InsightsSection(viewModel)

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SectionTitle("Accounts")
            accounts.forEach { account ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { dialog = AccountDialog(account) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(account.name, style = MaterialTheme.typography.bodyLarge)
                    val parts = listOfNotNull(
                        account.type.label,
                        account.last4?.let { "ending $it" },
                        account.balancePaise?.let { balance ->
                            "balance ${inr(balance)}" + (account.balanceAsOf?.let { " on ${fullDate(Timestamps.dateOf(it))}" } ?: "")
                        },
                    )
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick = { dialog = AccountDialog(null) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Add account") }
        }
    }

    dialog?.let { current ->
        AccountEditor(
            account = current.account,
            onSave = { name, type, last4 ->
                if (current.account == null) viewModel.addAccount(name, type, last4) else viewModel.rename(current.account, name)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
    }
}

/** Shortcuts to put cash entry one tap away from anywhere on the phone. */
@Composable
private fun InsightsSection(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val count = viewModel.export(context.contentResolver, uri)
            val message = if (count == null) "Couldn't write the file." else "Exported $count transactions."
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    SectionTitle("Insights")
    SwitchRow(
        title = "Week in review",
        detail = "Sunday evening: what you spent and what changed from a usual week.",
        checked = viewModel.weeklyDigest,
        onChange = viewModel::changeWeeklyDigest,
    )
    SwitchRow(
        title = "Budget alerts",
        detail = "When a category reaches 80% of its budget, and when it's used up. Set budgets in Insights.",
        checked = viewModel.budgetAlerts,
        onChange = viewModel::changeBudgetAlerts,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { exporter.launch("FinClave-${java.time.LocalDate.now()}.csv") }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("Export all transactions", style = MaterialTheme.typography.bodyLarge)
        Text(
            "A CSV file for Excel or Google Sheets. It isn't encrypted, so keep it somewhere private.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun QuickCaptureSection() {
    val context = LocalContext.current
    val widgets = remember { AppWidgetManager.getInstance(context) }
    SectionTitle("Quick cash entry")
    Text(
        "Log cash without opening the app: from the notification shade, the home screen, or by long-pressing the FinClave icon.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        TextButton(onClick = { requestTile(context) }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text("Add the \"Add cash\" tile to Quick Settings")
        }
    } else {
        Text(
            "To add the tile: pull down Quick Settings, tap the pencil, and drag \"Add cash\" in.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
    if (widgets.isRequestPinAppWidgetSupported) {
        TextButton(
            onClick = { widgets.requestPinAppWidget(ComponentName(context, CashChipsWidgetReceiver::class.java), null, null) },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Add the cash widget (categories)") }
        TextButton(
            onClick = { widgets.requestPinAppWidget(ComponentName(context, CashKeypadWidgetReceiver::class.java), null, null) },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Add the keypad widget") }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun requestTile(context: Context) {
    val statusBar = context.getSystemService(StatusBarManager::class.java) ?: return
    statusBar.requestAddTileService(
        ComponentName(context, QuickAddTileService::class.java),
        context.getString(R.string.tile_label),
        Icon.createWithResource(context, R.drawable.ic_tile_cash),
        context.mainExecutor,
    ) { result ->
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
            Toast.makeText(context, "The tile is already in Quick Settings", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun AccountEditor(account: AccountEntity?, onSave: (String, AccountType, String?) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(account?.name.orEmpty()) }
    var type by remember { mutableStateOf(account?.type ?: AccountType.BANK) }
    var last4 by remember { mutableStateOf(account?.last4.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (account == null) "Add account" else "Rename account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                if (account == null) {
                    DropdownField(label = "Type", selected = type, options = AccountType.entries, optionLabel = { it.label }, onSelect = { type = it })
                    OutlinedTextField(
                        value = last4,
                        onValueChange = { last4 = it.filter(Char::isDigit).take(4) },
                        label = { Text("Last 4 digits (optional)") },
                        supportingText = { Text("Lets statements and receipts find this account") },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name, type, last4.ifEmpty { null }) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
