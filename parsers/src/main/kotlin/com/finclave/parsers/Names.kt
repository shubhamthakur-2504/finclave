package com.finclave.parsers

/** Helpers for payee names and UPI IDs as they appear in statements, alerts and receipts. */
object Names {

    private val VPA = Regex("""[A-Za-z0-9][A-Za-z0-9._-]*@[A-Za-z][A-Za-z0-9]+""")
    private val ACRONYMS = setOf(
        "LIC", "SBI", "HDFC", "ICICI", "IRCTC", "BSNL", "UPI", "ATM", "KFC", "BPCL", "HPCL", "IOCL",
        "DTH", "NPS", "PPF", "EMI", "MF", "AMC", "IDFC", "IDBI", "PNB", "RBL", "DBS", "HSBC", "NSDL",
        "CDSL", "BSE", "NSE", "TCS", "ACT", "PVR", "INOX", "DMRC", "BMTC", "KSRTC", "MSEB", "LLP",
        "II", "III", "IV", "USA", "UAE", "UK",
    )

    /** First UPI ID in [text], ignoring e-mail addresses (a VPA handle has no dot-domain). */
    fun findVpa(text: String, startIndex: Int = 0): String? {
        for (m in VPA.findAll(text, startIndex)) {
            val after = text.substring(m.range.last + 1)
            val isEmail = Regex("""^\.[A-Za-z]{2,}""").containsMatchIn(after)
            if (!isEmail) return m.value.trimEnd('.', '-', '_').lowercase()
        }
        return null
    }

    /** Key used to recognise the same payee across sources: "Ramesh  Kumar." -> "RAMESH KUMAR". */
    fun normalize(name: String): String =
        name.uppercase().replace(Regex("""[^A-Z0-9 ]"""), " ").replace(Regex("""\s+"""), " ").trim()

    /** Banks shout names in capitals; show "RAMESH KUMAR" as "Ramesh Kumar" but leave mixed case alone. */
    fun display(name: String): String {
        val cleaned = name.replace(Regex("""\s+"""), " ").trim()
        if (cleaned.any { it.isLowerCase() }) return cleaned
        return cleaned.split(' ').joinToString(" ") { word ->
            if (word in ACRONYMS || word.none { it.isLetter() }) {
                word
            } else {
                word.lowercase().replaceFirstChar { it.titlecase() }
            }
        }
    }

    private val HONORIFIC = Regex("""^(?:MR|MRS|MS|MISS|SHRI|SMT|KUM)\.?\s+(?=\S)""", RegexOption.IGNORE_CASE)

    /** "Mr RAMESH KUMAR" -> "RAMESH KUMAR", so one person is one payee with or without the title. */
    fun stripHonorific(name: String): String = HONORIFIC.replace(name.trim(), "")

    /**
     * True when [candidate] names the same person as [fullName], allowing for the bank having
     * cut the candidate short ("Mr SHUBH", "SHUBHAM KAI" for "SHUBHAM KAILASH THAKUR").
     * Every word but the last must match exactly; the last may be a prefix.
     */
    fun isSamePerson(candidate: String, fullName: String): Boolean {
        val short = normalize(stripHonorific(candidate)).split(' ').filter { it.isNotEmpty() }
        val full = normalize(stripHonorific(fullName)).split(' ').filter { it.isNotEmpty() }
        if (short.isEmpty() || short.sumOf { it.length } < 4 || short.size > full.size) return false
        return short.indices.all { i -> if (i == short.lastIndex) full[i].startsWith(short[i]) else full[i] == short[i] }
    }

    /** A readable stand-in when only a UPI ID is known: "ramesh.milk@okaxis" -> "ramesh.milk". */
    fun fromVpa(vpa: String): String = vpa.substringBefore('@')
}
