package com.finclave.parsers.statement

import com.finclave.parsers.Channel
import com.finclave.parsers.Dates
import com.finclave.parsers.Direction
import com.finclave.parsers.Money
import com.finclave.parsers.Names
import com.finclave.parsers.NarrationParser
import com.finclave.parsers.ParsedTransaction
import java.time.LocalDate
import java.time.LocalTime

data class StatementResult(
    val bankName: String?,
    val accountLast4: String?,
    /** Oldest first, whatever order the file used. */
    val transactions: List<ParsedTransaction>,
    /** Rows under the header that held something but could not be read as a transaction. */
    val unreadableRows: Int,
    val hasBalanceColumn: Boolean,
    /** Consecutive row pairs whose balances were compared, and how many did not add up. */
    val balanceChecks: Int,
    val balanceMismatches: Int,
    val closingBalancePaise: Long?,
    /** Set when the file is a UPI app's history ("PhonePe") rather than a bank statement. */
    val upiApp: String? = null,
    /** The account holder's name as the statement prints it, so later messages can tell "from me" apart. */
    val holderNames: List<String> = emptyList(),
)

/**
 * Reads the transaction table out of a statement grid without knowing which bank produced it.
 * The header row is found by its column titles, each column is given a role, and every row
 * below it that starts with a date becomes a transaction.
 */
object StatementParser {

    private enum class Role { DATE, VALUE_DATE, NARRATION, REF, DEBIT, CREDIT, AMOUNT, DR_CR, BALANCE }

    private class Header(val rowIndex: Int, val columns: Map<Role, Int>)

    private class Row(
        val date: LocalDate,
        val time: LocalTime?,
        var narration: String,
        val refCell: String?,
        val amountPaise: Long,
        var direction: Direction?,
        val balancePaise: Long?,
    )

    private const val HEADER_SEARCH_ROWS = 80

