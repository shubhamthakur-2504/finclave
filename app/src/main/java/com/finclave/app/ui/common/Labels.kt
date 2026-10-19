package com.finclave.app.ui.common

import com.finclave.app.data.db.AccountType
import com.finclave.app.data.db.CategoryType
import com.finclave.app.data.db.Source
import com.finclave.app.data.db.TxnKind
import com.finclave.app.data.db.TxnRow
import com.finclave.parsers.Channel
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

fun inr(paise: Long): String = Money.formatInr(paise)

val TxnKind.label: String
    get() = when (this) {
        TxnKind.SPEND -> "Spend"
        TxnKind.INCOME -> "Income"
        TxnKind.TRANSFER -> "Transfer"
        TxnKind.LOAN_GIVEN -> "Lent"
        TxnKind.LOAN_REPAID -> "Repaid to me"
        TxnKind.GIFT -> "Gift"
        TxnKind.INVESTMENT -> "Investment"
        TxnKind.REFUND -> "Refund"
        TxnKind.REVERSED -> "Reversed"
        TxnKind.BORROWED -> "Borrowed"
        TxnKind.REPAID_BY_ME -> "Paid back"
    }

/** One line on what choosing this kind does to the totals. */
val TxnKind.hint: String
    get() = when (this) {
        TxnKind.SPEND -> "Counts as spending."
        TxnKind.INCOME -> "Counts as income."
        TxnKind.TRANSFER -> "Between your own accounts or to cash. Not counted as spending or income."
        TxnKind.LOAN_GIVEN -> "Money you expect back. Not counted as spending."
        TxnKind.LOAN_REPAID -> "Someone paying you back. Not counted as income."
        TxnKind.GIFT -> "Given or received with nothing owed. Not counted in the totals."
        TxnKind.INVESTMENT -> "Savings or investment. Not counted as spending."
        TxnKind.REFUND -> "Money back for something you bought. Reduces spending."
        TxnKind.REVERSED -> "A failed payment or its reversal. Not counted in the totals."
        TxnKind.BORROWED -> "Money you have to give back. Not counted as income."
        TxnKind.REPAID_BY_ME -> "Paying back money you borrowed. Not counted as spending."
    }

fun kindsFor(direction: Direction): List<TxnKind> = when (direction) {
    Direction.DEBIT -> listOf(
        TxnKind.SPEND, TxnKind.TRANSFER, TxnKind.LOAN_GIVEN, TxnKind.REPAID_BY_ME, TxnKind.GIFT, TxnKind.INVESTMENT, TxnKind.REVERSED,
    )
    Direction.CREDIT -> listOf(
        TxnKind.INCOME, TxnKind.TRANSFER, TxnKind.LOAN_REPAID, TxnKind.BORROWED, TxnKind.REFUND, TxnKind.GIFT, TxnKind.REVERSED,
    )
}

val Channel.label: String
    get() = when (this) {
        Channel.UPI -> "UPI"
        Channel.IMPS -> "IMPS"
        Channel.NEFT -> "NEFT"
        Channel.RTGS -> "RTGS"
        Channel.POS -> "Card"
        Channel.ATM -> "ATM withdrawal"
        Channel.AUTO_DEBIT -> "Auto-debit"
        Channel.INTEREST -> "Interest"
        Channel.CHARGES -> "Bank charges"
        Channel.CHEQUE -> "Cheque"
        Channel.CASH -> "Cash"
        Channel.OTHER -> "Other"
    }

val AccountType.label: String
    get() = when (this) {
        AccountType.BANK -> "Bank account"
        AccountType.CREDIT_CARD -> "Credit card"
        AccountType.CASH -> "Cash"
        AccountType.WALLET -> "Wallet"
    }

val CategoryType.label: String
    get() = when (this) {
        CategoryType.ESSENTIAL -> "Essential"
        CategoryType.DISCRETIONARY -> "Discretionary"
        CategoryType.BILL -> "Bill"
        CategoryType.INCOME -> "Income"
        CategoryType.BANK_CHARGE -> "Bank charge"
        CategoryType.OTHER -> "Other"
    }

val Source.label: String
    get() = when (this) {
        Source.STATEMENT -> "Bank statement"
        Source.SHARE -> "Shared to FinClave"
        Source.MANUAL -> "Entered by hand"
        Source.NOTIFICATION -> "Captured automatically"
    }

/** The best available name for a row: the payee if known, otherwise what the bank called it. */
fun TxnRow.title(): String =
    payeeName
        ?: txn.rawPayeeName
        ?: txn.vpa
        ?: txn.notes?.takeIf { txn.channel == Channel.CASH || txn.source == Source.MANUAL }
        ?: when (txn.channel) {
            Channel.ATM, Channel.INTEREST, Channel.CHARGES, Channel.CASH -> txn.channel.label
            // A transfer whose bank text names nobody is only codes (UPI/RRN 4123.../...); the
            // full narration is still shown in the details.
            Channel.UPI, Channel.IMPS, Channel.NEFT, Channel.RTGS ->
                txn.notes ?: (txn.channel.label + if (txn.direction == Direction.CREDIT) " received" else " payment")
            else -> txn.narration ?: txn.channel.label
        }

private val DAY_HEADER = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)
private val DAY_HEADER_WITH_YEAR = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
private val FULL_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

fun dayHeader(date: LocalDate, today: LocalDate = LocalDate.now()): String = when {
    date == today -> "Today"
    date == today.minusDays(1) -> "Yesterday"
    date.year == today.year -> date.format(DAY_HEADER)
    else -> date.format(DAY_HEADER_WITH_YEAR)
}

fun fullDate(date: LocalDate): String = date.format(FULL_DATE)
fun clock(time: LocalTime): String = time.format(CLOCK).lowercase()
fun monthLabel(month: java.time.YearMonth): String = month.format(MONTH)
