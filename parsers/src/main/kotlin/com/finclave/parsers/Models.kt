package com.finclave.parsers

import java.time.LocalDate
import java.time.LocalTime

/** Bump when parser behaviour changes, so stored raw events can be re-parsed selectively. */
const val PARSER_VERSION = 3

enum class Direction { DEBIT, CREDIT }

enum class Channel { UPI, IMPS, NEFT, RTGS, POS, ATM, AUTO_DEBIT, INTEREST, CHARGES, CHEQUE, CASH, OTHER }

enum class ParseWarning {
    /** The amount was read without a currency marker next to it (typical of OCR), so it may be wrong. */
    AMOUNT_UNCERTAIN,
    STATUS_FAILED,
    STATUS_PENDING,
}

/**
 * What a parser could extract from one piece of text or one statement row.
 * Every source (statement, share, and later notifications) produces this same shape.
 */
data class ParsedTransaction(
    val amountPaise: Long,
    val direction: Direction,
    val channel: Channel = Channel.OTHER,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val payeeName: String? = null,
    val vpa: String? = null,
    val refNo: String? = null,
    val accountLast4: String? = null,
    val balanceAfterPaise: Long? = null,
    val narration: String? = null,
    val note: String? = null,
    val isReversal: Boolean = false,
    /** True when the source itself says the payee is a merchant (an online "Payment to"); null when it doesn't say. */
    val payeeIsBusiness: Boolean? = null,
    val warnings: List<ParseWarning> = emptyList(),
)
