package com.finclave.parsers

import com.finclave.parsers.text.OcrLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class MoneyTest {

    @Test
    fun parsesIndianAmountCells() {
        assertEquals(12345678L, Money.parse("1,23,456.78")!!.paise)
        assertEquals(50000L, Money.parse("₹ 500")!!.paise)
        assertEquals(50000L, Money.parse("Rs.500.00")!!.paise)
        assertEquals(4050L, Money.parse("INR 40.5")!!.paise)
    }

    @Test
    fun readsSignAndDrCrMarkers() {
        assertTrue(Money.parse("-40.00")!!.negative)
        assertTrue(Money.parse("(40.00)")!!.negative)
        assertFalse(Money.parse("40.00")!!.negative)
        assertEquals(Direction.DEBIT, Money.parse("500.00 Dr")!!.marker)
        assertEquals(Direction.CREDIT, Money.parse("500.00 CR.")!!.marker)
        assertNull(Money.parse("500.00")!!.marker)
    }

    @Test
    fun rejectsCellsThatAreNotAmounts() {
        assertNull(Money.parse(""))
        assertNull(Money.parse(null))
        assertNull(Money.parse("-"))
        assertNull(Money.parse("Credits"))
        assertNull(Money.parse("UPI-427412345601"))
    }

    @Test
    fun formatsWithIndianGrouping() {
        assertEquals("₹40", Money.formatInr(4000))
        assertEquals("₹40.50", Money.formatInr(4050))
        assertEquals("₹999", Money.formatInr(99900))
        assertEquals("₹1,000", Money.formatInr(100000))
        assertEquals("₹1,23,456.78", Money.formatInr(12345678))
        assertEquals("₹12,34,56,789", Money.formatInr(12345678900))
        assertEquals("-₹40", Money.formatInr(-4000))
        assertEquals("40.00", Money.formatInr(4000, withSymbol = false, alwaysShowPaise = true))
    }

    @Test
    fun editableFormRoundTrips() {
        assertEquals("40", Money.toEditable(4000))
        assertEquals("40.05", Money.toEditable(4005))
        assertEquals(4005L, Money.toPaise(Money.toEditable(4005)))
    }
}

class DatesTest {

    private val oct9 = LocalDate.of(2026, 10, 9)

    @Test
    fun numericDatesAreDayFirst() {
        assertEquals(oct9, Dates.find("on 09/10/26 ref")!!.date)
        assertEquals(oct9, Dates.find("09-10-2026")!!.date)
        assertEquals(oct9, Dates.find("09.10.2026")!!.date)
        assertEquals(oct9, Dates.find("2026-10-09")!!.date)
    }

    @Test
    fun monthNameDates() {
        assertEquals(oct9, Dates.find("on date 09Oct26 trf")!!.date)
        assertEquals(oct9, Dates.find("9 Oct 2026, 10:32 am")!!.date)
        assertEquals(oct9, Dates.find("09-Oct-2026")!!.date)
        assertEquals(oct9, Dates.find("9th October, 2026")!!.date)
        assertEquals(oct9, Dates.find("Oct 9, 2026 10:32 AM")!!.date)
        assertEquals(LocalDate.of(2026, 9, 30), Dates.find("30 Sept 2026")!!.date)
    }

    @Test
    fun timeNextToTheDateIsPickedUp() {
        assertEquals(LocalTime.of(10, 32), Dates.find("9 Oct 2026, 10:32 am")!!.time)
        assertEquals(LocalTime.of(22, 32), Dates.find("9 Oct 2026, 10:32 PM")!!.time)
        assertEquals(LocalTime.of(0, 5), Dates.find("9 Oct 2026 12:05 am")!!.time)
        assertEquals(LocalTime.of(10, 32), Dates.find("10:32 am on 09 Oct 2026")!!.time)
        assertEquals(LocalTime.of(10, 32, 11), Dates.find("on 2026-10-09:10:32:11.")!!.time)
        assertEquals(LocalTime.of(14, 5, 9), Dates.find("09/10/2026 14:05:09")!!.time)
        assertNull(Dates.find("on 09-10-26 to VPA")!!.time)
    }

    @Test
    fun aDistantTimeIsNotAttachedToTheDate() {
        val text = "Paid on 09-10-26 for the order placed with the merchant. Support is open until 21:00 daily."
        assertNull(Dates.find(text)!!.time)
    }

