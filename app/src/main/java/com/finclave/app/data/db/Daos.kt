package com.finclave.app.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.finclave.parsers.Direction
import kotlinx.coroutines.flow.Flow

private const val ROW_SELECT = """
    SELECT t.*, p.display_name AS payee_name, p.payee_type AS payee_type, c.name AS category_name, c.icon AS category_icon, a.name AS account_name
    FROM transactions t
    LEFT JOIN payees p ON p.id = t.payee_id
    LEFT JOIN categories c ON c.id = t.category_id
    LEFT JOIN accounts a ON a.id = t.account_id
    WHERE t.is_deleted = 0
"""


private const val BALANCE_SELECT = """
    SELECT p.id AS payee_id, p.display_name AS display_name, p.payee_group AS payee_group,
      COALESCE((SELECT SUM(CASE
          WHEN t.kind = 'LOAN_GIVEN' AND t.direction = 'DEBIT' THEN t.amount_paise
          WHEN t.kind = 'LOAN_REPAID' AND t.direction = 'CREDIT' THEN -t.amount_paise
          WHEN t.kind = 'BORROWED' AND t.direction = 'CREDIT' THEN -t.amount_paise
          WHEN t.kind = 'REPAID_BY_ME' AND t.direction = 'DEBIT' THEN t.amount_paise
          ELSE 0 END) FROM transactions t WHERE COALESCE(t.ledger_payee_id, t.payee_id) = p.id AND t.is_deleted = 0), 0)
      + COALESCE((SELECT SUM(s.amount_paise) FROM splits s JOIN transactions t ON t.id = s.transaction_id
          WHERE s.payee_id = p.id AND t.is_deleted = 0), 0)
      + COALESCE((SELECT SUM(l.amount_paise) FROM ledger_entries l WHERE l.payee_id = p.id), 0) AS balance_paise,
      MAX(
        COALESCE((SELECT MAX(t.occurred_at) FROM transactions t WHERE COALESCE(t.ledger_payee_id, t.payee_id) = p.id AND t.is_deleted = 0
          AND t.kind IN ('LOAN_GIVEN', 'LOAN_REPAID', 'BORROWED', 'REPAID_BY_ME')), 0),
        COALESCE((SELECT MAX(t.occurred_at) FROM splits s JOIN transactions t ON t.id = s.transaction_id WHERE s.payee_id = p.id), 0),
        COALESCE((SELECT MAX(l.occurred_at) FROM ledger_entries l WHERE l.payee_id = p.id), 0)
      ) AS last_at
    FROM payees p
"""

@Dao
interface TransactionDao {

    @Query("$ROW_SELECT AND t.occurred_at >= :from AND t.occurred_at < :to ORDER BY t.occurred_at DESC, t.id DESC")
    fun observeRange(from: Long, to: Long): Flow<List<TxnRow>>

    /**
     * [pattern] is a LIKE pattern, e.g. "%ramesh%"; [amountPaise] also finds that exact amount
     * ("40" finds every ₹40), or -1 for none. Searches every period, newest first.
     */
    @Query(
        """$ROW_SELECT AND (
            t.amount_paise = :amountPaise OR
            p.display_name LIKE :pattern ESCAPE '\' OR t.raw_payee_name LIKE :pattern ESCAPE '\' OR
            t.narration LIKE :pattern ESCAPE '\' OR t.notes LIKE :pattern ESCAPE '\' OR
            t.vpa LIKE :pattern ESCAPE '\' OR t.ref_no LIKE :pattern ESCAPE '\' OR c.name LIKE :pattern ESCAPE '\'
        ) ORDER BY t.occurred_at DESC, t.id DESC LIMIT :limit""",
    )
    fun observeSearch(pattern: String, amountPaise: Long, limit: Int): Flow<List<TxnRow>>

    @Query("$ROW_SELECT AND t.occurred_at >= :from AND t.occurred_at < :to ORDER BY t.occurred_at DESC, t.id DESC")
    suspend fun getRange(from: Long, to: Long): List<TxnRow>

