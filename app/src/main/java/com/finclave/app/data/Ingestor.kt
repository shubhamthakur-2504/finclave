package com.finclave.app.data

import androidx.room.withTransaction
import com.finclave.app.data.db.AliasType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.ParseStatus
import com.finclave.app.data.db.PayeeAliasEntity
import com.finclave.app.data.db.PayeeEntity
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.RawEventEntity
import com.finclave.app.data.db.SeedData
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.KindRules
import com.finclave.app.data.smart.RuleMatcher
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import com.finclave.parsers.Names
import com.finclave.parsers.PARSER_VERSION
import com.finclave.parsers.PayeeTypes
import com.finclave.parsers.ParsedTransaction

/**
 * One sighting of a transaction, from any source, ready to be stored.
 * [categoryId], [kind] and [notes] carry what the user chose on a confirm screen; when they
 * are null the pipeline decides.
 */
data class Candidate(
    val parsed: ParsedTransaction,
    val source: Source,
    val origin: String,
    /** The text this was parsed from. Null only for hand-typed entries. */
    val rawText: String?,
    val dedupKey: String,
    val occurredAt: Long,
    val hasTime: Boolean,
    val accountId: Long? = null,
    val categoryId: Long? = null,
    val kind: TxnKind? = null,
    val notes: String? = null,
    /** True when the user saw and confirmed this (share sheet, manual entry), so it skips the Review Inbox. */
    val reviewed: Boolean = false,
)

data class IngestSummary(
    val added: Int,
    val updated: Int,
    val unchanged: Int,
    val lastTransactionId: Long?,
    /** Already-saved transactions that had no payee and got one from this import. */
    val namesAdded: Int = 0,
)

/**
 * The single entry point for storing transactions:
 *
 *     text or row -> parser -> Candidate -> ingest (upsert by dedup key)
 *
 * Statement import, share and manual entry all end here, and notification capture will too.
 * Ingesting the same thing twice changes nothing; a second sighting from another source only
 * fills in what the first one was missing.
 */
