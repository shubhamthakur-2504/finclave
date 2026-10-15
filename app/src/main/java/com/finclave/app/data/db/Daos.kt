package com.finclave.app.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

private const val ROW_SELECT = """
    SELECT t.*, p.display_name AS payee_name, c.name AS category_name, c.icon AS category_icon, a.name AS account_name
    FROM transactions t
    LEFT JOIN payees p ON p.id = t.payee_id
    LEFT JOIN categories c ON c.id = t.category_id
    LEFT JOIN accounts a ON a.id = t.account_id
    WHERE t.is_deleted = 0
"""

@Dao
interface TransactionDao {

    @Query("$ROW_SELECT AND t.occurred_at >= :from AND t.occurred_at < :to ORDER BY t.occurred_at DESC, t.id DESC")
    fun observeRange(from: Long, to: Long): Flow<List<TxnRow>>

    /** [pattern] is a LIKE pattern, e.g. "%ramesh%". Searches every period, newest first. */
    @Query(
        """$ROW_SELECT AND (
            p.display_name LIKE :pattern ESCAPE '\' OR t.raw_payee_name LIKE :pattern ESCAPE '\' OR
            t.narration LIKE :pattern ESCAPE '\' OR t.notes LIKE :pattern ESCAPE '\' OR
            t.vpa LIKE :pattern ESCAPE '\' OR t.ref_no LIKE :pattern ESCAPE '\' OR c.name LIKE :pattern ESCAPE '\'
        ) ORDER BY t.occurred_at DESC, t.id DESC LIMIT :limit""",
    )
    fun observeSearch(pattern: String, limit: Int): Flow<List<TxnRow>>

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

    @Query("UPDATE transactions SET category_id = :categoryId, updated_at = :now WHERE id = :id")
    suspend fun setCategory(id: Long, categoryId: Long?, now: Long)

    @Query("UPDATE transactions SET is_deleted = 1, updated_at = :now WHERE id = :id")
    suspend fun softDelete(id: Long, now: Long)

    @Query("SELECT COUNT(*) FROM transactions WHERE category_id = :categoryId AND is_deleted = 0")
    suspend fun countForCategory(categoryId: Long): Int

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

    @Insert
    suspend fun insert(payee: PayeeEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlias(alias: PayeeAliasEntity): Long
}

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories ORDER BY sort_order, name COLLATE NOCASE")
    fun observeAll(): Flow<List<CategoryEntity>>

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

    @Insert
    suspend fun insert(account: AccountEntity): Long

    @Update
    suspend fun update(account: AccountEntity)
}

@Dao
interface RawEventDao {

    @Insert
    suspend fun insert(event: RawEventEntity): Long
}
