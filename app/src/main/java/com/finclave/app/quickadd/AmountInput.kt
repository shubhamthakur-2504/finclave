package com.finclave.app.quickadd

import com.finclave.parsers.Money

/**
 * Keypad input for an amount, kept as the text the user sees ("40", "40.5", "0.").
 * Shared by the quick-add screen and the keypad widget, so both behave identically.
 */
object AmountInput {

    const val BACKSPACE = '<'
    private const val MAX_RUPEE_DIGITS = 7 // up to ₹99,99,999

    fun press(current: String, key: Char): String = when {
        key == BACKSPACE -> current.dropLast(1)
        key == '.' -> when {
            current.contains('.') -> current
            current.isEmpty() -> "0."
            else -> "$current."
        }
        key.isDigit() -> {
            val dot = current.indexOf('.')
            when {
                // At most two digits of paise.
                dot >= 0 && current.length - dot > 2 -> current
                dot < 0 && current.length >= MAX_RUPEE_DIGITS -> current
                // No leading zeros: "0" then "5" is "5", not "05".
                current == "0" -> key.toString()
                else -> current + key
            }
        }
        else -> current
    }

    /** Null while there is nothing worth saving (empty, "0", "0."). */
    fun paise(text: String): Long? = Money.toPaise(text.trimEnd('.'))?.takeIf { it > 0 }

    /** "1234.5" -> "1,234.5": grouped for display, keeping what the user typed after the dot. */
    fun display(text: String): String {
        if (text.isEmpty()) return "0"
        val rupees = text.substringBefore('.')
        val grouped = Money.formatInr((rupees.toLongOrNull() ?: 0) * 100, withSymbol = false)
        return if (text.contains('.')) grouped + "." + text.substringAfter('.') else grouped
    }
}
