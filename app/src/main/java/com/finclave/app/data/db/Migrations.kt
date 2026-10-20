package com.finclave.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.finclave.parsers.PayeeTypes

/**
 * Every schema change ships with a migration: the database on the phone holds real history and
 * there is no server to restore it from. Each one is tested in MigrationTest against the exported
 * schema JSON in app/schemas.
 */
object Migrations {

    /** Phase 3: review state, transfer links, payee default kinds, text rules, dismissed suggestions. */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `payees` ADD COLUMN `default_kind` TEXT")
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `reviewed` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `linked_txn_id` INTEGER")
            // Anything already categorised, or already given a non-default meaning, was dealt with
            // in Phase 1/2. Only the rest goes to the new Review Inbox.
            db.execSQL(
                "UPDATE `transactions` SET `reviewed` = 1 WHERE `category_id` IS NOT NULL OR `kind` NOT IN ('SPEND', 'INCOME')",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `pattern` TEXT NOT NULL, " +
                    "`direction` TEXT, `set_category_id` INTEGER, `set_kind` TEXT, `priority` INTEGER NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, FOREIGN KEY(`set_category_id`) REFERENCES `categories`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_rules_set_category_id` ON `rules` (`set_category_id`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `dismissed_suggestions` (`key` TEXT NOT NULL, `dismissed_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`key`))",
            )
        }
    }

    /**
     * Payee type (person or business) and group. Existing payees are sorted with the same guess
     * new ones get, from their name and UPI IDs; their remembered categories are left as they are.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `payees` ADD COLUMN `payee_type` TEXT NOT NULL DEFAULT 'PERSON'")
            db.execSQL("ALTER TABLE `payees` ADD COLUMN `payee_group` TEXT")
            val businesses = ArrayList<Long>()
            db.query(
                "SELECT p.id, p.display_name, (SELECT a.value FROM payee_aliases a WHERE a.payee_id = p.id AND a.type = 'VPA' LIMIT 1) " +
                    "FROM payees p",
            ).use { c ->
                while (c.moveToNext()) {
                    if (PayeeTypes.isLikelyBusiness(c.getString(1), if (c.isNull(2)) null else c.getString(2))) businesses += c.getLong(0)
                }
            }
            for (id in businesses) db.execSQL("UPDATE `payees` SET `payee_type` = 'BUSINESS' WHERE `id` = ?", arrayOf<Any>(id))
        }
    }

    /**
     * Phase 4: account ownership (mine / not mine / not yet asked) and messages held for an
     * account until the user answers. Every existing account was set up by the user: mine.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `accounts` ADD COLUMN `ownership` TEXT NOT NULL DEFAULT 'MINE'")
            db.execSQL("ALTER TABLE `raw_events` ADD COLUMN `held_account_id` INTEGER")
        }
    }

    /** Phase 5: splitting a payment with others, and manual ledger entries (owed from before, forgiven). */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `split_paise` INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `splits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `transaction_id` INTEGER NOT NULL, " +
                    "`payee_id` INTEGER NOT NULL, `amount_paise` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`transaction_id`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                    "FOREIGN KEY(`payee_id`) REFERENCES `payees`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_splits_transaction_id` ON `splits` (`transaction_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_splits_payee_id` ON `splits` (`payee_id`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `ledger_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `payee_id` INTEGER NOT NULL, " +
                    "`amount_paise` INTEGER NOT NULL, `kind` TEXT NOT NULL, `note` TEXT, `occurred_at` INTEGER NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`payee_id`) REFERENCES `payees`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_ledger_entries_payee_id` ON `ledger_entries` (`payee_id`)")
        }
    }

    /** A loan or repayment can be with someone other than its payee: paid to Jio for Sumit, repaid by a cousin for her brother. */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `transactions` ADD COLUMN `ledger_payee_id` INTEGER")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_ledger_payee_id` ON `transactions` (`ledger_payee_id`)")
        }
    }

    /** Phase 6: soft monthly budgets per category. */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `budgets` (`category_id` INTEGER NOT NULL, `monthly_limit_paise` INTEGER NOT NULL, " +
                    "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`category_id`), " +
                    "FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
}