    /** Everything, oldest first, for export. */
    @Query("$ROW_SELECT ORDER BY t.occurred_at, t.id")
    suspend fun getAllRows(): List<TxnRow>

    /** One account's transactions in a period (and ones with no account), deleted included, for comparing with its statement. */
    @Query(
        """SELECT * FROM transactions WHERE occurred_at >= :from AND occurred_at < :to
           AND (account_id = :accountId OR account_id IS NULL) ORDER BY occurred_at""",
    )
    suspend fun forReconcile(accountId: Long, from: Long, to: Long): List<TransactionEntity>

    @Query("SELECT dedup_key FROM transactions WHERE dedup_key IN (:keys)")
    suspend fun existingKeys(keys: List<String>): List<String>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getById(id: Long): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE dedup_key = :key")
    suspend fun findByDedupKey(key: String): TransactionEntity?

    @Query("SELECT MAX(occurred_at) FROM transactions WHERE is_deleted = 0")
    suspend fun latestOccurredAt(): Long?

    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM transactions WHERE payee_id = :payeeId AND category_id IS NULL AND is_deleted = 0 AND id != :exceptId")
    suspend fun countUncategorizedForPayee(payeeId: Long, exceptId: Long): Int

    @Query("UPDATE transactions SET category_id = :categoryId, updated_at = :now WHERE payee_id = :payeeId AND category_id IS NULL AND is_deleted = 0")
    suspend fun categorizeUncategorizedForPayee(payeeId: Long, categoryId: Long, now: Long): Int

    @Query("UPDATE transactions SET category_id = :categoryId, reviewed = 1, updated_at = :now WHERE id = :id")
    suspend fun setCategory(id: Long, categoryId: Long?, now: Long)

    // ---- review inbox

    @Query("$ROW_SELECT AND t.reviewed = 0 ORDER BY t.occurred_at DESC, t.id DESC")
    fun observeUnreviewed(): Flow<List<TxnRow>>

    @Query("$ROW_SELECT AND t.reviewed = 0 ORDER BY t.occurred_at DESC, t.id DESC")
    suspend fun getUnreviewed(): List<TxnRow>

    @Query("$ROW_SELECT AND t.payee_id = :payeeId ORDER BY t.occurred_at DESC, t.id DESC LIMIT :limit")
    fun observeForPayee(payeeId: Long, limit: Int): Flow<List<TxnRow>>

    /** What the suggestion engine learns from. */
    @Query(
        """SELECT id, amount_paise, direction, kind, category_id, payee_id, occurred_at FROM transactions
           WHERE is_deleted = 0 AND occurred_at >= :since""",
    )
    suspend fun history(since: Long): List<HistoryRow>

    /**
     * Money leaving one of the user's accounts and the same amount arriving in another soon
     * after: probably a transfer between their own accounts.
     */
    @Query(
        """SELECT d.id AS debit_id, c.id AS credit_id FROM transactions d
           JOIN transactions c ON c.amount_paise = d.amount_paise AND c.account_id != d.account_id
           WHERE d.direction = 'DEBIT' AND c.direction = 'CREDIT'
             AND d.is_deleted = 0 AND c.is_deleted = 0
             AND d.account_id IS NOT NULL AND c.account_id IS NOT NULL
             AND d.linked_txn_id IS NULL AND c.linked_txn_id IS NULL
             AND d.kind NOT IN ('TRANSFER', 'REVERSED') AND c.kind NOT IN ('TRANSFER', 'REVERSED')
             AND (d.reviewed = 0 OR c.reviewed = 0)
             AND ABS(c.occurred_at - d.occurred_at) <= :windowMillis
           ORDER BY d.occurred_at DESC LIMIT 100""",
    )
    suspend fun transferCandidates(windowMillis: Long): List<TransferCandidate>

    @Query("UPDATE transactions SET reviewed = 1, updated_at = :now WHERE id IN (:ids)")
    suspend fun markReviewed(ids: List<Long>, now: Long)

    @Query("UPDATE transactions SET category_id = :categoryId, kind = :kind, reviewed = 1, updated_at = :now WHERE id IN (:ids)")
    suspend fun classify(ids: List<Long>, categoryId: Long?, kind: TxnKind, now: Long)

