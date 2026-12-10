package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.util.Mth
import org.joml.Matrix4f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared 2D Modern UI rendering primitives & frame-independent Mth.lerp animation helpers.
 * Uses Minecraft's Tesselator/BufferUploader with smooth alpha blending and anti-aliased edges.
 */
object ModernUiRenderer {

    private const val CORNER_SEGMENTS = 6

    // --- Animation & Interpolation Helpers ---

    class FrameTimer {
        private var lastNanos: Long = System.nanoTime()

        fun nextDeltaSeconds(): Float {
            val now = System.nanoTime()
            val dt = (now - lastNanos) / 1_000_000_000f
            lastNanos = now
            return dt.coerceIn(0.001f, 0.05f)
        }

        fun reset() {
            lastNanos = System.nanoTime()
        }
    }

    fun expLerpFactor(speed: Float, dtSeconds: Float): Float {
        return (1f - exp(-speed * dtSeconds)).coerceIn(0f, 1f)
    }

    class HoverAnimator(private val speed: Float = 18f) {
        private val states = HashMap<Any, Float>()

        fun step(key: Any, hovered: Boolean, dtSeconds: Float): Float {
            val cur = states[key] ?: 0f
            val target = if (hovered) 1f else 0f
            val next = Mth.lerp(expLerpFactor(speed, dtSeconds), cur, target)
            val snapped = if (kotlin.math.abs(next - target) < 0.004f) target else next
            if (snapped == 0f) {
                states.remove(key)
            } else {
                states[key] = snapped
            }
            return snapped
        }

        fun clear() {
            states.clear()
        }
    }

    class SmoothScrollState(private val speed: Float = 20f) {
        var targetOffset: Float = 0f
            private set
        var displayOffset: Float = 0f
            private set
        var maxScroll: Int = 0
            private set

        val intOffset: Int
            get() = displayOffset.roundToInt()

        fun setMaxScroll(max: Int) {
            maxScroll = max.coerceAtLeast(0)
            targetOffset = targetOffset.coerceIn(0f, maxScroll.toFloat())
            displayOffset = displayOffset.coerceIn(0f, maxScroll.toFloat())
        }

        fun scrollBy(delta: Float) {
            targetOffset = (targetOffset + delta).coerceIn(0f, maxScroll.toFloat())
        }

        fun jumpTo(offset: Float) {
            val clamped = offset.coerceIn(0f, maxScroll.toFloat())
            targetOffset = clamped
            displayOffset = clamped
        }

        fun setTarget(offset: Float) {
            targetOffset = offset.coerceIn(0f, maxScroll.toFloat())
        }

        fun update(dtSeconds: Float): Int {
            val next = Mth.lerp(expLerpFactor(speed, dtSeconds), displayOffset, targetOffset)
            displayOffset = if (kotlin.math.abs(next - targetOffset) < 0.25f) targetOffset else next
            return displayOffset.roundToInt()
        }
    }

