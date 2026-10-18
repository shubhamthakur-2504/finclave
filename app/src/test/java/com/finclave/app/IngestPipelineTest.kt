package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.data.Candidate
import com.finclave.app.data.EditorInput
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.Totals
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.SeedData
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.parsers.Channel
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.Direction
import com.finclave.parsers.ParsedTransaction
import com.finclave.parsers.statement.StatementFiles
import com.finclave.parsers.statement.StatementParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

/**
 * The ingest pipeline end to end on a real (in-memory, unencrypted) Room database: the
 * guarantees every source relies on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class IngestPipelineTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private var accountId = 0L

    private val statement = """
        Date,Narration,Chq./Ref.No.,Withdrawal Amt.,Deposit Amt.,Closing Balance
        01/10/26,UPI-RAMESH KUMAR-ramesh@okaxis-UTIB0000123-427412345601-milk,0000427412345601,40.00,,9960.00
        02/10/26,UPI-RAMESH K-ramesh@okaxis-UTIB0000123-427512345602-milk,0000427512345602,40.00,,9920.00
        03/10/26,ATW-416021XXXXXX1234-S1ANDL01-NEW DELHI,0000000000001234,"2,000.00",,"7,920.00"
        04/10/26,SMS CHRG FOR QTR SEP-26 INCL GST,,17.70,,"7,902.30"
        05/10/26,UPI-AMIT SHARMA-amit@oksbi-SBIN0001234-427612345603-UPI,0000427612345603,,500.00,"8,402.30"
    """.trimIndent()

    @Before
    fun setUp() = runBlocking {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db)
        repository = Repository(db, ingestor)
        accountId = repository.addAccount("HDFC ··6789", AccountType.BANK, "HDFC Bank", "6789")
    }

    @After
    fun tearDown() = db.close()

    private suspend fun importStatement(csv: String = statement) =
        StatementParser.parse(StatementFiles.readTable(csv.toByteArray())).let { result ->
            val keys = DedupKeys.forStatement(accountId.toString(), result.transactions)
            ingestor.ingest(
                result.transactions.mapIndexed { i, txn ->
                    Candidate(
                        parsed = txn, source = Source.STATEMENT, origin = "test.csv", rawText = txn.narration,
                        dedupKey = keys[i], occurredAt = Timestamps.ofStatementRow(txn.date!!, txn.time, i),
                        hasTime = txn.time != null, accountId = accountId,
                    )
                },
            )
        }

    private suspend fun all(): List<TransactionEntity> =
        repository.observeMonth(YearMonth.of(2026, 10)).first().map { it.txn }

    @Test
    fun importingTheSameStatementTwiceAddsNothing() = runBlocking {
        val first = importStatement()
        assertEquals(5, first.added)
        val second = importStatement()
        assertEquals(0, second.added)
        assertEquals(5, second.unchanged)
        assertEquals(5, all().size)
    }

    @Test
    fun oneUpiIdIsOnePayeeWhateverTheBankCalledThem() = runBlocking {
        importStatement()
        val ramesh = all().filter { it.vpa == "ramesh@okaxis" }
        assertEquals(2, ramesh.size)
        assertEquals(1, ramesh.map { it.payeeId }.toSet().size)
        assertEquals("Ramesh Kumar", repository.getPayee(ramesh.first().payeeId!!)!!.displayName)
    }

    @Test
    fun defaultsKeepCashWithdrawalsAndChargesHonest() = runBlocking {
        importStatement()
        val rows = all()
        val atm = rows.single { it.channel == Channel.ATM }
        assertEquals("cash taken out is not spending", TxnKind.TRANSFER, atm.kind)
        val charge = rows.single { it.channel == Channel.CHARGES }
        assertEquals(SeedData.BANK_CHARGES, db.categoryDao().observeAll().first().single { it.id == charge.categoryId }.name)
        assertEquals(4000L + 4000L + 1770L, Totals.spent(rows))
        assertEquals(50000L, Totals.income(rows))
    }

    @Test
    fun aSharedReceiptAndItsStatementRowAreOneTransaction() = runBlocking {
        val receipt = ParsedTransaction(
            amountPaise = 4000, direction = Direction.DEBIT, channel = Channel.UPI,
            date = LocalDate.of(2026, 10, 1), time = LocalTime.of(7, 45),
            payeeName = "Ramesh Milk", vpa = "ramesh@okaxis", refNo = "427412345601",
        )
        val sharedId = repository.saveNew(
            EditorInput(
                amountPaise = 4000, direction = Direction.DEBIT,
                occurredAt = Timestamps.of(LocalDate.of(2026, 10, 1), LocalTime.of(7, 45)), hasTime = true,
                payeeName = "Ramesh Milk", categoryId = null, kind = TxnKind.SPEND, accountId = null,
                notes = "morning milk", rememberForPayee = false,
            ),
            Source.SHARE, "share:image", "receipt text", receipt,
        )

        val summary = importStatement()
        assertEquals("the shared payment is recognised, not added again", 4, summary.added)
        assertEquals(1, summary.updated)

        val merged = repository.getTransaction(sharedId)!!
        assertEquals("the statement fills in what the share lacked", accountId, merged.accountId)
        assertEquals(996000L, merged.balanceAfterPaise)
        assertTrue("the share's exact time is kept", merged.hasTime)
        assertEquals("the user's note is kept", "morning milk", merged.notes)
        assertEquals(Source.SHARE, merged.source)
    }

    @Test
    fun aLaterSightingAddsTheTimeOfDay() = runBlocking {
        importStatement()
        val row = all().single { it.refNo == "427512345602" }
        assertFalse(row.hasTime)

        val at = Timestamps.of(LocalDate.of(2026, 10, 2), LocalTime.of(19, 5))
        ingestor.ingest(
            listOf(
                Candidate(
                    parsed = ParsedTransaction(amountPaise = 4000, direction = Direction.DEBIT, channel = Channel.UPI, refNo = "427512345602"),
                    source = Source.SHARE, origin = "share:text", rawText = "x",
                    dedupKey = DedupKeys.forReference("427512345602", Direction.DEBIT), occurredAt = at, hasTime = true,
                ),
            ),
        )
        val updated = repository.getTransaction(row.id)!!
        assertTrue(updated.hasTime)
        assertEquals(at, updated.occurredAt)
    }

    @Test
    fun aDeletedTransactionStaysDeletedOnReimport() = runBlocking {
        importStatement()
        val atm = all().single { it.channel == Channel.ATM }
        repository.deleteTransaction(atm.id)
        val again = importStatement()
        assertEquals(0, again.added)
        assertNull(all().firstOrNull { it.id == atm.id })
    }

    @Test
    fun rememberingACategoryFillsThePayeesOtherTransactionsAndFutureOnes() = runBlocking {
        importStatement()
        val milk = db.categoryDao().findByName("Milk & Dairy")!!.id
        val first = all().first { it.vpa == "ramesh@okaxis" }
        repository.setCategory(first.id, milk, rememberForPayee = true)
        assertTrue(all().filter { it.vpa == "ramesh@okaxis" }.all { it.categoryId == milk })

        val novemberRow = "07/11/26,UPI-RAMESH KUMAR-ramesh@okaxis-UTIB0000123-428112345699-milk,,40.00,,8362.30"
        val header = statement.lines().first()
        importStatement("$header\n$novemberRow")
        val november = repository.observeMonth(YearMonth.of(2026, 11)).first().single()
        assertEquals("a new payment to a known payee arrives categorised", milk, november.txn.categoryId)
    }

    @Test
    fun renamingAPayeeFromTheEditorRenamesItEverywhere() = runBlocking {
        importStatement()
        val row = all().first { it.vpa == "ramesh@okaxis" }
        repository.updateExisting(
            row.id,
            EditorInput(
                amountPaise = row.amountPaise, direction = row.direction, occurredAt = row.occurredAt, hasTime = row.hasTime,
                payeeName = "Ramesh (milk)", categoryId = null, kind = row.kind, accountId = row.accountId, notes = null,
                rememberForPayee = false,
            ),
        )
        val names = repository.observeMonth(YearMonth.of(2026, 10)).first().filter { it.txn.vpa == "ramesh@okaxis" }.map { it.payeeName }
        assertEquals(listOf("Ramesh (milk)", "Ramesh (milk)"), names)
    }

    @Test
    fun manualCashEntriesAreNeverMergedWithEachOther() = runBlocking {
        val cash = repository.getAccounts().single { it.type == AccountType.CASH }
        val chai = EditorInput(
            amountPaise = 1000, direction = Direction.DEBIT, occurredAt = Timestamps.of(LocalDate.of(2026, 10, 3), LocalTime.NOON),
            hasTime = true, payeeName = null, categoryId = null, kind = TxnKind.SPEND, accountId = cash.id, notes = "chai",
            rememberForPayee = false,
        )
        val a = repository.saveNew(chai, Source.MANUAL, "manual", null, null)
        val b = repository.saveNew(chai, Source.MANUAL, "manual", null, null)
        assertTrue(a != b)
        assertEquals(Channel.CASH, repository.getTransaction(a)!!.channel)
        assertNotNull(all().single { it.id == b })
    }
    @Test
    fun phonePeHistoryNamesTheBanksNamelessPaymentsWithoutDuplicating() = runBlocking {
        val bank = """
            Account Number: 5300006789,,,,
            ,Post Date,Transaction Description,Debit,Credit,Balance
            ,03/10/2026,UPI/RRN 700000000001/Pay_Mr RAHUL VINOD PATIL, 19.00, ," 9,981.00 CR"
            ,04/10/2026,UPI/RRN 700000000002/MandateExecute_Mr RAHUL VINOD PA," 1,999.00", ," 7,982.00 CR"
            * Statement Downloaded By RAHUL VINOD PATIL on Fri Oct 16 21:03:31 IST 2026,,,,
        """.trimIndent()
        val phonePe = """
            Date,Time,Transaction Details,Transaction ID,UTR,Transaction Type,Credit/debit instrument,Amount
            "Oct 03, 2026","06:37 pm","Paid to MYJIO","T1","700000000001","DEBIT","Paid by XXXX6789","19"
            "Oct 04, 2026","04:18 pm","Payment to Google","OLEX1","700000000002","DEBIT","Paid by XXXX6789","1999"
            "Oct 05, 2026","09:58 pm","Received from Papa","T3","700000000003","CREDIT","Credited to XXXX6789","1000"
            This is an automatically generated statement from PhonePe.
        """.trimIndent()

        importStatement(bank)
        assertTrue("the bank names nobody", all().all { it.payeeId == null })

        val summary = importStatement(phonePe)
        assertEquals(1, summary.added)
        assertEquals(2, summary.namesAdded)
        val rows = all().sortedBy { it.occurredAt }
        assertEquals(3, rows.size)
        val names = rows.map { repository.getPayee(it.payeeId!!)!! }
        assertEquals(listOf("Myjio", "Google", "Papa"), names.map { it.displayName })
        assertTrue("PhonePe adds the time of day", rows.all { it.hasTime })
        assertEquals(PayeeType.BUSINESS, names[1].type)
        assertEquals(Ingestor.FAMILY_GROUP, names[2].group)
    }
}
