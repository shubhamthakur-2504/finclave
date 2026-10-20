package com.finclave.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.MutableStateFlow
import com.finclave.app.ui.capture.CaptureScreen
import com.finclave.app.ui.categories.CategoriesScreen
import com.finclave.app.ui.ledger.LendingScreen
import com.finclave.app.ui.ledger.PersonLedgerScreen
import com.finclave.app.ui.ledger.PersonLedgerViewModel
import com.finclave.app.ui.editor.EditorScreen
import com.finclave.app.ui.editor.EditorViewModel
import com.finclave.app.ui.home.HomeScreen
import com.finclave.app.ui.importer.ImportScreen
import com.finclave.app.ui.insights.InsightsScreen
import com.finclave.app.ui.insights.WeekScreen
import com.finclave.app.ui.inbox.InboxScreen
import com.finclave.app.ui.payees.PayeeDetailScreen
import com.finclave.app.ui.payees.PayeeDetailViewModel
import com.finclave.app.ui.payees.PayeesScreen
import com.finclave.app.ui.rules.RulesScreen
import com.finclave.app.ui.settings.SettingsScreen
import com.finclave.app.ui.theme.FinClaveTheme

/** A FragmentActivity because the system biometric prompt is hosted in a fragment. */
class MainActivity : FragmentActivity() {

    /** Where a notification asked to go ("editor?id=…", "capture"); consumed once navigated. */
    private val pendingRoute = MutableStateFlow<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        routeOf(intent)?.let { pendingRoute.value = it }
    }

    private fun routeOf(intent: Intent?): String? {
        intent ?: return null
        val transaction = intent.getLongExtra(EXTRA_OPEN_TRANSACTION, -1)
        return when {
            transaction >= 0 -> "editor?${EditorViewModel.ARG_ID}=$transaction"
            intent.getBooleanExtra(EXTRA_OPEN_CAPTURE, false) -> "capture"
            intent.hasExtra(EXTRA_OPEN_WEEK) -> "week?start=${intent.getLongExtra(EXTRA_OPEN_WEEK, 0)}"
            intent.getBooleanExtra(EXTRA_OPEN_INSIGHTS, false) -> "insights"
            else -> null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val appLock = container.appLock

        if (savedInstanceState == null) pendingRoute.value = routeOf(intent)

        // Keep balances out of the recent-apps thumbnail and screenshots, except in debug builds.
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (appLock.isEnabled && !debuggable) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            FinClaveTheme {
                val locked by appLock.locked.collectAsStateWithLifecycle()
                Box(Modifier.fillMaxSize()) {
                    // The app stays composed under the lock screen so navigation survives a re-lock.
                    FinClaveNavHost(pendingRoute)
                    if (locked) LockScreen(onUnlock = { appLock.prompt(this@MainActivity) })
                }
            }
        }
    }

    companion object {
        private const val EXTRA_OPEN_TRANSACTION = "open_transaction"
        private const val EXTRA_OPEN_CAPTURE = "open_capture"
        private const val EXTRA_OPEN_WEEK = "open_week"
        private const val EXTRA_OPEN_INSIGHTS = "open_insights"

        /** Opens the week in review for the week starting [monday], from the digest. */
        fun openWeekIntent(context: Context, monday: java.time.LocalDate): PendingIntent = PendingIntent.getActivity(
            context,
            -2,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_WEEK, monday.toEpochDay())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Opens Insights, from a budget notification. */
        fun openInsightsIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            -3,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_INSIGHTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Opens the editor on one transaction, from a capture notification. */
        fun openTransactionIntent(context: Context, transactionId: Long): PendingIntent = PendingIntent.getActivity(
            context,
            transactionId.toInt(),
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_TRANSACTION, transactionId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Opens the automatic capture screen, from a health warning. */
        fun openCaptureSetupIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            -1,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_CAPTURE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

@Composable
private fun FinClaveNavHost(pendingRoute: MutableStateFlow<String?>) {
    val nav = rememberNavController()
    val route by pendingRoute.collectAsStateWithLifecycle()
    LaunchedEffect(route) {
        route?.let {
            nav.navigate(it)
            pendingRoute.value = null
        }
    }
    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onAdd = { nav.navigate("editor") },
                onOpen = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") },
                onImport = { nav.navigate("import") },
                onCategories = { nav.navigate("categories") },
                onSettings = { nav.navigate("settings") },
                onInbox = { nav.navigate("inbox") },
                onPayees = { nav.navigate("payees") },
                onRules = { nav.navigate("rules") },
                onCaptureSetup = { nav.navigate("capture") },
                onLending = { nav.navigate("lending") },
                onInsights = { nav.navigate("insights") },
            )
        }
        composable("insights") {
            InsightsScreen(
                onBack = { nav.popBackStack() },
                onWeek = { nav.navigate("week") },
                onPayee = { id -> nav.navigate("payee/$id") },
            )
        }
        composable(
            route = "week?start={start}",
            arguments = listOf(navArgument("start") { type = NavType.LongType; defaultValue = -1L }),
        ) {
            WeekScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") })
        }
        composable(
            route = "editor?${EditorViewModel.ARG_ID}={${EditorViewModel.ARG_ID}}",
            arguments = listOf(navArgument(EditorViewModel.ARG_ID) { type = NavType.LongType; defaultValue = -1L }),
        ) {
            EditorScreen(onDone = { nav.popBackStack() })
        }
        composable("import") {
            ImportScreen(onDone = { nav.popBackStack() }, onOpen = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") })
        }
        composable("categories") { CategoriesScreen(onBack = { nav.popBackStack() }) }
        composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }, onCapture = { nav.navigate("capture") }) }
        composable("capture") { CaptureScreen(onBack = { nav.popBackStack() }) }
        composable("inbox") {
            InboxScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") })
        }
        composable("payees") {
            PayeesScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate("payee/$id") })
        }
        composable(
            route = "payee/{${PayeeDetailViewModel.ARG_ID}}",
            arguments = listOf(navArgument(PayeeDetailViewModel.ARG_ID) { type = NavType.LongType }),
        ) {
            PayeeDetailScreen(
                onBack = { nav.popBackStack() },
                onOpenTransaction = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") },
                // The merged-away payee no longer exists: replace its screen with the one it went into.
                onMerged = { target -> nav.navigate("payee/$target") { popUpTo("payees") } },
                onOpenLending = { id -> nav.navigate("lending/$id") },
            )
        }
        composable("lending") {
            LendingScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate("lending/$id") })
        }
        composable(
            route = "lending/{${PersonLedgerViewModel.ARG_ID}}",
            arguments = listOf(navArgument(PersonLedgerViewModel.ARG_ID) { type = NavType.LongType }),
        ) {
            PersonLedgerScreen(
                onBack = { nav.popBackStack() },
                onOpenTransaction = { id -> nav.navigate("editor?${EditorViewModel.ARG_ID}=$id") },
                onOpenPayee = { id -> nav.navigate("payee/$id") },
            )
        }
        composable("rules") {
            RulesScreen(onBack = { nav.popBackStack() }, onOpenPayee = { id -> nav.navigate("payee/$id") })
        }
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    // Ask straight away; the button is there if the prompt is dismissed.
    LaunchedEffect(Unit) { onUnlock() }
    // An opaque Surface also swallows touches meant for the app underneath.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("FinClave is locked", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUnlock) { Text("Unlock") }
        }
    }
}
