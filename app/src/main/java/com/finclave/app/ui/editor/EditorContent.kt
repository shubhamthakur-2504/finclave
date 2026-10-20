@file:OptIn(ExperimentalMaterial3Api::class)

package com.finclave.app.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.ui.common.CategoryChips
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.common.categoriesFor
import com.finclave.app.ui.common.clock
import com.finclave.app.ui.common.fullDate
import com.finclave.app.ui.common.hint
import com.finclave.app.ui.common.kindsFor
import com.finclave.app.ui.common.label
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.AccentRed
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** The form shared by "add", "edit" and "confirm a shared payment". */
@Composable
fun EditorContent(
    form: EditorForm,
    categories: List<CategoryEntity>,
    accounts: List<AccountEntity>,
    suggestions: List<PayeeEntity>,
    editor: TransactionEditor,
    modifier: Modifier = Modifier,
) {
    var showRaw by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(0.dp))
        form.banners.forEach { BannerCard(it) }

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(Direction.DEBIT to "Money out", Direction.CREDIT to "Money in").forEachIndexed { index, (direction, text) ->
                SegmentedButton(
                    selected = form.direction == direction,
                    onClick = { editor.setDirection(direction) },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                ) { Text(text) }
            }
        }

        OutlinedTextField(
            value = form.amountText,
            onValueChange = { text -> editor.update { it.copy(amountText = text.filter { c -> c.isDigit() || c == '.' }) } },
            label = { Text("Amount") },
            prefix = { Text("₹ ", style = amountStyle()) },
            textStyle = amountStyle(),
            singleLine = true,
            isError = form.amountText.isNotEmpty() && form.amountPaise == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )

        Column {
            OutlinedTextField(
                value = form.payeeName,
                onValueChange = editor::setPayeeName,
                label = { Text(if (form.direction == Direction.DEBIT) "Paid to" else "Received from") },
                supportingText = if (form.editsExistingPayee) {
                    { Text("Changing this renames the payee on all their transactions.") }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedVisibility(visible = suggestions.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    suggestions.forEach { payee ->
                        AssistChip(onClick = { editor.pickSuggestion(payee) }, label = { Text(payee.displayName) })
                    }
                }
            }
        }

        Column {
            SectionLabel("Category")
            CategoryChips(
                categories = categoriesFor(form.direction, categories),
                selectedId = form.categoryId,
                onSelect = { id -> editor.update { it.copy(categoryId = id) } },
            )
        }

        Column {
            DropdownField(
                label = "Type",
                selected = form.kind,
                options = kindsFor(form.direction),
                optionLabel = { it.label },
                onSelect = { kind -> editor.update { it.copy(kind = kind) } },
            )
            Text(
                form.kind.hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
        }

        if (form.isLoan) LoanPersonField(form, editor)

        if (editor.supportsSplits && form.splittable) SplitSection(form, editor)

        // A loan for someone else teaches nothing about what the payee's payments mean, only its category.
        val meaningful = form.categoryId != null ||
            (form.kind != TxnKind.SPEND && form.kind != TxnKind.INCOME && !form.loanForSomeoneElse)
        if (form.payeeName.isNotBlank() && meaningful) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Always do this for ${form.payeeName.trim()}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (form.loanForSomeoneElse) {
                            "Their future payments, and ones not yet reviewed, get the same category."
                        } else {
                            "Their future payments, and ones not yet reviewed, get the same category and type."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = form.rememberCategory, onCheckedChange = { on -> editor.update { it.copy(rememberCategory = on, rememberTouched = true) } })
            }
        }

        DropdownField(
            label = "Account",
            selected = accounts.firstOrNull { it.id == form.accountId },
            options = listOf<AccountEntity?>(null) + accounts,
            optionLabel = { it?.name ?: "No account" },
            onSelect = { account -> editor.update { it.copy(accountId = account?.id) } },
        )

        DateTimeRow(
            date = form.date,
            time = form.time,
            onDate = { date -> editor.update { it.copy(date = date) } },
            onTime = { time -> editor.update { it.copy(time = time) } },
        )

        OutlinedTextField(
            value = form.notes,
            onValueChange = { text -> editor.update { it.copy(notes = text) } },
            label = { Text("Note") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )

        if (form.details.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    form.details.forEach { (label, value) ->
                        Column {
                            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        form.rawText?.let { raw ->
            TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide the original text" else "Show the original text") }
            AnimatedVisibility(visible = showRaw) {
                Text(
                    raw,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun amountStyle() = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun BannerCard(banner: Banner) {
    val (color, text) = when (banner) {
        Banner.ALREADY_LOGGED -> MaterialTheme.colorScheme.primary to
            "This payment is already saved. You're editing the saved entry, so nothing will be duplicated."
        Banner.AMOUNT_UNCERTAIN -> AccentAmber to "The ₹ sign couldn't be read, so check the amount."
        Banner.STATUS_FAILED -> AccentRed to "This looks like a failed payment. A failed payment isn't spending, so you may not want to save it."
        Banner.STATUS_PENDING -> AccentAmber to "This payment looks pending. Save it once it has gone through."
    }
    Card(colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.15f), contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun DateTimeRow(date: LocalDate, time: LocalTime?, onDate: (LocalDate) -> Unit, onTime: (LocalTime?) -> Unit) {
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.DateRange, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(fullDate(date))
        }
        OutlinedButton(onClick = { pickTime = true }, modifier = Modifier.weight(1f)) {
            Text(time?.let(::clock) ?: "Add time")
        }
    }

    if (pickDate) {
        // The date picker works in UTC midnight millis; convert at the edges only.
        val state = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }

    if (pickTime) {
        val initial = time ?: LocalTime.now()
        val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    onTime(LocalTime.of(state.hour, state.minute))
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    if (time != null) {
                        TextButton(onClick = {
                            onTime(null)
                            pickTime = false
                        }) { Text("No time", color = Color.Unspecified) }
                    }
                    TextButton(onClick = { pickTime = false }) { Text("Cancel") }
                }
            },
            text = { TimePicker(state = state) },
        )
    }
}

/**
 * Whose loan this is. Usually the payee, but a recharge paid to Jio can be lent to Sumit, and
 * money from a cousin can pay back her brother's loan.
 */
@Composable
private fun LoanPersonField(form: EditorForm, editor: TransactionEditor) {
    val hint by editor.personHint.collectAsState()
    val suggestions by editor.personSuggestions.collectAsState()
    Column {
        OutlinedTextField(
            value = form.ledgerPersonShown,
            onValueChange = editor::setLedgerPerson,
            label = {
                Text(
                    when (form.kind) {
                        TxnKind.LOAN_GIVEN -> "Who owes you this"
                        TxnKind.LOAN_REPAID -> "Whose loan this pays back"
                        TxnKind.BORROWED -> "Who you owe this to"
                        else -> "Who you're paying back"
                    },
                )
            },
            supportingText = {
                Text(
                    hint?.text ?: "Usually the payee. Change it if someone else paid, or was paid, for them.",
                    color = if (hint?.warning == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        AnimatedVisibility(visible = suggestions.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { payee ->
                    AssistChip(onClick = { editor.pickPerson(payee) }, label = { Text(payee.displayName) })
                }
            }
        }
    }
}

/**
 * "Split with others": each person's share becomes money they owe the user, and only what's
 * left counts as the user's spending.
 */
@Composable
private fun SplitSection(form: EditorForm, editor: TransactionEditor) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (form.splits.isEmpty()) {
            TextButton(onClick = editor::addSplit, contentPadding = PaddingValues(0.dp)) { Text("Split with others…") }
            return@Column
        }
        SectionLabel("Split with others")
        form.splits.forEachIndexed { index, draft ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { editor.updateSplit(index, draft.copy(name = it)) },
                    placeholder = { Text("Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = draft.amountText,
                    onValueChange = { editor.updateSplit(index, draft.copy(amountText = it)) },
                    placeholder = { Text("₹") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.width(110.dp),
                )
                TextButton(onClick = { editor.removeSplit(index) }) { Text("✕") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = editor::addSplit) { Text("Add person") }
            TextButton(onClick = editor::splitEqually, enabled = form.amountPaise != null) { Text("Split equally") }
        }
        val amount = form.amountPaise
        Text(
            when {
                amount == null -> "Enter the amount first."
                form.splitTooBig -> "The shares add up to more than the payment."
                else -> "Your share: ${Money.formatInr(amount - form.splitPaise)}. The rest is owed to you and isn't counted as your spending."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (form.splitTooBig) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
