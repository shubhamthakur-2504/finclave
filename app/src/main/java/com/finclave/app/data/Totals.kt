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
    fun spent(transactions: Iterable<TransactionEntity>): Long = transactions.sumOf(::spentOf)

    /** One transaction's part of [spent]: negative for a refund. */
    fun spentOf(transaction: TransactionEntity): Long = when {
        transaction.direction == Direction.DEBIT && transaction.kind == TxnKind.SPEND -> transaction.amountPaise - transaction.splitPaise
        transaction.direction == Direction.CREDIT && transaction.kind == TxnKind.REFUND -> -transaction.amountPaise
        else -> 0L
    }

    fun income(transactions: Iterable<TransactionEntity>): Long = transactions.sumOf {
        if (it.direction == Direction.CREDIT && it.kind == TxnKind.INCOME) it.amountPaise else 0L
    }

    /** Only spending and income need a category; a transfer or a loan is already fully described by its kind. */
    fun needsCategory(transaction: TransactionEntity): Boolean =
        transaction.categoryId == null && (transaction.kind == TxnKind.SPEND || transaction.kind == TxnKind.INCOME)
}
