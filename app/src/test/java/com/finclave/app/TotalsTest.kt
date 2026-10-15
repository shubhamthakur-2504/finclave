package com.finclave.app

import com.finclave.app.data.Totals
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TotalsTest {

    private fun txn(amount: Long, direction: Direction, kind: TxnKind, categoryId: Long? = null) = TransactionEntity(
        amountPaise = amount, occurredAt = 0, hasTime = false, direction = direction, channel = Channel.UPI,
        source = Source.MANUAL, kind = kind, categoryId = categoryId, dedupKey = "k$amount$kind", createdAt = 0, updatedAt = 0,
    )

    @Test
    fun onlySpendingAndRefundsMoveTheSpentTotal() {
        val month = listOf(
            txn(100_00, Direction.DEBIT, TxnKind.SPEND),
            txn(1500_00, Direction.DEBIT, TxnKind.LOAN_GIVEN),
            txn(300_00, Direction.DEBIT, TxnKind.GIFT),
            txn(2000_00, Direction.DEBIT, TxnKind.TRANSFER),
            txn(5000_00, Direction.DEBIT, TxnKind.INVESTMENT),
            txn(20_00, Direction.CREDIT, TxnKind.REFUND),
        )
        assertEquals(80_00L, Totals.spent(month))
    }

    @Test
    fun repaymentsAreNotIncome() {
        val month = listOf(
            txn(50000_00, Direction.CREDIT, TxnKind.INCOME),
            txn(500_00, Direction.CREDIT, TxnKind.LOAN_REPAID),
            txn(1000_00, Direction.CREDIT, TxnKind.TRANSFER),
        )
        assertEquals(50000_00L, Totals.income(month))
    }

    @Test
    fun onlySpendingAndIncomeAskForACategory() {
        assertTrue(Totals.needsCategory(txn(1, Direction.DEBIT, TxnKind.SPEND)))
        assertFalse(Totals.needsCategory(txn(1, Direction.DEBIT, TxnKind.SPEND, categoryId = 3)))
        assertFalse(Totals.needsCategory(txn(1, Direction.DEBIT, TxnKind.TRANSFER)))
        assertFalse(Totals.needsCategory(txn(1, Direction.DEBIT, TxnKind.LOAN_GIVEN)))
    }
}
