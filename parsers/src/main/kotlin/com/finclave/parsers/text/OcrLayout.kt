package com.finclave.parsers.text

/**
 * Rebuilds reading order from OCR output.
 *
 * OCR returns text fragments with boxes, grouped into blocks in an order that often splits a
 * receipt's "label ... value" pairs apart. This lays the fragments back into rows by vertical
 * position: fragments on the same visual row become one line, left to right, separated by a
 * tab so parsers can still tell the columns apart.
 */
object OcrLayout {

    data class Fragment(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerY: Float get() = (top + bottom) / 2f
        val height: Int get() = bottom - top
    }

    fun toText(fragments: List<Fragment>): String {
        val rows = ArrayList<MutableList<Fragment>>()
        for (fragment in fragments.filter { it.text.isNotBlank() }.sortedBy { it.centerY }) {
            val row = rows.lastOrNull()
            if (row != null && sameRow(row, fragment)) row.add(fragment) else rows.add(mutableListOf(fragment))
        }
        return rows.joinToString("\n") { row ->
            row.sortedBy { it.left }.joinToString("\t") { it.text.trim() }
        }
    }

    private fun sameRow(row: List<Fragment>, fragment: Fragment): Boolean {
        val rowCenter = row.map { it.centerY }.average().toFloat()
        val rowHeight = row.maxOf { it.height }
        // Big headline text (the amount) next to small text still counts as one row if centres are close.
        val tolerance = minOf(rowHeight, fragment.height).coerceAtLeast(1) * 0.6f
        return Math.abs(fragment.centerY - rowCenter) <= tolerance
    }
}
