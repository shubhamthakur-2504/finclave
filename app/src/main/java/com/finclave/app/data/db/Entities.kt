package com.finclave.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction

enum class AccountType { BANK, CREDIT_CARD, CASH, WALLET }

/**
 * Whose account it is. One phone number often gets SMS for several accounts (a parent's linked
 * to the same number); only MINE are recorded. An account first seen in a message is UNKNOWN
 * until the user answers, and its messages wait in raw_events (HELD) until then.
 */
enum class AccountOwnership { MINE, NOT_MINE, UNKNOWN }

enum class CategoryType { ESSENTIAL, DISCRETIONARY, BILL, INCOME, BANK_CHARGE, OTHER }

/**
 * What a movement of money *means*, independent of its direction. Only SPEND, INCOME and
 * REFUND enter the spend/income totals; the rest are logged but kept out of them.
 */
enum class TxnKind {
    SPEND, INCOME, TRANSFER, LOAN_GIVEN, LOAN_REPAID, GIFT, INVESTMENT, REFUND, REVERSED,

    /** Money in that the user owes back (someone lent it to them). */
    BORROWED,

    /** Money out paying back what the user borrowed. */
    REPAID_BY_ME,
}

/** A manual change to what someone owes, outside any transaction. */
enum class LedgerEntryKind {
    /** Owed from before the user started using the app. */
    OPENING,

    /** Let go: the rest of a loan becomes a gift. */
    FORGIVEN,

    /** Any other correction ("we settled ₹200 in cash"). */
    ADJUSTMENT,
}

/** How a transaction reached the app. NOTIFICATION arrives with the automation phase. */
enum class Source { STATEMENT, SHARE, MANUAL, NOTIFICATION }

enum class AliasType { VPA, NAME }

/**
 * A business is paid for the same thing every time, so its category can be remembered. A person
 * can be paid for anything (groceries today, a loan tomorrow), so by default each payment is asked.
 */
enum class PayeeType { PERSON, BUSINESS }

/** HELD: a message for an account the user hasn't yet said is theirs; recorded or deleted once they answer. */
enum class ParseStatus { PARSED, FAILED, HELD }

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: AccountType,
    @ColumnInfo(name = "bank_name") val bankName: String? = null,
    val last4: String? = null,
    @ColumnInfo(name = "balance_paise") val balancePaise: Long? = null,
    @ColumnInfo(name = "balance_as_of") val balanceAsOf: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(defaultValue = "'MINE'") val ownership: AccountOwnership = AccountOwnership.MINE,
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: CategoryType,
    /** An emoji shown next to the name. */
    val icon: String,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
)

@Entity(
    tableName = "payees",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["default_category_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("default_category_id")],
)
data class PayeeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "display_name") val displayName: String,
    /** Applied to new transactions from this payee, so a payee is only ever categorised once. */
    @ColumnInfo(name = "default_category_id") val defaultCategoryId: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /**
     * What payments with this payee usually mean, when it isn't plain spending or income, e.g.
     * lending to a sister. Stored as the money-out kind and mirrored for money in; see
     * [com.finclave.app.data.KindRules.forDirection].
     */
    @ColumnInfo(name = "default_kind") val defaultKind: TxnKind? = null,
    @ColumnInfo(name = "payee_type") val type: PayeeType = PayeeType.PERSON,
    /**
     * Who they are to the user ("Family", "Friends", "Work"), kept apart from the category, which
     * says what a payment was for: groceries bought through a brother are still groceries.
     */
    @ColumnInfo(name = "payee_group") val group: String? = null,
)

