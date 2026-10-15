package com.finclave.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