    @Query(
        """UPDATE transactions SET kind = 'TRANSFER', category_id = NULL, linked_txn_id = :otherId, reviewed = 1, updated_at = :now
           WHERE id = :id""",
    )
    suspend fun linkAsTransfer(id: Long, otherId: Long, now: Long)

    @Query("UPDATE transactions SET payee_id = :toPayeeId, updated_at = :now WHERE payee_id = :fromPayeeId")
    suspend fun movePayee(fromPayeeId: Long, toPayeeId: Long, now: Long)

    @Query("UPDATE transactions SET payee_id = :payeeId, updated_at = :now WHERE id = :id")
    suspend fun setPayee(id: Long, payeeId: Long, now: Long)

    /** Transactions of [amountPaise] in [direction] between [from] and [to], closest to [at] first. */
    @Query(
        """SELECT * FROM transactions WHERE is_deleted = 0 AND amount_paise = :amountPaise AND direction = :direction
           AND occurred_at BETWEEN :from AND :to ORDER BY ABS(occurred_at - :at) LIMIT 5""",
    )
    suspend fun near(amountPaise: Long, direction: Direction, at: Long, from: Long, to: Long): List<TransactionEntity>

    @Query("UPDATE transactions SET dedup_key = :key WHERE id = :id")
    suspend fun setDedupKey(id: Long, key: String)

    @Query("UPDATE transactions SET payee_id = :payeeId, updated_at = :now WHERE id IN (:ids)")
    suspend fun setPayeeFor(ids: List<Long>, payeeId: Long, now: Long)

    /** Money out that could be part of a repeating payment (not transfers or reversals). */
    @Query(
        """SELECT id, amount_paise, payee_id, occurred_at, channel, narration, reviewed FROM transactions
           WHERE is_deleted = 0 AND direction = 'DEBIT' AND kind NOT IN ('TRANSFER', 'REVERSED') AND occurred_at >= :since""",
    )
    suspend fun seriesRows(since: Long): List<SeriesRow>

    @Query("$ROW_SELECT AND t.id IN (:ids)")
    suspend fun getRows(ids: List<Long>): List<TxnRow>

    /** A rule filling in a transaction the user hasn't touched; it stays in review terms "automatic". */
    @Query("UPDATE transactions SET category_id = :categoryId, kind = :kind, updated_at = :now WHERE id = :id")
    suspend fun autoClassify(id: Long, categoryId: Long?, kind: TxnKind, now: Long)

    @Query(
        """UPDATE transactions SET kind = :kind, updated_at = :now
           WHERE payee_id = :payeeId AND direction = :direction AND reviewed = 0 AND is_deleted = 0
             AND kind IN ('SPEND', 'INCOME')""",
    )
    suspend fun setKindForUnreviewedOfPayee(payeeId: Long, direction: Direction, kind: TxnKind, now: Long)

    @Query("UPDATE transactions SET is_deleted = 1, updated_at = :now WHERE id = :id")
    suspend fun softDelete(id: Long, now: Long)

    @Query("SELECT COUNT(*) FROM transactions WHERE category_id = :categoryId AND is_deleted = 0")
    suspend fun countForCategory(categoryId: Long): Int

    /**
     * Net cash movement after [since]: money in and out of the cash account, plus ATM
     * withdrawals from any other account (cash taken out lands in your pocket).
     */
    @Query(
        """SELECT COALESCE(SUM(CASE
              WHEN account_id = :cashAccountId AND direction = 'CREDIT' THEN amount_paise
              WHEN account_id = :cashAccountId AND direction = 'DEBIT' THEN -amount_paise
              WHEN channel = 'ATM' AND direction = 'DEBIT' AND kind != 'REVERSED' THEN amount_paise
              ELSE 0 END), 0)
           FROM transactions WHERE is_deleted = 0 AND occurred_at > :since""",
    )
    fun observeCashMovementSince(cashAccountId: Long, since: Long): Flow<Long>