    fun parse(table: List<List<String>>, fileName: String? = null): StatementResult {
        // A UPI app's history also has date, details and amount columns; it is told apart by its UTR column.
        UpiAppStatementParser.tryParse(table)?.let { return it }
        val header = findHeader(table) ?: throw StatementException(
            StatementException.Reason.NO_TRANSACTION_TABLE,
            "Couldn't find a transaction table in this file. It needs columns for date, description and amount.",
        )
        val cols = header.columns
        var unreadable = 0
        var sawNegativeAmount = false
        val rows = ArrayList<Row>()

        for (index in header.rowIndex + 1 until table.size) {
            val cells = table[index]
            if (cells.all { it.isBlank() }) continue
            fun cell(role: Role): String? = cols[role]?.let { cells.getOrNull(it) }?.takeIf { it.isNotBlank() }

            val stamp = (cell(Role.DATE) ?: cell(Role.VALUE_DATE))?.let(Dates::parseCell)
            if (stamp == null) {
                // A wrapped narration continues on its own row: text in the description, nothing else.
                val continuation = cell(Role.NARRATION)
                val amountsEmpty = listOf(Role.DEBIT, Role.CREDIT, Role.AMOUNT).all { cell(it) == null }
                if (continuation != null && amountsEmpty && cell(Role.DATE) == null && rows.isNotEmpty() && !looksLikeFooter(continuation)) {
                    rows.last().narration += " $continuation"
                }
                continue
            }

            val debit = Money.parse(cell(Role.DEBIT))?.takeIf { it.paise > 0 }
            val credit = Money.parse(cell(Role.CREDIT))?.takeIf { it.paise > 0 }
            val single = Money.parse(cell(Role.AMOUNT))?.takeIf { it.paise > 0 }
            val amountPaise: Long
            val direction: Direction?
            when {
                debit != null && credit == null -> { amountPaise = debit.paise; direction = Direction.DEBIT }
                credit != null && debit == null -> { amountPaise = credit.paise; direction = Direction.CREDIT }
                debit == null && credit == null && single != null -> {
                    amountPaise = single.paise
                    if (single.negative) sawNegativeAmount = true
                    direction = markerDirection(cell(Role.DR_CR)) ?: single.marker ?: if (single.negative) Direction.DEBIT else null
                }
                else -> {
                    // No amount at all (opening-balance lines and the like), or both a debit and a credit.
                    if (debit != null && credit != null) unreadable++
                    continue
                }
            }

            rows.add(
                Row(
                    date = stamp.date,
                    time = stamp.time,
                    narration = cell(Role.NARRATION).orEmpty(),
                    refCell = cell(Role.REF),
                    amountPaise = amountPaise,
                    direction = direction,
                    balancePaise = Money.parse(cell(Role.BALANCE))?.let { if (it.negative || it.marker == Direction.DEBIT) -it.paise else it.paise },
                ),
            )
        }

        // Banks disagree on newest-first vs oldest-first; work in chronological order from here on.
        if (rows.size >= 2 && rows.first().date.isAfter(rows.last().date)) rows.reverse()

        if (sawNegativeAmount) {
            // A single signed amount column: negatives were debits, so unmarked positives are credits.
            rows.filter { it.direction == null }.forEach { it.direction = Direction.CREDIT }
        } else {
            inferDirectionsFromBalance(rows)
        }
        unreadable += rows.count { it.direction == null }
        val usable = rows.filter { it.direction != null }

        var checks = 0
        var mismatches = 0
        for (i in 1 until usable.size) {
            val previous = usable[i - 1].balancePaise ?: continue
            val current = usable[i].balancePaise ?: continue
            checks++
            val delta = if (usable[i].direction == Direction.DEBIT) -usable[i].amountPaise else usable[i].amountPaise
            if (previous + delta != current) mismatches++
        }

        val preamble = table.take(header.rowIndex).flatten().filter { it.isNotBlank() }.joinToString(" ")
        val accountLast4 = findAccountLast4(preamble)
        val holderNames = findHolderNames(
            table.filterIndexed { i, cells ->
                val dateCell = (cols[Role.DATE] ?: cols[Role.VALUE_DATE])?.let { cells.getOrNull(it) }
                i < header.rowIndex || (i > header.rowIndex && dateCell?.let(Dates::parseCell) == null)
            },
        )
        return StatementResult(
            bankName = findBank(preamble) ?: fileName?.let(::findBank),
            accountLast4 = accountLast4,
            transactions = usable.map { toTransaction(it, accountLast4, holderNames) },
            unreadableRows = unreadable,
            hasBalanceColumn = cols[Role.BALANCE] != null,
            balanceChecks = checks,
            balanceMismatches = mismatches,
            closingBalancePaise = usable.lastOrNull()?.balancePaise,
            holderNames = holderNames,
        )
    }

    private fun toTransaction(row: Row, accountLast4: String?, holderNames: List<String>): ParsedTransaction {
        val info = NarrationParser.parse(row.narration)
        val refFromCell = row.refCell?.let(::normalizeRefCell)
        val transfer = info.channel in setOf(Channel.UPI, Channel.IMPS, Channel.NEFT, Channel.RTGS)
        // Some banks (Central Bank of India) print the sender's name on every UPI row, which on a
        // debit is the account holder. That is not who was paid, so it is no payee at all.
        val payeeName = info.payeeName?.takeUnless { name -> holderNames.any { Names.isSamePerson(name, it) } }
        return ParsedTransaction(
            amountPaise = row.amountPaise,
            direction = row.direction!!,
            channel = info.channel,
            date = row.date,
            time = row.time,
            payeeName = payeeName,
            vpa = info.vpa,
            // The narration's reference is the network's own (RRN/UTR); the ref column is often a cheque or branch number.
            refNo = info.refNo ?: refFromCell.takeIf { transfer || info.channel == Channel.CHEQUE },
            accountLast4 = accountLast4,
            balanceAfterPaise = row.balancePaise,
            narration = row.narration.replace(Regex("""\s+"""), " ").trim().ifEmpty { null },
            note = info.note,
            isReversal = info.isReversal,
        )
    }

    /** "0000412345678901" -> "412345678901"; placeholders like "-" or "0" -> null. */
    private fun normalizeRefCell(cell: String): String? {
        val compact = cell.replace(Regex("""[\s']"""), "").trimStart('0')
        return compact.takeIf { it.length >= 6 && it.any(Char::isDigit) }
    }