    @Test
    fun yearlessDateUsesTheReferenceDay() {
        assertEquals(LocalDate.of(2026, 10, 7), Dates.find("7 Oct, 6:05 pm", reference = oct9)!!.date)
        // 25 Dec seen on 9 Oct must be last year's, not two months in the future.
        assertEquals(LocalDate.of(2025, 12, 25), Dates.find("25 Dec, 6:05 pm", reference = oct9)!!.date)
        assertNull(Dates.find("7 Oct, 6:05 pm"))
    }

    @Test
    fun thingsThatLookLikeDatesButAreNot() {
        assertNull(Dates.find("Call 1800-258-6161 now"))
        assertNull(Dates.find("Rs.1,250.00 spent at AMAZON"))
        assertNull(Dates.find("32/13/2026"))
        assertNull(Dates.find("meeting at 5 pm tomorrow"))
    }

    @Test
    fun statementCellMustStartWithTheDate() {
        assertEquals(oct9, Dates.parseCell(" 09/10/2026 ")!!.date)
        assertEquals(oct9, Dates.parseCell("09 Oct 2026 10:32:11")!!.date)
        assertNull(Dates.parseCell("Opening Balance"))
        assertNull(Dates.parseCell("10,000.00"))
        assertNull(Dates.parseCell("Statement From : 01/10/2026"))
    }
}

class NarrationParserTest {

    @Test
    fun icicStyleWithNameBeforeVpa() {
        val info = NarrationParser.parse("UPI/RAMESH KUM/ramesh@okaxis/Payment fr/AXIS BANK/427412345601/ICI4f2b9c1d2e3f")
        assertEquals(Channel.UPI, info.channel)
        assertEquals("RAMESH KUM", info.payeeName)
        assertEquals("ramesh@okaxis", info.vpa)
        assertEquals("427412345601", info.refNo)
        assertNull(info.note)
    }

    @Test
    fun axisStyleKeepsTheUsersNote() {
        val info = NarrationParser.parse("UPI/P2A/427412345601/RAMESH KUMAR/State Bank Of India/milk bill")
        assertEquals("RAMESH KUMAR", info.payeeName)
        assertEquals("milk bill", info.note)
        assertEquals("427412345601", info.refNo)
    }

    @Test
    fun aBankNameIsNotThePayeeUnlessNothingElseIs() {
        assertEquals("RAMESH", NarrationParser.parse("UPI/427412345601/DR/RAMESH/SBIN/ramesh@oksbi").payeeName)
        assertEquals("HDFC BANK CREDIT CARD", NarrationParser.parse("UPI/HDFC BANK CREDIT CARD/427412345601/bill").payeeName)
    }

    @Test
    fun narrationWithoutDelimiters() {
        val info = NarrationParser.parse("UPI 427412345601 RAMESH KUMAR")
        assertEquals(Channel.UPI, info.channel)
        assertEquals("RAMESH KUMAR", info.payeeName)
        assertEquals("427412345601", info.refNo)
    }

    @Test
    fun aBareVpaStillMeansUpi() {
        val info = NarrationParser.parse("TRANSFER TO ramesh.milk@okaxis")
        assertEquals(Channel.UPI, info.channel)
        assertEquals("ramesh.milk@okaxis", info.vpa)
    }

    @Test
    fun impsAndNeft() {
        val imps = NarrationParser.parse("MMT/IMPS/427412345678/rent oct/SURESH LAN/HDFC0001234")
        assertEquals(Channel.IMPS, imps.channel)
        assertEquals("427412345678", imps.refNo)
        // Field order is ambiguous here; the first plain-text piece is taken as the payee.
        assertEquals("rent oct", imps.payeeName)

        val neft = NarrationParser.parse("NEFT-N275261234567890-ACME CORP PVT LTD-SALARY OCT")
        assertEquals(Channel.NEFT, neft.channel)
        assertEquals("N275261234567890", neft.refNo)
        assertEquals("ACME CORP PVT LTD", neft.payeeName)
        assertEquals("SALARY OCT", neft.note)
    }

