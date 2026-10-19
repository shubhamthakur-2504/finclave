@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.capture

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.finclave.app.FinClaveApp
import com.finclave.app.capture.CaptureHealth
import com.finclave.app.capture.CaptureListenerService
import com.finclave.app.capture.CaptureProcessor
import com.finclave.app.capture.CaptureSelfTest
import com.finclave.app.capture.CaptureStatus
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountOwnership
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.ParseStatus
import com.finclave.app.data.db.RawEventEntity
import com.finclave.app.data.db.Source
import com.finclave.app.security.Prefs
import com.finclave.app.ui.theme.CreditGreen
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class CaptureViewModel(
    private val context: Context,
    private val prefs: Prefs,
    db: FinClaveDatabase,
    private val capture: CaptureProcessor,
) : ViewModel() {

    var status by mutableStateOf(CaptureHealth.status(context, prefs))
        private set
    /** Set while a self-test notification is out; cleared on the next refresh after it passes. */
    var testStartedAt by mutableStateOf(0L)
        private set
    var notifyOnCapture by mutableStateOf(prefs.notifyOnCapture)
        private set

    val accounts = db.accountDao().observeAll()
        .map { all -> all.filter { it.type == AccountType.BANK || it.type == AccountType.CREDIT_CARD } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val recent = db.rawEventDao().observeRecent(Source.NOTIFICATION, 40)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refresh() {
        status = CaptureHealth.status(context, prefs)
    }

    fun setNotify(on: Boolean) {
        prefs.notifyOnCapture = on
        notifyOnCapture = on
    }

    fun setMine(account: AccountEntity, mine: Boolean) = viewModelScope.launch { capture.answerAccount(account.id, mine) }

    /** Posts FinClave's own test notification; the listener marks the test passed when it sees it. */
    fun startTest(): Boolean {
        val started = CaptureSelfTest.start(context)
        if (started) {
            testStartedAt = System.currentTimeMillis()
            // The listener reacts within a second or two; look again shortly after.
            viewModelScope.launch {
                repeat(5) {
                    delay(1_000)
                    refresh()
                    if (status.testPassedAt >= testStartedAt) return@launch
                }
            }
        }
        return started
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as FinClaveApp
                val container = app.container
                CaptureViewModel(app, container.prefs, container.database, container.capture)
            }
        }
    }
}

@Composable
fun CaptureScreen(onBack: () -> Unit, viewModel: CaptureViewModel = viewModel(factory = CaptureViewModel.Factory)) {
    val context = LocalContext.current
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    // Every setting is changed in system screens; re-check whenever the user comes back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refresh() }
    val status = viewModel.status

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Automatic capture") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "summary") { Summary(status) }

            item(key = "steps") {
                Panel("Set up") {
                    Step(
                        done = status.accessGranted,
                        title = "Allow notification access",
                        detail = "FinClave reads only the notifications of your SMS app (bank messages) and UPI apps " +
                            "(PhonePe, Paytm, Google Pay, BHIM). No SMS permission, and nothing leaves this phone.",
                        action = "Open settings",
                        onAction = { openListenerSettings(context) },
                    )
                    if (!status.accessGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Note(
                            "Switch greyed out? Android blocks it for apps installed from a file. Open App info, tap ⋮ at the " +
                                "top right, choose \"Allow restricted settings\", then try again.",
                        )
                        TextButton(onClick = { openAppInfo(context) }) { Text("Open App info") }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Step(
                            done = status.notificationsAllowed,
                            title = "Allow FinClave's notifications",
                            detail = "For \"₹299 to MyJio · Looks right / Change\" after each capture, and warnings if capture stops.",
                            action = "Allow",
                            onAction = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        )
                    }
                    Step(
                        done = status.batteryUnrestricted,
                        title = "Don't let battery saving stop it",
                        detail = "In the list, find FinClave and choose \"Don't optimise\" (or \"Unrestricted\").",
                        action = "Open settings",
                        onAction = { open(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                    )
                    autostartIntents().takeIf { it.isNotEmpty() }?.let { intents ->
                        Step(
                            done = false,
                            title = "Allow autostart (${Build.MANUFACTURER})",
                            detail = "Your phone stops apps it doesn't know after a restart. Turn autostart on for FinClave.",
                            action = "Open settings",
                            onAction = { openFirst(context, intents) },
                        )
                    }
                    TestStep(viewModel, status)
                }
            }

            item(key = "seen") { LastSeen(status) }

            item(key = "notify") {
                Panel("Notifications") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Notify me after each capture", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Confirm or change a transaction from the notification, without opening the app.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = viewModel.notifyOnCapture, onCheckedChange = viewModel::setNotify)
                    }
                }
            }

            item(key = "accounts") {
                Panel("Whose accounts") {
                    Note(
                        "Only accounts marked Mine are recorded. Messages for an account marked Not mine (a parent's " +
                            "linked to your number, say) are ignored and never stored.",
                    )
                    if (accounts.isEmpty()) Note("No bank accounts yet. They appear here from statements and messages.")
                    accounts.forEach { account -> AccountRow(account, onMine = { viewModel.setMine(account, it) }) }
                }
            }

            item(key = "recentTitle") {
                Text("Recent messages", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Note("What capture saw lately. Share one that couldn't be read, so the reader can be fixed for it.")
            }
            if (recent.isEmpty()) {
                item(key = "recentEmpty") { Note("Nothing captured yet.") }
            }
            items(recent, key = { it.id }) { event -> RecentRow(event, onShare = { share(context, event.rawText) }) }
        }
    }
}

