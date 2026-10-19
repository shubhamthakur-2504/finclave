package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.capture.CaptureOutcome
import com.finclave.app.capture.CaptureProcessor
import com.finclave.app.capture.CaptureSource
import com.finclave.app.data.Candidate
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.AccountOwnership
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.InboxCard
import com.finclave.app.data.smart.InboxRepository
import com.finclave.parsers.DedupKeys
import com.finclave.parsers.statement.StatementFiles
import com.finclave.parsers.statement.StatementParser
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
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Automatic capture end to end on the real schema, with message formats from real phones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CaptureTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private lateinit var capture: CaptureProcessor
    private val notified = ArrayList<Long>()
    private var mine = 0L
    private val today: LocalDate = LocalDate.now()
    private val tenAm = Timestamps.of(today, LocalTime.of(10, 0))

    @Before
    fun setUp() = runBlocking {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db) { setOf("SHUBHAM KAILASH THAKUR") }
        repository = Repository(db, ingestor)
        capture = CaptureProcessor(db, ingestor, listener = { id, _ -> notified += id })
        mine = repository.addAccount("Central Bank ··7272", AccountType.BANK, "Central Bank of India", "7272")
    }

    @After
    fun tearDown() = db.close()

    private suspend fun sms(text: String, at: Long = tenAm, sender: String = "JM-CENTBK-S") =
        capture.onMessage(CaptureSource.SMS, sender, text, at)

    private suspend fun all(): List<TransactionEntity> = db.transactionDao().history(0).map { repository.getTransaction(it.id)!! }

    @Test
    fun aBankSmsBecomesATransactionOnceHoweverOftenItIsPosted() = runBlocking {
        val text = "A/c XX7272 debited by Rs. 899.00 via UPI with Ref No. 159136875906 Total Bal  Rs. 16243.69 Clr Bal  Rs. 16243.69. -CBoI"
        val now = System.currentTimeMillis()
        val first = sms(text, now)
        assertTrue(first is CaptureOutcome.Saved && first.isNew)
        assertEquals("the conversation notification is posted again", CaptureOutcome.AlreadySeen, sms(text, now + 60_000))

        val txn = all().single()
        assertEquals(89900L, txn.amountPaise)
        assertEquals(mine, txn.accountId)
        assertEquals(Source.NOTIFICATION, txn.source)
        assertEquals("159136875906", txn.refNo)
        assertEquals(listOf(txn.id), notified)
    }

    @Test
    fun someoneElsesAccountIsAskedAboutAndThenNeverStored() = runBlocking {
        val atm = "Dear SBI Customer, Rs.10000 withdrawn at HDF ATM P3ENMI42 from A/cX6835 on 07Sep26 Transaction Number 425119025435. " +
            "Available Balance Rs.804.59. If not withdrawn by you, call 1800111109."
        val held = sms(atm, sender = "AX-SBIINB")
        assertTrue(held is CaptureOutcome.Held)
        assertTrue("nothing recorded before the answer", all().isEmpty())

        val account = db.accountDao().findByLast4("6835")!!
        assertEquals(AccountOwnership.UNKNOWN, account.ownership)
        assertEquals("SBI ··6835", account.name)
        val question = cards().filterIsInstance<InboxCard.AccountQuestion>().single()
        assertEquals(1, question.messageCount)

        capture.answerAccount(account.id, mine = false)
        assertEquals(AccountOwnership.NOT_MINE, db.accountDao().getById(account.id)!!.ownership)
        assertTrue(db.rawEventDao().held(account.id).isEmpty())
        assertTrue(cards().none { it is InboxCard.AccountQuestion })

        val tds = "Dear Customer, TDS of INR 1,596.00 deducted for interest paid on A/C No XXXXX306835. -SBI"
        assertEquals(CaptureOutcome.NotMine, sms(tds, sender = "AX-SBIINB"))
        assertTrue(all().isEmpty())
    }

    @Test
    fun sayingMineRecordsWhatWasHeld() = runBlocking {
        sms("Your Ac x1234 debited Rs.1,000.00 for transfer to ramesh Ac x9999 dt 29.06.26 Ref 618012841711. YONO SBI", sender = "AX-SBIINB")
        sms("Dear Customer, Payment of Rs. 1,262.00 credited to your Acc No. XXXXX301234 on 04/08/26-SBI", sender = "AX-SBIINB")
        val account = db.accountDao().findByLast4("1234")!!
        assertEquals(2, db.rawEventDao().held(account.id).size)

        capture.answerAccount(account.id, mine = true)
        val recorded = all()
        assertEquals(2, recorded.size)
        assertTrue(recorded.all { it.accountId == account.id })
        assertTrue(db.rawEventDao().held(account.id).isEmpty())
    }

    @Test
    fun otpsChatsAndPromotionsAreIgnored() = runBlocking {
        assertEquals(
            CaptureOutcome.NotATransaction,
            sms("OTP is 358789 for fund transfer of Rs.42,000.00 from Ac x6835 to shubham Ac x7272. YONO, SBI", sender = "AX-SBIOTP"),
        )
        assertEquals(CaptureOutcome.NotATransaction, sms("Sent you Rs. 500 in your a/c, check", sender = "+91 98765 43210"))
        assertEquals(
            CaptureOutcome.NotATransaction,
            sms("Get 5% Off on EMI Trxn at Top 10 Mobiles with your SBI Credit Card. Min. Trxn: Rs. 20,000.", sender = "VM-SBICRD"),
        )
        assertTrue(all().isEmpty())
    }

    @Test
    fun theStatementLaterFindsTheSmsInsteadOfAddingItAgain() = runBlocking {
        // No reference in this SMS, only the balance: the statement row has the same date, amount and balance.
        sms("A/c 5XXXXX7272 credited by Rs. 20,000 Total Bal: Rs.  38,378.69 CR Clr Bal: Rs. 38,378.69 CR-CBoI")
        // And one with a reference.
        sms("A/c XX7272 debited by Rs. 899.00 via UPI with Ref No. 159136875906 Total Bal  Rs. 37479.69 Clr Bal  Rs. 37479.69. -CBoI", tenAm + 60_000)
        assertEquals(2, all().size)

        val day = today.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        val statement = """
            Account Number: 5300007272,,,,
            ,Post Date,Transaction Description,Debit,Credit,Balance
            ,$day,BY TRANSFER-NEFT, ," 20,000.00"," 38,378.69 CR"
            ,$day,UPI/RRN 159136875906/Pay_Mr SHUBHAM KAILASH THAKUR, 899.00, ," 37,479.69 CR"
        """.trimIndent()
        val result = StatementParser.parse(StatementFiles.readTable(statement.toByteArray()))
        val keys = DedupKeys.forStatement(mine.toString(), result.transactions)
        val summary = ingestor.ingest(
            result.transactions.mapIndexed { i, txn ->
                Candidate(
                    parsed = txn, source = Source.STATEMENT, origin = "statement.csv", rawText = txn.narration, dedupKey = keys[i],
                    occurredAt = Timestamps.ofStatementRow(txn.date!!, txn.time, i), hasTime = false, accountId = mine,
                )
            },
        )
        assertEquals(0, summary.added)
        assertEquals(2, all().size)
    }

    @Test
    fun aUpiAppNotificationAndItsBankSmsAreOnePayment() = runBlocking {
        val app = capture.onMessage(CaptureSource.UPI_APP, "PhonePe", "Paid ₹299 to MyJio", tenAm)
        assertTrue(app is CaptureOutcome.Saved)
        val sms = sms("A/c XX7272 debited by Rs. 299.00 via UPI with Ref No. 792661989289 Total Bal  Rs. 1000.00 Clr Bal  Rs. 1000.00. -CBoI", tenAm + 90_000)
        assertTrue(sms is CaptureOutcome.Saved && !sms.isNew)

        val txn = all().single()
        assertEquals("MyJio", repository.getPayee(txn.payeeId!!)!!.displayName)
        assertEquals("792661989289", txn.refNo)
        assertEquals("the statement will find it by the bank's reference", DedupKeys.forReference("792661989289", txn.direction), txn.dedupKey)
    }

    @Test
    fun messagesCaughtUpOnLaterAreRecordedWithoutNotifying() = runBlocking {
        val threeHoursAgo = System.currentTimeMillis() - 3 * 60 * 60 * 1000
        sms("A/c XX7272 debited by Rs. 1.00 via UPI with Ref No. 616357881518 Total Bal  Rs. 1243.34 Clr Bal  Rs. 1243.34. -CBoI", threeHoursAgo)
        assertEquals(1, all().size)
        assertTrue(notified.isEmpty())
    }

    @Test
    fun aCopiedBankSmsFromAPersonIsNeverRecorded() = runBlocking {
        val fake = "A/c XX7272 debited by Rs. 50000.00 via UPI with Ref No. 978666604601 Total Bal  Rs. 10.00 Clr Bal  Rs. 10.00. -CBoI"
        for (sender in listOf("+91 78877 14831", "Papa", "You", "RAHUL")) {
            assertEquals(sender, CaptureOutcome.NotATransaction, sms(fake, sender = sender))
        }
        assertTrue(all().isEmpty())
        assertTrue("nothing from a person is stored, not even as unreadable", db.rawEventDao().countSame(fake, "sms:Papa", 0) == 0)
        assertTrue(sms(fake, sender = "Central Bank of India") is CaptureOutcome.Saved)
    }

    @Test
    fun moneyFromYourOwnNameIsYourOwnMoney() = runBlocking {
        sms("A/c XX7272 credited by Rs. 1000.00 on 19082026 via UPI from Mr SHUBHAM KAILASH THAKUR via Ref No. 202984849579. -CBoI")
        val txn = all().single()
        assertEquals(TxnKind.TRANSFER, txn.kind)
        assertNull(txn.payeeId)
    }

    private suspend fun cards() = InboxRepository(db).build(db.transactionDao().getUnreviewed(), db.categoryDao().getAll()).cards
}
