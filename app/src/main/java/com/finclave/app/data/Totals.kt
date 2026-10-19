package com.finclave.app.data

import com.finclave.app.data.db.TransactionEntity
import com.finclave.app.data.db.TxnKind
import com.finclave.parsers.Direction

/**
 * The one definition of "how much did I spend / earn". Everything that shows a total uses it,
 * so lending, gifts, transfers and investments are kept out of spending consistently.
 */
object Totals {

    /** Spending, net of refunds. Of a split payment only the user's own share counts; the rest is owed back. */
    fun spent(transactions: Iterable<TransactionEntity>): Long = transactions.sumOf {
        when {
            it.direction == Direction.DEBIT && it.kind == TxnKind.SPEND -> it.amountPaise - it.splitPaise
            it.direction == Direction.CREDIT && it.kind == TxnKind.REFUND -> -it.amountPaise
            else -> 0L
        }
    }

    fun income(transactions: Iterable<TransactionEntity>): Long = transactions.sumOf {
        if (it.direction == Direction.CREDIT && it.kind == TxnKind.INCOME) it.amountPaise else 0L
    }

    /** Only spending and income need a category; a transfer or a loan is already fully described by its kind. */
    fun needsCategory(transaction: TransactionEntity): Boolean =
        transaction.categoryId == null && (transaction.kind == TxnKind.SPEND || transaction.kind == TxnKind.INCOME)
}