/** One real payee is seen under several UPI IDs and spellings; each is an alias pointing at it. */
@Entity(
    tableName = "payee_aliases",
    foreignKeys = [
        ForeignKey(entity = PayeeEntity::class, parentColumns = ["id"], childColumns = ["payee_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("payee_id"), Index(value = ["type", "value"], unique = true)],
)
data class PayeeAliasEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "payee_id") val payeeId: Long,
    val type: AliasType,
    /** Normalised: lower-case for a VPA, [com.finclave.parsers.Names.normalize] for a name. */
    val value: String,
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["account_id"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = PayeeEntity::class, parentColumns = ["id"], childColumns = ["payee_id"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [
        Index(value = ["dedup_key"], unique = true),
        Index("occurred_at"),
        Index("account_id"),
        Index("payee_id"),
        Index("category_id"),
        Index("ledger_payee_id"),
    ],
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    /** Epoch millis. When [hasTime] is false only the calendar day is real. */
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "has_time") val hasTime: Boolean,
    val direction: Direction,
    val channel: Channel,
    @ColumnInfo(name = "account_id") val accountId: Long? = null,
    @ColumnInfo(name = "payee_id") val payeeId: Long? = null,
    val vpa: String? = null,
    @ColumnInfo(name = "raw_payee_name") val rawPayeeName: String? = null,
    @ColumnInfo(name = "ref_no") val refNo: String? = null,
    val source: Source,
    @ColumnInfo(name = "category_id") val categoryId: Long? = null,
    val kind: TxnKind,
    @ColumnInfo(name = "balance_after_paise") val balanceAfterPaise: Long? = null,
    /** The bank's own description of the transaction, when one exists. */
    val narration: String? = null,
    val notes: String? = null,
    /** Identity of the real-world transaction across sources; see [com.finclave.parsers.DedupKeys]. */
    @ColumnInfo(name = "dedup_key") val dedupKey: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** Soft delete: a deleted transaction must not come back when its statement is imported again. */
    @ColumnInfo(name = "is_deleted") val isDeleted: Boolean = false,
    /**
     * True once the user has confirmed or corrected this transaction (anywhere in the app).
     * Unreviewed transactions are what the Review Inbox works through.
     */
    @ColumnInfo(defaultValue = "0") val reviewed: Boolean = false,
    /** The other half of a transfer between the user's own accounts. */
    @ColumnInfo(name = "linked_txn_id") val linkedTxnId: Long? = null,
    /**
     * How much of this payment was for other people (sum of its [SplitEntity] rows). Only the
     * rest counts as the user's spending; the split part is owed back to them.
     */
    @ColumnInfo(name = "split_paise", defaultValue = "0") val splitPaise: Long = 0,
    /**
     * For a loan or repayment: the person it is owed by or to, when that isn't who the money went
     * to or came from. A phone recharge paid to Jio for Sumit is a loan to Sumit; a cousin paying
     * back her brother's loan is his repayment. Null means the payee. No foreign key (adding one
     * means rebuilding the table): merging payees moves it, and payees are only deleted by a merge.
     */
    @ColumnInfo(name = "ledger_payee_id") val ledgerPayeeId: Long? = null,
)

/** "₹300 of this dinner was Rahul's": a share of a payment the user made that someone owes back. */
@Entity(
    tableName = "splits",
    foreignKeys = [
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = PayeeEntity::class, parentColumns = ["id"], childColumns = ["payee_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("transaction_id"), Index("payee_id")],
)
data class SplitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "payee_id") val payeeId: Long,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * A change to what someone owes that no bank transaction shows. Positive: they owe the user
 * more; negative: they owe less (or the user owes them).
 */
@Entity(
    tableName = "ledger_entries",
    foreignKeys = [
        ForeignKey(entity = PayeeEntity::class, parentColumns = ["id"], childColumns = ["payee_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("payee_id")],
)
data class LedgerEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "payee_id") val payeeId: Long,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    val kind: LedgerEntryKind,
    val note: String? = null,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** One person's running balance. Positive: they owe the user; negative: the user owes them. */
data class PersonBalance(
    @ColumnInfo(name = "payee_id") val payeeId: Long,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "payee_group") val group: String?,
    @ColumnInfo(name = "balance_paise") val balancePaise: Long,
    @ColumnInfo(name = "last_at") val lastAt: Long?,
)

/** A split as shown on a person's page: the share and the payment it came from. */
data class SplitLine(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "payee_name") val paidTo: String?,
    val notes: String?,
)

/**
 * "When the description contains <pattern>, it's <category> / <kind>." For transactions that
 * have no stable payee: auto-debits, bank charges, card merchants, cheques.
 * Payee-level defaults live on [PayeeEntity]; both show up together on the Rules screen.
 */
@Entity(
    tableName = "rules",
    foreignKeys = [
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["set_category_id"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("set_category_id")],
)
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Looked for, ignoring case, in the payee name, UPI ID, bank description and note. */
    val pattern: String,
    /** Only money out, only money in, or either when null. */
    val direction: Direction? = null,
    @ColumnInfo(name = "set_category_id") val setCategoryId: Long? = null,
    @ColumnInfo(name = "set_kind") val setKind: TxnKind? = null,
    /** Lower runs first; the first matching rule decides. */
    val priority: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * A soft monthly limit for one category. Nothing is blocked: the user is told at 80% and again at
 * 100% of it, once each per month.
 */
@Entity(
    tableName = "budgets",
    foreignKeys = [
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.CASCADE),
    ],
)
data class BudgetEntity(
    @PrimaryKey @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "monthly_limit_paise") val monthlyLimitPaise: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** A suggestion the user said no to ("not a transfer", "not Ramesh"), so it is never asked again. */
@Entity(tableName = "dismissed_suggestions")
data class DismissedSuggestionEntity(
    @PrimaryKey val key: String,
    @ColumnInfo(name = "dismissed_at") val dismissedAt: Long,
)

/**
 * The text a transaction was parsed from, kept verbatim. When a parser is fixed, these can be
 * parsed again; when a parse fails, this is the sample needed to fix it.
 */
@Entity(
    tableName = "raw_events",
    foreignKeys = [
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("transaction_id")],
)
data class RawEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: Source,
    /** Where it came from: a statement file name, "share:text", "share:image". */
    val origin: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    @ColumnInfo(name = "raw_text") val rawText: String,
    @ColumnInfo(name = "parse_status") val parseStatus: ParseStatus,
    @ColumnInfo(name = "parser_version") val parserVersion: Int,
    @ColumnInfo(name = "transaction_id") val transactionId: Long? = null,
    /** For a HELD message: the account it is waiting on. */
    @ColumnInfo(name = "held_account_id") val heldAccountId: Long? = null,
)

/** Messages waiting on one account's "is this yours?" answer. */
data class HeldSummary(
    @ColumnInfo(name = "account_id") val accountId: Long,
    val count: Int,
    @ColumnInfo(name = "last_at") val lastAt: Long,
)

/** The slice of a transaction the suggestion engine needs. */
data class HistoryRow(
    val id: Long,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    val direction: Direction,
    val kind: TxnKind,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    @ColumnInfo(name = "payee_id") val payeeId: Long?,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
)

/** A money-out row as the repeat-payment finder sees it. */
data class SeriesRow(
    val id: Long,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "payee_id") val payeeId: Long?,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    val channel: com.finclave.parsers.Channel,
    val narration: String?,
    val reviewed: Boolean,
)

data class TransferCandidate(
    @ColumnInfo(name = "debit_id") val debitId: Long,
    @ColumnInfo(name = "credit_id") val creditId: Long,
)

/** A payee with what's known about them, for the Payees screen. */
data class PayeeSummary(
    @androidx.room.Embedded val payee: PayeeEntity,
    @ColumnInfo(name = "txn_count") val txnCount: Int,
    @ColumnInfo(name = "spent_paise") val spentPaise: Long,
    @ColumnInfo(name = "received_paise") val receivedPaise: Long,
    @ColumnInfo(name = "last_at") val lastAt: Long?,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "category_icon") val categoryIcon: String?,
)

/** A transaction joined with the names needed to show it in a list. */
data class TxnRow(
    @androidx.room.Embedded val txn: TransactionEntity,
    @ColumnInfo(name = "payee_name") val payeeName: String?,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "category_icon") val categoryIcon: String?,
    @ColumnInfo(name = "account_name") val accountName: String?,
    @ColumnInfo(name = "payee_type") val payeeType: PayeeType? = null,
)
