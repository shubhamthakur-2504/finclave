package com.finclave.parsers

/**
 * Tells businesses (MyJio, a kirana store, an employer) from people (a brother, a friend).
 *
 * It matters because a business is paid for the same thing every time, so its category can be
 * remembered, while a person can be paid for anything. When unsure the answer is "person":
 * that only means the app asks, whereas wrongly calling someone a business files their payments
 * under a category without asking.
 */
object PayeeTypes {

    /**
     * Payment gateways and merchant-only handles. Handles that individuals also use (Paytm's
     * @pt..., Mobikwik's @ikwik) are left out on purpose.
     */
    private val MERCHANT_VPA = Regex(
        """easebuzz|razorpay|^rzp|\.rzp|paytmqr|^paytm[.-]|bharatpe|@fbpe|billdesk|cashfree|payu|ccavenue|juspay|""" +
            """pinelabs|mswipe|ezetap|@okbiz|^q\d{6,}@|^gpay-\d|merchant""",
    )

    /** Words that only appear in business names. Matched as whole words. */
    private val BUSINESS_WORDS = setOf(
        "PVT", "PRIVATE", "LTD", "LIMITED", "LLP", "INC", "CORP", "CORPORATION", "CO", "COMPANY",
        "STORE", "STORES", "MART", "SHOP", "SHOPPE", "ENTERPRISE", "ENTERPRISES", "TRADERS", "TRADING", "AGENCY",
        "AGENCIES", "SERVICES", "SERVICE", "SOLUTIONS", "TECHNOLOGIES", "TECHNOLOGIE", "TECHNOLOGY", "TECH",
        "INDUSTRIES", "INDUSTRY", "INTERNATIONAL", "GLOBAL", "INDIA", "VENTURES", "GROUP", "HOLDINGS",
        "MEDICAL", "MEDICALS", "PHARMA", "PHARMACY", "CHEMIST", "CHEMISTS", "HOSPITAL", "CLINIC", "DIAGNOSTICS", "LAB", "LABS",
        "RESTAURANT", "HOTEL", "CAFE", "FOODS", "FOOD", "BAKERY", "SWEETS", "DHABA", "KITCHEN",
        "KIRANA", "GENERAL", "SUPERMARKET", "SUPER", "BAZAAR", "BAZAR", "MALL", "CENTRE", "CENTER",
        "PETROL", "PETROLEUM", "FUELS", "FILLING", "MOTORS", "AUTOMOBILES", "GARAGE",
        "ELECTRICALS", "ELECTRONICS", "MOBILES", "TELECOM", "COMMUNICATION", "COMMUNICATIONS", "NETWORKS",
        "BANK", "FINANCE", "FINANCIAL", "FINSERV", "CAPITAL", "INSURANCE", "SECURITIES", "BROKING", "MUTUAL", "FUND",
        "SCHOOL", "COLLEGE", "ACADEMY", "INSTITUTE", "CLASSES", "TUITION", "UNIVERSITY",
        "TRAVELS", "TOURS", "TRANSPORT", "LOGISTICS", "COURIER", "CARGO",
        "BROADBAND", "CABLE", "DTH", "RECHARGE", "BILL", "BILLS", "ELECTRICITY", "POWER", "GAS", "WATER",
        "MUNICIPAL", "CORPORATION", "NIGAM", "BOARD", "GOVT", "GOVERNMENT", "TRUST", "FOUNDATION", "SOCIETY",
        "WEB", "ONLINE", "RECHARGES", "PREPAID", "POSTPAID", "RAILWAYS", "RAILWAY", "DAIRY", "SWEET", "TRAVELS", "PETROLEUM",
    )

    /** Brands and billers people pay by name. */
    private val BRANDS = setOf(
        "JIO", "MYJIO", "RELIANCE", "AIRTEL", "VODAFONE", "IDEA", "VI", "BSNL", "MTNL", "TATA", "TATAPLAY",
        "AMAZON", "FLIPKART", "MYNTRA", "MEESHO", "AJIO", "NYKAA", "SWIGGY", "ZOMATO", "ZEPTO", "BLINKIT",
        "BIGBASKET", "DMART", "JIOMART", "INSTAMART", "DUNZO", "UBER", "OLA", "RAPIDO", "IRCTC", "REDBUS",
        "MAKEMYTRIP", "GOIBIBO", "NETFLIX", "SPOTIFY", "HOTSTAR", "GOOGLE", "YOUTUBE", "APPLE", "MICROSOFT",
        "PHONEPE", "PAYTM", "CRED", "ZERODHA", "GROWW", "UPSTOX", "LIC", "HDFC", "ICICI", "SBI", "AXIS", "KOTAK",
        "MSEDCL", "MAHAVITARAN", "ADANI", "TORRENT", "BESCOM", "TNEB", "BSES", "TPDDL", "MAHANAGAR", "IGL", "MGL",
        "HPCL", "BPCL", "IOCL", "INDANE", "BHARATGAS", "HP", "SHELL", "NAYARA", "DOMINOS", "MCDONALDS", "KFC",
        "STARBUCKS", "PVR", "INOX", "BOOKMYSHOW", "DECATHLON", "LENSKART", "PHARMEASY", "NETMEDS", "APOLLO", "TATA1MG",
        "MSRTC", "KSRTC", "GSRTC", "APSRTC", "TSRTC", "UPSRTC", "BEST", "METRO",
    )

    /** What people save family members as in their contacts. Only a name made of these counts. */
    private val KIN = setOf(
        "PAPA", "PAPAJI", "DAD", "DADDY", "PITAJI", "MUMMY", "MUMMA", "MUMMI", "MAMMI", "MOMMY", "MOM", "MAA", "MA", "AAI", "AAI",
        "BHAI", "BHAIYA", "BHAIYYA", "BHAIJAAN", "DADA", "DIDI", "DI", "DIDU", "TAI", "BEHEN", "BEHENA", "BROTHER", "SISTER", "BRO", "SIS",
        "CHACHA", "CHACHU", "CHACHI", "MAMA", "MAMU", "MAMI", "MAUSI", "MASI", "MAUSA", "BUA", "FUFA", "NANA", "NANI", "DADI",
        "BHABHI", "VAHINI", "JIJU", "JIJA", "JIJAJI", "TAU", "TAUJI", "TAAI", "AJJI", "AJOBA", "AAJI", "AAJOBA", "WIFE", "HUSBAND",
        "SON", "BETA", "BETI", "DAUGHTER", "HOME", "GHAR", "FAMILY",
    )
    private val KIN_FILLERS = setOf("MY", "JI", "SAHAB", "DEAR", "LOVE")

    /** True for a contact name like "Papa", "Di", "Mummy Ji": a family member, by the user's own label. */
    fun looksLikeFamily(name: String?): Boolean {
        val words = name?.let(Names::normalize)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        return words.any { it in KIN } && words.all { it in KIN || it in KIN_FILLERS }
    }

    fun isLikelyBusiness(name: String?, vpa: String?): Boolean {
        val handle = vpa?.trim()?.lowercase()
        if (handle != null && MERCHANT_VPA.containsMatchIn(handle)) return true
        val words = name?.let(Names::normalize)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        if (words.any { it in BUSINESS_WORDS || it in BRANDS }) return true
        // A UPI ID named after a brand ("jio.recharge@...", "airtelpayments@...").
        val local = handle?.substringBefore('@')?.uppercase()?.split(Regex("""[^A-Z]+"""))?.filter { it.length >= 3 }.orEmpty()
        return local.any { it in BRANDS || BRANDS.any { brand -> brand.length >= 4 && it.startsWith(brand) } }
    }
}
