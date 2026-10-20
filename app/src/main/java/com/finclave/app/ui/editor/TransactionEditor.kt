package com.finclave.app.ui.editor

import com.finclave.app.data.EditorInput
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.ledger.LedgerRepository
import com.finclave.app.data.ledger.SplitShare
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.Ingestor
import com.finclave.app.data.smart.KindRules
import com.finclave.app.ui.common.kindsFor
import com.finclave.app.ui.common.label
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import com.finclave.parsers.ParseWarning
import com.finclave.parsers.ParsedTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

enum class Banner { ALREADY_LOGGED, AMOUNT_UNCERTAIN, STATUS_FAILED, STATUS_PENDING }

/** What the loan's person owes, before and after this payment. [warning]: this probably isn't who the user means. */
data class PersonHint(val text: String, val warning: Boolean)

private data class HintKey(val name: String, val kind: TxnKind, val direction: Direction, val amountPaise: Long?)

/** One person's share of a split payment, as typed. */
data class SplitDraft(val name: String = "", val amountText: String = "") {
    val amountPaise: Long? get() = Money.toPaise(amountText.trim())?.takeIf { it > 0 }
}

data class EditorForm(
    val transactionId: Long? = null,
    val amountText: String = "",
    val direction: Direction = Direction.DEBIT,
    val payeeName: String = "",
    val categoryId: Long? = null,
    val kind: TxnKind = TxnKind.SPEND,
    val accountId: Long? = null,
    val date: LocalDate = LocalDate.now(),
    /** Null when only the day is known (most statement rows). */
    val time: LocalTime? = null,
    val notes: String = "",
    /** "Always do this for <payee>": on for businesses, off for people, until the user flips it. */
    val rememberCategory: Boolean = false,
    val rememberTouched: Boolean = false,
    /** Read-only facts from the source, shown under the form: label to value. */
    val details: List<Pair<String, String>> = emptyList(),
    val rawText: String? = null,
    val banners: List<Banner> = emptyList(),
    /** True when this edits a saved transaction that already has a payee: typing renames that payee. */
    val editsExistingPayee: Boolean = false,
    /** Other people's shares of this payment; only spending can be split. */
    val splits: List<SplitDraft> = emptyList(),
    /**
     * For a loan or repayment: whose it is, as typed. Null until the user changes it, meaning the
     * payee ("Paid to Jio" can be lent to Sumit; "From Priya" can repay her brother's loan).
     */
    val ledgerPerson: String? = null,
) {
    val isLoan: Boolean get() = kind in KindRules.LOAN_KINDS

    /** What the person field shows: the payee until the user types someone else. */
    val ledgerPersonShown: String get() = ledgerPerson ?: payeeName

    /** True when this loan is with someone other than the payee. */
    val loanForSomeoneElse: Boolean
        get() = isLoan && !ledgerPerson.isNullOrBlank() && !ledgerPerson.trim().equals(payeeName.trim(), ignoreCase = true)

    val amountPaise: Long? get() = Money.toPaise(amountText.trim())?.takeIf { it > 0 }
    val splittable: Boolean get() = direction == Direction.DEBIT && kind == TxnKind.SPEND
    val splitPaise: Long get() = if (splittable) splits.sumOf { it.amountPaise ?: 0L } else 0L
    val splitTooBig: Boolean get() = amountPaise?.let { splitPaise > it } == true
    val canSave: Boolean get() = amountPaise != null && !splitTooBig
}

/**
 * The state behind the add / edit / confirm-a-share screen. Not a ViewModel itself, so both the
 * in-app editor and the share screen can own one.
 */
