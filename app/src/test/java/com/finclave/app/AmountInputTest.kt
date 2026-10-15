package com.finclave.app

import com.finclave.app.quickadd.AmountInput
import com.finclave.app.quickadd.AmountInput.BACKSPACE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmountInputTest {

    private fun type(keys: String): String = keys.fold("") { text, key -> AmountInput.press(text, key) }

    @Test
    fun digitsAndDecimal() {
        assertEquals("40", type("40"))
        assertEquals("40.5", type("40.5"))
        assertEquals("0.5", type(".5"))
        assertEquals("40.55", type("40.559"))
        assertEquals("40.5", type("40..5"))
    }

    @Test
    fun noLeadingZeros() {
        assertEquals("5", type("05"))
        assertEquals("0.05", type("0.05"))
    }

    @Test
    fun backspace() {
        assertEquals("4", type("40$BACKSPACE"))
        assertEquals("", type("4$BACKSPACE$BACKSPACE"))
    }

    @Test
    fun capsAtCroreScale() {
        assertEquals("9999999", type("99999999"))
    }

    @Test
    fun onlyRealAmountsCanBeSaved() {
        assertNull(AmountInput.paise(""))
        assertNull(AmountInput.paise("0"))
        assertNull(AmountInput.paise("0."))
        assertEquals(4000L, AmountInput.paise("40."))
        assertEquals(4050L, AmountInput.paise("40.5"))
    }

    @Test
    fun displayGroupsRupeesAndKeepsWhatWasTyped() {
        assertEquals("0", AmountInput.display(""))
        assertEquals("1,23,456", AmountInput.display("123456"))
        assertEquals("1,234.", AmountInput.display("1234."))
        assertEquals("1,234.5", AmountInput.display("1234.5"))
    }
}
