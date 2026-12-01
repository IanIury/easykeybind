package org.ian.easykeybind.core.radial

import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.RadialSlice
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

object RadialGeometry {
    private const val TWO_PI = PI * 2.0
    private const val START_OFFSET = -PI * 0.5 // 12 o'clock

    fun buildSlices(bindings: List<KeyBindingSnapshot>): List<RadialSlice> {
        if (bindings.isEmpty()) return emptyList()
        val step = TWO_PI / bindings.size
        return bindings.mapIndexed { index, binding ->
            val start = START_OFFSET + index * step
            val end = start + step
            RadialSlice(
                binding = binding,
                index = index,
                startAngleRad = start,
                endAngleRad = end
            )
        }
    }

    /**
     * Returns the index of the slice under the cursor, or -1 if inside the center deadzone or outside hit range.
     */
    fun hitTestSlice(
        centerX: Double,
        centerY: Double,
        innerRadius: Double,
        outerRadius: Double,
        sliceCount: Int,
        mouseX: Double,
        mouseY: Double
    ): Int {
        if (sliceCount <= 0) return -1
        val dx = mouseX - centerX
        val dy = mouseY - centerY
        val dist = hypot(dx, dy)
        if (dist < innerRadius || dist > outerRadius * 1.35) return -1

        val angle = pointerAngleNormalized(dx, dy)
        val step = TWO_PI / sliceCount
        return floor(angle / step).toInt().coerceIn(0, sliceCount - 1)
    }

    /**
     * Normalized clockwise angle in [0, 2*PI) relative to 12 o'clock (-PI/2).
     */
    fun pointerAngleNormalized(dx: Double, dy: Double): Double {
        var angle = atan2(dy, dx) - START_OFFSET
        while (angle < 0.0) angle += TWO_PI
        while (angle >= TWO_PI) angle -= TWO_PI
        return angle
    }

    fun pointOnCircle(centerX: Double, centerY: Double, radius: Double, angleRad: Double): Pair<Double, Double> {
        return (centerX + cos(angleRad) * radius) to (centerY + sin(angleRad) * radius)
    }

    /**
     * Cycles continuously across main radial slices [0..mainCount-1] followed by
     * modifier-chord satellite slices [mainCount..mainCount+satelliteCount-1].
     */
    fun stepUnifiedIndex(currentIndex: Int, scrollYOffset: Double, mainCount: Int, satelliteCount: Int): Int {
        val total = mainCount + satelliteCount
        if (total <= 0) return 0
        if (scrollYOffset == 0.0) return currentIndex.coerceIn(0, total - 1)
        val step = if (scrollYOffset < 0.0) 1 else -1
        return Math.floorMod(currentIndex + step, total)
    }
}
