package org.ian.easykeybind.core.keyboard

import kotlin.math.roundToInt

/**
 * Pure geometry model for the two-row legend & interaction-hints footer box in
 * VisualKeybindManagerScreen, ensuring balanced padding and zero overlap across GUI scales.
 */
data class LegendFooterLayout(
    val paddingTop: Int,
    val paddingBottom: Int,
    val paddingHorizontal: Int,
    val rowGap: Int,
    val swatchSize: Int,
    val row1Height: Int,
    val row2Height: Int,
    val swatchToLabelGap: Int,
    val statusItemGap: Int,
    val pillToLabelGap: Int,
    val hintPairGap: Int
) {
    val totalHeight: Int
        get() = paddingTop + row1Height + rowGap + row2Height + paddingBottom

    fun row1Top(footerY: Int): Int = footerY + paddingTop

    fun row1Bottom(footerY: Int): Int = row1Top(footerY) + row1Height

    fun row1CenterY(footerY: Int): Int = (row1Top(footerY) + row1Height * 0.5f).roundToInt()

    fun row2Top(footerY: Int): Int = row1Bottom(footerY) + rowGap

    fun row2Bottom(footerY: Int): Int = row2Top(footerY) + row2Height

    fun row2CenterY(footerY: Int): Int = row2Top(footerY) + (row2Height / 2)

    companion object {
        val DEFAULT = LegendFooterLayout(
            paddingTop = 8,
            paddingBottom = 8,
            paddingHorizontal = 12,
            rowGap = 10,
            swatchSize = 9,
            row1Height = 9,
            row2Height = 14,
            swatchToLabelGap = 6,
            statusItemGap = 18,
            pillToLabelGap = 6,
            hintPairGap = 20
        )
    }
}
