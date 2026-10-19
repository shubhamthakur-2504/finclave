package com.finclave.app.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.finclave.app.data.Candidate
import com.finclave.app.data.IngestSummary
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountEntity
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.Source
import com.finclave.app.security.Prefs
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.Money
import com.finclave.parsers.ParsedTransaction
import com.finclave.parsers.statement.StatementException
import com.finclave.parsers.statement.StatementFiles
import com.finclave.parsers.statement.StatementParser
import com.finclave.parsers.statement.StatementResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** A parsed statement, shown to the user before anything is written. */
data class StatementPreview(
    val fileName: String,
    val result: StatementResult,
    val accounts: List<AccountEntity>,
    /** The existing account this statement appears to belong to, by its last four digits. */
    val matchedAccountId: Long?,
    val suggestedAccountName: String,
)

sealed interface AccountTarget {
    data class Existing(val accountId: Long) : AccountTarget
    data class New(val name: String) : AccountTarget
}

class StatementImporter(
    private val context: Context,
    private val repository: Repository,
    private val ingestor: Ingestor,
    private val prefs: Prefs? = null,
) {

    /** Reads and parses the file. Throws [StatementException] with a message fit to show the user. */
    suspend fun preview(uri: Uri): StatementPreview = withContext(Dispatchers.IO) {
        val fileName = displayName(uri)
        val bytes = readBytes(uri)
        val result = StatementParser.parse(StatementFiles.readTable(bytes), fileName)
        if (result.transactions.isEmpty()) {
            throw StatementException(
                StatementException.Reason.NO_TRANSACTION_TABLE,
                "The transaction table was found, but it has no rows that could be read.",
            )
        }
        val accounts = repository.getAccounts().filter { it.type == AccountType.BANK || it.type == AccountType.CREDIT_CARD }
        val matched = result.accountLast4?.let { last4 -> accounts.firstOrNull { it.last4 == last4 } }
        // A UPI app's history is money in and out of a bank account, so it is saved there, not in a "PhonePe" account.
        val suggested = listOfNotNull(result.bankName ?: "Bank account", result.accountLast4?.let { "··$it" }).joinToString(" ")
        StatementPreview(fileName, result, accounts, matched?.id, suggested)
    }

    suspend fun import(preview: StatementPreview, target: AccountTarget): IngestSummary = withContext(Dispatchers.IO) {
        val result = preview.result
        val accountId = when (target) {
            is AccountTarget.Existing -> target.accountId
            is AccountTarget.New -> repository.addAccount(target.name, AccountType.BANK, result.bankName, result.accountLast4)
        }
        val keys = DedupKeys.forStatement(accountId.toString(), result.transactions)
        var day: LocalDate? = null
        var positionInDay = 0
        val candidates = result.transactions.mapIndexed { index, txn ->
            val date = txn.date!!
            if (date == day) positionInDay++ else positionInDay = 0
            day = date
            Candidate(
                parsed = txn,
                source = Source.STATEMENT,
                origin = preview.fileName,
                rawText = rawRow(txn),
                dedupKey = keys[index],
                occurredAt = Timestamps.ofStatementRow(date, txn.time, positionInDay),
                hasTime = txn.time != null,
                accountId = accountId,
            )
        }
        // The holder's name, so a later SMS "credited ... from <you>" is recognised as your own money.
        prefs?.addOwnerNames(result.holderNames)
        val summary = ingestor.ingest(candidates)
        val closing = result.closingBalancePaise
        val lastDate = result.transactions.last().date
        if (closing != null && lastDate != null) {
            repository.updateAccountBalance(accountId, closing, Timestamps.of(lastDate.plusDays(1), java.time.LocalTime.MIDNIGHT) - 1)
        }
        summary
    }

    /** The statement row in a fixed column order, so it can be parsed again without the original file. */
    private fun rawRow(txn: ParsedTransaction): String = listOf(
        txn.date.toString(),
        txn.narration.orEmpty(),
        txn.refNo.orEmpty(),
        txn.direction.name,
        Money.toEditable(txn.amountPaise),
        txn.balanceAfterPaise?.let(Money::toEditable).orEmpty(),
    ).joinToString("\t")

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { return it }
        }
        return uri.lastPathSegment ?: "statement"
    }

    private fun readBytes(uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw StatementException(StatementException.Reason.UNREADABLE_FILE, "The file couldn't be opened.")
        input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_FILE_BYTES) {
                    throw StatementException(StatementException.Reason.UNREADABLE_FILE, "This file is too large to be a statement.")
                }
            }
            return out.toByteArray()
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 25 * 1024 * 1024
    }
}
