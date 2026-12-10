package org.ian.easykeybind.core.radial

import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.RadialSlice
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

enum class RadialScrollTargetKind {
    MAIN_SLICE,
    MAIN_CENTER,
    SATELLITE_SLICE,
    SATELLITE_CENTER
}

data class RadialScrollTarget(
    val kind: RadialScrollTargetKind,
    val sliceIndex: Int = -1
)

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

    fun buildGroupedSlices(entries: List<RadialEntry>): List<RadialSlice> {
        if (entries.isEmpty()) return emptyList()
        val step = TWO_PI / entries.size
        return entries.mapIndexed { index, entry ->
            val start = START_OFFSET + index * step
            val end = start + step
            RadialSlice(
                binding = entry.primaryBinding,
                index = index,
                startAngleRad = start,
                endAngleRad = end,
                entryId = entry.entryId,
                members = entry.members,
                customGroupName = entry.customName,
                isAutoGroup = entry.isAutoGroup,
                autoSignature = entry.autoSignature
            )
        }
    }

    /**
     * Returns true when the cursor is inside the clickable central keycap/hub circle.
     */
    fun isPointInCenterHub(
        centerX: Double,
        centerY: Double,
        innerRadius: Double,
        mouseX: Double,
        mouseY: Double
    ): Boolean {
        if (innerRadius <= 0.0) return false
        return hypot(mouseX - centerX, mouseY - centerY) <= innerRadius
    }

    /**
     * Filters ignored bindings eligible for execution from the radial center button:
     * strictly [IgnoreExecutionTiming.ALWAYS_ON_PRESS] and [IgnoreExecutionTiming.ON_CLOSE]
     * (excluding [IgnoreExecutionTiming.BEFORE_OPEN] and [IgnoreExecutionTiming.ON_OPEN]),
     * deduplicated by binding ID while preserving order.
     */
    fun filterCenterTriggerableIgnored(bindings: List<KeyBindingSnapshot>): List<KeyBindingSnapshot> {
        if (bindings.isEmpty()) return emptyList()
        val seenIds = HashSet<String>(bindings.size)
        val result = ArrayList<KeyBindingSnapshot>(bindings.size)
        for (binding in bindings) {
            if (!binding.isIgnored) continue
            if (binding.ignoreTiming != IgnoreExecutionTiming.ALWAYS_ON_PRESS &&
                binding.ignoreTiming != IgnoreExecutionTiming.ON_CLOSE
            ) {
                continue
            }
            if (seenIds.add(binding.id)) {
                result.add(binding)
            }
        }
        return result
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

    /**
     * Builds the unified scroll target sequence across main slices, optional main center hub,
     * satellite slices, and optional satellite center hub.
     * Main slice indices always occupy [0 until mainCount] so remembered slice indices remain aligned.
     */
    fun buildUnifiedScrollTargets(
        mainCount: Int,
        includeMainCenter: Boolean,
        satelliteCount: Int,
        includeSatelliteCenter: Boolean
    ): List<RadialScrollTarget> {
        val total = mainCount.coerceAtLeast(0) +
            (if (includeMainCenter) 1 else 0) +
            satelliteCount.coerceAtLeast(0) +
            (if (includeSatelliteCenter) 1 else 0)
        if (total <= 0) return emptyList()
        val result = ArrayList<RadialScrollTarget>(total)
        for (i in 0 until mainCount.coerceAtLeast(0)) {
            result.add(RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, i))
        }
        if (includeMainCenter) {
            result.add(RadialScrollTarget(RadialScrollTargetKind.MAIN_CENTER, -1))
        }
        for (i in 0 until satelliteCount.coerceAtLeast(0)) {
            result.add(RadialScrollTarget(RadialScrollTargetKind.SATELLITE_SLICE, i))
        }
        if (includeSatelliteCenter) {
            result.add(RadialScrollTarget(RadialScrollTargetKind.SATELLITE_CENTER, -1))
        }
        return result
    }

    fun stepUnifiedTargetIndex(
        currentIndex: Int,
        scrollYOffset: Double,
        targets: List<RadialScrollTarget>
    ): Int {
        if (targets.isEmpty()) return 0
        if (scrollYOffset == 0.0) return currentIndex.coerceIn(0, targets.lastIndex)
        val step = if (scrollYOffset < 0.0) 1 else -1
        return Math.floorMod(currentIndex + step, targets.size)
    }
}