class TransactionEditor(
    private val repository: Repository,
    private val scope: CoroutineScope,
    /** Null where splitting isn't offered (the quick share sheet). */
    private val ledger: LedgerRepository? = null,
) {

    val supportsSplits: Boolean get() = ledger != null

    private val _form = MutableStateFlow<EditorForm?>(null)
    val form: StateFlow<EditorForm?> = _form.asStateFlow()

    private val _suggestions = MutableStateFlow<List<PayeeEntity>>(emptyList())
    val suggestions: StateFlow<List<PayeeEntity>> = _suggestions.asStateFlow()

    private val _personSuggestions = MutableStateFlow<List<PayeeEntity>>(emptyList())
    val personSuggestions: StateFlow<List<PayeeEntity>> = _personSuggestions.asStateFlow()

    private var original: TransactionEntity? = null
    private var parsedContext: ParsedTransaction? = null
    private var source = Source.MANUAL
    private var origin = "manual"
    private var rawTextToStore: String? = null
    private var suggestJob: Job? = null
    private var personSuggestJob: Job? = null

    /** "Sumit owes you ₹42,000. After this, ₹22,000." Only where the ledger is available. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val personHint: StateFlow<PersonHint?> = _form
        .map { form -> form?.takeIf { it.isLoan }?.let { HintKey(it.ledgerPersonShown.trim(), it.kind, it.direction, it.amountPaise) } }
        .distinctUntilChanged()
        .mapLatest { key ->
            delay(150)
            key?.let { hintFor(it) }
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** A blank form. Hand-typed entries default to the cash account, since UPI arrives by share or statement. */
    suspend fun startNew() {
        val cash = repository.getAccounts().firstOrNull { it.type == AccountType.CASH }
        _form.value = EditorForm(accountId = cash?.id, time = nowToMinute())
    }

    /** Returns false if the transaction no longer exists. */
    suspend fun startExisting(id: Long, banners: List<Banner> = emptyList(), fillFrom: ParsedTransaction? = null): Boolean {
        val txn = repository.getTransaction(id) ?: return false
        original = txn
        val payee = txn.payeeId?.let { repository.getPayee(it) }
        val dateTime = Timestamps.dateTime(txn.occurredAt)
        _form.value = EditorForm(
            transactionId = txn.id,
            amountText = Money.toEditable(txn.amountPaise),
            direction = txn.direction,
            payeeName = payee?.displayName ?: txn.rawPayeeName ?: fillFrom?.payeeName.orEmpty(),
            categoryId = txn.categoryId,
            kind = txn.kind,
            accountId = txn.accountId,
            date = dateTime.toLocalDate(),
            time = if (txn.hasTime) dateTime.toLocalTime() else fillFrom?.time,
            notes = txn.notes.orEmpty(),
            details = detailsOf(txn.source, txn.channel.label, txn.refNo, txn.vpa ?: fillFrom?.vpa, txn.narration, txn.balanceAfterPaise),
            banners = banners,
            editsExistingPayee = payee != null,
            rememberCategory = payee?.type?.let { it == PayeeType.BUSINESS }
                ?: repository.isBusiness(txn.rawPayeeName ?: fillFrom?.payeeName, txn.vpa ?: fillFrom?.vpa),
            splits = ledger?.splitsOf(txn.id).orEmpty().map { SplitDraft(it.name, Money.toEditable(it.amountPaise)) },
            ledgerPerson = txn.ledgerPayeeId?.let { repository.getPayee(it)?.displayName },
        )
        return true
    }

    /**
     * Pre-fills the form from text a parser read. If the same payment is already saved (same
     * UPI reference), the saved entry is opened instead, so sharing twice never duplicates.
     */
    suspend fun startFromParse(parsed: ParsedTransaction, rawText: String, origin: String) {
        val existing = parsed.refNo?.let { repository.findByReference(it, parsed.direction) }
        if (existing != null && startExisting(existing.id, listOf(Banner.ALREADY_LOGGED), fillFrom = parsed)) return

        parsedContext = parsed
        source = Source.SHARE
        this.origin = origin
        rawTextToStore = rawText
        val accounts = repository.getAccounts()
        val account = parsed.accountLast4?.let { last4 -> accounts.firstOrNull { it.last4 == last4 } }
        _form.value = EditorForm(
            amountText = Money.toEditable(parsed.amountPaise),
            direction = parsed.direction,
            payeeName = parsed.payeeName ?: parsed.vpa.orEmpty(),
            kind = Ingestor.defaultKind(parsed),
            accountId = account?.id,
            date = parsed.date ?: LocalDate.now(),
            time = parsed.time,
            notes = parsed.note.orEmpty(),
            details = detailsOf(Source.SHARE, parsed.channel.label, parsed.refNo, parsed.vpa, null, parsed.balanceAfterPaise),
            rawText = rawText,
            rememberCategory = repository.isBusiness(parsed.payeeName, parsed.vpa),
            banners = parsed.warnings.map {
                when (it) {
                    ParseWarning.AMOUNT_UNCERTAIN -> Banner.AMOUNT_UNCERTAIN
                    ParseWarning.STATUS_FAILED -> Banner.STATUS_FAILED
                    ParseWarning.STATUS_PENDING -> Banner.STATUS_PENDING
                }
            },
        )
    }

    /** The shared text couldn't be read: a blank form that still records where it came from. */
    suspend fun startManualFromShare(rawText: String, origin: String) {
        startNew()
        source = Source.SHARE
        this.origin = origin
        // The unparsed text was already recorded for parser fixes; don't store it twice.
        rawTextToStore = null
        _form.update { it?.copy(accountId = null, rawText = rawText) }
    }

    fun update(transform: (EditorForm) -> EditorForm) = _form.update { it?.let(transform) }

    fun setDirection(direction: Direction) = update { form ->
        val kind = when {
            form.kind in kindsFor(direction) -> form.kind
            direction == Direction.CREDIT -> TxnKind.INCOME
            else -> TxnKind.SPEND
        }
        form.copy(direction = direction, kind = kind)
    }

    fun setPayeeName(name: String) {
        update { it.copy(payeeName = name) }
        suggestJob?.cancel()
        suggestJob = scope.launch {
            delay(150)
            val matches = repository.suggestPayees(name)
            _suggestions.value = matches.filterNot { it.displayName.equals(name.trim(), ignoreCase = true) }
            if (_form.value?.rememberTouched == false) {
                val business = repository.isBusiness(name, parsedContext?.vpa ?: original?.vpa)
                update { if (it.rememberTouched) it else it.copy(rememberCategory = business) }
            }
        }
    }

    fun pickSuggestion(payee: PayeeEntity) {
        suggestJob?.cancel()
        _suggestions.value = emptyList()
        update { form ->
            // Picking a known payee also brings their usual category along.
            form.copy(
                payeeName = payee.displayName,
                categoryId = form.categoryId ?: payee.defaultCategoryId,
                rememberCategory = if (form.rememberTouched) form.rememberCategory else payee.type == PayeeType.BUSINESS,
            )
        }
    }

    fun setLedgerPerson(name: String) {
        update { it.copy(ledgerPerson = name) }
        personSuggestJob?.cancel()
        personSuggestJob = scope.launch {
            delay(150)
            _personSuggestions.value = repository.suggestPayees(name)
                .filter { it.type == PayeeType.PERSON && !it.displayName.equals(name.trim(), ignoreCase = true) }
        }
    }

    fun pickPerson(payee: PayeeEntity) {
        personSuggestJob?.cancel()
        _personSuggestions.value = emptyList()
        update { it.copy(ledgerPerson = payee.displayName) }
    }

    private suspend fun hintFor(key: HintKey): PersonHint? {
        val ledger = ledger ?: return null
        if (key.name.isEmpty()) return null
        val person = repository.findPayeeByName(key.name)
        val name = person?.displayName ?: key.name
        if (person?.type == PayeeType.BUSINESS) {
            return PersonHint("$name looks like a business. If you paid this for someone, or someone paid you for them, put their name here.", true)
        }
        val before = person?.let { ledger.balanceWithout(it.id, original) } ?: 0L
        val after = before + KindRules.ledgerEffect(key.kind, key.direction, key.amountPaise ?: 0L)
        return when {
            key.kind == TxnKind.LOAN_REPAID && before <= 0 -> PersonHint(
                "$name doesn't owe you anything in FinClave. If this pays back someone else's loan, put their name here. " +
                    "Or open the money you lent $name and set its type to Lent.",
                true,
            )
            key.kind == TxnKind.REPAID_BY_ME && before >= 0 -> PersonHint(
                "You don't owe $name anything in FinClave. If this pays back money you borrowed from someone else, put their name here.",
                true,
            )
            before == 0L -> PersonHint("After this, ${owing(name, after)}.", false)
            // Paying back more than was owed flips who owes whom: worth a second look.
            else -> PersonHint("Now ${owing(name, before)}. After this, ${owing(name, after)}.", after != 0L && (before > 0) != (after > 0))
        }
    }

    private fun owing(name: String, balance: Long): String = when {
        balance > 0 -> "$name owes you ${Money.formatInr(balance)}"
        balance < 0 -> "you owe $name ${Money.formatInr(-balance)}"
        else -> "you and $name are even"
    }

    /** Saves and returns the transaction id, or null if the form is not valid yet. */
    suspend fun save(): Long? {
        val form = _form.value ?: return null
        val amount = form.amountPaise ?: return null
        val existing = original
        val keepOriginalTime = existing != null && !existing.hasTime && form.time == null &&
            Timestamps.dateOf(existing.occurredAt) == form.date
        val occurredAt = when {
            // Keep a statement row's position within its day if the user didn't touch the date.
            keepOriginalTime -> existing!!.occurredAt
            form.time != null -> Timestamps.of(form.date, form.time)
            else -> Timestamps.of(form.date, LocalTime.MIDNIGHT)
        }
        val input = EditorInput(
            amountPaise = amount,
            direction = form.direction,
            occurredAt = occurredAt,
            hasTime = form.time != null,
            payeeName = form.payeeName.trim().ifEmpty { null },
            categoryId = form.categoryId,
            kind = form.kind,
            accountId = form.accountId,
            notes = form.notes.trim().ifEmpty { null },
            rememberForPayee = form.rememberCategory,
            ledgerPersonName = form.ledgerPerson?.trim()?.takeIf { form.loanForSomeoneElse },
        )
        val id = if (form.transactionId != null) {
            repository.updateExisting(form.transactionId, input)
            form.transactionId
        } else {
            repository.saveNew(input, source, origin, rawTextToStore, parsedContext)
        }
        // Only spending is split; changing the type to anything else clears the shares.
        val shares = if (form.splittable) {
            form.splits.mapNotNull { draft -> draft.amountPaise?.let { SplitShare(draft.name, it) } }.filter { it.name.isNotBlank() }
        } else {
            emptyList()
        }
        if (ledger != null && (shares.isNotEmpty() || form.transactionId != null)) ledger.setSplits(id, shares)
        return id
    }

    // ---- splitting

    fun addSplit() = update { it.copy(splits = it.splits + SplitDraft()) }

    fun removeSplit(index: Int) = update { it.copy(splits = it.splits.filterIndexed { i, _ -> i != index }) }

    fun updateSplit(index: Int, draft: SplitDraft) = update { form ->
        form.copy(splits = form.splits.mapIndexed { i, old -> if (i == index) draft else old })
    }

    /** Everyone, the user included, pays the same; the user takes any odd paise. */
    fun splitEqually() = update { form ->
        val amount = form.amountPaise ?: return@update form
        val people = form.splits.ifEmpty { listOf(SplitDraft()) }
        val each = amount / (people.size + 1)
        form.copy(splits = people.map { it.copy(amountText = Money.toEditable(each)) })
    }

    suspend fun delete() {
        _form.value?.transactionId?.let { repository.deleteTransaction(it) }
    }

    private fun detailsOf(
        source: Source,
        channel: String,
        refNo: String?,
        vpa: String?,
        narration: String?,
        balanceAfter: Long?,
    ): List<Pair<String, String>> = listOfNotNull(
        "Source" to source.label,
        "Paid via" to channel,
        refNo?.let { "Reference" to it },
        vpa?.let { "UPI ID" to it },
        balanceAfter?.let { "Balance after" to Money.formatInr(it) },
        narration?.let { "Bank description" to it },
    )

    private fun nowToMinute(): LocalTime = LocalTime.now().truncatedTo(ChronoUnit.MINUTES)
}
