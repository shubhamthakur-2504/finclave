package com.finclave.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.finclave.app.data.CashInHand
import com.finclave.app.data.Timestamps
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.parsers.Money

/** Cash in hand on the home screen, with the two things you do with cash: log it, or count it. */
@Composable
fun CashCard(cash: CashInHand?, onQuickAdd: () -> Unit, onCount: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("💵 Cash in hand", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (cash == null) {
                    Text("Count your wallet to start tracking", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(
                        inr(cash.balancePaise),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (cash.balancePaise < 0) AccentAmber else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Counted ${dayHeader(Timestamps.dateOf(cash.countedAt)).lowercase().replaceFirstChar { it.titlecase() }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(onClick = onCount) { Text("Count") }
            Spacer(Modifier.width(4.dp))
            FilledTonalButton(onClick = onQuickAdd) { Text("+ Cash") }
        }
    }
}

/**
 * "How much cash do you have right now?" A shortfall against the expected amount can be logged
 * as one unaccounted spend, which keeps totals honest without logging every small payment.
 */
@Composable
fun CountCashDialog(cash: CashInHand?, onSave: (countedPaise: Long, logShortfall: Boolean) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var logShortfall by rememberSaveable { mutableStateOf(true) }
    val counted = Money.toPaise(text.trim().ifEmpty { "x" })?.takeIf { it >= 0 }
    val shortfall = if (cash != null && counted != null) cash.balancePaise - counted else null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Count your cash") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (cash == null) {
                        "Enter the cash you have on you now. From here on, cash you log is taken off it and ATM withdrawals are added."
                    } else {
                        "FinClave expects ${inr(cash.balancePaise)}. Enter what you actually have."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { value -> text = value.filter { it.isDigit() || it == '.' } },
                    label = { Text("Cash in hand") },
                    prefix = { Text("₹ ") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                when {
                    shortfall == null || shortfall == 0L -> Unit
                    shortfall > 0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = logShortfall, onCheckedChange = { logShortfall = it })
                        Text("Log the missing ${inr(shortfall)} as unaccounted cash spending", style = MaterialTheme.typography.bodyMedium)
                    }
                    else -> Text(
                        "That's ${inr(-shortfall)} more than expected. The count will simply be reset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = counted != null, onClick = { counted?.let { onSave(it, logShortfall && (shortfall ?: 0) > 0) } }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