    @Test
    fun centralBankRemarkAndName() {
        val credit = NarrationParser.parse("UPI/RRN 736953494511/Payment from PhonePe_Sumit Ka")
        assertEquals(Channel.UPI, credit.channel)
        assertEquals("736953494511", credit.refNo)
        assertEquals("Sumit Ka", credit.payeeName)
        assertNull(credit.note)

        val upi = NarrationParser.parse("UPI/RRN 130805723498/UPI_VIVEKKUMAR PARMA TIWARI")
        assertEquals("VIVEKKUMAR PARMA TIWARI", upi.payeeName)
        assertEquals("130805723498", upi.refNo)

        val titled = NarrationParser.parse("UPI/RRN 783853227856/Pay_Mr RAMESH KUMAR")
        assertEquals("RAMESH KUMAR", titled.payeeName)

        val mandate = NarrationParser.parse("UPI/RRN 564424842776/MandateExecute_Mr RAMESH KUM")
        assertEquals("RAMESH KUM", mandate.payeeName)
        assertEquals("UPI AutoPay", mandate.note)

        // One underscore inside a single word is not the remark_name shape.
        assertEquals("BIG_BAZAAR", NarrationParser.parse("UPI/427412345601/BIG_BAZAAR").payeeName)
    }

    @Test
    fun truncatedNamesMatchTheFullName() {
        assertTrue(Names.isSamePerson("Mr SHUBH", "SHUBHAM KAILASH THAKUR"))
        assertTrue(Names.isSamePerson("SHUBHAM KAI", "SHUBHAM KAILASH THAKUR"))
        assertTrue(Names.isSamePerson("Mr SHUBHAM KAILASH THAKUR", "SHUBHAM KAILASH THAKUR"))
        assertFalse(Names.isSamePerson("THAKUR", "SHUBHAM KAILASH THAKUR"))
        assertFalse(Names.isSamePerson("Sumit Ka", "SHUBHAM KAILASH THAKUR"))
        assertFalse(Names.isSamePerson("SHU", "SHUBHAM KAILASH THAKUR"))
    }

    @Test
    fun channelsThatAreNotTransfers() {
        assertEquals(Channel.ATM, NarrationParser.parse("ATM WDL-ATM CASH 1234 MAIN ROAD").channel)
        assertEquals(Channel.POS, NarrationParser.parse("PCD/1234/SWIGGY/BANGALORE").channel)
        assertEquals("SWIGGY", NarrationParser.parse("PCD/1234/SWIGGY/BANGALORE").payeeName)
        assertEquals(Channel.CHARGES, NarrationParser.parse("SMS CHRG FOR QTR SEP-26 INCL GST").channel)
        assertEquals(Channel.INTEREST, NarrationParser.parse("Int.Pd:01-07-2026 to 30-09-2026").channel)
        assertEquals(Channel.AUTO_DEBIT, NarrationParser.parse("ACH D- HDFC MUTUAL FUND-12345678").channel)
        assertEquals(Channel.CHEQUE, NarrationParser.parse("CHQ PAID-MICR CTS-NEW DELHI").channel)
        assertEquals(Channel.OTHER, NarrationParser.parse("SALARY OCT ACME CORP").channel)
    }

    @Test
    fun reversalsAreFlagged() {
        assertTrue(NarrationParser.parse("REV-UPI/427412345601/RAMESH KUMAR/ramesh@okaxis").isReversal)
        assertFalse(NarrationParser.parse("UPI/427412345601/RAMESH KUMAR/ramesh@okaxis").isReversal)
    }
}

class NamesTest {

    @Test
    fun vpaIsFoundButEmailIsNot() {
        assertEquals("ramesh@okaxis", Names.findVpa("to VPA ramesh@okaxis(UPI Ref"))
        assertEquals("ramesh.milk-1@okhdfcbank", Names.findVpa("pay RAMESH.MILK-1@OKHDFCBANK now"))
        assertNull(Names.findVpa("mail support@hdfcbank.com for help"))
        assertEquals("ramesh@ybl", Names.findVpa("mail support@hdfcbank.com or pay ramesh@ybl"))
    }

    @Test
    fun displayNameOnlyRewritesShoutedNames() {
        assertEquals("Ramesh Kumar", Names.display("RAMESH  KUMAR"))
        assertEquals("Acme Corp Pvt Ltd", Names.display("ACME CORP PVT LTD"))
        assertEquals("LIC Of India", Names.display("LIC OF INDIA"))
        assertEquals("Sharma Sweets", Names.display("Sharma Sweets"))
        assertEquals("iStore Delhi", Names.display("iStore Delhi"))
    }

