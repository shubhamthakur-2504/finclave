package com.finclave.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        PayeeEntity::class,
        PayeeAliasEntity::class,
        TransactionEntity::class,
        RawEventEntity::class,
        RuleEntity::class,
        DismissedSuggestionEntity::class,
        SplitEntity::class,
        LedgerEntryEntity::class,
        BudgetEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class FinClaveDatabase : RoomDatabase() {

    abstract fun transactionDao(): TransactionDao
    abstract fun payeeDao(): PayeeDao
    abstract fun categoryDao(): CategoryDao
    abstract fun accountDao(): AccountDao
    abstract fun rawEventDao(): RawEventDao
    abstract fun ruleDao(): RuleDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun budgetDao(): BudgetDao

    companion object {
        private const val FILE_NAME = "finclave.db"

        fun open(context: Context): FinClaveDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = DatabaseKey.getOrCreate(context)
            return Room.databaseBuilder(context, FinClaveDatabase::class.java, FILE_NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(*Migrations.ALL)
                .addCallback(SeedCallback)
                .build()
        }

        /** Unencrypted and in memory, with the same seed data. For tests only. */
        @androidx.annotation.VisibleForTesting
        fun inMemory(context: Context): FinClaveDatabase =
            Room.inMemoryDatabaseBuilder(context, FinClaveDatabase::class.java)
                .addCallback(SeedCallback)
                .build()
    }
}

/** Starting categories and the cash account, written once when the database file is created. */
private object SeedCallback : RoomDatabase.Callback() {

    override fun onCreate(db: SupportSQLiteDatabase) {
        val now = System.currentTimeMillis()
        SeedData.categories.forEachIndexed { index, (name, icon, type) ->
            db.execSQL(
                "INSERT INTO categories (name, type, icon, sort_order) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(name, type.name, icon, index + 1),
            )
        }
        db.execSQL(
            "INSERT INTO accounts (name, type, created_at, ownership) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(SeedData.CASH_ACCOUNT_NAME, AccountType.CASH.name, now, AccountOwnership.MINE.name),
        )
    }
}

object SeedData {
    const val CASH_ACCOUNT_NAME = "Cash"
    const val BANK_CHARGES = "Bank Charges"
    const val INTEREST = "Interest"
    const val MISC = "Misc"
    const val SALARY = "Salary"
    const val OTHER_INCOME = "Other Income"

    /** Shown on the quick-add screen and widgets until the user's own habits take over. */
    val quickDefaults = listOf("Chai & Snacks", "Transport", "Groceries", "Food & Dining", "Milk & Dairy", MISC)

    val categories: List<Triple<String, String, CategoryType>> = listOf(
        Triple("Groceries", "🛒", CategoryType.ESSENTIAL),
        Triple("Milk & Dairy", "🥛", CategoryType.ESSENTIAL),
        Triple("Food & Dining", "🍽️", CategoryType.DISCRETIONARY),
        Triple("Chai & Snacks", "☕", CategoryType.DISCRETIONARY),
        Triple("Transport", "🛺", CategoryType.ESSENTIAL),
        Triple("Fuel", "⛽", CategoryType.ESSENTIAL),
        Triple("Shopping", "🛍️", CategoryType.DISCRETIONARY),
        Triple("Bills & Utilities", "💡", CategoryType.BILL),
        Triple("Recharge", "📱", CategoryType.BILL),
        Triple("Rent", "🏠", CategoryType.BILL),
        Triple("Health", "💊", CategoryType.ESSENTIAL),
        Triple("Entertainment", "🎬", CategoryType.DISCRETIONARY),
        Triple("Education", "📚", CategoryType.ESSENTIAL),
        Triple("Travel", "✈️", CategoryType.DISCRETIONARY),
        Triple(BANK_CHARGES, "🏦", CategoryType.BANK_CHARGE),
        Triple(MISC, "📦", CategoryType.OTHER),
        Triple(SALARY, "💼", CategoryType.INCOME),
        Triple(INTEREST, "💰", CategoryType.INCOME),
        Triple(OTHER_INCOME, "➕", CategoryType.INCOME),
    )
}
