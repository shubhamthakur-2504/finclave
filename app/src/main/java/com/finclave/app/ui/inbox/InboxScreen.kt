@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.finclave.app.ui.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.finclave.app.data.Timestamps
import com.finclave.app.capture.CaptureProcessor
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.CategoryEntity
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.SeedData
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.app.data.smart.Inbox
import com.finclave.app.data.smart.InboxCard
import com.finclave.app.data.smart.InboxRepository
import com.finclave.app.data.smart.Series
import com.finclave.app.ui.common.CategoryPickerSheet
import com.finclave.app.ui.common.categoriesFor
import com.finclave.app.ui.common.clock
import com.finclave.app.ui.common.dayHeader
import com.finclave.app.ui.common.inr
import com.finclave.app.ui.common.label
import com.finclave.app.ui.common.title
import com.finclave.app.ui.theme.CreditGreen
import com.finclave.parsers.Direction
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class InboxViewModel(
    private val inbox: InboxRepository,
    private val repository: Repository,
    private val capture: CaptureProcessor,
) : ViewModel() {

    val state: StateFlow<Inbox?> = inbox.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val categories = repository.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun confirmTransfer(card: InboxCard.Transfer) = launch { inbox.confirmTransfer(card) }
    fun answerAccount(card: InboxCard.AccountQuestion, mine: Boolean) = launch { capture.answerAccount(card.account.id, mine) }
    fun cardBill(card: InboxCard.CardBill) = launch { inbox.markCardBillAsTransfer(card) }
    fun confirmRepayment(card: InboxCard.Repayment) = launch { inbox.confirmRepayment(card) }
    fun confirmPayee(card: InboxCard.PayeeGuess) = launch { inbox.confirmPayee(card) }
    fun confirmSeriesPayee(card: InboxCard.SeriesPayee) = launch { inbox.confirmSeriesPayee(card) }
    fun nameSeries(card: InboxCard.NameSeries, name: String) = launch { inbox.nameSeries(card, name) }
    suspend fun suggestPayees(prefix: String): List<PayeeEntity> = repository.suggestPayees(prefix)
    fun dismiss(card: InboxCard) = launch { inbox.dismiss(card) }
    fun skip(card: InboxCard) = launch { inbox.skip(card) }
    fun classify(card: InboxCard.NeedsCategory, categoryId: Long?, kind: TxnKind, remember: Boolean) =
        launch { inbox.classify(card, categoryId, kind, remember) }
    fun fileOld(days: Int) = launch { inbox.fileOlderThan(days) }
    suspend fun countOld(days: Int): Int = inbox.countOlderThan(days)

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        const val OLD_DAYS = 14

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as FinClaveApp).container
                InboxViewModel(container.inbox, container.repository, container.capture)
            }
        }
    }
}