class Ingestor(
    private val db: FinClaveDatabase,
    private val onChange: ChangeListener = ChangeListener {},
    /** The user's own name(s): a payment "from" or "to" them is their own money moving. */
    private val ownerNames: () -> Set<String> = { emptySet() },
) {

    private val transactions = db.transactionDao()
    private val payees = db.payeeDao()
    private val categories = db.categoryDao()
    private val rawEvents = db.rawEventDao()

    suspend fun ingest(candidates: List<Candidate>): IngestSummary = db.withTransaction {
        var added = 0
        var updated = 0
        var unchanged = 0
        var namesAdded = 0
        var lastId: Long? = null
        val now = System.currentTimeMillis()
        val bankChargesId = categories.findByName(SeedData.BANK_CHARGES)?.id
        val interestId = categories.findByName(SeedData.INTEREST)?.id
        val rules = db.ruleDao().getAll()

        val owners = ownerNames()
        for (original in candidates) {
            // "Credited ... from Mr SHUBHAM KAILASH THAKUR": the user's own money from another account.
            val fromSelf = original.parsed.payeeName?.let { name -> owners.any { Names.isSamePerson(name, it) } } == true
            val candidate = if (fromSelf) {
                original.copy(parsed = original.parsed.copy(payeeName = null), kind = original.kind ?: TxnKind.TRANSFER)
            } else {
                original
            }
            val parsed = candidate.parsed
            val existing = transactions.findByDedupKey(candidate.dedupKey)
            // The same payment already has a payee: this source's name for it is another spelling of
            // that payee, not a new one (PhonePe's "JIO" for the payment already filed under MyJio).
            val payee = existing?.payeeId?.let { payees.getById(it) }?.also { known -> addAliases(known, parsed.payeeName, parsed.vpa) }
                ?: resolvePayee(parsed.payeeName, parsed.vpa, now, parsed.payeeIsBusiness == true)
            val ruleText = RuleMatcher.text(parsed.payeeName, payee?.displayName, parsed.vpa, parsed.narration, candidate.notes)
            // Most specific first: what the user chose here, then what they said about this payee,
            // then their text rules, then what the bank's own wording makes certain.
            val categoryId = candidate.categoryId
                ?: payee?.defaultCategoryId
                ?: RuleMatcher.categoryFor(rules, ruleText, parsed.direction)
                ?: when {
                    parsed.channel == Channel.CHARGES && parsed.direction == Direction.DEBIT -> bankChargesId
                    parsed.channel == Channel.INTEREST && parsed.direction == Direction.CREDIT -> interestId
                    else -> null
                }
            val kind = candidate.kind
                ?: KindRules.forDirection(payee?.defaultKind, parsed.direction)
                ?: RuleMatcher.kindFor(rules, ruleText, parsed.direction)
                ?: defaultKind(parsed)

            val transactionId: Long
            if (existing == null) {
                transactionId = transactions.insert(
                    TransactionEntity(
                        amountPaise = parsed.amountPaise,
                        occurredAt = candidate.occurredAt,
                        hasTime = candidate.hasTime,
                        direction = parsed.direction,
                        channel = parsed.channel,
                        accountId = candidate.accountId,
                        payeeId = payee?.id,
                        vpa = parsed.vpa,
                        rawPayeeName = parsed.payeeName,
                        refNo = parsed.refNo,
                        source = candidate.source,
                        categoryId = categoryId,
                        kind = kind,
                        balanceAfterPaise = parsed.balanceAfterPaise,
                        narration = parsed.narration,
                        notes = candidate.notes ?: parsed.note,
                        dedupKey = candidate.dedupKey,
                        createdAt = now,
                        updatedAt = now,
                        reviewed = candidate.reviewed,
                    ),
                )
                added++
            } else {
                transactionId = existing.id
                // A row the user deleted stays deleted, and nothing the user may have edited is overwritten.
                val enriched = if (existing.isDeleted) existing else enrich(existing, candidate, payee?.id, categoryId)
                if (enriched == existing) {
                    unchanged++
                    lastId = transactionId
                    continue
                }
                transactions.update(enriched.copy(updatedAt = now))
                updated++
                if (existing.payeeId == null && enriched.payeeId != null) namesAdded++
            }
            lastId = transactionId

            if (candidate.rawText != null) {
                rawEvents.insert(
                    RawEventEntity(
                        source = candidate.source,
                        origin = candidate.origin,
                        receivedAt = now,
                        rawText = candidate.rawText,
                        parseStatus = ParseStatus.PARSED,
                        parserVersion = PARSER_VERSION,
                        transactionId = transactionId,
                    ),
                )
            }
        }
        IngestSummary(added, updated, unchanged, lastId, namesAdded)
    }.also { if (it.added + it.updated > 0) onChange.onDataChanged() }

    /** Keeps text that could not be parsed, so the parser can be improved against it later. */
    suspend fun recordUnparsed(source: Source, origin: String, rawText: String) {
        rawEvents.insert(
            RawEventEntity(
                source = source,
                origin = origin,
                receivedAt = System.currentTimeMillis(),
                rawText = rawText,
                parseStatus = ParseStatus.FAILED,
                parserVersion = PARSER_VERSION,
            ),
        )
    }

    /** A later sighting may only fill gaps the earlier one left. */
    private fun enrich(existing: TransactionEntity, candidate: Candidate, payeeId: Long?, categoryId: Long?): TransactionEntity {
        val parsed = candidate.parsed
        val gainsTime = !existing.hasTime && candidate.hasTime
        return existing.copy(
            occurredAt = if (gainsTime) candidate.occurredAt else existing.occurredAt,
            hasTime = existing.hasTime || candidate.hasTime,
            accountId = existing.accountId ?: candidate.accountId,
            payeeId = existing.payeeId ?: payeeId,
            vpa = existing.vpa ?: parsed.vpa,
            rawPayeeName = existing.rawPayeeName ?: parsed.payeeName,
            refNo = existing.refNo ?: parsed.refNo,
            categoryId = existing.categoryId ?: categoryId,
            balanceAfterPaise = existing.balanceAfterPaise ?: parsed.balanceAfterPaise,
            narration = existing.narration ?: parsed.narration,
        )
    }

    /**
     * Finds the payee a name/UPI ID belongs to, creating one if this is the first sighting.
     * A UPI ID identifies a payee exactly; a name is the fallback when no UPI ID is known.
     */
    suspend fun resolvePayee(name: String?, vpa: String?, now: Long, knownBusiness: Boolean = false): PayeeEntity? {
        val vpaKey = vpa?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val nameKey = name?.let(Names::normalize)?.takeIf { it.length >= 2 }
        if (vpaKey == null && nameKey == null) return null

        var payee = vpaKey?.let { payees.findByAlias(AliasType.VPA, it) }
            ?: nameKey?.let { payees.findByAlias(AliasType.NAME, it) }
        if (payee == null) {
            val displayName = if (nameKey != null) Names.display(name!!) else Names.fromVpa(vpaKey!!)
            val type = if (knownBusiness || PayeeTypes.isLikelyBusiness(name, vpaKey)) PayeeType.BUSINESS else PayeeType.PERSON
            // A contact saved as "Papa" or "Di" (UPI apps show the user's own contact names) is family.
            val group = if (PayeeTypes.looksLikeFamily(name)) FAMILY_GROUP else null
            val created = PayeeEntity(displayName = displayName, createdAt = now, type = type, group = group)
            payee = created.copy(id = payees.insert(created))
        }
        // Remember every spelling and UPI ID this payee has been seen under.
        vpaKey?.let { payees.insertAlias(PayeeAliasEntity(payeeId = payee.id, type = AliasType.VPA, value = it)) }
        nameKey?.let { payees.insertAlias(PayeeAliasEntity(payeeId = payee.id, type = AliasType.NAME, value = it)) }
        return payee
    }

    private suspend fun addAliases(payee: PayeeEntity, name: String?, vpa: String?) {
        vpa?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { payees.insertAlias(PayeeAliasEntity(payeeId = payee.id, type = AliasType.VPA, value = it)) }
        name?.let(Names::normalize)?.takeIf { it.length >= 2 }?.let { payees.insertAlias(PayeeAliasEntity(payeeId = payee.id, type = AliasType.NAME, value = it)) }
    }

    companion object {
        const val FAMILY_GROUP = "Family"

        /** What a transaction most likely means before the user has said anything about it. */
        fun defaultKind(parsed: ParsedTransaction): TxnKind = when {
            parsed.direction == Direction.CREDIT && parsed.isReversal -> TxnKind.REFUND
            // Cash taken out of an ATM is still yours; it becomes spending when it is spent.
            parsed.direction == Direction.DEBIT && parsed.channel == Channel.ATM -> TxnKind.TRANSFER
            parsed.direction == Direction.DEBIT -> TxnKind.SPEND
            else -> TxnKind.INCOME
        }
    }
}
