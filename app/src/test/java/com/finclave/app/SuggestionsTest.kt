package com.finclave.app

import com.finclave.app.data.Timestamps
import com.finclave.app.data.db.HistoryRow
import com.finclave.app.data.db.RuleEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.smart.KindRules
import com.finclave.app.data.smart.RuleMatcher
import com.finclave.app.data.smart.Suggestions
import com.finclave.parsers.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class SuggestionsTest {

    private val day = 86_400_000L
    private val start = Timestamps.of(LocalDate.of(2026, 9, 1), LocalTime.of(7, 30))
    private var nextId = 1L

    private fun row(amount: Long, at: Long, payee: Long? = null, category: Long? = null, direction: Direction = Direction.DEBIT) =
        HistoryRow(nextId++, amount, direction, TxnKind.SPEND, category, payee, at)

    /** The milk vendor: ₹40 every morning for a month. */
    private fun dailyMilk(payee: Long = 7, category: Long? = 2, days: Int = 30) =
        (0 until days).map { row(4000, start + it * day, payee, category) }

    @Test
    fun theSamePayeeOutvotesEverythingElse() {
        val history = dailyMilk() + (0 until 10).map { row(4000, start + it * day, payee = 9, category = 5) }
        assertEquals(2L, Suggestions.predictCategories(4000, Direction.DEBIT, payeeId = 7, occurredAt = start, history = history).first())
    }

    @Test
    fun withoutAPayeeSimilarAmountsVote() {
        val history = dailyMilk(payee = 7, category = 2) + listOf(row(250000, start, payee = 8, category = 9))
        assertEquals(listOf(2L, 9L), Suggestions.predictCategories(4500, Direction.DEBIT, payeeId = null, occurredAt = start, history = history))
    }

    @Test
    fun moneyInIsPredictedOnlyFromMoneyIn() {
        val history = dailyMilk() + listOf(row(5000000, start, payee = 3, category = 17, direction = Direction.CREDIT))
        assertEquals(listOf(17L), Suggestions.predictCategories(5000000, Direction.CREDIT, null, start, history))
    }

    @Test
    fun aDailyVendorIsRecurringButOneOffShoppingIsNot() {
        val shopping = listOf(row(129900, start, 11), row(4500, start + 3 * day, 11), row(89000, start + 20 * day, 11))
        val recurrences = Suggestions.recurrences(dailyMilk() + shopping).associateBy { it.payeeId }
        val milk = assertNotNull(recurrences[7]).let { recurrences.getValue(7) }
        assertEquals(4000L, milk.typicalAmountPaise)
        assertEquals(1.0, milk.typicalGapDays, 0.01)
        assertNull("irregular amounts and gaps", recurrences[11])
    }

    @Test
    fun aPaymentWithNoPayeeIsMatchedToTheOneVendorItFits() {
        val recurrences = Suggestions.recurrences(dailyMilk())
        val tomorrow = start + 30 * day
        assertEquals(7L, Suggestions.guessPayee(4000, tomorrow, recurrences)?.payeeId)
        assertNull("wrong amount", Suggestions.guessPayee(129900, tomorrow, recurrences))
    }

    @Test
    fun twoVendorsAtTheSameAmountIsNoAnswer() {
        val paper = (0 until 30).map { row(4000, start + it * day + 3_600_000, payee = 8) }
        val recurrences = Suggestions.recurrences(dailyMilk() + paper)
        assertEquals(2, recurrences.size)
        assertNull(Suggestions.guessPayee(4000, start + 30 * day, recurrences))
    }

    @Test
    fun aRemembered_loanReadsAsRepaymentWhenMoneyComesBack() {
        assertEquals(TxnKind.LOAN_GIVEN, KindRules.forDirection(TxnKind.LOAN_GIVEN, Direction.DEBIT))
        assertEquals(TxnKind.LOAN_REPAID, KindRules.forDirection(TxnKind.LOAN_GIVEN, Direction.CREDIT))
        assertEquals(TxnKind.GIFT, KindRules.forDirection(TxnKind.GIFT, Direction.CREDIT))
        assertNull(KindRules.forDirection(TxnKind.INVESTMENT, Direction.CREDIT))
        assertNull(KindRules.forDirection(TxnKind.SPEND, Direction.DEBIT))
        assertEquals(TxnKind.LOAN_GIVEN, KindRules.toStored(TxnKind.LOAN_REPAID))
        assertNull(KindRules.toStored(TxnKind.INCOME))
    }

    @Test
    fun textRulesMatchInOrderAndRespectDirection() {
        val rules = listOf(
            RuleEntity(id = 1, pattern = "Mutual Fund", setKind = TxnKind.INVESTMENT, priority = 10, createdAt = 0),
            RuleEntity(id = 2, pattern = "hdfc", direction = Direction.CREDIT, setCategoryId = 4, priority = 20, createdAt = 0),
            RuleEntity(id = 3, pattern = "hdfc", setCategoryId = 5, priority = 30, createdAt = 0),
        )
        val text = RuleMatcher.text(null, "ACH D- HDFC MUTUAL FUND-12345678", null)
        assertEquals(TxnKind.INVESTMENT, RuleMatcher.kindFor(rules, text, Direction.DEBIT))
        assertEquals("the money-in rule is skipped for money out", 5L, RuleMatcher.categoryFor(rules, text, Direction.DEBIT))
        assertEquals(4L, RuleMatcher.categoryFor(rules, text, Direction.CREDIT))
        assertNull("an investment rule says nothing about money in", RuleMatcher.kindFor(rules, text, Direction.CREDIT))
    }

    @Test
    fun cardBillWording() {
        assertTrue(Suggestions.looksLikeCardBill("upi cred club cred.club@axisb"))
        assertTrue(Suggestions.looksLikeCardBill("bil/hdfc credit card payment"))
        assertTrue(Suggestions.looksLikeCardBill("cc bill paid"))
        assertFalse(Suggestions.looksLikeCardBill("credited by neft acme"))
        assertFalse(Suggestions.looksLikeCardBill("ramesh kumar milk"))
    }
}
