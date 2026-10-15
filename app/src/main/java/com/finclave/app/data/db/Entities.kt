package com.finclave.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction

enum class AccountType { BANK, CREDIT_CARD, CASH, WALLET }

enum class CategoryType { ESSENTIAL, DISCRETIONARY, BILL, INCOME, BANK_CHARGE, OTHER }

/**
 * What a movement of money *means*, independent of its direction. Only SPEND, INCOME and
 * REFUND enter the spend/income totals; the rest are logged but kept out of them.
 */
enum class TxnKind { SPEND, INCOME, TRANSFER, LOAN_GIVEN, LOAN_REPAID, GIFT, INVESTMENT, REFUND, REVERSED }

/** How a transaction reached the app. NOTIFICATION arrives with the automation phase. */
enum class Source { STATEMENT, SHARE, MANUAL, NOTIFICATION }

enum class AliasType { VPA, NAME }

enum class ParseStatus { PARSED, FAILED }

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
)

/** A transaction joined with the names needed to show it in a list. */
data class TxnRow(
    @androidx.room.Embedded val txn: TransactionEntity,
    @ColumnInfo(name = "payee_name") val payeeName: String?,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "category_icon") val categoryIcon: String?,
    @ColumnInfo(name = "account_name") val accountName: String?,
)
