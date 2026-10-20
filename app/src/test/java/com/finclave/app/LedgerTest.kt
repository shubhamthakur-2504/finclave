package com.finclave.app

import androidx.test.core.app.ApplicationProvider
import com.finclave.app.data.Candidate
import com.finclave.app.data.EditorInput
import com.finclave.app.data.Ingestor
import com.finclave.app.data.Repository
import com.finclave.app.data.Totals
import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.FinClaveDatabase
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.ledger.LedgerRepository
import com.finclave.app.data.ledger.SplitShare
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

/** Lending, borrowing and splits on the real schema. Amounts in paise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LedgerTest {

    private lateinit var db: FinClaveDatabase
    private lateinit var ingestor: Ingestor
    private lateinit var repository: Repository
    private lateinit var ledger: LedgerRepository
    private var bank = 0L
    private var key = 0
    private val day = 86_400_000L
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() = runBlocking {
        db = FinClaveDatabase.inMemory(ApplicationProvider.getApplicationContext())
        ingestor = Ingestor(db)
        repository = Repository(db, ingestor)
        ledger = LedgerRepository(db, repository, ingestor)
        bank = repository.addAccount("Central Bank", AccountType.BANK, last4 = "7272")
    }

    @After
    fun tearDown() = db.close()

    private suspend fun row(amount: Long, direction: Direction, payee: String, kind: TxnKind? = null, at: Long = now - day): Long =
        ingestor.ingest(
            listOf(
                Candidate(
                    parsed = ParsedTransaction(amountPaise = amount, direction = direction, channel = Channel.UPI, payeeName = payee),
                    source = Source.STATEMENT, origin = "test", rawText = null, dedupKey = "k${key++}",
                    occurredAt = at, hasTime = true, accountId = bank, kind = kind,
                ),
            ),
        ).lastTransactionId!!

    private suspend fun txn(id: Long): TransactionEntity = repository.getTransaction(id)!!
    private suspend fun balanceOf(id: Long): Long? = db.ledgerDao().balance(txn(id).payeeId!!)?.balancePaise

    @Test
    fun lendingAndRepaymentsMakeABalanceAndStayOutOfTheTotals() = runBlocking {
        val lent = row(200000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        val back = row(50000, Direction.CREDIT, "Sumit", TxnKind.LOAN_REPAID)
        assertEquals(150000L, balanceOf(lent))

        val totals = ledger.observeTotals().first()
        assertEquals(150000L, totals.owedToMePaise)
        assertEquals(0L, totals.iOwePaise)
        val both = listOf(txn(lent), txn(back))
        assertEquals("lending is not spending", 0L, Totals.spent(both))
        assertEquals("a repayment is not income", 0L, Totals.income(both))
    }

    @Test
    fun borrowingIsOwedTheOtherWay() = runBlocking {
        val borrowed = row(100000, Direction.CREDIT, "Rahul", TxnKind.BORROWED)
        row(40000, Direction.DEBIT, "Rahul", TxnKind.REPAID_BY_ME)
        assertEquals(-60000L, balanceOf(borrowed))
        assertEquals(60000L, ledger.observeTotals().first().iOwePaise)
    }

    @Test
    fun aSplitCountsOnlyYourShareAndTheRestIsOwed() = runBlocking {
        val dinner = row(90000, Direction.DEBIT, "BARBEQUE NATION", TxnKind.SPEND)
        ledger.setSplits(dinner, listOf(SplitShare("Rahul", 30000), SplitShare("Amit", 30000)))

        assertEquals(60000L, txn(dinner).splitPaise)
        assertEquals("only your ₹300 is spending", 30000L, Totals.spent(listOf(txn(dinner))))
        val owed = db.ledgerDao().balances().associate { it.displayName to it.balancePaise }
        assertEquals(mapOf("Rahul" to 30000L, "Amit" to 30000L), owed)
        assertEquals(2, ledger.splitsOf(dinner).size)

        // Changing the split replaces it.
        ledger.setSplits(dinner, listOf(SplitShare("Rahul", 45000)))
        assertEquals(45000L, txn(dinner).splitPaise)
        assertEquals(mapOf("Rahul" to 45000L), db.ledgerDao().balances().associate { it.displayName to it.balancePaise })
    }

    @Test
    fun forgivingClearsTheBalanceWithoutTouchingTotals() = runBlocking {
        val lent = row(150000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        ledger.forgive(txn(lent).payeeId!!)
        assertEquals(0L, balanceOf(lent))
        assertTrue(db.ledgerDao().balances().isEmpty())
        assertEquals(0L, Totals.spent(listOf(txn(lent))))
    }

    @Test
    fun settlingInCashIsRecordedOnTheCashAccount() = runBlocking {
        val lent = row(30000, Direction.DEBIT, "Amit", TxnKind.LOAN_GIVEN)
        val amit = txn(lent).payeeId!!
        ledger.settleInCash(amit, 30000)

        assertEquals(0L, balanceOf(lent))
        val cash = repository.cashAccount()!!
        val repaid = db.transactionDao().history(0).map { txn(it.id) }.single { it.id != lent }
        assertEquals(cash.id, repaid.accountId)
        assertEquals(TxnKind.LOAN_REPAID, repaid.kind)
        assertEquals(amit, repaid.payeeId)
    }

    @Test
    fun moneyFromSomeoneWhoOwesYouIsOfferedAsARepayment() = runBlocking {
        row(200000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        db.transactionDao().markReviewed(db.transactionDao().history(0).map { it.id }, now)
        val incoming = row(50000, Direction.CREDIT, "Sumit", at = now)

        val card = cards().filterIsInstance<InboxCard.Repayment>().single()
        assertEquals(200000L, card.balancePaise)
        InboxRepository(db).confirmRepayment(card)
        assertEquals(TxnKind.LOAN_REPAID, txn(incoming).kind)
        assertEquals(150000L, balanceOf(incoming))
        assertTrue(cards().none { it is InboxCard.Repayment })
    }

    @Test
    fun moneyOwedFromBeforeCanBeAdded() = runBlocking {
        val papa = ledger.addOpening("Papa", -500000, "for the phone")!!
        assertEquals(-500000L, db.ledgerDao().balance(papa)!!.balancePaise)
        assertEquals("Family", db.ledgerDao().balance(papa)!!.group)
        val lines = ledger.observeHistory(papa).first()
        assertEquals("From before", lines.single().title)
        ledger.deleteEntry(lines.single().entryId!!)
        assertTrue(db.ledgerDao().balances().isEmpty())
    }

    @Test
    fun mergingPayeesMovesWhatTheyOwe() = runBlocking {
        val dinner = row(60000, Direction.DEBIT, "ZOMATO", TxnKind.SPEND)
        ledger.setSplits(dinner, listOf(SplitShare("Sumit Ka", 30000)))
        val lent = row(100000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        val source = db.ledgerDao().balances().single { it.displayName == "Sumit Ka" }.payeeId
        val target = txn(lent).payeeId!!

        RulesRepository(db).mergePayees(source, target)
        assertEquals(130000L, db.ledgerDao().balance(target)!!.balancePaise)
        assertNull(db.ledgerDao().balance(source))
    }

    /** Opens a saved transaction and changes its type, and whose loan it is, as the editor does. */
    private suspend fun edit(id: Long, kind: TxnKind, person: String?, remember: Boolean = false) {
        val t = txn(id)
        repository.updateExisting(
            id,
            EditorInput(
                amountPaise = t.amountPaise, direction = t.direction, occurredAt = t.occurredAt, hasTime = t.hasTime,
                payeeName = repository.getPayee(t.payeeId!!)!!.displayName, categoryId = t.categoryId, kind = kind,
                accountId = t.accountId, notes = null, rememberForPayee = remember, ledgerPersonName = person,
            ),
        )
    }

    private suspend fun balanceOfPerson(name: String): Long? =
        repository.findPayeeByName(name)?.let { db.ledgerDao().balance(it.id)?.balancePaise }

    @Test
    fun aRechargePaidToJioCanBeALoanToSumit() = runBlocking {
        val recharge = row(23900, Direction.DEBIT, "JIO PREPAID", TxnKind.SPEND)
        edit(recharge, TxnKind.LOAN_GIVEN, "Sumit")

        assertEquals("Sumit owes it", 23900L, balanceOfPerson("Sumit"))
        assertEquals("Jio owes nothing", 0L, balanceOf(recharge))
        assertEquals("lending is not spending", 0L, Totals.spent(listOf(txn(recharge))))
        val sumit = repository.findPayeeByName("Sumit")!!.id
        val line = ledger.observeHistory(sumit).first().single()
        assertEquals("You lent", line.title)
        assertTrue(line.detail!!, line.detail!!.startsWith("Paid to Jio"))

        // His money back, sent straight from him, settles it.
        row(23900, Direction.CREDIT, "Sumit", TxnKind.LOAN_REPAID)
        assertTrue(db.ledgerDao().balances().isEmpty())
    }

    @Test
    fun aSisterCanPayBackHerBrothersLoan() = runBlocking {
        row(500000, Direction.DEBIT, "Rohit", TxnKind.LOAN_GIVEN)
        val fromSister = row(500000, Direction.CREDIT, "Priya", TxnKind.INCOME)
        edit(fromSister, TxnKind.LOAN_REPAID, "Rohit")

        assertTrue("nobody owes anybody", db.ledgerDao().balances().isEmpty())
        assertEquals("a repayment is not income", 0L, Totals.income(listOf(txn(fromSister))))
        assertEquals(repository.findPayeeByName("Priya")!!.id, txn(fromSister).payeeId)
    }

    @Test
    fun theLoanGoesBackToThePayeeWhenThePersonIsClearedOrItIsNoLongerALoan() = runBlocking {
        val recharge = row(23900, Direction.DEBIT, "JIO PREPAID", TxnKind.SPEND)
        edit(recharge, TxnKind.LOAN_GIVEN, "Sumit")
        edit(recharge, TxnKind.LOAN_GIVEN, null)
        assertNull(txn(recharge).ledgerPayeeId)

        edit(recharge, TxnKind.LOAN_GIVEN, "Sumit")
        edit(recharge, TxnKind.SPEND, "Sumit")
        assertNull("plain spending has nobody owing it", txn(recharge).ledgerPayeeId)
        assertTrue(db.ledgerDao().balances().isEmpty())
    }

    @Test
    fun alwaysDoThisForJioDoesNotMakeEveryRechargeALoan() = runBlocking {
        val recharge = row(23900, Direction.DEBIT, "JIO PREPAID", TxnKind.SPEND)
        edit(recharge, TxnKind.LOAN_GIVEN, "Sumit", remember = true)
        assertNull(repository.getPayee(txn(recharge).payeeId!!)!!.defaultKind)

        val next = row(23900, Direction.DEBIT, "JIO PREPAID", at = now)
        assertEquals(TxnKind.SPEND, txn(next).kind)
    }

    @Test
    fun mergingMovesLoansMadeThroughSomeoneElse() = runBlocking {
        val recharge = row(23900, Direction.DEBIT, "JIO PREPAID", TxnKind.SPEND)
        edit(recharge, TxnKind.LOAN_GIVEN, "Sumit K")
        val lent = row(100000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        val source = repository.findPayeeByName("Sumit K")!!.id

        RulesRepository(db).mergePayees(source, txn(lent).payeeId!!)
        assertEquals(123900L, balanceOf(lent))
        assertEquals(txn(lent).payeeId, txn(recharge).ledgerPayeeId)
    }

    @Test
    fun theEditorSeesTheBalanceWithoutThePaymentBeingEdited() = runBlocking {
        row(200000, Direction.DEBIT, "Sumit", TxnKind.LOAN_GIVEN)
        val back = row(50000, Direction.CREDIT, "Sumit", TxnKind.LOAN_REPAID)
        val sumit = txn(back).payeeId!!
        assertEquals(150000L, db.ledgerDao().balance(sumit)!!.balancePaise)
        assertEquals(200000L, ledger.balanceWithout(sumit, txn(back)))
        assertEquals(150000L, ledger.balanceWithout(sumit, null))
    }

    private suspend fun cards() = InboxRepository(db).build(db.transactionDao().getUnreviewed(), db.categoryDao().getAll()).cards
}