    @Test
    fun normalizeIgnoresCaseSpacingAndPunctuation() {
        assertEquals(Names.normalize("Ramesh  Kumar."), Names.normalize("RAMESH KUMAR"))
        assertNotEquals(Names.normalize("RAMESH K"), Names.normalize("RAMESH KUMAR"))
    }
}

class DedupKeysTest {

    private fun upi(ref: String?, amount: Long = 4000, direction: Direction = Direction.DEBIT, balance: Long? = null, narration: String = "x") =
        ParsedTransaction(
            amountPaise = amount, direction = direction, channel = if (ref != null) Channel.UPI else Channel.OTHER,
            date = LocalDate.of(2026, 10, 1), refNo = ref, balanceAfterPaise = balance, narration = narration,
        )

    @Test
    fun sameReferenceGivesSameKeyAcrossSources() {
        val fromStatement = DedupKeys.forStatement("7", listOf(upi("427412345601", balance = 996000))).single()
        assertEquals(DedupKeys.forReference("427412345601", Direction.DEBIT), fromStatement)
        assertEquals(fromStatement, DedupKeys.forReference("0000427412345601", Direction.DEBIT))
    }

    @Test
    fun aPaymentAndItsReversalAreDifferentTransactions() {
        assertNotEquals(
            DedupKeys.forReference("427412345601", Direction.DEBIT),
            DedupKeys.forReference("427412345601", Direction.CREDIT),
        )
    }

    @Test
    fun identicalRowsOnOneDayStayDistinct() {
        val chai = upi(null, amount = 1000, narration = "CHAI")
        val keys = DedupKeys.forStatement("7", listOf(chai, chai, chai))
        assertEquals(3, keys.toSet().size)
    }

    @Test
    fun reimportingTheSameRowsGivesTheSameKeys() {
        val rows = listOf(upi(null, balance = 996000), upi(null, amount = 1000, narration = "CHAI"), upi("427412345601"))
        assertEquals(DedupKeys.forStatement("7", rows), DedupKeys.forStatement("7", rows))
    }

    @Test
    fun sameContentInAnotherAccountIsAnotherTransaction() {
        val row = listOf(upi(null, balance = 996000))
        assertNotEquals(DedupKeys.forStatement("7", row), DedupKeys.forStatement("8", row))
    }

    @Test
    fun aChequeNumberIsNotANetworkReference() {
        val cheque = ParsedTransaction(amountPaise = 4000, direction = Direction.DEBIT, channel = Channel.CHEQUE, refNo = "000123456")
        assertFalse(DedupKeys.hasNetworkReference(cheque))
    }
}

class OcrLayoutTest {

    private fun frag(text: String, left: Int, top: Int, height: Int = 20) =
        OcrLayout.Fragment(text, left, top, left + text.length * 10, top + height)

    @Test
    fun fragmentsOnOneRowAreJoinedLeftToRight() {
        val text = OcrLayout.toText(
            listOf(
                frag("412345678901", left = 400, top = 102),
                frag("Paid to Ramesh", left = 10, top = 40),
                frag("UPI transaction ID", left = 10, top = 100),
            ),
        )
        assertEquals("Paid to Ramesh\nUPI transaction ID\t412345678901", text)
    }

    @Test
    fun separateRowsStaySeparate() {
        val text = OcrLayout.toText(listOf(frag("A", 10, 10), frag("B", 10, 40), frag("C", 10, 70)))
        assertEquals("A\nB\nC", text)
    }
}

class PayeeTypesTest {

    @Test
    fun businessesAreRecognisedByUpiIdOrName() {
        assertTrue(PayeeTypes.isLikelyBusiness("MYJIO", "myjio4.easebuzz@hdfcbank"))
        assertTrue(PayeeTypes.isLikelyBusiness(null, "q123456789@ybl"))
        assertTrue(PayeeTypes.isLikelyBusiness("Sharma", "gpay-11223344@okbizaxis"))
        assertTrue(PayeeTypes.isLikelyBusiness("UTHAAN TECHNOLOGIE", null))
        assertTrue(PayeeTypes.isLikelyBusiness("SHREE GANESH KIRANA STORES", null))
        assertTrue(PayeeTypes.isLikelyBusiness(null, "airtelpayments@icici"))
    }