    fun lerpColor(t: Float, argbA: Int, argbB: Int): Int {
        val clamped = t.coerceIn(0f, 1f)
        val aA = (argbA ushr 24) and 0xFF
        val rA = (argbA ushr 16) and 0xFF
        val gA = (argbA ushr 8) and 0xFF
        val bA = argbA and 0xFF

        val aB = (argbB ushr 24) and 0xFF
        val rB = (argbB ushr 16) and 0xFF
        val gB = (argbB ushr 8) and 0xFF
        val bB = argbB and 0xFF

        val a = Mth.lerp(clamped, aA.toFloat(), aB.toFloat()).roundToInt().coerceIn(0, 255)
        val r = Mth.lerp(clamped, rA.toFloat(), rB.toFloat()).roundToInt().coerceIn(0, 255)
        val g = Mth.lerp(clamped, gA.toFloat(), gB.toFloat()).roundToInt().coerceIn(0, 255)
        val b = Mth.lerp(clamped, bA.toFloat(), bB.toFloat()).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(argb: Int, alphaFactor: Float): Int {
        val baseAlpha = (argb ushr 24) and 0xFF
        val newAlpha = (baseAlpha * alphaFactor.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return (argb and 0x00FFFFFF) or (newAlpha shl 24)
    }

    // --- Core Geometry Builders ---

    private fun buildRoundedPerimeter(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        segmentsPerCorner: Int = CORNER_SEGMENTS
    ): List<Pair<Float, Float>> {
        val r = radius.coerceIn(0f, min(w, h) * 0.5f)
        if (r <= 0.25f) {
            return listOf(
                x to y,
                (x + w) to y,
                (x + w) to (y + h),
                x to (y + h)
            )
        }
        val pts = ArrayList<Pair<Float, Float>>((segmentsPerCorner + 1) * 4)
        // Top-Left corner: PI -> 1.5*PI
        addCornerArc(pts, x + r, y + r, r, PI, PI * 1.5, segmentsPerCorner)
        // Top-Right corner: 1.5*PI -> 2*PI
        addCornerArc(pts, x + w - r, y + r, r, PI * 1.5, PI * 2.0, segmentsPerCorner)
        // Bottom-Right corner: 0 -> 0.5*PI
        addCornerArc(pts, x + w - r, y + h - r, r, 0.0, PI * 0.5, segmentsPerCorner)
        // Bottom-Left corner: 0.5*PI -> PI
        addCornerArc(pts, x + r, y + h - r, r, PI * 0.5, PI, segmentsPerCorner)
        return pts
    }

    private fun addCornerArc(
        out: MutableList<Pair<Float, Float>>,
        cx: Float,
        cy: Float,
        r: Float,
        startAngle: Double,
        endAngle: Double,
        segments: Int
    ) {
        for (i in 0..segments) {
            val a = startAngle + (endAngle - startAngle) * (i.toDouble() / segments.toDouble())
            out.add((cx + cos(a).toFloat() * r) to (cy + sin(a).toFloat() * r))
        }
    }

    private fun drawClosedRingStrip(
        matrix: Matrix4f,
        outerPts: List<Pair<Float, Float>>,
        innerPts: List<Pair<Float, Float>>,
        outerColor: Int,
        innerColor: Int
    ) {
        val count = min(outerPts.size, innerPts.size)
        if (count < 3) return
        val strip = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR)
        for (i in 0 until count) {
            val (ox, oy) = outerPts[i]
            val (ix, iy) = innerPts[i]
            strip.addVertex(matrix, ox, oy, 0f).setColor(outerColor)
            strip.addVertex(matrix, ix, iy, 0f).setColor(innerColor)
        }
        val (ox0, oy0) = outerPts[0]
        val (ix0, iy0) = innerPts[0]
        strip.addVertex(matrix, ox0, oy0, 0f).setColor(outerColor)
        strip.addVertex(matrix, ix0, iy0, 0f).setColor(innerColor)
        BufferUploader.drawWithShader(strip.buildOrThrow())
    }

    // --- 2D Primitives ---

    fun drawRoundedRect(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float,
        color: Int
    ) {
        drawRoundedRect(guiGraphics, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), radius, color)
    }

    fun drawRoundedRect(
        guiGraphics: GuiGraphics,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        color: Int
    ) {
        if (w <= 0.2f || h <= 0.2f) return
        val alpha = (color ushr 24) and 0xFF
        if (alpha == 0) return

        val clampedR = radius.coerceIn(0f, min(w, h) * 0.5f)
        if (clampedR <= 0.4f) {
            guiGraphics.fill(x.roundToInt(), y.roundToInt(), (x + w).roundToInt(), (y + h).roundToInt(), color)
            return
        }

        val feather = min(0.55f, clampedR * 0.25f)
        val innerPts = buildRoundedPerimeter(
            x + feather,
            y + feather,
            max(0.5f, w - feather * 2f),
            max(0.5f, h - feather * 2f),
            max(0f, clampedR - feather)
        )
        val outerPts = buildRoundedPerimeter(x, y, w, h, clampedR)
        val zeroAlpha = color and 0x00FFFFFF

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val fan = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR)
        fan.addVertex(matrix, x + w * 0.5f, y + h * 0.5f, 0f).setColor(color)
        for ((px, py) in innerPts) {
            fan.addVertex(matrix, px, py, 0f).setColor(color)
        }
        fan.addVertex(matrix, innerPts[0].first, innerPts[0].second, 0f).setColor(color)
        BufferUploader.drawWithShader(fan.buildOrThrow())

        if (feather > 0.1f) {
            drawClosedRingStrip(matrix, outerPts, innerPts, zeroAlpha, color)
        }

