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
    private val CARD = Regex("""(?i)credit card|\bcard\s*(?:no\.?|ending|xx)|\bcard\s+[xX*]+\d""")

    /** True for a person's number: their texts are never bank alerts. */
    fun isPhoneNumber(sender: String?): Boolean = sender != null && PHONE_NUMBER.matches(sender.trim())

    /** The bank behind a message, from its sender or its sign-off; null when neither says. */
    fun bankOf(sender: String?, text: String): String? {
        val header = sender?.uppercase()?.replace(Regex("""[^A-Z]"""), "")
        if (!header.isNullOrEmpty()) HEADERS.firstOrNull { it.first.containsMatchIn(header) }?.let { return it.second }
        return SIGN_OFFS.firstOrNull { it.first.containsMatchIn(text) }?.second
    }

    /** True when the alert is about a credit card rather than a bank account. */
    fun isCardAlert(text: String): Boolean = CARD.containsMatchIn(text)
}