    private fun findHeader(table: List<List<String>>): Header? {
        for (index in 0 until minOf(table.size, HEADER_SEARCH_ROWS)) {
            val columns = LinkedHashMap<Role, Int>()
            table[index].forEachIndexed { col, title ->
                val role = roleOf(title) ?: return@forEachIndexed
                columns.putIfAbsent(role, col)
            }
            val hasDate = Role.DATE in columns || Role.VALUE_DATE in columns
            val hasAmount = Role.DEBIT in columns || Role.CREDIT in columns || Role.AMOUNT in columns
            if (hasDate && hasAmount && Role.NARRATION in columns) return Header(index, columns)
        }
        return null
    }

    private fun roleOf(title: String): Role? {
        val words = title.lowercase().split(Regex("""[^a-z]+""")).filter { it.isNotEmpty() }.toSet()
        if (words.isEmpty() || words.size > 6) return null
        fun has(vararg options: String) = options.any { it in words }
        val debit = has("debit", "debits", "withdrawal", "withdrawals", "withdraw", "dr")
        val credit = has("credit", "credits", "deposit", "deposits", "cr")
        return when {
            debit && credit -> Role.DR_CR
            has("value") && has("date", "dt") -> Role.VALUE_DATE
            has("date", "dt") -> Role.DATE
            has("balance", "bal") -> Role.BALANCE
            debit -> Role.DEBIT
            credit -> Role.CREDIT
            has("amount", "amt") -> Role.AMOUNT
            has("narration", "description", "particulars", "particular", "remarks", "remark", "details") -> Role.NARRATION
            has("ref", "reference", "chq", "cheque", "utr", "instrument") -> Role.REF
            has("type") -> Role.DR_CR
            else -> null
        }
    }

    private fun markerDirection(cell: String?): Direction? {
        val value = cell?.trim()?.lowercase()?.trimEnd('.') ?: return null
        return when {
            value in setOf("dr", "d", "debit", "withdrawal", "w") -> Direction.DEBIT
            value in setOf("cr", "c", "credit", "deposit") -> Direction.CREDIT
            else -> null
        }
    }

    /** With one unsigned amount column and no Dr/Cr marker, the running balance says which way money moved. */
    private fun inferDirectionsFromBalance(rows: List<Row>) {
        for (i in rows.indices) {
            val row = rows[i]
            if (row.direction != null) continue
            val current = row.balancePaise ?: continue
            val previous = rows.getOrNull(i - 1)?.balancePaise ?: continue
            row.direction = when (current - previous) {
                row.amountPaise -> Direction.CREDIT
                -row.amountPaise -> Direction.DEBIT
                else -> null
            }
        }
    }

    private fun looksLikeFooter(text: String): Boolean =
        Regex("""(?i)\b(total|closing balance|opening balance|statement summary|page \d+|end of statement|generated on)\b""")
            .containsMatchIn(text)

    private val ACCOUNT_NUMBER = Regex(
        """(?i)\b(?:a/c|acc(?:oun)?t)\b\.?\s*(?:no|number|num)?\b\.?\s*[:#\-]?[\s_']*([0-9Xx*][0-9Xx*\- ]{5,24})""",
    )

    private val HOLDER_PATTERNS = listOf(
        Regex("""\bDOWNLOADED BY\s+([A-Z][A-Z .]{2,60}?)\s+ON\b"""),
        Regex("""\b(?:CUSTOMER|ACCOUNT|A/C)\s*(?:HOLDER)?\s*NAME\s*[:\-]\s*([A-Z][A-Z .]{2,60})"""),
        Regex("""^NAME\s*[:\-]\s*([A-Z][A-Z .]{2,60})$"""),
        Regex("""^((?:MR|MRS|MS|MISS|SHRI|SMT)\.?\s+[A-Z][A-Z .]{2,60})$"""),
    )

