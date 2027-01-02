package org.koitharu.kotatsu.core.ui.widgets

import kotlin.math.max
import kotlin.math.roundToInt

/** Zero dimensions follow the theme; padding -1 keeps the theme's asymmetric spacing. */
data class BottomNavSizing(
    val iconSizeDp: Int = 0,
    val labelSizeSp: Int = 0,
    val minHeightDp: Int = 0,
    val itemPaddingDp: Int = -1,
    val labelMaxLines: Int = 2,
) {
    fun normalized() = copy(
        iconSizeDp = if (iconSizeDp <= 0) 0 else iconSizeDp.coerceIn(18, 40),
        labelSizeSp = if (labelSizeSp <= 0) 0 else ((labelSizeSp.coerceIn(10, 20) + 1) / 2) * 2,
        minHeightDp = if (minHeightDp <= 0) 0 else minHeightDp.coerceIn(56, 160),
        itemPaddingDp = if (itemPaddingDp < 0) -1 else itemPaddingDp.coerceAtMost(24),
        labelMaxLines = labelMaxLines.coerceIn(1, 3),
    )

    /** A minimum, never a fixed height: scaled labels may require more space. */
    fun minimumHeightPx(themeHeightPx: Int, density: Float, labelsVisible: Boolean): Int {
        val requested = if (minHeightDp > 0) (minHeightDp.coerceIn(56, 160) * density).roundToInt()
        else if (labelsVisible) themeHeightPx else 0
        return max((48 * density).roundToInt(), requested)
    }
}
