package com.finclave.app

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.Migrations
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upgrades a database built from the exported version-1 schema (what Phase 1 and 2 builds
 * create on the phone) and checks both the resulting schema and that the data survives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FinClaveDatabase::class.java)

    @Test
    fun version1To2KeepsDataAndQueuesOnlyUnhandledRowsForReview() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO categories (id, name, type, icon, sort_order) VALUES (1, 'Milk & Dairy', 'ESSENTIAL', 'm', 1)")
            execSQL("INSERT INTO accounts (id, name, type, created_at) VALUES (1, 'HDFC', 'BANK', 0)")
            execSQL("INSERT INTO payees (id, display_name, default_category_id, created_at) VALUES (1, 'Ramesh Kumar', 1, 0)")
            execSQL("INSERT INTO payee_aliases (payee_id, type, value) VALUES (1, 'VPA', 'ramesh@okaxis')")
            val columns = "amount_paise, occurred_at, has_time, direction, channel, account_id, payee_id, source, category_id, kind, " +
                "dedup_key, created_at, updated_at, is_deleted"
            // Categorised by the user in Phase 1.
            execSQL("INSERT INTO transactions (id, $columns) VALUES (1, 4000, 1, 1, 'DEBIT', 'UPI', 1, 1, 'STATEMENT', 1, 'SPEND', 'a', 0, 0, 0)")
            // Never looked at.
            execSQL("INSERT INTO transactions (id, $columns) VALUES (2, 9900, 2, 0, 'DEBIT', 'POS', 1, NULL, 'STATEMENT', NULL, 'SPEND', 'b', 0, 0, 0)")
            // ATM withdrawal: already a transfer by default.
            execSQL("INSERT INTO transactions (id, $columns) VALUES (3, 200000, 3, 0, 'DEBIT', 'ATM', 1, NULL, 'STATEMENT', NULL, 'TRANSFER', 'c', 0, 0, 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 2, true, *Migrations.ALL)

        db.query("SELECT id, reviewed, linked_txn_id FROM transactions ORDER BY id").use { c ->
            val reviewed = buildList { while (c.moveToNext()) add(c.getLong(0) to c.getInt(1)) }
            assertEquals(listOf(1L to 1, 2L to 0, 3L to 1), reviewed)
        }
        db.query("SELECT display_name, default_category_id, default_kind FROM payees").use { c ->
            c.moveToFirst()
            assertEquals("Ramesh Kumar", c.getString(0))
            assertEquals(1L, c.getLong(1))
            assertEquals(true, c.isNull(2))
        }
        db.query("SELECT COUNT(*) FROM payee_aliases").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
        }
    }

    @Test
    fun version2To3SortsExistingPayeesIntoPeopleAndBusinesses() {
        helper.createDatabase(DB, 2).apply {
            execSQL("INSERT INTO categories (id, name, type, icon, sort_order) VALUES (1, 'Recharge', 'BILL', 'r', 1)")
            execSQL("INSERT INTO payees (id, display_name, default_category_id, created_at) VALUES (1, 'Myjio', 1, 0)")
            execSQL("INSERT INTO payee_aliases (payee_id, type, value) VALUES (1, 'VPA', 'myjio4.easebuzz@hdfcbank')")
            execSQL("INSERT INTO payees (id, display_name, created_at) VALUES (2, 'Sumit Ka', 0)")
            execSQL("INSERT INTO payees (id, display_name, created_at) VALUES (3, 'Uthaan Technologie', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 3, true, *Migrations.ALL)

        db.query("SELECT id, payee_type, payee_group, default_category_id FROM payees ORDER BY id").use { c ->
            val rows = buildList { while (c.moveToNext()) add(listOf(c.getLong(0), c.getString(1), c.getString(2), if (c.isNull(3)) null else c.getLong(3))) }
            assertEquals(
                listOf(
                    listOf(1L, "BUSINESS", null, 1L),
                    listOf(2L, "PERSON", null, null),
                    listOf(3L, "BUSINESS", null, null),
                ),
                rows,
            )
        }
    }

    @Test
    fun version3To4MarksExistingAccountsAsMine() {
        helper.createDatabase(DB, 3).apply {
            execSQL("INSERT INTO accounts (id, name, type, last4, created_at) VALUES (1, 'Central Bank', 'BANK', '7272', 0)")
            execSQL("INSERT INTO accounts (id, name, type, created_at) VALUES (2, 'Cash', 'CASH', 0)")
            execSQL(
                "INSERT INTO raw_events (source, origin, received_at, raw_text, parse_status, parser_version) " +
                    "VALUES ('STATEMENT', 'x.csv', 0, 'row', 'PARSED', 2)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 4, true, *Migrations.ALL)

        db.query("SELECT ownership FROM accounts ORDER BY id").use { c ->
            val ownership = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertEquals(listOf("MINE", "MINE"), ownership)
        }
        db.query("SELECT held_account_id FROM raw_events").use { c ->
            c.moveToFirst()
            assertEquals(true, c.isNull(0))
        }
    }

    @Test
    fun version4To5AddsSplitsAndLedgerWithoutTouchingTransactions() {
        helper.createDatabase(DB, 4).apply {
            execSQL("INSERT INTO accounts (id, name, type, created_at, ownership) VALUES (1, 'Central Bank', 'BANK', 0, 'MINE')")
            execSQL(
                "INSERT INTO transactions (id, amount_paise, occurred_at, has_time, direction, channel, account_id, source, kind, " +
                    "dedup_key, created_at, updated_at, is_deleted, reviewed) " +
                    "VALUES (1, 90000, 1, 1, 'DEBIT', 'UPI', 1, 'STATEMENT', 'SPEND', 'a', 0, 0, 0, 1)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 5, true, *Migrations.ALL)

        db.query("SELECT amount_paise, split_paise FROM transactions").use { c ->
            c.moveToFirst()
            assertEquals(90000L, c.getLong(0))
            assertEquals(0L, c.getLong(1))
        }
        db.query("SELECT COUNT(*) FROM splits").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
    }

    @Test
    fun version5To6LeavesEveryLoanWithItsPayee() {
        helper.createDatabase(DB, 5).apply {
            execSQL("INSERT INTO payees (id, display_name, created_at, payee_type) VALUES (1, 'Sumit', 0, 'PERSON')")
            execSQL(
                "INSERT INTO transactions (id, amount_paise, occurred_at, has_time, direction, channel, payee_id, source, kind, " +
                    "dedup_key, created_at, updated_at, is_deleted, reviewed, split_paise) " +
                    "VALUES (1, 2000000, 1, 1, 'DEBIT', 'UPI', 1, 'STATEMENT', 'LOAN_GIVEN', 'a', 0, 0, 0, 1, 0)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 6, true, *Migrations.ALL)

        db.query("SELECT payee_id, ledger_payee_id FROM transactions").use { c ->
            c.moveToFirst()
            assertEquals(1L, c.getLong(0))
            assertEquals(true, c.isNull(1))
        }
    }

    @Test
    fun version6To7AddsBudgetsThatGoWithTheirCategory() {
        helper.createDatabase(DB, 6).apply {
            execSQL("INSERT INTO categories (id, name, type, icon, sort_order) VALUES (1, 'Food', 'DISCRETIONARY', 'f', 1)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 7, true, *Migrations.ALL)

        db.execSQL("PRAGMA foreign_keys = ON")
        db.execSQL("INSERT INTO budgets (category_id, monthly_limit_paise, updated_at) VALUES (1, 600000, 0)")
        db.execSQL("DELETE FROM categories WHERE id = 1")
        db.query("SELECT COUNT(*) FROM budgets").use { c ->
            c.moveToFirst()
            assertEquals("a deleted category takes its budget with it", 0, c.getInt(0))
        }
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