@Composable
fun InboxScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, viewModel: InboxViewModel = viewModel(factory = InboxViewModel.Factory)) {
    val inbox by viewModel.state.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var fileOldCount by remember { mutableStateOf<Int?>(null) }
    var moreFor by remember { mutableStateOf<InboxCard.NeedsCategory?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Review")
                        inbox?.takeIf { it.cards.isNotEmpty() }?.let {
                            Text(
                                "${it.cards.size} to decide · ${it.transactionCount} transactions",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("File old ones as Misc…") },
                                onClick = {
                                    menu = false
                                    scope.launch { fileOldCount = viewModel.countOld(InboxViewModel.OLD_DAYS) }
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        val current = inbox
        when {
            current == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            current.cards.isEmpty() -> AllCaughtUp(Modifier.padding(padding))
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(current.cards, key = { it.key }) { card ->
                    val modifier = Modifier.animateItem()
                    when (card) {
                        is InboxCard.AccountQuestion -> AccountQuestionCard(card, viewModel, modifier)
                        is InboxCard.Transfer -> TransferCard(card, viewModel, onOpen, modifier)
                        is InboxCard.CardBill -> CardBillCard(card, viewModel, onOpen, modifier)
                        is InboxCard.Repayment -> RepaymentCard(card, viewModel, onOpen, modifier)
                        is InboxCard.PayeeGuess -> PayeeGuessCard(card, viewModel, onOpen, modifier)
                        is InboxCard.SeriesPayee -> SeriesPayeeCard(card, viewModel, onOpen, modifier)
                        is InboxCard.NameSeries -> NameSeriesCard(card, viewModel, onOpen, modifier)
                        is InboxCard.NeedsCategory -> NeedsCategoryCard(card, categories, viewModel, onOpen, onMore = { moreFor = card }, modifier)
                    }
                }
            }
        }
    }

    moreFor?.let { card ->
        CategoryPickerSheet(
            title = "Category for ${card.payeeName ?: card.rows.first().title()}",
            payeeName = card.payeeName,
            categories = categoriesFor(card.direction, categories),
            selectedId = null,
            onPick = { categoryId, remember ->
                viewModel.classify(card, categoryId, defaultKind(card.direction), remember)
                moreFor = null
            },
            onDismiss = { moreFor = null },
            rememberByDefault = card.payeeType == PayeeType.BUSINESS,
        )
    }

    fileOldCount?.let { count ->
        AlertDialog(
            onDismissRequest = { fileOldCount = null },
            title = { Text("File old transactions?") },
            text = {
                Text(
                    if (count == 0) {
                        "Nothing older than ${InboxViewModel.OLD_DAYS} days is waiting."
                    } else {
                        "$count transactions older than ${InboxViewModel.OLD_DAYS} days still have no category. Money out will be filed " +
                            "as Misc and money in as Other Income, so the inbox only holds recent things."
                    },
                )
            },
            confirmButton = {
                if (count > 0) {
                    TextButton(onClick = {
                        viewModel.fileOld(InboxViewModel.OLD_DAYS)
                        fileOldCount = null
                    }) { Text("File $count") }
                }
            },
            dismissButton = { TextButton(onClick = { fileOldCount = null }) { Text(if (count == 0) "OK" else "Cancel") } },
        )
    }
}

private fun defaultKind(direction: Direction) = if (direction == Direction.DEBIT) TxnKind.SPEND else TxnKind.INCOME

@Composable
private fun AllCaughtUp(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("✓", style = MaterialTheme.typography.displayMedium, color = CreditGreen)
        Spacer(Modifier.height(8.dp))
        Text("All caught up", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "New transactions land here only when FinClave can't tell what they are. Every answer you give is remembered.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun InboxCardShell(modifier: Modifier, content: @Composable () -> Unit) {
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun Question(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

/** One line identifying a transaction; tapping it opens the full editor. */
@Composable
private fun RowLine(row: TxnRow, onOpen: (Long) -> Unit) {
    val txn = row.txn
    val date = Timestamps.dateTime(txn.occurredAt)
    TextButton(onClick = { onOpen(txn.id) }, contentPadding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    (if (txn.direction == Direction.CREDIT) "+" else "") + inr(txn.amountPaise),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (txn.direction == Direction.CREDIT) CreditGreen else MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                listOfNotNull(
                    dayHeader(date.toLocalDate()) + if (txn.hasTime) ", ${clock(date.toLocalTime())}" else "",
                    row.accountName,
                    txn.channel.label,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun YesNo(yes: String, no: String, onYes: () -> Unit, onNo: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onYes) { Text(yes) }
        OutlinedButton(onClick = onNo) { Text(no) }
    }
}

@Composable
private fun AccountQuestionCard(card: InboxCard.AccountQuestion, viewModel: InboxViewModel, modifier: Modifier) {
    val account = card.account
    val what = if (account.type == AccountType.CREDIT_CARD) "card" else "account"
    InboxCardShell(modifier) {
        Question("Is ${account.name} your $what?")
        Text(
            "${card.messageCount} message${if (card.messageCount == 1) "" else "s"} from " +
                "${account.bankName ?: "a bank"} about $what ending ${account.last4}, latest ${dayHeader(Timestamps.dateOf(card.lastAt))}. " +
                "Your phone number may get messages for someone else's $what too (a parent's, say). Only your own are recorded; " +
                "if it isn't yours, these messages are deleted and later ones are ignored.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        YesNo("Yes, mine", "Not mine", onYes = { viewModel.answerAccount(card, true) }, onNo = { viewModel.answerAccount(card, false) })
    }
}

@Composable
private fun TransferCard(card: InboxCard.Transfer, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    InboxCardShell(modifier) {
        Question("Moved between your own accounts?")
        Text(
            "${inr(card.debit.txn.amountPaise)} left ${card.debit.accountName ?: "one account"} and arrived in " +
                "${card.credit.accountName ?: "another"}. A transfer isn't spending or income.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RowLine(card.debit, onOpen)
        RowLine(card.credit, onOpen)
        YesNo("Yes, a transfer", "No", onYes = { viewModel.confirmTransfer(card) }, onNo = { viewModel.dismiss(card) })
    }
}

@Composable
private fun RepaymentCard(card: InboxCard.Repayment, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    val name = card.row.payeeName ?: "them"
    val theyPay = card.kind == TxnKind.LOAN_REPAID
    InboxCardShell(modifier) {
        Question(if (theyPay) "Paying you back?" else "Paying $name back?")
        Text(
            if (theyPay) {
                "$name owes you ${inr(card.balancePaise)}. If this is a repayment, it comes off what they owe and doesn't count as income."
            } else {
                "You owe $name ${inr(-card.balancePaise)}. If this pays it back, it comes off what you owe and doesn't count as spending."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RowLine(card.row, onOpen)
        YesNo(if (theyPay) "Yes, repayment" else "Yes, paying back", "No", onYes = { viewModel.confirmRepayment(card) }, onNo = { viewModel.dismiss(card) })
    }
}

@Composable
private fun CardBillCard(card: InboxCard.CardBill, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    InboxCardShell(modifier) {
        Question("Credit card bill?")
        Text(
            "Paying the card bill only moves money; the things you bought on the card were the spending.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RowLine(card.row, onOpen)
        YesNo("Yes, card bill", "No", onYes = { viewModel.cardBill(card) }, onNo = { viewModel.dismiss(card) })
    }
}

@Composable
private fun PayeeGuessCard(card: InboxCard.PayeeGuess, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    InboxCardShell(modifier) {
        Question("${card.payee.displayName} again?")
        Text(
            "You usually pay ${card.payee.displayName} about ${inr(card.recurrence.typicalAmountPaise)} ${rhythm(card.recurrence.typicalGapDays)}.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RowLine(card.row, onOpen)
        YesNo("Yes", "No", onYes = { viewModel.confirmPayee(card) }, onNo = { viewModel.dismiss(card) })
    }
}

private fun datesOf(series: Series): String =
    series.dates.joinToString(", ") { dayHeader(Timestamps.dateOf(it)) }

@Composable
private fun SeriesPayeeCard(card: InboxCard.SeriesPayee, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    val name = card.payee.displayName
    InboxCardShell(modifier) {
        Question("Also $name?")
        Text(
            "${inr(card.series.amountPaise)} went out ${rhythm(card.series.gapDays)} with the same bank wording " +
                "(${datesOf(card.series)}), and one of them was $name.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        card.rows.forEach { RowLine(it, onOpen) }
        YesNo("Yes, $name", "No", onYes = { viewModel.confirmSeriesPayee(card) }, onNo = { viewModel.dismiss(card) })
    }
}

@Composable
private fun NameSeriesCard(card: InboxCard.NameSeries, viewModel: InboxViewModel, onOpen: (Long) -> Unit, modifier: Modifier) {
    var name by rememberSaveable(card.key) { mutableStateOf("") }
    var suggestions by remember(card.key) { mutableStateOf<List<PayeeEntity>>(emptyList()) }
    LaunchedEffect(name) {
        delay(150)
        suggestions = viewModel.suggestPayees(name).filterNot { it.displayName.equals(name.trim(), ignoreCase = true) }
    }
    InboxCardShell(modifier) {
        Question("Who do you pay ${inr(card.series.amountPaise)} ${rhythm(card.series.gapDays)}?")
        Text(
            "Same amount and same bank wording on ${datesOf(card.series)}. Your bank doesn't say who it went to; " +
                "name it once and every one of them gets the name.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        card.rows.forEach { RowLine(it, onOpen) }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = { Text("e.g. Jio recharge, Netflix, Rent") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (suggestions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { payee -> AssistChip(onClick = { name = payee.displayName }, label = { Text(payee.displayName) }) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.nameSeries(card, name) }, enabled = name.isNotBlank()) { Text("Name them") }
            OutlinedButton(onClick = { viewModel.dismiss(card) }) { Text("Not the same") }
        }
    }
}

fun rhythm(gapDays: Double): String = when {
    gapDays < 1.5 -> "every day"
    gapDays < 4.5 -> "every ${Math.round(gapDays)} days"
    gapDays < 10 -> "every week"
    gapDays < 20 -> "every two weeks"
    else -> "every month"
}

@Composable
private fun NeedsCategoryCard(
    card: InboxCard.NeedsCategory,
    allCategories: List<CategoryEntity>,
    viewModel: InboxViewModel,
    onOpen: (Long) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier,
) {
    val business = card.payeeType == PayeeType.BUSINESS
    var remember by rememberSaveable(card.key) { mutableStateOf(business) }
    val rememberFor = remember && card.payeeId != null
    val credit = card.direction == Direction.CREDIT
    InboxCardShell(modifier) {
        val name = card.payeeName ?: card.rows.first().title()
        if (card.rows.size > 1) {
            Question(if (credit) "${card.rows.size} payments from $name" else "${card.rows.size} payments to $name")
            val first = Timestamps.dateOf(card.rows.last().txn.occurredAt)
            val last = Timestamps.dateOf(card.rows.first().txn.occurredAt)
            Text(
                "${inr(card.totalPaise)} in total · ${dayHeader(first)} to ${dayHeader(last)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Question(if (credit) "What was this money in?" else "What was this for?")
            RowLine(card.rows.first(), onOpen)
        }
        if (card.payeeId != null && !business) {
            Text(
                "$name is a person, so this answer is for ${if (card.rows.size > 1) "these payments" else "this payment"} only. " +
                    "Tick \"Always\" if every payment to them is the same thing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (credit) {
                // Money in is mostly one of a few things; ask in those words.
                val salary = allCategories.firstOrNull { it.name == SeedData.SALARY }
                val other = allCategories.firstOrNull { it.name == SeedData.OTHER_INCOME }
                salary?.let { CategoryChoice(it) { viewModel.classify(card, it.id, TxnKind.INCOME, rememberFor) } }
                KindChoice(TxnKind.REFUND) { viewModel.classify(card, null, TxnKind.REFUND, rememberFor) }
                KindChoice(TxnKind.LOAN_REPAID) { viewModel.classify(card, null, TxnKind.LOAN_REPAID, rememberFor) }
                KindChoice(TxnKind.BORROWED) { viewModel.classify(card, null, TxnKind.BORROWED, rememberFor) }
                KindChoice(TxnKind.TRANSFER, "My own money") { viewModel.classify(card, null, TxnKind.TRANSFER, rememberFor) }
                card.predicted.filter { it.id != salary?.id && it.id != other?.id }.forEach { category ->
                    CategoryChoice(category) { viewModel.classify(card, category.id, TxnKind.INCOME, rememberFor) }
                }
                other?.let { CategoryChoice(it) { viewModel.classify(card, it.id, TxnKind.INCOME, rememberFor) } }
            } else {
                card.predicted.forEach { category ->
                    CategoryChoice(category) { viewModel.classify(card, category.id, TxnKind.SPEND, rememberFor) }
                }
                SuggestionChip(onClick = onMore, label = { Text("Other category…") })
                KindChoice(TxnKind.LOAN_GIVEN, "Lent") { viewModel.classify(card, null, TxnKind.LOAN_GIVEN, rememberFor) }
                KindChoice(TxnKind.REPAID_BY_ME) { viewModel.classify(card, null, TxnKind.REPAID_BY_ME, rememberFor) }
                KindChoice(TxnKind.GIFT) { viewModel.classify(card, null, TxnKind.GIFT, rememberFor) }
                KindChoice(TxnKind.TRANSFER, "My own account") { viewModel.classify(card, null, TxnKind.TRANSFER, rememberFor) }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (card.payeeId != null) {
                Checkbox(checked = remember, onCheckedChange = { remember = it })
                Text("Always for $name", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { viewModel.skip(card) }) { Text("Skip") }
        }
    }
}

@Composable
private fun CategoryChoice(category: CategoryEntity, onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text("${category.icon} ${category.name}") })
}

@Composable
private fun KindChoice(kind: TxnKind, text: String = kind.label, onClick: () -> Unit) {
    SuggestionChip(onClick = onClick, label = { Text(text) })
}