    @Query(
        """SELECT COALESCE(SUM(CASE
              WHEN account_id = :cashAccountId AND direction = 'CREDIT' THEN amount_paise
              WHEN account_id = :cashAccountId AND direction = 'DEBIT' THEN -amount_paise
              WHEN channel = 'ATM' AND direction = 'DEBIT' AND kind != 'REVERSED' THEN amount_paise
              ELSE 0 END), 0)
           FROM transactions WHERE is_deleted = 0 AND occurred_at > :since""",
    )
    suspend fun cashMovementSince(cashAccountId: Long, since: Long): Long

    /** The categories most used for money out of [accountId] since [since], most used first. */
    @Query(
        """SELECT category_id FROM transactions
           WHERE is_deleted = 0 AND category_id IS NOT NULL AND account_id = :accountId
             AND direction = 'DEBIT' AND occurred_at >= :since
           GROUP BY category_id ORDER BY COUNT(*) DESC, MAX(occurred_at) DESC LIMIT :limit""",
    )
    suspend fun mostUsedCategoryIds(accountId: Long, since: Long, limit: Int): List<Long>

    @Insert
    suspend fun insert(transaction: TransactionEntity): Long

    @Update
    suspend fun update(transaction: TransactionEntity)
}

@Dao
interface PayeeDao {

    @Query("SELECT p.* FROM payees p JOIN payee_aliases a ON a.payee_id = p.id WHERE a.type = :type AND a.value = :value LIMIT 1")
    suspend fun findByAlias(type: AliasType, value: String): PayeeEntity?

    @Query("SELECT * FROM payees WHERE id = :id")
    suspend fun getById(id: Long): PayeeEntity?

    /** Payees whose name, or any word in it, starts with [prefix]. */
    @Query(
        """SELECT * FROM payees
           WHERE display_name LIKE :prefix || '%' ESCAPE '\' OR display_name LIKE '% ' || :prefix || '%' ESCAPE '\'
           ORDER BY display_name COLLATE NOCASE LIMIT :limit""",
    )
    suspend fun suggest(prefix: String, limit: Int): List<PayeeEntity>

    @Query("UPDATE payees SET default_category_id = :categoryId WHERE id = :id")
    suspend fun setDefaultCategory(id: Long, categoryId: Long?)

    @Query("UPDATE payees SET display_name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE payees SET default_category_id = :categoryId, default_kind = :kind WHERE id = :id")
    suspend fun setDefaults(id: Long, categoryId: Long?, kind: TxnKind?)

    @Query("UPDATE payees SET payee_type = :type WHERE id = :id")
    suspend fun setType(id: Long, type: PayeeType)

    @Query("UPDATE payees SET payee_group = :group WHERE id = :id")
    suspend fun setGroup(id: Long, group: String?)

    /** Every group in use, for picking one again. */
    @Query("SELECT DISTINCT payee_group FROM payees WHERE payee_group IS NOT NULL ORDER BY payee_group COLLATE NOCASE")
    fun observeGroups(): Flow<List<String>>

    @Query(
        """SELECT p.*, COUNT(t.id) AS txn_count,
             COALESCE(SUM(CASE WHEN t.direction = 'DEBIT' THEN t.amount_paise END), 0) AS spent_paise,
             COALESCE(SUM(CASE WHEN t.direction = 'CREDIT' THEN t.amount_paise END), 0) AS received_paise,
             MAX(t.occurred_at) AS last_at, c.name AS category_name, c.icon AS category_icon
           FROM payees p
           LEFT JOIN transactions t ON t.payee_id = p.id AND t.is_deleted = 0
           LEFT JOIN categories c ON c.id = p.default_category_id
           GROUP BY p.id ORDER BY last_at DESC""",
    )
    fun observeSummaries(): Flow<List<PayeeSummary>>

    @Query("SELECT * FROM payees WHERE id = :id")
    fun observeById(id: Long): Flow<PayeeEntity?>

    @Query("SELECT * FROM payee_aliases WHERE payee_id = :payeeId ORDER BY type, value")
    fun observeAliases(payeeId: Long): Flow<List<PayeeAliasEntity>>