    @Test
    fun peopleAndUnknownsAreTreatedAsPeople() {
        assertFalse(PayeeTypes.isLikelyBusiness("Sumit Ka", null))
        assertFalse(PayeeTypes.isLikelyBusiness("VIVEKKUMAR PARMA TIWARI", null))
        assertFalse(PayeeTypes.isLikelyBusiness("RAMESH KUMAR", "ramesh@okaxis"))
        assertFalse(PayeeTypes.isLikelyBusiness(null, "9876543210@ybl"))
        assertFalse(PayeeTypes.isLikelyBusiness(null, null))
    }
}

class FamilyNamesTest {

    @Test
    fun contactNamesForFamilyAreRecognised() {
        assertTrue(PayeeTypes.looksLikeFamily("Papa"))
        assertTrue(PayeeTypes.looksLikeFamily("Di"))
        assertTrue(PayeeTypes.looksLikeFamily("Mummy Ji"))
        assertFalse(PayeeTypes.looksLikeFamily("Ramesh Bhai"))
        assertFalse(PayeeTypes.looksLikeFamily("Sumit"))
        assertFalse(PayeeTypes.looksLikeFamily(null))
    }
}

class SmsSendersTest {

    @Test
    fun banksAreKnownByHeaderOrSignOff() {
        assertEquals("Central Bank of India", com.finclave.parsers.text.SmsSenders.bankOf("JM-CENTBK-S", "anything"))
        assertEquals("State Bank of India", com.finclave.parsers.text.SmsSenders.bankOf("AX-SBIINB", "anything"))
        assertEquals("SBI Card", com.finclave.parsers.text.SmsSenders.bankOf("VM-SBICRD", "anything"))
        assertEquals("Central Bank of India", com.finclave.parsers.text.SmsSenders.bankOf("Messages", "A/c XX7272 debited by Rs. 1.00 -CBoI"))
        assertEquals("State Bank of India", com.finclave.parsers.text.SmsSenders.bankOf(null, "Dear SBI Customer, Rs.10000 withdrawn"))
        assertNull(com.finclave.parsers.text.SmsSenders.bankOf("Papa", "hello"))
    }

    @Test
    fun peopleAndCardsAreTold() {
        assertTrue(com.finclave.parsers.text.SmsSenders.isPhoneNumber("+91 98765 43210"))
        assertFalse(com.finclave.parsers.text.SmsSenders.isPhoneNumber("JM-CENTBK-S"))
        assertTrue(com.finclave.parsers.text.SmsSenders.isCardAlert("OTP for Trxn at ASSPL with your credit card ending 5940"))
        assertFalse(com.finclave.parsers.text.SmsSenders.isCardAlert("A/c XX7272 debited by Rs. 1.00"))
    }
}

class BankSenderTest {

    private fun trusted(sender: String?) = com.finclave.parsers.text.SmsSenders.isBankSender(sender)

    @Test
    fun realBankSendersAreTrusted() {
        assertTrue(trusted("AD-CENTBK-T"))
        assertTrue(trusted("JM-CENTBK-S"))
        assertTrue(trusted("AX-SBIINB"))
        assertTrue(trusted("CENTBK"))
        assertTrue(trusted("CENTBK-S"))
        assertTrue(trusted("Central Bank of India"))
        assertTrue(trusted("State Bank of India"))
        assertTrue(trusted("56767"))
    }

    @Test
    fun anyoneElseIsNotEvenWithABankLikeMessage() {
        assertFalse(trusted("+91 78877 14831"))
        assertFalse(trusted("7887714831"))
        assertFalse(trusted("Papa"))
        assertFalse(trusted("You"))
        assertFalse(trusted("RAHUL"))
        assertFalse(trusted("Bobby"))
        assertFalse("promotional", trusted("AD-CENTBK-P"))
        assertFalse("promotional", trusted("CENTBK-P"))
        assertFalse(trusted("Central Bank Fraud Team 9876543210"))
        assertFalse(trusted(null))
        assertFalse(trusted(""))
    }
}
