package com.finclave.app.capture

import androidx.room.withTransaction
import com.finclave.app.data.Candidate
import com.finclave.app.data.ChangeListener
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountOwnership
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.ParseStatus
import com.finclave.app.data.db.RawEventEntity
import com.finclave.app.data.db.Source
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.PARSER_VERSION
import com.finclave.parsers.ParseWarning
import com.finclave.parsers.ParsedTransaction
import com.finclave.parsers.text.BankAlertParser
import com.finclave.parsers.text.SmsSenders
import com.finclave.parsers.text.TextParsers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalTime

/** Where a captured message came from. The prefix of a raw event's origin ("sms:JM-CENTBK-S"). */
enum class CaptureSource(val prefix: String) {
    /** A bank SMS, read from the SMS app's notification. */
    SMS("sms"),

    /** A UPI app's own notification ("Paid ₹299 to MyJio"). */
    UPI_APP("app"),
}

sealed interface CaptureOutcome {
    data class Saved(val transactionId: Long, val isNew: Boolean) : CaptureOutcome

    /** For an account the user hasn't said is theirs yet; waits for the answer. */
    data class Held(val accountId: Long) : CaptureOutcome

    /** For an account the user said isn't theirs. Nothing was stored. */
    data object NotMine : CaptureOutcome

    /** The same message seen again (notifications are re-posted as new SMS arrive). */
    data object AlreadySeen : CaptureOutcome

    /** An OTP, promotion, reminder, failed payment or chat. */
    data object NotATransaction : CaptureOutcome
}

/** Told when a capture saved or changed a transaction, so it can be shown to the user. */
fun interface CaptureListener {
    suspend fun onCaptured(transactionId: Long, isNew: Boolean)
}

/**
 * Turns one captured message into a transaction. The listener service only extracts text;
 * everything that decides what the text means is here, so it runs the same in tests.
 *
 * A message is recorded only for an account the user calls theirs. A message naming an account
 * not seen before is held, and the Review Inbox asks once whose account it is.
 */