    @Query("UPDATE payee_aliases SET payee_id = :toPayeeId WHERE payee_id = :fromPayeeId")
    suspend fun moveAliases(fromPayeeId: Long, toPayeeId: Long)

    @Query("DELETE FROM payees WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert
    suspend fun insert(payee: PayeeEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlias(alias: PayeeAliasEntity): Long
}

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories ORDER BY sort_order, name COLLATE NOCASE")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sort_order, name COLLATE NOCASE")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun getById(id: Long): CategoryEntity?

    @Query("SELECT * FROM categories WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): CategoryEntity?

    @Query("SELECT COALESCE(MAX(sort_order), 0) FROM categories")
    suspend fun maxSortOrder(): Int

    @Insert
    suspend fun insert(category: CategoryEntity): Long

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)
}

@Dao
interface AccountDao {

    @Query("SELECT * FROM accounts ORDER BY type, name COLLATE NOCASE")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY type, name COLLATE NOCASE")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun getById(id: Long): AccountEntity?

    @Query("SELECT * FROM accounts WHERE last4 = :last4 ORDER BY id LIMIT 1")
    suspend fun findByLast4(last4: String): AccountEntity?

    @Query("UPDATE accounts SET ownership = :ownership WHERE id = :id")
    suspend fun setOwnership(id: Long, ownership: AccountOwnership)

    @Insert
    suspend fun insert(account: AccountEntity): Long

    @Update
    suspend fun update(account: AccountEntity)
}

@Dao
interface RuleDao {

