package com.finclave.parsers

/**
 * Reads the narration/description column of a bank statement, e.g.
 *   UPI-RAMESH KUMAR-ramesh@okaxis-UTIB0000123-412345678901-milk          (HDFC style)
 *   TO TRANSFER-UPI/DR/412345678901/RAMESH K/SBIN/ramesh@oksbi/Payment--  (SBI style)
 *   UPI/P2A/412345678901/RAMESH KUMAR/State Bank/milk                     (Axis style)
 *
 * Banks disagree on field order, so instead of one pattern per bank the narration is split on
 * its delimiter and each piece is classified (reference, UPI ID, bank, noise). What is left
 * over is the payee name and, after it, the user's note.
 */
object NarrationParser {

    data class Info(
        val channel: Channel,
        val payeeName: String? = null,
        val vpa: String? = null,
        val refNo: String? = null,
        val note: String? = null,
        val isReversal: Boolean = false,
    )

    private val WHITESPACE = Regex("""\s+""")
    private val UPI_MARK = Regex("""(?<![A-Z])UPI""")
    private val REVERSAL = Regex("""\b(REV|REVERSAL|REVERSED|RVSL|RETURN|RETURNED|REFUND|REFUNDED)\b""")
    private val RRN = Regex("""(?<!\d)\d{12}(?!\d)""")
    private val IFSC = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")
    private val MASKED_ACCOUNT = Regex("""^[\dXx*]*[Xx*]{2,}[\dXx*]*$""")
    private val TRANSFER_REF = Regex("""^[A-Z]{1,8}\d{6,}[A-Z0-9]*$""")
    /** A label in front of a reference number: "RRN 412345678901", "UTR:4123...". */
    private val MANDATE = Regex("""MANDATE""")
    const val AUTOPAY_NOTE = "UPI AutoPay"

    private val REF_LABEL = Regex("""^(?:RRN|UTR|REF(?:ERENCE)?(?: ?NO)?|TXN(?: ?ID)?)[\s.:#-]*(?=\d)""", RegexOption.IGNORE_CASE)

    private val NOISE_WORDS = setOf(
        "TO", "BY", "TRANSFER", "TRF", "TFR", "UPI", "UPIAR", "UPIAB", "IMPS", "NEFT", "RTGS", "MMT",
        "DR", "CR", "P2A", "P2M", "P2V", "P2P", "IN", "OUT", "REV", "RET", "MB", "MOB", "INB", "IB",
        "INET", "FT", "NA", "INWARD", "OUTWARD", "INW", "OUTW", "REVERSAL", "RETURN", "REFUND", "MOBILE",
        "BANKING", "FUND", "FUNDS", "XUTR",
    )

    private val GENERIC_NOTE = Regex(
        """^(PAY(MENT)?( .*)?|PAID( .*)?|SENT( .*)?|UPI( .*)?|N/?A|NIL|NONE|NO REMARKS?|OTHERS?|TRANSFER|COLLECT.*|""" +
            """GENERATING DYNAMIC.*|MERCHANT( .*)?|OID.*|REQUEST.*|PHONEPE|GPAY|PAYTM|BHIM|VERIFIED MERCHANT)$""",
    )

    private val BANK_CODES = setOf(
        "SBIN", "HDFC", "ICIC", "UTIB", "KKBK", "PUNB", "BARB", "CNRB", "UBIN", "YESB", "IDFB", "INDB",
        "IDIB", "CBIN", "BKID", "IOBA", "FDRL", "PYTM", "AIRP", "JIOP", "MAHB", "UCBA", "PSIB", "KARB",
        "KVBL", "SIBL", "TMBL", "CIUB", "RATN", "DBSS", "AUBL", "ESFB", "UTKS", "NSPB", "FINO", "IPOS",
        "JAKA", "BDBL", "CSBK", "DLXB", "DCBL", "IBKL", "SCBL", "HSBC", "CITI", "UJVN", "JSFB", "NESF",
    )
    private val BANK_SHORT_NAMES = setOf(
        "SBI", "ICICI", "AXIS", "KOTAK", "PNB", "BOB", "BOI", "CBI", "IDBI", "YES", "IDFC", "INDUSIND",
        "FEDERAL", "CANARA", "UNION", "RBL", "DBS", "IOB", "UCO", "BOM", "KVB", "TMB", "CUB", "DCB",
        "CSB", "SIB", "KBL", "BANDHAN", "EQUITAS", "UJJIVAN", "AIRTEL", "FINO",
    )
    private val BANK_WORD = Regex("""\bBANK\b|\bBK\b""")

    private val POS_NOISE = Regex(
        """\b(POS|PUR|PURCHASE|ECOM|PCD|VPS|IPS|MPS|VIN|DEBIT CARD|CARD|TXN|REF|NO|VISA|RUPAY|MASTERCARD)\b""",
    )
    private val CARD_LIKE = Regex("""[\dXx*]{6,}""")