    /** The account holder's name, from the lines around the table that state it. */
    private fun findHolderNames(table: List<List<String>>): List<String> {
        val names = LinkedHashSet<String>()
        for (cell in table.asSequence().flatten()) {
            if (cell.isBlank()) continue
            for (line in cell.uppercase().lines()) {
                val trimmed = line.trim()
                for (pattern in HOLDER_PATTERNS) {
                    val name = pattern.find(trimmed)?.groupValues?.get(1)?.trim()?.trimEnd('.') ?: continue
                    if (name.count { it.isLetter() } >= 4) names.add(name)
                }
            }
        }
        return names.toList()
    }

    private fun findAccountLast4(preamble: String): String? {
        for (m in ACCOUNT_NUMBER.findAll(preamble)) {
            val digits = m.groupValues[1].filter(Char::isDigit)
            if (digits.length >= 4) return digits.takeLast(4)
        }
        return null
    }

    private val IFSC = Regex("""\b([A-Z]{4})0[A-Z0-9]{6}\b""")
    private val IFSC_BANKS = mapOf(
        "HDFC" to "HDFC Bank", "ICIC" to "ICICI Bank", "SBIN" to "State Bank of India", "UTIB" to "Axis Bank",
        "KKBK" to "Kotak Mahindra Bank", "CBIN" to "Central Bank of India", "PUNB" to "Punjab National Bank",
        "BARB" to "Bank of Baroda", "CNRB" to "Canara Bank", "UBIN" to "Union Bank of India", "YESB" to "Yes Bank",
        "IDFB" to "IDFC First Bank", "INDB" to "IndusInd Bank", "IDIB" to "Indian Bank", "BKID" to "Bank of India",
        "IOBA" to "Indian Overseas Bank", "FDRL" to "Federal Bank", "IBKL" to "IDBI Bank", "MAHB" to "Bank of Maharashtra",
        "UCBA" to "UCO Bank", "PSIB" to "Punjab & Sind Bank", "RATN" to "RBL Bank", "AUBL" to "AU Small Finance Bank",
        "PYTM" to "Paytm Payments Bank", "AIRP" to "Airtel Payments Bank", "BDBL" to "Bandhan Bank",
    )
    /** Checked in order, so the more specific names come before the names they contain. */
    private val BANK_NAMES = listOf(
        "CENTRAL BANK OF INDIA" to "Central Bank of India", "STATE BANK OF INDIA" to "State Bank of India",
        "UNION BANK OF INDIA" to "Union Bank of India", "INDIAN OVERSEAS BANK" to "Indian Overseas Bank",
        "BANK OF BARODA" to "Bank of Baroda", "BANK OF MAHARASHTRA" to "Bank of Maharashtra",
        "PUNJAB NATIONAL BANK" to "Punjab National Bank", "PUNJAB & SIND" to "Punjab & Sind Bank",
        "HDFC" to "HDFC Bank", "ICICI" to "ICICI Bank", "AXIS BANK" to "Axis Bank", "KOTAK" to "Kotak Mahindra Bank",
        "CANARA" to "Canara Bank", "INDUSIND" to "IndusInd Bank", "YES BANK" to "Yes Bank", "IDFC" to "IDFC First Bank",
        "FEDERAL BANK" to "Federal Bank", "IDBI" to "IDBI Bank", "UCO BANK" to "UCO Bank", "RBL BANK" to "RBL Bank",
        "BANDHAN" to "Bandhan Bank", "AU SMALL FINANCE" to "AU Small Finance Bank", "PAYTM PAYMENTS" to "Paytm Payments Bank",
        "AIRTEL PAYMENTS" to "Airtel Payments Bank", "INDIAN BANK" to "Indian Bank", "BANK OF INDIA" to "Bank of India",
        "SBI" to "State Bank of India",
    )

    private fun findBank(text: String): String? {
        val upper = text.uppercase()
        IFSC.find(upper)?.let { m -> IFSC_BANKS[m.groupValues[1]]?.let { return it } }
        return BANK_NAMES.firstOrNull { (needle, _) ->
            Regex("""(?<![A-Z])${Regex.escape(needle)}(?![A-Z])""").containsMatchIn(upper)
        }?.second
    }
}