@Composable
private fun Summary(status: CaptureStatus) {
    val problem = CaptureHealth.problem(status)
    val working = status.accessGranted && problem == null
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                when {
                    working -> "✓ Capturing automatically"
                    status.accessGranted -> "⚠ Needs attention"
                    else -> "Not set up yet"
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (working) CreditGreen else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                problem ?: if (working) {
                    "New bank SMS and UPI payments are recorded within seconds. Statement imports later only fill in what's missing."
                } else {
                    "Once set up, every bank SMS and UPI payment notification becomes a transaction, matched against your statements " +
                        "so nothing is counted twice."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TestStep(viewModel: CaptureViewModel, status: CaptureStatus) {
    val started = viewModel.testStartedAt
    val passed = status.testPassedAt > 0 && status.accessGranted
    val waiting = started > 0 && status.testPassedAt < started
    var failedToStart by remember { mutableStateOf(false) }
    Step(
        done = passed && !waiting,
        title = "Check it's working",
        detail = when {
            !status.accessGranted -> "Turn on notification access first."
            failedToStart -> "Allow FinClave's notifications first: the check works by showing one."
            waiting -> "Checking… if this doesn't turn green in a few seconds, turn notification access off and on again."
            passed -> "Working: FinClave sees new notifications (checked ${ago(status.testPassedAt)}). " +
                "\"Any SMS notification\" below shows the SMS side once your next SMS (an OTP is fine) arrives."
            else -> "Shows a test notification for a moment and checks that FinClave sees it. No SMS needed."
        },
        action = "Check now",
        enabled = status.accessGranted,
        onAction = { failedToStart = !viewModel.startTest() },
    )
}

@Composable
private fun LastSeen(status: CaptureStatus) {
    Panel("Last seen") {
        Fact("Any SMS notification", status.smsAppSeenAt)
        Fact("Bank message recorded", status.bankCaptureAt)
        Fact("UPI app payment recorded", status.upiAppCaptureAt)
        Fact("Capture service started", status.listenerConnectedAt)
    }
}

@Composable
private fun Fact(label: String, at: Long) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(if (at > 0) ago(at) else "never", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AccountRow(account: AccountEntity, onMine: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(account.name, style = MaterialTheme.typography.bodyLarge)
        Text(
            listOfNotNull(account.bankName, account.last4?.let { "ending $it" }, "not answered yet".takeIf { account.ownership == AccountOwnership.UNKNOWN })
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = account.ownership == AccountOwnership.MINE, onClick = { onMine(true) }, label = { Text("Mine") })
            FilterChip(selected = account.ownership == AccountOwnership.NOT_MINE, onClick = { onMine(false) }, label = { Text("Not mine") })
        }
    }
}

@Composable
private fun RecentRow(event: RawEventEntity, onShare: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (event.parseStatus) {
                    ParseStatus.PARSED -> "Recorded"
                    ParseStatus.FAILED -> "Couldn't read"
                    ParseStatus.HELD -> "Waiting: is the account yours?"
                },
                style = MaterialTheme.typography.labelLarge,
                color = when (event.parseStatus) {
                    ParseStatus.PARSED -> CreditGreen
                    ParseStatus.FAILED -> MaterialTheme.colorScheme.error
                    ParseStatus.HELD -> MaterialTheme.colorScheme.primary
                },
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${event.origin.substringAfter(':')} · ${ago(event.receivedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (event.parseStatus == ParseStatus.FAILED) TextButton(onClick = onShare) { Text("Share") }
        }
        Text(
            event.rawText,
            style = MaterialTheme.typography.bodySmall,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Step(done: Boolean, title: String, detail: String, action: String, enabled: Boolean = true, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Text(if (done) "✓" else "○", color = if (done) CreditGreen else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!done) FilledTonalButton(onClick = onAction, enabled = enabled) { Text(action) }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 48 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} days ago"
    }
}

private fun openListenerSettings(context: Context) {
    val component = ComponentName(context, CaptureListenerService::class.java).flattenToString()
    val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
    } else {
        null
    }
    openFirst(context, listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)))
}

private fun openAppInfo(context: Context) =
    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))

/** Each phone maker hides "autostart" somewhere else; these are the usual places. */
private fun autostartIntents(): List<Intent> {
    fun screen(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))
    return when (Build.MANUFACTURER.lowercase()) {
        "xiaomi", "redmi", "poco" -> listOf(screen("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        "oppo", "realme", "oneplus" -> listOf(
            screen("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            screen("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            screen("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        )
        "vivo", "iqoo" -> listOf(
            screen("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            screen("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
        )
        "huawei", "honor" -> listOf(screen("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))
        "asus" -> listOf(screen("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"))
        else -> emptyList()
    }
}

private fun openFirst(context: Context, intents: List<Intent>) {
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (e: ActivityNotFoundException) {
            continue
        } catch (e: SecurityException) {
            continue
        }
    }
    openAppInfo(context)
}

private fun open(context: Context, intent: Intent) = openFirst(context, listOf(intent))

private fun share(context: Context, text: String) {
    open(context, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share message"))
}
