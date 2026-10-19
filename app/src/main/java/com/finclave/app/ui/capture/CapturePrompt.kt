package com.finclave.app.ui.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.finclave.app.capture.CaptureHealth
import com.finclave.app.container

/**
 * Makes sure automatic capture is set up without the user having to find it in Settings:
 * asks once on first launch, then keeps a banner on the home screen until it works. "Not now"
 * hides the banner for a week. Once set up, the banner only comes back if capture breaks.
 */
@Composable
fun CapturePrompt(onSetUp: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.container.prefs }
    var status by remember { mutableStateOf(CaptureHealth.status(context, prefs)) }
    var askedBefore by remember { mutableStateOf(prefs.captureIntroShown) }
    var snoozedAt by remember { mutableStateOf(prefs.captureBannerSnoozedAt) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = CaptureHealth.status(context, prefs) }

    if (!status.accessGranted && !askedBefore) {
        val close = {
            prefs.captureIntroShown = true
            askedBefore = true
        }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Record payments automatically?") },
            text = {
                Text(
                    "FinClave can turn your bank SMS and UPI payment notifications into transactions as they arrive, so " +
                        "you don't have to share or type them. It needs notification access, which you turn on once in " +
                        "your phone's settings. It reads only your SMS app and UPI apps, and nothing leaves this phone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    onSetUp()
                }) { Text("Set up") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Later") } },
        )
    }

    val problem = CaptureHealth.problem(status)
    val snoozed = System.currentTimeMillis() - snoozedAt < SNOOZE_MILLIS
    val (title, text) = when {
        problem != null -> "Automatic capture needs attention" to problem
        !status.accessGranted && !snoozed ->
            "Turn on automatic capture" to "Bank SMS and UPI payments are recorded as they happen. Takes a minute to set up."
        else -> return
    }
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onSetUp) { Text(if (problem != null) "Fix" else "Set up") }
                if (problem == null) {
                    TextButton(onClick = {
                        prefs.captureBannerSnoozedAt = System.currentTimeMillis()
                        snoozedAt = prefs.captureBannerSnoozedAt
                    }) { Text("Not now") }
                }
            }
        }
    }
}

private const val SNOOZE_MILLIS = 7L * 24 * 60 * 60 * 1000