    fun parse(narration: String): Info {
        val text = WHITESPACE.replace(narration.trim(), " ")
        val upper = text.uppercase()
        val vpaAnywhere = Names.findVpa(text)
        var channel = detectChannel(upper)
        if (channel == Channel.OTHER && vpaAnywhere != null) channel = Channel.UPI
        val isReversal = REVERSAL.containsMatchIn(upper)

        return when (channel) {
            Channel.UPI, Channel.IMPS, Channel.NEFT, Channel.RTGS -> parseTransfer(text, channel, isReversal)
            Channel.POS -> Info(channel, payeeName = posMerchant(text), isReversal = isReversal)
            else -> Info(channel, vpa = vpaAnywhere, refNo = RRN.find(text)?.value, isReversal = isReversal)
        }
    }

    internal fun detectChannel(upper: String): Channel = when {
        UPI_MARK.containsMatchIn(upper) -> Channel.UPI
        Regex("""\bIMPS\b|\bMMT\b""").containsMatchIn(upper) -> Channel.IMPS
        Regex("""\bNEFT\b""").containsMatchIn(upper) -> Channel.NEFT
        Regex("""\bRTGS\b""").containsMatchIn(upper) -> Channel.RTGS
        Regex("""\bATM\b|\bATW\b|\bNWD\b|\bEAW\b|\bAWB\b|\bCWDR\b|CASH ?WDL|CASH WITHDRAWAL""").containsMatchIn(upper) -> Channel.ATM
        Regex("""\bPOS\b|\bPUR\b|\bECOM\b|\bPCD\b|\bVPS\b|\bIPS\b|\bMPS\b|\bVIN\b|DEBIT CARD|\bVISA\b|\bRUPAY\b|\bMASTERCARD\b""")
            .containsMatchIn(upper) -> Channel.POS
        Regex("""CHRG|CHARGES?\b|\bCHGS?\b|\bFEES?\b|\bGST\b|\bAMC\b|MIN ?BAL|PENALTY|\bCESS\b""").containsMatchIn(upper) -> Channel.CHARGES
        Regex("""\bINT\.? ?PD\b|\bINTEREST\b|\bINT\.? ?CR\b|\bSB ?INT\b|\bINT:""").containsMatchIn(upper) -> Channel.INTEREST
        Regex("""\bACH\b|\bNACH\b|\bECS\b|\bSI[-/ ]|STANDING INSTRUCTION|\bAUTOPAY\b|\bMANDATE\b|\bEMI\b|\bBIL/|\bBILLPAY\b|\bBBPS\b|\bSIP\b""")
            .containsMatchIn(upper) -> Channel.AUTO_DEBIT
        Regex("""\bCHQ\b|CHEQUE|\bCLG\b|CLEARING|\bCTS\b""").containsMatchIn(upper) -> Channel.CHEQUE
        else -> Channel.OTHER
    }

    private fun parseTransfer(text: String, channel: Channel, isReversal: Boolean): Info {
        val delimiter = when {
            text.count { it == '/' } >= 2 -> '/'
            text.count { it == '*' } >= 2 -> '*'
            text.count { it == '-' } >= 2 -> '-'
            else -> null
        }
        var tokens = (if (delimiter != null) text.split(delimiter) else splitUndelimited(text))
            .map { REF_LABEL.replace(it.trim(), "").trim('-', '.', ':', ',').trim() }
            .filter { it.isNotEmpty() }
        if (delimiter == '-') tokens = rejoinHyphenatedVpa(tokens)

        var vpa: String? = null
        var refNo: String? = null
        val candidates = ArrayList<String>()

        for (token in tokens) {
            val upper = token.uppercase()
            val compact = upper.replace(" ", "")
            if (vpa == null && token.contains('@')) {
                val found = Names.findVpa(token)
                if (found != null) {
                    vpa = found
                    continue
                }
            }
            if (IFSC.matches(compact)) continue
            if (compact.all { it.isDigit() }) {
                if (refNo == null && isRef(compact, channel)) refNo = compact
                continue
            }
            if (MASKED_ACCOUNT.matches(compact)) continue
            if (isNoise(upper)) continue
            if (!token.contains(' ') && isIdLike(compact)) {
                // NEFT/RTGS references carry a letter prefix (N123456789012, HDFCN2628...).
                if (refNo == null && channel != Channel.UPI && TRANSFER_REF.matches(compact)) refNo = compact
                continue
            }
            val remarkAndName = splitRemarkAndName(token)
            if (remarkAndName != null) {
                // The name is the payee; the remark is the note, so it goes after.
                candidates.add(remarkAndName.second)
                remarkAndName.first?.let { candidates.add(it) }
                continue
            }
            candidates.add(stripNoisePrefix(token))
        }

        if (refNo == null) refNo = RRN.find(text)?.value

        val meaningful = candidates.filter { it.length >= 2 && !GENERIC_NOTE.matches(it.uppercase()) }
        // The name always precedes the bank, so the first piece wins even if it mentions a bank
        // ("HDFC BANK CREDIT CARD"). Only a bare bank code can never be the payee.
        val payee = meaningful.firstOrNull { !isBankCode(it.uppercase()) } ?: meaningful.firstOrNull()
        val note = meaningful.dropWhile { it !== payee }.drop(1).firstOrNull { !isBank(it.uppercase()) }
            // A UPI mandate being executed is an AutoPay debit (subscriptions, EMIs); say so plainly.
            ?.let { if (MANDATE.containsMatchIn(it.uppercase())) AUTOPAY_NOTE else it }

        return Info(
            channel = channel,
            payeeName = payee?.let(Names::stripHonorific),
            vpa = vpa,
            refNo = refNo,
            note = note,
            isReversal = isReversal,
        )
    }