class CaptureProcessor(
    private val db: FinClaveDatabase,
    private val ingestor: Ingestor,
    private val onChange: ChangeListener = ChangeListener {},
    private val listener: CaptureListener = CaptureListener { _, _ -> },
    private val onSourceCaptured: (CaptureSource) -> Unit = {},
) {

    private val accounts = db.accountDao()
    private val rawEvents = db.rawEventDao()
    private val transactions = db.transactionDao()

    /** Messages arrive in bursts (a re-posted conversation); one at a time keeps dedup exact. */
    private val mutex = Mutex()

    suspend fun onMessage(source: CaptureSource, sender: String?, text: String, at: Long): CaptureOutcome = mutex.withLock {
        val clean = text.replace(' ', ' ').trim()
        if (clean.isEmpty()) return CaptureOutcome.NotATransaction
        // Only a real bank sender counts. Anyone can text a perfect copy of a bank SMS; it arrives under
        // their number or contact name and must never become a transaction. Such texts aren't stored either.
        if (source == CaptureSource.SMS && !SmsSenders.isBankSender(sender)) return CaptureOutcome.NotATransaction

        val origin = "${source.prefix}:${sender?.trim().orEmpty()}"
        if (rawEvents.countSame(clean, origin, at - REPOST_WINDOW_MILLIS) > 0) return CaptureOutcome.AlreadySeen

        val parsed = parse(source, clean, at)
        if (parsed == null) {
            // Kept so a missed format can be fixed; anything that doesn't even mention money is not kept.
            if (MONEY.containsMatchIn(clean) && !OTP.containsMatchIn(clean)) {
                rawEvents.insert(
                    RawEventEntity(
                        source = Source.NOTIFICATION, origin = origin, receivedAt = at, rawText = clean,
                        parseStatus = ParseStatus.FAILED, parserVersion = PARSER_VERSION,
                    ),
                )
            }
            return CaptureOutcome.NotATransaction
        }

        val account = accountFor(parsed, sender, clean)
        return when (account?.ownership) {
            AccountOwnership.NOT_MINE -> CaptureOutcome.NotMine
            AccountOwnership.UNKNOWN -> {
                rawEvents.insert(
                    RawEventEntity(
                        source = Source.NOTIFICATION, origin = origin, receivedAt = at, rawText = clean,
                        parseStatus = ParseStatus.HELD, parserVersion = PARSER_VERSION, heldAccountId = account.id,
                    ),
                )
                onChange.onDataChanged()
                CaptureOutcome.Held(account.id)
            }
            else -> record(parsed, account?.id, source, origin, clean, at)
        }
    }

    /**
     * The user's answer to "is this your account?". Yes records every message held for it;
     * no deletes them, and later messages for it are dropped without being stored.
     */
    suspend fun answerAccount(accountId: Long, mine: Boolean) = mutex.withLock {
        val held = rawEvents.held(accountId)
        if (!mine) {
            db.withTransaction {
                accounts.setOwnership(accountId, AccountOwnership.NOT_MINE)
                rawEvents.deleteHeld(accountId)
            }
            onChange.onDataChanged()
            return@withLock
        }
        accounts.setOwnership(accountId, AccountOwnership.MINE)
        for (event in held) {
            val source = CaptureSource.entries.firstOrNull { event.origin.startsWith(it.prefix + ":") } ?: CaptureSource.SMS
            val parsed = parse(source, event.rawText, event.receivedAt)
            if (parsed != null) record(parsed, accountId, source, event.origin, event.rawText, event.receivedAt, notify = false)
            rawEvents.delete(event.id)
        }
        onChange.onDataChanged()
    }

    private fun parse(source: CaptureSource, text: String, at: Long): ParsedTransaction? {
        val receivedAt = Timestamps.dateTime(at)
        // A bank SMS is read only as a bank alert; the looser receipt reader is for UPI apps.
        val parsed = when (source) {
            CaptureSource.SMS -> BankAlertParser.parse(text, receivedAt)
            CaptureSource.UPI_APP -> TextParsers.parse(text, receivedAt)
        } ?: return null
        if (ParseWarning.STATUS_FAILED in parsed.warnings || ParseWarning.STATUS_PENDING in parsed.warnings) return null
        return parsed
    }

    /**
     * The account a message is about, by the last digits it quotes. A number never seen before
     * becomes an account marked UNKNOWN, so the user is asked about it. Without digits, the
     * user's only account at that bank is assumed; with no clear answer, none is.
     */
    private suspend fun accountFor(parsed: ParsedTransaction, sender: String?, text: String): AccountEntity? {
        val bank = SmsSenders.bankOf(sender, text)
        val last4 = parsed.accountLast4
        if (last4 != null) {
            accounts.findByLast4(last4)?.let { return it }
            val card = SmsSenders.isCardAlert(text)
            val created = AccountEntity(
                name = listOfNotNull(bank?.let(::shortBankName) ?: if (card) "Card" else "Account", "··$last4").joinToString(" "),
                type = if (card) AccountType.CREDIT_CARD else AccountType.BANK,
                bankName = bank,
                last4 = last4,
                createdAt = System.currentTimeMillis(),
                ownership = AccountOwnership.UNKNOWN,
            )
            return created.copy(id = accounts.insert(created))
        }
        val mine = accounts.getAll().filter {
            it.ownership == AccountOwnership.MINE && (it.type == AccountType.BANK || it.type == AccountType.CREDIT_CARD)
        }
        val sameBank = if (bank != null) mine.filter { it.bankName == bank } else mine
        return sameBank.singleOrNull()
    }

    private suspend fun record(
        parsed: ParsedTransaction,
        accountId: Long?,
        source: CaptureSource,
        origin: String,
        text: String,
        at: Long,
        notify: Boolean = true,
    ): CaptureOutcome {
        val date = parsed.date ?: Timestamps.dateOf(at)
        val time = parsed.time ?: Timestamps.dateTime(at).toLocalTime().takeIf { date == Timestamps.dateOf(at) }
        val occurredAt = if (time != null) Timestamps.of(date, time) else Timestamps.of(date, LocalTime.NOON)
        val key = dedupKeyFor(parsed, accountId, occurredAt, hasTime = time != null)

        val summary = ingestor.ingest(
            listOf(
                Candidate(
                    parsed = parsed,
                    source = Source.NOTIFICATION,
                    origin = origin,
                    rawText = text,
                    dedupKey = key,
                    occurredAt = occurredAt,
                    hasTime = time != null,
                    accountId = accountId,
                ),
            ),
        )
        onSourceCaptured(source)
        val id = summary.lastTransactionId ?: return CaptureOutcome.AlreadySeen
        val isNew = summary.added > 0
        // Messages caught up on when capture starts are recorded quietly; only fresh ones ask for a tap.
        val fresh = System.currentTimeMillis() - at < NOTIFY_WITHIN_MILLIS
        if (notify && fresh && (isNew || summary.updated > 0)) listener.onCaptured(id, isNew)
        return CaptureOutcome.Saved(id, isNew)
    }

    /**
     * The key that makes this message land on the transaction it belongs to: the bank's
     * reference, or the date + amount + balance its statement row will have. A message with
     * neither (a UPI app notification without a UTR) is matched to a transaction of the same
     * amount within a few minutes; if this message brings the reference, that transaction takes
     * the reference key, so the statement still finds it later.
     */
    private suspend fun dedupKeyFor(parsed: ParsedTransaction, accountId: Long?, occurredAt: Long, hasTime: Boolean): String {
        val own = DedupKeys.forSingle(accountId?.toString() ?: "none", parsed)
        if (transactions.findByDedupKey(own) != null || !hasTime) return own
        val nearby = transactions.near(
            parsed.amountPaise, parsed.direction, occurredAt, occurredAt - MATCH_WINDOW_MILLIS, occurredAt + MATCH_WINDOW_MILLIS,
        ).firstOrNull { other ->
            other.hasTime &&
                (other.refNo == null || parsed.refNo == null || other.refNo == parsed.refNo) &&
                (other.accountId == null || accountId == null || other.accountId == accountId)
        } ?: return own
        if (DedupKeys.hasNetworkReference(parsed) && !nearby.dedupKey.startsWith("ref:")) {
            transactions.setDedupKey(nearby.id, own)
            return own
        }
        return nearby.dedupKey
    }

    private fun shortBankName(bank: String): String = when (bank) {
        "State Bank of India" -> "SBI"
        "Central Bank of India" -> "Central Bank"
        "Punjab National Bank" -> "PNB"
        "Kotak Mahindra Bank" -> "Kotak"
        else -> bank.removeSuffix(" Bank")
    }

    private companion object {
        const val REPOST_WINDOW_MILLIS = 3L * 24 * 60 * 60 * 1000
        const val MATCH_WINDOW_MILLIS = 20L * 60 * 1000
        const val NOTIFY_WITHIN_MILLIS = 2L * 60 * 60 * 1000
        val MONEY = Regex("""(?i)₹|\bRs\.?\s*\d|\bINR\b""")
        val OTP = Regex("""(?i)\bOTP\b|one[- ]time password|verification code""")
    }
}
