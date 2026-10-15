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

    private companion object {
        const val DB = "migration-test.db"
    }
}
