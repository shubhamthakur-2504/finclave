package com.finclave.parsers.text

/**
 * Who sent an SMS, as far as banking is concerned. Indian bank SMS come from DLT headers like
 * "JM-CENTBK-S" or "AX-SBIINB"; some phones show a verified name ("Central Bank of India")
 * instead. The message usually signs off too ("-CBoI", "- SBI").
 */
object SmsSenders {

    /** The middle part of a DLT header, or a sign-off in the text, to a bank's name. */
    private val HEADERS = listOf(
        Regex("""CENTBK|CBOI|CBIN""") to "Central Bank of India",
        Regex("""SBICRD|SBICARD|SBIPSG""") to "SBI Card",
        Regex("""SBI|CBSSBI|SBMSMS|YONO""") to "State Bank of India",
        Regex("""HDFC""") to "HDFC Bank",
        Regex("""ICICI""") to "ICICI Bank",
        Regex("""AXIS""") to "Axis Bank",
        Regex("""KOTAK""") to "Kotak Mahindra Bank",
        Regex("""PNB""") to "Punjab National Bank",
        Regex("""BOB|BARODA""") to "Bank of Baroda",
        Regex("""CANBNK|CANARA""") to "Canara Bank",
        Regex("""UNION|UBOI""") to "Union Bank of India",
        Regex("""IDFC""") to "IDFC First Bank",
        Regex("""INDUS""") to "IndusInd Bank",
        Regex("""YESB""") to "Yes Bank",
        Regex("""BOIIND|BOI""") to "Bank of India",
        Regex("""INDBNK|INDIANB""") to "Indian Bank",
        Regex("""IOB""") to "Indian Overseas Bank",
        Regex("""MAHABK|MAHB""") to "Bank of Maharashtra",
        Regex("""FEDBNK|FEDERAL""") to "Federal Bank",
        Regex("""PAYTM""") to "Paytm Payments Bank",
        Regex("""AIRTEL""") to "Airtel Payments Bank",
    )

    private val SIGN_OFFS = listOf(
        Regex("""(?i)-\s*CBoI\b|Central Bank of India""") to "Central Bank of India",
        Regex("""(?i)SBI Card""") to "SBI Card",
        Regex("""(?i)-\s*SBI\b|YONO SBI|Dear SBI Customer|State Bank of India""") to "State Bank of India",
        Regex("""(?i)HDFC Bank""") to "HDFC Bank",
        Regex("""(?i)ICICI Bank""") to "ICICI Bank",
        Regex("""(?i)Axis Bank""") to "Axis Bank",
        Regex("""(?i)Kotak""") to "Kotak Mahindra Bank",
    )

    private val PHONE_NUMBER = Regex("""^\+?[\d\s()-]{7,}$""")

    /** A DLT header as phones show it: "AD-CENTBK-T", "JM-SBIINB", "VM-HDFCBK". */
    private val DLT_HEADER = Regex("""^[A-Z0-9]{2}-[A-Z0-9]{3,10}(?:-[A-Z])?$""", RegexOption.IGNORE_CASE)

    private val LONG_DIGITS = Regex("""\d{7,}""")
    private val PROMOTIONAL_SUFFIX = Regex("""-\s*P$""", RegexOption.IGNORE_CASE)

    /** Operator short codes some banks send from. A person's number is never this short. */
    private val SHORT_CODE = Regex("""^\d{5,6}$""")

    /** Names a phone shows for a verified business sender. */
    private val BANK_DISPLAY_NAMES = (HEADERS.map { it.second } + listOf("SBI", "SBI Card", "CBoI", "Central Bank", "YONO SBI"))
        .map { normalize(it) }
        .toSet()
    private val CARD = Regex("""(?i)credit card|\bcard\s*(?:no\.?|ending|xx)|\bcard\s+[xX*]+\d""")

    /** True for a person's number: their texts are never bank alerts. */
    fun isPhoneNumber(sender: String?): Boolean = sender != null && PHONE_NUMBER.matches(sender.trim())

    /**
     * True only for senders a bank can send from and a person can't: a registered DLT header,
     * an operator short code, or a phone's verified business name for a bank.
     *
     * This is an allow-list on purpose. Anyone can text a perfect copy of a bank SMS from their
     * own phone, and it arrives under their number or their contact name ("Papa", "Rahul"); none
     * of those may ever become a transaction.
     */
    fun isBankSender(sender: String?): Boolean {
        val trimmed = sender?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (isPhoneNumber(trimmed)) return false
        if (SHORT_CODE.matches(trimmed)) return true
        // Anything carrying a phone number ("Bank Help 98765...") is a person, whatever else it says.
        if (LONG_DIGITS.containsMatchIn(trimmed)) return false
        // Since May 2025 operators mark each header with its message type: -T transactional, -S service,
        // -P promotional, -G government. Debit and credit alerts are never promotional.
        if (PROMOTIONAL_SUFFIX.containsMatchIn(trimmed)) return false
        if (DLT_HEADER.matches(trimmed)) return true
        // A header shown some other way ("CENTBK", "CENTBK-S"): capitals only, and a known bank's code.
        // Contact names are written in mixed case ("Bobby"), so they don't get here.
        if (trimmed == trimmed.uppercase() && HEADERS.any { it.first.containsMatchIn(trimmed.replace(Regex("""[^A-Z0-9]"""), "")) }) return true
        return normalize(trimmed) in BANK_DISPLAY_NAMES
    }

    private fun normalize(name: String): String = name.lowercase().replace(Regex("""[^a-z0-9]"""), "")

    /** The bank behind a message, from its sender or its sign-off; null when neither says. */
    fun bankOf(sender: String?, text: String): String? {
        val header = sender?.uppercase()?.replace(Regex("""[^A-Z]"""), "")
        if (!header.isNullOrEmpty()) HEADERS.firstOrNull { it.first.containsMatchIn(header) }?.let { return it.second }
        return SIGN_OFFS.firstOrNull { it.first.containsMatchIn(text) }?.second
    }

    /** True when the alert is about a credit card rather than a bank account. */
    fun isCardAlert(text: String): Boolean = CARD.containsMatchIn(text)
}
