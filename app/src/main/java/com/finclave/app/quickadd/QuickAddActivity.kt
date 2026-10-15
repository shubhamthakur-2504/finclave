@file:OptIn(ExperimentalLayoutApi::class)

package com.finclave.app.quickadd

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.finclave.app.container
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.ui.common.DropdownField
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.app.ui.theme.FinClaveTheme
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The fastest way to log cash: a keypad sheet over whatever you were doing, opened from the
 * Quick Settings tile, a widget chip, or the app. Type the amount, tap a category, Save.
 *
 * Not behind the app lock: it only adds data, and speed is the whole point.
 */
class QuickAddActivity : ComponentActivity() {

    private val viewModel: QuickAddViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            viewModel.preset(categoryId = intent.getLongExtra(EXTRA_CATEGORY_ID, -1L).takeIf { it > 0 })
        }
        setContent {
            FinClaveTheme {
                QuickAddSheet(viewModel, onClose = ::finish, onSaved = { message ->
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                    finish()
                })
            }
        }
    }

    companion object {
        const val EXTRA_CATEGORY_ID = "category_id"

        fun intent(context: Context, categoryId: Long? = null): Intent =
            Intent(context, QuickAddActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { categoryId?.let { putExtra(EXTRA_CATEGORY_ID, it) } }
    }
}

class QuickAddViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.container.repository

    val categories = repository.observeQuickCategories(QUICK_CATEGORY_COUNT)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allCategories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val accounts = repository.observeAccounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var amountText by mutableStateOf("")
        private set
    var categoryId by mutableStateOf<Long?>(null)
        private set
    var direction by mutableStateOf(Direction.DEBIT)
        private set
    var note by mutableStateOf("")
    var accountId by mutableStateOf<Long?>(null)
        private set
    var saving by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch { if (accountId == null) accountId = repository.cashAccount()?.id }
    }

    fun preset(categoryId: Long?) {
        this.categoryId = categoryId
    }

    fun press(key: Char) {
        amountText = AmountInput.press(amountText, key)
    }

    fun pickCategory(id: Long) {
        categoryId = if (categoryId == id) null else id
    }

    fun toggleDirection() {
        direction = if (direction == Direction.DEBIT) Direction.CREDIT else Direction.DEBIT
    }

    fun pickAccount(id: Long?) {
        accountId = id
    }

    /** Saves and returns a confirmation line, or null if there's no amount yet. */
    suspend fun save(): String? {
        val amount = AmountInput.paise(amountText) ?: return null
        if (saving) return null
        saving = true
        repository.saveQuick(amount, direction, categoryId, accountId, note)
        val category = allCategories.value.firstOrNull { it.id == categoryId }
        return listOfNotNull("Saved ${Money.formatInr(amount)}", category?.let { "${it.icon} ${it.name}" }).joinToString(" · ")
    }

    companion object {
        const val QUICK_CATEGORY_COUNT = 8
    }
}

@Composable
private fun QuickAddSheet(viewModel: QuickAddViewModel, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val quick by viewModel.categories.collectAsStateWithLifecycle()
    val all by viewModel.allCategories.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showAll by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(viewModel.note.isNotEmpty()) }

    // Tapping the dimmed area outside the sheet closes it, like a system bottom sheet.
    Box(
        Modifier
            .fillMaxSize()
            .background(ComposeColor.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                // Swallow taps so they don't reach the dismiss layer behind.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Column(
                Modifier
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = viewModel::toggleDirection) {
                        Text(
                            if (viewModel.direction == Direction.DEBIT) "Spent ⇄" else "Received ⇄",
                            color = if (viewModel.direction == Direction.CREDIT) CreditGreen else MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
                }

                Text(
                    "₹" + AmountInput.display(viewModel.amountText),
                    fontSize = 44.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    color = if (viewModel.amountText.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Amount ${viewModel.amountText.ifEmpty { "0" }} rupees" },
                )

                val shown = if (showAll) all else quick
                val selected = all.firstOrNull { it.id == viewModel.categoryId }
                // A preset category from a widget may not be among the quick ones; keep it visible.
                val chips = if (selected != null && shown.none { it.id == selected.id }) listOf(selected) + shown else shown
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chips.forEach { category -> CategoryChip(category, category.id == viewModel.categoryId) { viewModel.pickCategory(category.id) } }
                    if (!showAll) FilterChip(selected = false, onClick = { showAll = true }, label = { Text("More…") })
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    DropdownField(
                        label = "From",
                        selected = accounts.firstOrNull { it.id == viewModel.accountId },
                        options = listOf<AccountEntity?>(null) + accounts,
                        optionLabel = { it?.name ?: "No account" },
                        onSelect = { viewModel.pickAccount(it?.id) },
                        modifier = Modifier.weight(1f),
                    )
                    if (!showNote) TextButton(onClick = { showNote = true }) { Text("+ Note") }
                }
                if (showNote) {
                    OutlinedTextField(
                        value = viewModel.note,
                        onValueChange = { viewModel.note = it },
                        label = { Text("Note") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Keypad(onKey = viewModel::press)

                val amount = AmountInput.paise(viewModel.amountText)
                Button(
                    onClick = { scope.launch { viewModel.save()?.let(onSaved) } },
                    enabled = amount != null && !viewModel.saving,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(
                        if (amount == null) "Enter an amount" else listOfNotNull("Save ${Money.formatInr(amount)}", selected?.name).joinToString(" · "),
                        fontSize = 16.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryChip(category: CategoryEntity, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text("${category.icon} ${category.name}") })
}

@Composable
private fun Keypad(onKey: (Char) -> Unit) {
    val rows = listOf("123", "456", "789", ".0${AmountInput.BACKSPACE}")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { key ->
                    Surface(
                        onClick = { onKey(key) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f).height(54.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (key == AmountInput.BACKSPACE) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Delete digit")
                            } else {
                                Text(key.toString(), fontSize = 24.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
