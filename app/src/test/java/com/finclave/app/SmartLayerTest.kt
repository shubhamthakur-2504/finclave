package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.data.Candidate
import com.finclave.app.data.EditorInput
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Totals
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.PayeeType
import com.finclave.app.data.db.RuleEntity
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.InboxCard
import com.finclave.app.data.smart.InboxRepository
import com.finclave.app.data.smart.RulesRepository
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

/** Review Inbox, rules and payee management end to end on the real schema. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SmartLayerTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private lateinit var inbox: InboxRepository
    private lateinit var rules: RulesRepository
    private var hdfc = 0L
    private var sbi = 0L
    private var key = 0
    private val day = 86_400_000L
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() = runBlocking {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db)
        repository = Repository(db, ingestor)
        inbox = InboxRepository(db)
        rules = RulesRepository(db)
        hdfc = repository.addAccount("HDFC", AccountType.BANK)
        sbi = repository.addAccount("SBI", AccountType.BANK)
    }

    @After
    fun tearDown() = db.close()

    /** A statement-style row: nobody has looked at it yet. */
    private suspend fun row(
        amount: Long,
        direction: Direction = Direction.DEBIT,
        at: Long = now - day,
        payee: String? = null,
        vpa: String? = null,
        narration: String? = null,
        channel: Channel = Channel.UPI,
        account: Long = hdfc,
    ): Long = ingestor.ingest(
        listOf(
            Candidate(
                parsed = ParsedTransaction(amountPaise = amount, direction = direction, channel = channel, payeeName = payee, vpa = vpa, narration = narration),
                source = Source.STATEMENT, origin = "test", rawText = narration, dedupKey = "k${key++}",
                occurredAt = at, hasTime = false, accountId = account,
            ),
        ),
    ).lastTransactionId!!

    private suspend fun cards() = inbox.build(db.transactionDao().getUnreviewed(), db.categoryDao().getAll()).cards
    private suspend fun txn(id: Long): TransactionEntity = repository.getTransaction(id)!!
    private suspend fun category(name: String) = db.categoryDao().findByName(name)!!.id

    @Test
    fun aTransferBetweenOwnAccountsIsAskedOnceAndLeavesTheTotals() = runBlocking {
        val out = row(500000, Direction.DEBIT, account = hdfc, narration = "IMPS TO SELF")
        val `in` = row(500000, Direction.CREDIT, at = now - day + 3_600_000, account = sbi, narration = "IMPS FROM SELF")

        val card = cards().filterIsInstance<InboxCard.Transfer>().single()
        assertEquals(setOf(out, `in`), card.transactionIds.toSet())
        inbox.confirmTransfer(card)

        assertEquals(TxnKind.TRANSFER, txn(out).kind)
        assertEquals(`in`, txn(out).linkedTxnId)
        assertEquals(0L, Totals.spent(listOf(txn(out), txn(`in`))) + Totals.income(listOf(txn(out), txn(`in`))))
        assertTrue(cards().isEmpty())
    }

    @Test
    fun sayingNoToATransferIsRemembered() = runBlocking {
        row(500000, Direction.DEBIT, account = hdfc)
        row(500000, Direction.CREDIT, account = sbi)
        inbox.dismiss(cards().filterIsInstance<InboxCard.Transfer>().single())
        // Both still need a category, but the transfer question doesn't come back.
        assertTrue(cards().none { it is InboxCard.Transfer })
        assertEquals(2, cards().filterIsInstance<InboxCard.NeedsCategory>().size)
    }

    @Test
    fun aPayeesBacklogIsOneDecisionAndTheAnswerSticks() = runBlocking {
        repeat(3) { row(4000, at = now - (it + 1) * day, payee = "RAMESH KUMAR", vpa = "ramesh@okaxis") }
        val card = cards().filterIsInstance<InboxCard.NeedsCategory>().single()
        assertEquals(3, card.rows.size)

        val milk = category("Milk & Dairy")
        inbox.classify(card, milk, TxnKind.SPEND, rememberForPayee = true)
        assertTrue(cards().isEmpty())

        val next = row(4000, at = now, payee = "RAMESH K", vpa = "ramesh@okaxis")
        assertEquals("a future payment arrives categorised", milk, txn(next).categoryId)
        assertTrue("and never reaches the inbox", cards().isEmpty())
    }

    @Test
    fun lendingToSomeoneMakesTheirPaymentsBackRepayments() = runBlocking {
        val lent = row(150000, payee = "PRIYA SHARMA", vpa = "priya@ybl")
        val card = cards().filterIsInstance<InboxCard.NeedsCategory>().single()
        inbox.classify(card, null, TxnKind.LOAN_GIVEN, rememberForPayee = true)
        assertEquals(TxnKind.LOAN_GIVEN, txn(lent).kind)

        val back = row(50000, Direction.CREDIT, payee = "PRIYA SHARMA", vpa = "priya@ybl")
        assertEquals(TxnKind.LOAN_REPAID, txn(back).kind)
        assertEquals("a repayment is not income", 0L, Totals.income(listOf(txn(back))))
    }

    @Test
    fun aCardBillIsOfferedAsATransfer() = runBlocking {
        val bill = row(1234000, payee = "CRED", vpa = "cred.club@axisb")
        val card = cards().filterIsInstance<InboxCard.CardBill>().single()
        inbox.markCardBillAsTransfer(card)
        assertEquals(TxnKind.TRANSFER, txn(bill).kind)
        assertTrue(cards().isEmpty())
    }

    @Test
    fun aPaymentWithNoPayeeIsMatchedToTheRegularVendor() = runBlocking {
        repeat(10) { row(4000, at = now - (11 - it) * day, payee = "RAMESH KUMAR", vpa = "ramesh@okaxis") }
        val milk = category("Milk & Dairy")
        inbox.classify(cards().filterIsInstance<InboxCard.NeedsCategory>().single(), milk, TxnKind.SPEND, rememberForPayee = true)

        // The bank only said "₹40 debited".
        val anonymous = row(4000, at = now, narration = "UPI DEBIT")
        val guess = cards().filterIsInstance<InboxCard.PayeeGuess>().single()
        assertEquals("Ramesh Kumar", guess.payee.displayName)
        inbox.confirmPayee(guess)
        assertEquals(guess.payee.id, txn(anonymous).payeeId)
        assertEquals(milk, txn(anonymous).categoryId)
    }

    @Test
    fun aTextRuleCoversPaymentsWithNoPayeeNowAndLater() = runBlocking {
        val sip = row(500000, narration = "ACH D- HDFC MUTUAL FUND-12345678", channel = Channel.AUTO_DEBIT)
        val applied = rules.saveRule(RuleEntity(pattern = "mutual fund", setKind = TxnKind.INVESTMENT, priority = 0, createdAt = 0), applyToUnreviewed = true)
        assertEquals(1, applied)
        assertEquals(TxnKind.INVESTMENT, txn(sip).kind)

        val nextSip = row(500000, at = now, narration = "ACH D- HDFC MUTUAL FUND-12345679", channel = Channel.AUTO_DEBIT)
        assertEquals(TxnKind.INVESTMENT, txn(nextSip).kind)
        assertEquals("investment is not spending", 0L, Totals.spent(listOf(txn(sip), txn(nextSip))))
    }

    @Test
    fun mergingPayeesMovesHistoryAndFuturePayments() = runBlocking {
        val a = row(4000, payee = "RAMESH K", vpa = "ramesh@okaxis")
        val b = row(4000, payee = "RAMESH MILK", vpa = "rameshmilk@ybl")
        val target = txn(a).payeeId!!
        val source = txn(b).payeeId!!
        assertTrue(target != source)

        rules.mergePayees(source, target)
        assertEquals(target, txn(b).payeeId)
        assertNull(repository.getPayee(source))
        val later = row(4000, at = now, payee = "RAMESH MILK", vpa = "rameshmilk@ybl")
        assertEquals("the old UPI ID now points at the merged payee", target, txn(later).payeeId)
    }

    @Test
    fun whatTheUserConfirmedNeverReachesTheInbox() = runBlocking {
        repository.saveNew(
            EditorInput(
                amountPaise = 9900, direction = Direction.DEBIT, occurredAt = now, hasTime = true, payeeName = "Chai Point",
                categoryId = null, kind = TxnKind.SPEND, accountId = null, notes = null, rememberForPayee = false,
            ),
            Source.SHARE, "share:text", "x", null,
        )
        assertTrue(cards().isEmpty())
    }

    @Test
    fun anOldBacklogCanBeFiledInOneGo() = runBlocking {
        row(4000, at = now - 30 * day, payee = "OLD SHOP")
        row(50000, Direction.CREDIT, at = now - 40 * day, payee = "SOMEONE")
        row(9900, at = now - day, payee = "NEW SHOP")
        assertEquals(2, inbox.fileOlderThan(14))
        val left = cards().filterIsInstance<InboxCard.NeedsCategory>()
        assertEquals(listOf("New Shop"), left.map { it.payeeName })
        assertEquals("Misc", db.categoryDao().getById(db.transactionDao().history(0).first { it.amountPaise == 4000L }.categoryId!!)!!.name)
    }

    @Test
    fun aPersonsPaymentsAreAskedOnePurposeAtATime() = runBlocking {
        row(10000, at = now - 3 * day, payee = "RAHUL THAKUR", vpa = "rahul@ybl")
        row(100000, at = now - 2 * day, payee = "RAHUL THAKUR", vpa = "rahul@ybl")
        row(10000, at = now - day, payee = "RAHUL THAKUR", vpa = "rahul@ybl")
        val asked = cards().filterIsInstance<InboxCard.NeedsCategory>()
        assertEquals("₹100s together, the ₹1,000 on its own", listOf(1, 2), asked.map { it.rows.size }.sorted())
        assertTrue(asked.all { it.payeeType == PayeeType.PERSON })

        // Groceries this once, without "always": the next payment to him is asked again.
        inbox.classify(asked.single { it.rows.size == 2 }, category("Groceries"), TxnKind.SPEND, rememberForPayee = false)
        val next = row(10000, at = now, payee = "RAHUL THAKUR", vpa = "rahul@ybl")
        assertNull(txn(next).categoryId)
    }

    @Test
    fun aBusinessesPaymentsAreOneDecision() = runBlocking {
        row(29900, at = now - 40 * day, payee = "MYJIO", vpa = "myjio4.easebuzz@hdfcbank")
        row(39900, at = now - 10 * day, payee = "MYJIO", vpa = "myjio4.easebuzz@hdfcbank")
        val card = cards().filterIsInstance<InboxCard.NeedsCategory>().single()
        assertEquals(PayeeType.BUSINESS, card.payeeType)
        assertEquals(2, card.rows.size)
    }

    @Test
    fun aNamelessRepeatOfAKnownPaymentGetsItsName() = runBlocking {
        val narration = { rrn: String -> "UPI/RRN $rrn/Pay_Mr SHUBHAM KAILASH THAKUR" }
        val september = row(29900, at = now - 30 * day, narration = narration("783853227856"))
        // The October one was shared from PhonePe, so it has a name.
        row(29900, at = now - 3 * day, payee = "MYJIO", vpa = "myjio4.easebuzz@hdfcbank", narration = narration("792661989289"))

        val card = cards().filterIsInstance<InboxCard.SeriesPayee>().single()
        assertEquals("Myjio", card.payee.displayName)
        assertEquals(listOf(september), card.transactionIds)
        inbox.confirmSeriesPayee(card)
        assertEquals(card.payee.id, txn(september).payeeId)
        assertTrue(cards().none { it is InboxCard.SeriesPayee })
    }

    @Test
    fun aRepeatNobodyNamedCanBeNamedOnce() = runBlocking {
        val narration = "UPI/RRN 1/MandateExecute_Mr SHUBHAM KAI"
        val a = row(199900, at = now - 62 * day, narration = narration)
        val b = row(199900, at = now - 31 * day, narration = narration)
        val c = row(199900, at = now - day, narration = narration)
        val card = cards().filterIsInstance<InboxCard.NameSeries>().single()
        assertEquals(setOf(a, b, c), card.transactionIds.toSet())

        inbox.nameSeries(card, "Netflix")
        val payee = txn(a).payeeId!!
        assertEquals(listOf(payee, payee), listOf(txn(b).payeeId, txn(c).payeeId))
        assertEquals("Netflix", repository.getPayee(payee)!!.displayName)
    }

    @Test
    fun roundAmountsAtNoSteadyRhythmAreNotLumpedTogether() = runBlocking {
        val narration = "UPI/RRN 1/Payment from PhonePe_Mr SHUBH"
        row(100000, at = now - 28 * day, narration = narration)
        row(100000, at = now - 16 * day, narration = narration)
        row(100000, at = now - 10 * day, narration = narration)
        assertTrue(cards().none { it is InboxCard.NameSeries || it is InboxCard.SeriesPayee })
    }

    @Test
    fun theInboxFlowUpdatesAsAnswersComeIn() = runBlocking {
        row(4000, payee = "RAMESH KUMAR")
        assertEquals(1, inbox.observe().first().cards.size)
        inbox.skip(cards().single())
        assertEquals(0, inbox.observe().first().cards.size)
    }
}