    @Query("SELECT * FROM rules ORDER BY priority, id")
    fun observeAll(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules ORDER BY priority, id")
    suspend fun getAll(): List<RuleEntity>

    @Query("SELECT COALESCE(MAX(priority), 0) FROM rules")
    suspend fun maxPriority(): Int

    @Insert
    suspend fun insert(rule: RuleEntity): Long

    @Update
    suspend fun update(rules: List<RuleEntity>)

    @Delete
    suspend fun delete(rule: RuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun dismiss(suggestion: DismissedSuggestionEntity)

    @Query("SELECT `key` FROM dismissed_suggestions")
    suspend fun dismissedKeys(): List<String>
}

/** Lending and splits: who owes whom, worked out from transactions, splits and manual entries. */
@Dao
interface LedgerDao {

    /** Everyone with something outstanding, largest first. */
    @Query("SELECT * FROM ($BALANCE_SELECT) WHERE balance_paise != 0 ORDER BY ABS(balance_paise) DESC")
    fun observeBalances(): Flow<List<PersonBalance>>

    @Query("SELECT * FROM ($BALANCE_SELECT) WHERE balance_paise != 0")
    suspend fun balances(): List<PersonBalance>

    @Query("SELECT * FROM ($BALANCE_SELECT) WHERE payee_id = :payeeId")
    fun observeBalance(payeeId: Long): Flow<PersonBalance?>

    @Query("SELECT * FROM ($BALANCE_SELECT) WHERE payee_id = :payeeId")
    suspend fun balance(payeeId: Long): PersonBalance?

    /** The loans and repayments with one person, newest first, including ones paid to or by someone else for them. */
    @Query(
        """$ROW_SELECT AND COALESCE(t.ledger_payee_id, t.payee_id) = :payeeId AND t.kind IN ('LOAN_GIVEN', 'LOAN_REPAID', 'BORROWED', 'REPAID_BY_ME')
           ORDER BY t.occurred_at DESC""",
    )
    fun observeLoanRows(payeeId: Long): Flow<List<TxnRow>>

    @Query(
        """SELECT s.transaction_id, s.amount_paise, t.occurred_at, p.display_name AS payee_name, t.notes
           FROM splits s JOIN transactions t ON t.id = s.transaction_id LEFT JOIN payees p ON p.id = t.payee_id
           WHERE s.payee_id = :payeeId AND t.is_deleted = 0 ORDER BY t.occurred_at DESC""",
    )
    fun observeSplitLines(payeeId: Long): Flow<List<SplitLine>>

    @Query("SELECT * FROM ledger_entries WHERE payee_id = :payeeId ORDER BY occurred_at DESC")
    fun observeEntries(payeeId: Long): Flow<List<LedgerEntryEntity>>

    @Insert
    suspend fun insertEntry(entry: LedgerEntryEntity): Long

    @Query("DELETE FROM ledger_entries WHERE id = :id")
    suspend fun deleteEntry(id: Long)

    @Query("SELECT * FROM splits WHERE transaction_id = :transactionId ORDER BY id")
    suspend fun splitsOf(transactionId: Long): List<SplitEntity>

    @Query("DELETE FROM splits WHERE transaction_id = :transactionId")
    suspend fun deleteSplitsOf(transactionId: Long)

    @Insert
    suspend fun insertSplit(split: SplitEntity): Long

    @Query("UPDATE transactions SET split_paise = :splitPaise, updated_at = :now WHERE id = :transactionId")
    suspend fun setSplitTotal(transactionId: Long, splitPaise: Long, now: Long)

    @Query("UPDATE splits SET payee_id = :toPayeeId WHERE payee_id = :fromPayeeId")
    suspend fun moveSplits(fromPayeeId: Long, toPayeeId: Long)

    @Query("UPDATE ledger_entries SET payee_id = :toPayeeId WHERE payee_id = :fromPayeeId")
    suspend fun moveEntries(fromPayeeId: Long, toPayeeId: Long)

    /** Loans owed by [fromPayeeId] through someone else now belong to [toPayeeId]; one pointing at its own payee goes back to null. */
    @Query(
        """UPDATE transactions SET ledger_payee_id = CASE WHEN payee_id = :toPayeeId THEN NULL ELSE :toPayeeId END
           WHERE ledger_payee_id = :fromPayeeId""",
    )
    suspend fun moveLedgerPerson(fromPayeeId: Long, toPayeeId: Long)

    @Query("UPDATE transactions SET ledger_payee_id = :personId, updated_at = :now WHERE id = :id")
    suspend fun setLedgerPerson(id: Long, personId: Long?, now: Long)
}

@Dao
interface BudgetDao {

    @Query("SELECT * FROM budgets")
    fun observeAll(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets")
    suspend fun getAll(): List<BudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(budget: BudgetEntity)

    @Query("DELETE FROM budgets WHERE category_id = :categoryId")
    suspend fun delete(categoryId: Long)
}

@Dao
interface RawEventDao {

    @Insert
    suspend fun insert(event: RawEventEntity): Long

    /** The same message text from the same sender recently: a notification posted again, not a new SMS. */
    @Query("SELECT COUNT(*) FROM raw_events WHERE raw_text = :text AND origin = :origin AND received_at >= :since")
    suspend fun countSame(text: String, origin: String, since: Long): Int

    @Query("SELECT * FROM raw_events WHERE parse_status = 'HELD' AND held_account_id = :accountId ORDER BY received_at")
    suspend fun held(accountId: Long): List<RawEventEntity>

    @Query(
        """SELECT held_account_id AS account_id, COUNT(*) AS count, MAX(received_at) AS last_at FROM raw_events
           WHERE parse_status = 'HELD' AND held_account_id IS NOT NULL GROUP BY held_account_id""",
    )
    suspend fun heldSummaries(): List<HeldSummary>

    @Query(
        """SELECT held_account_id AS account_id, COUNT(*) AS count, MAX(received_at) AS last_at FROM raw_events
           WHERE parse_status = 'HELD' AND held_account_id IS NOT NULL GROUP BY held_account_id""",
    )
    fun observeHeldSummaries(): Flow<List<HeldSummary>>

    @Query("DELETE FROM raw_events WHERE parse_status = 'HELD' AND held_account_id = :accountId")
    suspend fun deleteHeld(accountId: Long)

    @Query("DELETE FROM raw_events WHERE id = :id")
    suspend fun delete(id: Long)

    /** What automatic capture has seen lately, for the capture screen. */
    @Query("SELECT * FROM raw_events WHERE source = :source ORDER BY received_at DESC, id DESC LIMIT :limit")
    fun observeRecent(source: Source, limit: Int): Flow<List<RawEventEntity>>
}
