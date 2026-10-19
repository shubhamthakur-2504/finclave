package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.data.Candidate
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Totals
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.Source
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import com.finclave.parsers.ParsedTransaction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CashInHandTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private var changes = 0

    @Before
    fun setUp() {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db, onChange = { changes++ })
        repository = Repository(db, ingestor) { changes++ }
    }

    @After
    fun tearDown() = db.close()

    private suspend fun atmWithdrawal(amountPaise: Long, bankId: Long, at: Long) = ingestor.ingest(
        listOf(
            Candidate(
                parsed = ParsedTransaction(amountPaise = amountPaise, direction = Direction.DEBIT, channel = Channel.ATM),
                source = Source.STATEMENT, origin = "test", rawText = "ATM WDL", dedupKey = "atm-$at",
                occurredAt = at, hasTime = true, accountId = bankId,
            ),
        ),
    )

    @Test
    fun nothingIsShownUntilTheFirstCount() = runBlocking {
        assertNull(repository.cashInHand())
        assertNull(repository.observeCashInHand().first())
    }

    @Test
    fun cashFollowsSpendingAndAtmWithdrawalsAfterTheCount() = runBlocking {
        val bank = repository.addAccount("HDFC", AccountType.BANK)
        val cash = repository.cashAccount()!!.id
        repository.countCash(1000_00, logShortfall = false)
        Thread.sleep(2) // movements must land after the count's timestamp

        repository.saveQuick(20_00, Direction.DEBIT, null, cash, "chai")
        repository.saveQuick(500_00, Direction.CREDIT, null, cash, "sister paid back")
        atmWithdrawal(2000_00, bank, System.currentTimeMillis())
        // Spending from the bank account doesn't touch cash.
        repository.saveQuick(300_00, Direction.DEBIT, null, bank, null)

        assertEquals(1000_00L - 20_00 + 500_00 + 2000_00, repository.cashInHand()!!.balancePaise)
        assertEquals(repository.cashInHand(), repository.observeCashInHand().first())
    }

    @Test
    fun movementsBeforeTheCountDoNotCount() = runBlocking {
        val bank = repository.addAccount("HDFC", AccountType.BANK)
        // An old statement's ATM withdrawal was spent long ago; it must not inflate today's cash.
        atmWithdrawal(5000_00, bank, System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
        repository.countCash(800_00, logShortfall = false)
        assertEquals(800_00L, repository.cashInHand()!!.balancePaise)
    }

    @Test
    fun aShortfallBecomesOneUnaccountedSpendAndTheCountResets() = runBlocking {
        val cash = repository.cashAccount()!!.id
        repository.countCash(1000_00, logShortfall = false)
        Thread.sleep(2)
        repository.saveQuick(100_00, Direction.DEBIT, null, cash, null)
        Thread.sleep(2)

        // Expected 900, but only 750 is actually in the wallet.
        repository.countCash(750_00, logShortfall = true)
        assertEquals(750_00L, repository.cashInHand()!!.balancePaise)

        val month = repository.observeMonth(YearMonth.now()).first().map { it.txn }
        val unaccounted = month.single { it.notes == Repository.UNACCOUNTED_NOTE }
        assertEquals(150_00L, unaccounted.amountPaise)
        assertEquals("the gap counts as spending", 250_00L, Totals.spent(month))
        assertEquals("Misc", repository.getCategory(unaccounted.categoryId!!)!!.name)
    }

    @Test
    fun quickCategoriesFollowHabitsThenDefaults() = runBlocking {
        val cash = repository.cashAccount()!!.id
        val defaults = repository.quickCategories(6)
        assertEquals("Chai & Snacks", defaults.first().name)

        val fuel = db.categoryDao().findByName("Fuel")!!.id
        repeat(3) { repository.saveQuick(100_00, Direction.DEBIT, fuel, cash, null) }
        assertEquals("Fuel", repository.quickCategories(6).first().name)
        assertEquals(6, repository.quickCategories(6).map { it.id }.toSet().size)
    }

    @Test
    fun writesNotifyTheWidgets() = runBlocking {
        val before = changes
        repository.saveQuick(10_00, Direction.DEBIT, null, repository.cashAccount()!!.id, null)
        assertTrue(changes > before)
    }
}