        RenderSystem.enableCull()
    }

    fun drawRoundedOutline(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float,
        thickness: Float,
        color: Int
    ) {
        drawRoundedOutline(guiGraphics, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), radius, thickness, color)
    }

    fun drawRoundedOutline(
        guiGraphics: GuiGraphics,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        thickness: Float,
        color: Int
    ) {
        if (w <= 0.5f || h <= 0.5f || thickness <= 0.05f) return
        val alpha = (color ushr 24) and 0xFF
        if (alpha == 0) return

        val clampedR = radius.coerceIn(0f, min(w, h) * 0.5f)
        val t = thickness.coerceAtMost(min(w, h) * 0.45f)
        val outerPts = buildRoundedPerimeter(x, y, w, h, clampedR)
        val innerPts = buildRoundedPerimeter(
            x + t,
            y + t,
            max(0.2f, w - t * 2f),
            max(0.2f, h - t * 2f),
            max(0f, clampedR - t)
        )

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        drawClosedRingStrip(matrix, outerPts, innerPts, color, color)

        RenderSystem.enableCull()
    }

    fun drawDropShadow(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float,
        spread: Float = 8f,
        alpha: Float = 0.40f
    ) {
        drawDropShadow(guiGraphics, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), radius, spread, alpha)
    }

    fun drawDropShadow(
        guiGraphics: GuiGraphics,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        spread: Float = 8f,
        alpha: Float = 0.40f
    ) {
        if (w <= 2f || h <= 2f || spread <= 0.5f || alpha <= 0.01f) return
        val baseR = radius.coerceIn(0f, min(w, h) * 0.5f)
        val sy = y + 2.0f
        val midExpand = spread * 0.44f

        val aCore = (alpha * 255f * 0.48f).roundToInt().coerceIn(0, 255) shl 24
        val aMid = (alpha * 255f * 0.22f).roundToInt().coerceIn(0, 255) shl 24
        val aEdge = 0x00000000

        val innerPts = buildRoundedPerimeter(x + 1f, sy + 1f, max(1f, w - 2f), max(1f, h - 2f), max(0f, baseR - 1f))
        val rimPts = buildRoundedPerimeter(x - 0.5f, sy - 0.5f, w + 1f, h + 1f, baseR + 0.5f)
        val midPts = buildRoundedPerimeter(x - midExpand, sy - midExpand * 0.8f, w + midExpand * 2f, h + midExpand * 1.8f, baseR + midExpand)
        val outerPts = buildRoundedPerimeter(x - spread, sy - spread * 0.7f, w + spread * 2f, h + spread * 1.7f, baseR + spread)

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        // Gentle core backing under panel + feathered outer halo bands
        val fan = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR)
        fan.addVertex(matrix, x + w * 0.5f, sy + h * 0.5f, 0f).setColor(aCore)
        for ((px, py) in innerPts) {
            fan.addVertex(matrix, px, py, 0f).setColor(aCore)
        }
        fan.addVertex(matrix, innerPts[0].first, innerPts[0].second, 0f).setColor(aCore)
        BufferUploader.drawWithShader(fan.buildOrThrow())

        drawClosedRingStrip(matrix, rimPts, innerPts, aCore, aCore)
        drawClosedRingStrip(matrix, midPts, rimPts, aMid, aCore)
        drawClosedRingStrip(matrix, outerPts, midPts, aEdge, aMid)

        RenderSystem.enableCull()
    }

    /**
     * Draws a dark translucent Figma-style floating panel with optional soft drop shadow,
     * configurable border thickness/glow, and optional soft top inner specular rim.
     */
    fun drawFloatingPanel(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float = UiTheme.RADIUS_PANEL,
        fillColor: Int = UiTheme.PANEL_BG,
        borderColor: Int = UiTheme.PANEL_BORDER,
        shadowSpread: Float = 8f,
        shadowAlpha: Float = 0.38f,
        topHighlight: Boolean = true,
        borderThickness: Float = UiTheme.BORDER_THICKNESS,
        borderGlow: Boolean = UiTheme.BORDER_GLOW
    ) {
        if (shadowSpread > 0.5f && shadowAlpha > 0.01f) {
            drawDropShadow(guiGraphics, x, y, w, h, radius, shadowSpread, shadowAlpha)
        }
        drawRoundedRect(guiGraphics, x, y, w, h, radius, fillColor)
        if (topHighlight && w > 12 && h > 6) {
            val inset = radius.coerceIn(2f, 6f).roundToInt()
            guiGraphics.fill(x + inset, y + 1, x + w - inset, y + 2, UiTheme.PANEL_TOP_HIGHLIGHT)
        }
        if (borderGlow) {
            drawRoundedOutline(
                guiGraphics,
                x - 1f,
                y - 1f,
                w + 2f,
                h + 2f,
                radius + 1f,
                2.2f,
                withAlpha(borderColor, 0.24f)
            )
        }
        drawRoundedOutline(guiGraphics, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), radius, borderThickness, borderColor)
    }

    fun drawPillBadge(
        guiGraphics: GuiGraphics,
        font: Font,
        text: String,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        bgColor: Int,
        borderColor: Int,
        textColor: Int,
        scale: Float = 0.72f,
        shadow: Boolean = false
    ) {
        val r = min(UiTheme.RADIUS_PILL, h * 0.5f)
        drawRoundedRect(guiGraphics, x, y, w, h, r, bgColor)
        drawRoundedOutline(guiGraphics, x, y, w, h, r, 1.0f, borderColor)
        val clipped = RadialRenderUtils.ellipsize(font, text, ((w - 6) / scale).toInt().coerceAtLeast(6))
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = clipped,
            centerX = x + w * 0.5f,
            centerY = y + h * 0.5f + 0.3f,
            scale = scale,
            color = textColor,
            shadow = shadow
        )
    }

    fun drawModernButton(
        guiGraphics: GuiGraphics,
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float = UiTheme.RADIUS_BUTTON,
        label: String,
        hoverT: Float,
        fillNormal: Int,
        fillHover: Int,
        borderNormal: Int,
        borderHover: Int,
        textNormal: Int,
        textHover: Int,
        scale: Float = 0.78f,
        shadow: Boolean = false
    ) {
        val fill = lerpColor(hoverT, fillNormal, fillHover)
        val border = lerpColor(hoverT, borderNormal, borderHover)
        val txt = lerpColor(hoverT, textNormal, textHover)
        drawRoundedRect(guiGraphics, x, y, w, h, radius, fill)
        drawRoundedOutline(guiGraphics, x, y, w, h, radius, 1.0f, border)
        val clipped = RadialRenderUtils.ellipsize(font, label, ((w - 8) / scale).toInt().coerceAtLeast(8))
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = clipped,
            centerX = x + w * 0.5f,
            centerY = y + h * 0.5f + 0.3f,
            scale = scale,
            color = txt,
            shadow = shadow
        )
    }

    fun drawModernScrollbar(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        h: Int,
        scrollOffset: Int,
        maxScroll: Int,
        contentRatio: Float,
        active: Boolean = false,
        accentColor: Int = UiTheme.SCROLLBAR_THUMB_ACTIVE
    ): Pair<Int, Int> {
        if (maxScroll <= 0 || h < 16) return y to h
        val trackW = 3
        val radius = 1.5f
        drawRoundedRect(guiGraphics, x, y, trackW, h, radius, UiTheme.SCROLLBAR_TRACK)

        val thumbH = (h * contentRatio.coerceIn(0.08f, 1.0f)).roundToInt().coerceIn(18, h)
        val travel = (h - thumbH).coerceAtLeast(0)
        val progress = (scrollOffset.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        val thumbY = y + (progress * travel).roundToInt()
        val thumbColor = if (active) accentColor else UiTheme.SCROLLBAR_THUMB
        drawRoundedRect(guiGraphics, x, thumbY, trackW, thumbH, radius, thumbColor)
        return thumbY to thumbH
    }

    /**
     * Draws a modern rounded physical keycap (with subtle 2px darker bottom bevel skirt,
     * 1px border, top specular edge, optional diagonal dual-state modifier split,
     * optional selection outline, and a discrete top-right badge dot/circle).
     */
    fun drawModernKeycap(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float = UiTheme.RADIUS_KEYCAP,
        topFill: Int,
        skirtFill: Int,
        borderColor: Int,
        isDualSplit: Boolean = false,
        modTopFill: Int = 0,
        modBorderColor: Int = 0,
        selectedRingColor: Int = 0,
        badgeDotColor: Int? = null
    ) {
        if (w <= 2 || h <= 2) return
        val fx = x.toFloat()
        val fy = y.toFloat()
        val fw = w.toFloat()
        val fh = h.toFloat()
        val r = radius.coerceIn(1f, min(fw, fh) * 0.4f)
        val bevelH = if (fh >= 14f) 2.0f else 1.5f
        val faceH = max(4f, fh - bevelH)

        // 1. Bottom bevel skirt (3D physical keycap depth)
        drawRoundedRect(guiGraphics, fx, fy, fw, fh, r, skirtFill)

        // 2. Elevated top face (either solid or clean diagonal split inside the rounded polygon)
        if (!isDualSplit) {
            drawRoundedRect(guiGraphics, fx, fy, fw, faceH, r, topFill)
        } else {
            drawDiagonalRoundedFace(guiGraphics, fx, fy, fw, faceH, r, topFill, modTopFill)
        }

        // 3. Subtle top inner specular sheen
        if (fw > 10f && faceH > 6f) {
            val inset = min(r, 3.5f).roundToInt().coerceAtLeast(2)
            guiGraphics.fill(x + inset, y + 1, x + w - inset, y + 2, 0x20FFFFFF)
        }

        // 4. Crisp 1px rounded border
        if (!isDualSplit) {
            drawRoundedOutline(guiGraphics, fx, fy, fw, fh, r, 1.0f, borderColor)
        } else {
            drawDiagonalRoundedOutline(guiGraphics, fx, fy, fw, fh, r, 1.0f, borderColor, modBorderColor)
        }

        // 5. Optional outer/inner highlight ring (selected / search / drag target)
        if (selectedRingColor != 0) {
            drawRoundedOutline(guiGraphics, fx, fy, fw, fh, r, 1.5f, selectedRingColor)
        }

        // 6. Optional discrete rounded badge dot in top-right corner
        if (badgeDotColor != null && w >= 12 && h >= 12) {
            RadialRenderUtils.drawSmoothCircle(
                guiGraphics = guiGraphics,
                centerX = fx + fw - 3.6f,
                centerY = fy + 3.6f,
                radius = 2.0f,
                argbColor = badgeDotColor
            )
        }
    }

    private fun diagVal(px: Float, py: Float, x: Float, y: Float, w: Float, h: Float): Float {
        return (px - x) / w + (py - y) / h - 1.0f
    }

    private fun drawDiagonalRoundedFace(
        guiGraphics: GuiGraphics,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        topLeftColor: Int,
        bottomRightColor: Int
    ) {
        val pts = buildRoundedPerimeter(x, y, w, h, radius)
        if (pts.size < 4) return
        val cx = x + w * 0.5f
        val cy = y + h * 0.5f

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val tris = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR)
        for (i in pts.indices) {
            val p1 = pts[i]
            val p2 = pts[(i + 1) % pts.size]
            val d1 = diagVal(p1.first, p1.second, x, y, w, h)
            val d2 = diagVal(p2.first, p2.second, x, y, w, h)
            if (d1 <= 0f && d2 <= 0f) {
                tris.addVertex(matrix, cx, cy, 0f).setColor(topLeftColor)
                tris.addVertex(matrix, p1.first, p1.second, 0f).setColor(topLeftColor)
                tris.addVertex(matrix, p2.first, p2.second, 0f).setColor(topLeftColor)
            } else if (d1 >= 0f && d2 >= 0f) {
                tris.addVertex(matrix, cx, cy, 0f).setColor(bottomRightColor)
                tris.addVertex(matrix, p1.first, p1.second, 0f).setColor(bottomRightColor)
                tris.addVertex(matrix, p2.first, p2.second, 0f).setColor(bottomRightColor)
            } else {
                val t = (d1 / (d1 - d2)).coerceIn(0f, 1f)
                val mx = p1.first + (p2.first - p1.first) * t
                val my = p1.second + (p2.second - p1.second) * t
                val col1 = if (d1 < 0f) topLeftColor else bottomRightColor
                val col2 = if (d2 < 0f) topLeftColor else bottomRightColor
                tris.addVertex(matrix, cx, cy, 0f).setColor(col1)
                tris.addVertex(matrix, p1.first, p1.second, 0f).setColor(col1)
                tris.addVertex(matrix, mx, my, 0f).setColor(col1)

                tris.addVertex(matrix, cx, cy, 0f).setColor(col2)
                tris.addVertex(matrix, mx, my, 0f).setColor(col2)
                tris.addVertex(matrix, p2.first, p2.second, 0f).setColor(col2)
            }
        }
        BufferUploader.drawWithShader(tris.buildOrThrow())
        RenderSystem.enableCull()
    }

    private fun drawDiagonalRoundedOutline(
        guiGraphics: GuiGraphics,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        thickness: Float,
        topLeftColor: Int,
        bottomRightColor: Int
    ) {
        val outerPts = buildRoundedPerimeter(x, y, w, h, radius)
        val innerPts = buildRoundedPerimeter(
            x + thickness,
            y + thickness,
            max(0.2f, w - thickness * 2f),
            max(0.2f, h - thickness * 2f),
            max(0f, radius - thickness)
        )
        val count = min(outerPts.size, innerPts.size)
        if (count < 4) return

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val strip = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR)
        for (i in 0..count) {
            val idx = i % count
            val (ox, oy) = outerPts[idx]
            val (ix, iy) = innerPts[idx]
            val c = if (diagVal(ox, oy, x, y, w, h) <= 0f) topLeftColor else bottomRightColor
            strip.addVertex(matrix, ox, oy, 0f).setColor(c)
            strip.addVertex(matrix, ix, iy, 0f).setColor(c)
        }
        BufferUploader.drawWithShader(strip.buildOrThrow())
        RenderSystem.enableCull()
    }
}
