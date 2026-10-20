package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.data.Candidate
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.Source
import com.finclave.app.data.insights.InsightsRepository
import com.finclave.app.importer.AccountTarget
import com.finclave.app.importer.StatementImporter
import com.finclave.app.importer.StatementPreview
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import com.finclave.parsers.ParsedTransaction
import com.finclave.parsers.statement.StatementResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

/** The monthly statement check, budgets and search on the real schema. Amounts in paise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReconcileTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private lateinit var importer: StatementImporter
    private var bank = 0L
    private val day = LocalDate.of(2026, 10, 5)

    @Before
    fun setUp() = runBlocking {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db)
        repository = Repository(db, ingestor)
        importer = StatementImporter(ApplicationProvider.getApplicationContext(), repository, ingestor, db)
        bank = repository.addAccount("Central Bank", AccountType.BANK, last4 = "7272")
    }

    @After
    fun tearDown() = db.close()

    /** A bank SMS captured without a reference or balance: saved under a key its statement row won't have. */
    private suspend fun captured(amount: Long, date: LocalDate, direction: Direction = Direction.DEBIT, vpa: String? = null, account: Long? = bank): Long =
        ingestor.ingest(
            listOf(
                Candidate(
                    parsed = ParsedTransaction(amountPaise = amount, direction = direction, channel = Channel.UPI, vpa = vpa, date = date),
                    source = Source.NOTIFICATION, origin = "sms", rawText = "sms", dedupKey = "sms:$amount:$date:${vpa.orEmpty()}",
                    occurredAt = Timestamps.of(date, LocalTime.of(19, 30)), hasTime = true, accountId = account,
                ),
            ),
        ).lastTransactionId!!

    private fun statementRow(amount: Long, date: LocalDate, ref: String, direction: Direction = Direction.DEBIT, vpa: String? = null, name: String? = null) =
        ParsedTransaction(
            amountPaise = amount, direction = direction, channel = Channel.UPI, date = date, refNo = ref, vpa = vpa, payeeName = name,
            narration = "UPI/$ref/${name ?: "X"}",
        )

    private fun preview(vararg rows: ParsedTransaction) = StatementPreview(
        fileName = "statement.xlsx",
        result = StatementResult(
            bankName = "Central Bank", accountLast4 = "7272", transactions = rows.toList(), unreadableRows = 0,
            hasBalanceColumn = false, balanceChecks = 0, balanceMismatches = 0, closingBalancePaise = null,
        ),
        accounts = emptyList(),
        matchedAccountId = bank,
        suggestedAccountName = "Central Bank",
    )

    private suspend fun all() = db.transactionDao().history(0).map { repository.getTransaction(it.id)!! }

    @Test
    fun theStatementShowsWhatCaptureMissedAndImportingAddsOnlyThat() = runBlocking {
        val milk = captured(4000, day, vpa = "ramesh@okaxis")
        val statement = preview(
            statementRow(4000, day, "628012345678", vpa = "ramesh@okaxis", name = "RAMESH KUMAR"),
            statementRow(129900, day.plusDays(1), "628012345679", name = "CROMA"),
            statementRow(50000, day.plusDays(2), "628012345680", Direction.CREDIT, name = "SUMIT"),
        )

        val rec = importer.reconcile(statement, bank)!!
        assertEquals(setOf(0), rec.matched.keys)
        assertEquals(milk, rec.matched.getValue(0).id)
        assertEquals(2, rec.missing.size)
        assertEquals(129900L, rec.missingOutPaise)
        assertEquals(50000L, rec.missingInPaise)
        assertTrue(rec.extra.isEmpty())

        val summary = importer.import(statement, AccountTarget.Existing(bank))
        assertEquals(2, summary.added)
        assertEquals("the captured payment wasn't added twice", 3, all().size)
        val filled = repository.getTransaction(milk)!!
        assertEquals("the statement filled in its reference", "628012345678", filled.refNo)

        // The check after importing: nothing left to add.
        val again = importer.reconcile(statement, bank)!!
        assertTrue(again.missing.isEmpty())
        assertEquals(3, again.alreadySaved + again.matched.size)
    }

    @Test
    fun aDifferentUpiIdIsADifferentPaymentHoweverAlike() = runBlocking {
        captured(4000, day, vpa = "paperwala@ybl")
        val rec = importer.reconcile(preview(statementRow(4000, day, "628012345678", vpa = "ramesh@okaxis")), bank)!!
        assertEquals(1, rec.missing.size)
        assertEquals("the paper payment isn't in this statement", 1, rec.extra.size)
    }

    @Test
    fun twoAlikePaymentsMatchOneCaptureEach() = runBlocking {
        captured(1000, day)
        val rec = importer.reconcile(preview(statementRow(1000, day, "628000000001"), statementRow(1000, day, "628000000002")), bank)!!
        assertEquals(1, rec.matched.size)
        assertEquals(1, rec.missing.size)
    }

    @Test
    fun aShareWithNoAccountIsMatchedButNeverCalledExtra() = runBlocking {
        val shared = captured(25000, day.minusDays(1), account = null)
        captured(9900, day, account = null)
        val rec = importer.reconcile(preview(statementRow(25000, day, "628000000009")), bank)!!
        assertEquals(shared, rec.matched.getValue(0).id)
        assertTrue(rec.extra.isEmpty())
    }

    @Test
    fun aRowTheUserDeletedStaysDeletedAndIsntMissing() = runBlocking {
        val statement = preview(statementRow(4000, day, "628012345678"))
        importer.import(statement, AccountTarget.Existing(bank))
        repository.deleteTransaction(all().single().id)
        val rec = importer.reconcile(statement, bank)!!
        assertEquals(1, rec.alreadySaved)
        assertTrue(rec.missing.isEmpty())
    }

    @Test
    fun budgetAlertsComeOncePerLevel() = runBlocking {
        val insights = InsightsRepository(db)
        val food = db.categoryDao().getAll().first().id
        insights.setBudget(food, 100000)
        val month = YearMonth.now()
        val today = LocalDate.now()
        val row = { amount: Long, key: String ->
            Candidate(
                parsed = ParsedTransaction(amountPaise = amount, direction = Direction.DEBIT, channel = Channel.UPI),
                source = Source.MANUAL, origin = "test", rawText = null, dedupKey = key,
                occurredAt = Timestamps.of(today, LocalTime.NOON), hasTime = true, categoryId = food,
            )
        }
        ingestor.ingest(listOf(row(85000, "a")))
        val first = insights.budgetAlerts(month, emptySet())
        assertEquals(80, first.single().budgetLevel)
        assertTrue(insights.budgetAlerts(month, setOf("$food:80")).isEmpty())
        ingestor.ingest(listOf(row(20000, "b")))
        assertEquals(100, insights.budgetAlerts(month, setOf("$food:80")).single().budgetLevel)

        insights.setBudget(food, null)
        assertTrue(insights.budgetAlerts(month, emptySet()).isEmpty())
    }

    @Test
    fun searchingAnAmountFindsIt() = runBlocking {
        captured(4000, day)
        captured(129900, day)
        assertEquals(listOf(4000L), repository.observeSearch("40").first().map { it.txn.amountPaise })
        assertEquals(listOf(129900L), repository.observeSearch("₹1,299").first().map { it.txn.amountPaise })
    }
}