    /**
     * HDFC separates fields with '-', which is also legal inside a UPI ID ("gpay-1122@okbizaxis").
     * If the piece before the '@' piece has no space and a separate name piece precedes it,
     * treat it as the front half of the UPI ID.
     */
    private fun rejoinHyphenatedVpa(tokens: List<String>): List<String> {
        val at = tokens.indexOfFirst { it.contains('@') }
        if (at < 2) return tokens
        val previous = tokens[at - 1]
        val nameBefore = tokens.subList(0, at - 1).any { !isNoise(it.uppercase()) }
        if (previous.contains(' ') || !nameBefore || isNoise(previous.uppercase())) return tokens
        return tokens.subList(0, at - 1) + listOf(previous + "-" + tokens[at]) + tokens.subList(at + 1, tokens.size)
    }

    /**
     * Central Bank of India joins the UPI remark and the sender's name with one underscore:
     * "Pay_Mr RAMESH KUMAR", "Payment from PhonePe_SURESH KU", "UPI_AMIT SHARMA".
     * Returns (remark or null, name), or null when the piece is not of that shape. A single word
     * on the right is only taken as a name when the left side is a generic remark, so that
     * something like "BIG_BAZAAR" stays whole.
     */
    private fun splitRemarkAndName(token: String): Pair<String?, String>? {
        if (token.count { it == '_' } != 1 || token.contains('@')) return null
        val left = token.substringBefore('_').trim()
        val right = token.substringAfter('_').trim()
        if (right.count { it.isLetter() } < 2 || right.any { it.isDigit() }) return null
        val leftIsGeneric = left.isEmpty() || isNoise(left.uppercase()) || GENERIC_NOTE.matches(left.uppercase())
        if (!right.contains(' ') && !leftIsGeneric) return null
        val remark = left.takeUnless { it.isEmpty() || isNoise(it.uppercase()) }
        return remark to WHITESPACE.replace(right, " ")
    }

    private fun isRef(digits: String, channel: Channel): Boolean = when (channel) {
        Channel.UPI, Channel.IMPS -> digits.length == 12
        else -> digits.length in 10..22
    }

    private fun isNoise(upper: String): Boolean {
        val words = upper.split(Regex("""[^A-Z0-9]+""")).filter { it.isNotEmpty() }
        return words.isEmpty() || words.all { it in NOISE_WORDS }
    }

    /**
     * A narration with no usable delimiter ("UPI 412345678901 RAMESH KUMAR"): every word that is
     * a number, UPI ID or id stands alone, and the runs of ordinary words between them stay together.
     */
    private fun splitUndelimited(text: String): List<String> {
        val out = ArrayList<String>()
        val run = StringBuilder()
        fun flush() {
            if (run.isNotEmpty()) out.add(run.toString())
            run.clear()
        }
        for (word in text.split(' ')) {
            val upper = word.uppercase()
            val standsAlone = word.contains('@') || upper.any { it.isDigit() } || upper in NOISE_WORDS
            if (standsAlone) {
                flush()
                out.add(word)
            } else {
                if (run.isNotEmpty()) run.append(' ')
                run.append(word)
            }
        }
        flush()
        return out
    }

    /** Long single-word letter+digit blobs are bank-internal ids, never names. */
    private fun isIdLike(compact: String): Boolean =
        compact.length >= 10 && compact.all { it.isLetterOrDigit() } && compact.count { it.isDigit() } >= 3

    private fun isBankCode(upper: String): Boolean = upper in BANK_CODES || upper in BANK_SHORT_NAMES

    private fun isBank(upper: String): Boolean = isBankCode(upper) || BANK_WORD.containsMatchIn(upper)

    /** "TO TRANSFER-UPI RAMESH" style leftovers: drop leading noise words, keep the rest. */
    private fun stripNoisePrefix(token: String): String {
        val words = token.split(' ')
        val firstReal = words.indexOfFirst { it.uppercase().trim('-', '.', ':') !in NOISE_WORDS }
        return if (firstReal <= 0) token else words.drop(firstReal).joinToString(" ")
    }

    private fun posMerchant(text: String): String? {
        val pieces = if (text.contains('/')) text.split('/') else listOf(text)
        for (piece in pieces) {
            var cleaned = POS_NOISE.replace(piece.uppercase(), " ")
            cleaned = CARD_LIKE.replace(cleaned, " ")
            cleaned = WHITESPACE.replace(cleaned, " ").trim().trim('-', '.', ':', ',').trim()
            if (cleaned.count { it.isLetter() } >= 3) return cleaned
        }
        return null
    }
}
