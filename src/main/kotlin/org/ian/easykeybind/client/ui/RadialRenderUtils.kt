package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import org.ian.easykeybind.platform.CachedModIcon
import org.lwjgl.opengl.GL11
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object RadialRenderUtils {

    val KEY_FREE_FILL: Int = 0xFF1D2432.toInt()
    val KEY_FREE_FILL_HOVER: Int = 0xFF2E384B.toInt()
    val KEY_FREE_BORDER: Int = 0xFF364154.toInt()
    val KEY_FREE_BORDER_HOVER: Int = 0xFF94A3B8.toInt()
    val KEY_FREE_TEXT: Int = 0xFFCBD5E1.toInt()
    val KEY_FREE_TEXT_HOVER: Int = 0xFFFFFFFF.toInt()

    val KEY_IN_USE_FILL: Int = 0xFF134E4A.toInt()
    val KEY_IN_USE_FILL_HOVER: Int = 0xFF1C6B64.toInt()
    val KEY_IN_USE_BORDER: Int = 0xFF2DD4BF.toInt()
    val KEY_IN_USE_BORDER_HOVER: Int = 0xFF5EEAD4.toInt()
    val KEY_IN_USE_TEXT: Int = 0xFFECFDF5.toInt()

    val KEY_CONFLICT_FILL: Int = 0xFF6E1E22.toInt()
    val KEY_CONFLICT_FILL_HOVER: Int = 0xFF992B2B.toInt()
    val KEY_CONFLICT_BORDER: Int = 0xFFEF4444.toInt()
    val KEY_CONFLICT_BORDER_HOVER: Int = 0xFFF87171.toInt()
    val KEY_CONFLICT_TEXT: Int = 0xFFFFF1F2.toInt()

    val KEY_MODIFIER_FILL: Int = 0xFF7E22CE.toInt()
    val KEY_MODIFIER_PURE_FILL: Int = 0xFF6D28D9.toInt()
    val KEY_MODIFIER_FILL_HOVER: Int = 0xFF9333EA.toInt()
    val KEY_MODIFIER_BORDER: Int = 0xFFA855F7.toInt()
    val KEY_MODIFIER_BORDER_HOVER: Int = 0xFFD8B4FE.toInt()
    val KEY_MODIFIER_PURE_TEXT: Int = 0xFFFAF5FF.toInt()
    val KEY_SELECTED_BORDER: Int = 0xFFFACC15.toInt()

    private const val FULL_CIRCLE_SEGMENTS = 168
    private const val FEATHER_PX = 1.5f

    private fun segmentsForSpan(spanRad: Double): Int {
        val ratio = kotlin.math.abs(spanRad) / (PI * 2.0)
        return (FULL_CIRCLE_SEGMENTS * ratio).roundToInt().coerceIn(24, FULL_CIRCLE_SEGMENTS)
    }

    /**
     * Draws an anti-aliased annular sector using TRIANGLE_STRIP with high angular resolution
     * (>= 168 segments per full circle) and 1.5px alpha-gradient feathering along both inner & outer edges.
     */
    fun drawSmoothAnnularSector(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        innerRadius: Float,
        outerRadius: Float,
        startAngleRad: Double,
        endAngleRad: Double,
        argbColor: Int
    ) {
        if (outerRadius <= innerRadius + 0.5f) return
        val feather = min(FEATHER_PX, (outerRadius - innerRadius) * 0.25f)
        val bodyInner = innerRadius + feather
        val bodyOuter = outerRadius - feather
        val zeroAlphaColor = argbColor and 0x00FFFFFF
        val segments = segmentsForSpan(endAngleRad - startAngleRad)

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        // Core solid-alpha body
        if (bodyOuter > bodyInner) {
            drawStripBand(matrix, centerX, centerY, bodyInner, bodyOuter, startAngleRad, endAngleRad, argbColor, argbColor, segments)
        }
        // 1.5px inner alpha-gradient edge (0% -> 100%)
        if (innerRadius > 0.5f) {
            drawStripBand(matrix, centerX, centerY, innerRadius, bodyInner, startAngleRad, endAngleRad, zeroAlphaColor, argbColor, segments)
        }
        // 1.5px outer alpha-gradient edge (100% -> 0%)
        drawStripBand(matrix, centerX, centerY, bodyOuter, outerRadius, startAngleRad, endAngleRad, argbColor, zeroAlphaColor, segments)

        RenderSystem.enableCull()
    }

    /**
     * Draws a smooth filled disc using TRIANGLE_FAN + 1.5px anti-aliased outer feather ring.
     */
    fun drawSmoothCircle(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        radius: Float,
        argbColor: Int
    ) {
        if (radius <= 1f) return
        val feather = min(FEATHER_PX, radius * 0.25f)
        val coreRadius = radius - feather
        val zeroAlphaColor = argbColor and 0x00FFFFFF

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val fan = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR)
        fan.addVertex(matrix, centerX, centerY, 0f).setColor(argbColor)
        for (i in 0..FULL_CIRCLE_SEGMENTS) {
            val angle = (PI * 2.0 * i) / FULL_CIRCLE_SEGMENTS
            val vx = centerX + cos(angle).toFloat() * coreRadius
            val vy = centerY + sin(angle).toFloat() * coreRadius
            fan.addVertex(matrix, vx, vy, 0f).setColor(argbColor)
        }
        BufferUploader.drawWithShader(fan.buildOrThrow())

        // 1.5px outer anti-aliasing feather
        drawStripBand(matrix, centerX, centerY, coreRadius, radius, 0.0, PI * 2.0, argbColor, zeroAlphaColor, FULL_CIRCLE_SEGMENTS)

        RenderSystem.enableCull()
    }

    /**
     * Draws an anti-aliased ring or highlight arc with a bright core and 1.5px soft alpha falloff.
     */
    fun drawSmoothArcRing(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        radius: Float,
        coreThickness: Float,
        startAngleRad: Double,
        endAngleRad: Double,
        argbColor: Int
    ) {
        val halfCore = coreThickness * 0.5f
        val innerEdge = max(0f, radius - halfCore - FEATHER_PX)
        val innerCore = max(0f, radius - halfCore)
        val outerCore = radius + halfCore
        val outerEdge = radius + halfCore + FEATHER_PX
        val zeroAlpha = argbColor and 0x00FFFFFF
        val segments = segmentsForSpan(endAngleRad - startAngleRad)

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        drawStripBand(matrix, centerX, centerY, innerEdge, innerCore, startAngleRad, endAngleRad, zeroAlpha, argbColor, segments)
        drawStripBand(matrix, centerX, centerY, innerCore, outerCore, startAngleRad, endAngleRad, argbColor, argbColor, segments)
        drawStripBand(matrix, centerX, centerY, outerCore, outerEdge, startAngleRad, endAngleRad, argbColor, zeroAlpha, segments)

        RenderSystem.enableCull()
    }

    /**
     * Draws a smooth anti-aliased radial divider line between slices using TRIANGLE_STRIP.
     */
    fun drawSmoothRadialLine(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        innerRadius: Float,
        outerRadius: Float,
        angleRad: Double,
        coreThickness: Float,
        argbColor: Int
    ) {
        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        val cosA = cos(angleRad).toFloat()
        val sinA = sin(angleRad).toFloat()
        val nx = -sinA
        val ny = cosA

        val halfCore = coreThickness * 0.5f
        val featherOut = halfCore + 1.1f
        val zeroAlpha = argbColor and 0x00FFFFFF

        val x1 = centerX + cosA * innerRadius
        val y1 = centerY + sinA * innerRadius
        val x2 = centerX + cosA * outerRadius
        val y2 = centerY + sinA * outerRadius

        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        // Left feather -> core -> right feather using 3 strips
        drawQuadLine(matrix, x1, y1, x2, y2, nx, ny, -featherOut, -halfCore, zeroAlpha, argbColor)
        drawQuadLine(matrix, x1, y1, x2, y2, nx, ny, -halfCore, halfCore, argbColor, argbColor)
        drawQuadLine(matrix, x1, y1, x2, y2, nx, ny, halfCore, featherOut, argbColor, zeroAlpha)

        RenderSystem.enableCull()
    }

    private fun drawStripBand(
        matrix: org.joml.Matrix4f,
        centerX: Float,
        centerY: Float,
        rInner: Float,
        rOuter: Float,
        startAngleRad: Double,
        endAngleRad: Double,
        innerColor: Int,
        outerColor: Int,
        segments: Int
    ) {
        val buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR)
        val span = endAngleRad - startAngleRad
        for (i in 0..segments) {
            val angle = startAngleRad + (span * i / segments)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            buffer.addVertex(matrix, centerX + cosA * rOuter, centerY + sinA * rOuter, 0f).setColor(outerColor)
            buffer.addVertex(matrix, centerX + cosA * rInner, centerY + sinA * rInner, 0f).setColor(innerColor)
        }
        BufferUploader.drawWithShader(buffer.buildOrThrow())
    }

    private fun drawQuadLine(
        matrix: org.joml.Matrix4f,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        nx: Float,
        ny: Float,
        offsetA: Float,
        offsetB: Float,
        colorA: Int,
        colorB: Int
    ) {
        val buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR)
        buffer.addVertex(matrix, x1 + nx * offsetA, y1 + ny * offsetA, 0f).setColor(colorA)
        buffer.addVertex(matrix, x1 + nx * offsetB, y1 + ny * offsetB, 0f).setColor(colorB)
        buffer.addVertex(matrix, x2 + nx * offsetA, y2 + ny * offsetA, 0f).setColor(colorA)
        buffer.addVertex(matrix, x2 + nx * offsetB, y2 + ny * offsetB, 0f).setColor(colorB)
        BufferUploader.drawWithShader(buffer.buildOrThrow())
    }

    fun drawPanel(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        fillColor: Int,
        borderColor: Int
    ) {
        guiGraphics.fill(x, y, x + width, y + height, fillColor)
        guiGraphics.renderOutline(x, y, width, height, borderColor)
    }

    /**
     * Draws a split keycap panel diagonally (top-left in primary status color, bottom-right in purple modifier color)
     * with matching split borders so dual-state keys (IN_USE/CONFLICT + MODIFIER) stay immediately readable.
     */
    fun drawDiagonalSplitPanel(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        topLeftFill: Int,
        bottomRightFill: Int,
        topLeftBorder: Int,
        bottomRightBorder: Int
    ) {
        if (width <= 0 || height <= 0) return
        val x0 = x.toFloat()
        val y0 = y.toFloat()
        val x1 = (x + width).toFloat()
        val y1 = (y + height).toFloat()

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val tris = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR)
        tris.addVertex(matrix, x0, y0, 0f).setColor(topLeftFill)
        tris.addVertex(matrix, x0, y1, 0f).setColor(topLeftFill)
        tris.addVertex(matrix, x1, y0, 0f).setColor(topLeftFill)

        tris.addVertex(matrix, x1, y0, 0f).setColor(bottomRightFill)
        tris.addVertex(matrix, x0, y1, 0f).setColor(bottomRightFill)
        tris.addVertex(matrix, x1, y1, 0f).setColor(bottomRightFill)
        BufferUploader.drawWithShader(tris.buildOrThrow())

        RenderSystem.enableCull()

        // Top & Left edges in primary border color; Bottom & Right edges in purple modifier border color
        guiGraphics.fill(x, y, x + width, y + 1, topLeftBorder)
        guiGraphics.fill(x, y, x + 1, y + height, topLeftBorder)
        guiGraphics.fill(x + width - 1, y + 1, x + width, y + height, bottomRightBorder)
        guiGraphics.fill(x + 1, y + height - 1, x + width, y + height, bottomRightBorder)
    }

    fun drawSoftCard(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        fillColor: Int,
        borderColor: Int
    ) {
        // Soft layered drop shadow
        guiGraphics.fill(x + 2, y + 3, x + width + 2, y + height + 3, 0x55000000)
        guiGraphics.fill(x + 1, y + 1, x + width + 1, y + height + 1, 0x35000000)
        // Chamfered smooth corners feel by insetting 1px outer frame
        guiGraphics.fill(x + 1, y, x + width - 1, y + height, fillColor)
        guiGraphics.fill(x, y + 1, x + 1, y + height - 1, fillColor)
        guiGraphics.fill(x + width - 1, y + 1, x + width, y + height - 1, fillColor)
        guiGraphics.renderOutline(x, y, width, height, borderColor)
    }

    /**
     * Blits a mod icon centered at (centerX, centerY) preserving aspect ratio,
     * forcing GL_LINEAR filtering so scaled logos remain crisp and smooth.
     */
    fun drawInscribedModIcon(
        guiGraphics: GuiGraphics,
        icon: CachedModIcon,
        centerX: Int,
        centerY: Int,
        maxBoxW: Int,
        maxBoxH: Int,
        alpha: Float
    ) {
        val scale = min(
            maxBoxW.toFloat() / icon.width.toFloat(),
            maxBoxH.toFloat() / icon.height.toFloat()
        )
        val drawW = max(1, (icon.width * scale).roundToInt())
        val drawH = max(1, (icon.height * scale).roundToInt())
        val drawX = centerX - drawW / 2
        val drawY = centerY - drawH / 2

        guiGraphics.flush()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()

        val glTex = Minecraft.getInstance().textureManager.getTexture(icon.textureId)
        RenderSystem.bindTexture(glTex.id)
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)

        guiGraphics.setColor(1f, 1f, 1f, alpha)
        guiGraphics.blit(
            icon.textureId,
            drawX,
            drawY,
            drawW,
            drawH,
            0f,
            0f,
            icon.width,
            icon.height,
            icon.width,
            icon.height
        )
        guiGraphics.flush()
        guiGraphics.setColor(1f, 1f, 1f, 1f)
    }

    fun drawScaledCenteredText(
        guiGraphics: GuiGraphics,
        font: Font,
        text: String,
        centerX: Float,
        centerY: Float,
        scale: Float,
        color: Int,
        shadow: Boolean = true
    ) {
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(centerX, centerY, 0f)
        pose.scale(scale, scale, 1f)
        val w = font.width(text)
        guiGraphics.drawString(font, text, -w / 2f, -font.lineHeight / 2f, color, shadow)
        pose.popPose()
    }

    fun drawScaledCenteredComponent(
        guiGraphics: GuiGraphics,
        font: Font,
        component: net.minecraft.network.chat.Component,
        centerX: Float,
        centerY: Float,
        scale: Float,
        color: Int,
        shadow: Boolean = true
    ) {
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(centerX, centerY, 0f)
        pose.scale(scale, scale, 1f)
        val w = font.width(component)
        guiGraphics.drawString(font, component.visualOrderText, -w / 2f, -font.lineHeight / 2f, color, shadow)
        pose.popPose()
    }

    fun ellipsize(font: Font, text: String, maxWidthPx: Int): String {
        if (font.width(text) <= maxWidthPx) return text
        val ellipsis = "..."
        val ellipsisWidth = font.width(ellipsis)
        if (maxWidthPx <= ellipsisWidth) return ellipsis
        var end = text.length
        while (end > 0 && font.width(text.substring(0, end)) + ellipsisWidth > maxWidthPx) {
            end--
        }
        return text.substring(0, end) + ellipsis
    }

    /**
     * Draws a clean stylized vector mouse icon centered at (centerX, centerY),
     * highlighting the active button (0=LMB, 1=RMB, 2=MMB/Wheel, 3=M4 Back, 4=M5 Forward, 5+=Body).
     */
    fun drawMouseIcon(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        size: Float,
        mouseButton: Int
    ) {
        val w = (size * 0.72f).roundToInt().coerceAtLeast(14)
        val h = size.roundToInt().coerceAtLeast(20)
        val x = (centerX - w * 0.5f).roundToInt()
        val y = (centerY - h * 0.5f).roundToInt()

        val splitY = y + (h * 0.44f).roundToInt()
        val midX = x + w / 2

        val activeFill = if (mouseButton == 2) 0xFFFB923C.toInt() else 0xFF38BDF8.toInt()
        val activeGlow = if (mouseButton == 2) 0xFFFDBA74.toInt() else 0xFFBAE6FD.toInt()
        val bodyFill = 0xFF132238.toInt()
        val passiveBtnFill = 0xFF1C304E.toInt()
        val borderColor = 0xFF7DD3FC.toInt()
        val dividerColor = 0xFF475569.toInt()

        // Drop shadow
        guiGraphics.fill(x + 2, y + 2, x + w - 1, y + h + 1, 0x55000000)

        // Rounded outer silhouette (chamfered top & bottom corners)
        val bodyBase = if (mouseButton >= 5) activeFill else bodyFill
        guiGraphics.fill(x + 2, y, x + w - 2, y + h, bodyBase)
        guiGraphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bodyBase)
        guiGraphics.fill(x, y + 3, x + w, y + h - 3, bodyBase)

        // Left button zone (button == 0)
        val lmbFill = if (mouseButton == 0) activeFill else passiveBtnFill
        guiGraphics.fill(x + 2, y + 1, midX, splitY, lmbFill)
        guiGraphics.fill(x + 1, y + 2, midX, splitY, lmbFill)

        // Right button zone (button == 1)
        val rmbFill = if (mouseButton == 1) activeFill else passiveBtnFill
        guiGraphics.fill(midX, y + 1, x + w - 2, splitY, rmbFill)
        guiGraphics.fill(midX, y + 2, x + w - 1, splitY, rmbFill)

        // Outer rounded border strokes
        guiGraphics.fill(x + 3, y, x + w - 3, y + 1, borderColor)
        guiGraphics.fill(x + 3, y + h - 1, x + w - 3, y + h, borderColor)
        guiGraphics.fill(x, y + 3, x + 1, y + h - 3, borderColor)
        guiGraphics.fill(x + w - 1, y + 3, x + w, y + h - 3, borderColor)
        // Corner pixels
        guiGraphics.fill(x + 1, y + 1, x + 3, y + 2, borderColor)
        guiGraphics.fill(x + w - 3, y + 1, x + w - 1, y + 2, borderColor)
        guiGraphics.fill(x + 1, y + 2, x + 2, y + 3, borderColor)
        guiGraphics.fill(x + w - 2, y + 2, x + w - 1, y + 3, borderColor)
        guiGraphics.fill(x + 1, y + h - 2, x + 3, y + h - 1, borderColor)
        guiGraphics.fill(x + w - 3, y + h - 2, x + w - 1, y + h - 1, borderColor)
        guiGraphics.fill(x + 1, y + h - 3, x + 2, y + h - 2, borderColor)
        guiGraphics.fill(x + w - 2, y + h - 3, x + w - 1, y + h - 2, borderColor)

        // Button separator lines
        guiGraphics.fill(x + 1, splitY, x + w - 1, splitY + 1, dividerColor)
        guiGraphics.fill(midX, y + 1, midX + 1, splitY, dividerColor)

        // Center scroll wheel (button == 2)
        val wheelW = max(3, (w * 0.22f).roundToInt())
        val wheelH = max(5, (h * 0.24f).roundToInt())
        val wheelX = midX - wheelW / 2
        val wheelY = y + max(3, ((splitY - y - wheelH) * 0.5f).roundToInt())
        val wheelFill = if (mouseButton == 2) activeFill else 0xFF0B1320.toInt()
        val wheelBorder = if (mouseButton == 2) activeGlow else 0xFF94A3B8.toInt()
        guiGraphics.fill(wheelX, wheelY, wheelX + wheelW, wheelY + wheelH, wheelFill)
        guiGraphics.renderOutline(wheelX, wheelY, wheelW, wheelH, wheelBorder)

        // Side thumb buttons on left edge for M4 (3) and M5 (4)
        if (mouseButton == 3 || mouseButton == 4) {
            val sideW = 3
            val sideH = max(4, (h * 0.16f).roundToInt())
            val sx = x - 2
            val frontY = splitY + 2
            val backY = frontY + sideH + 2
            guiGraphics.fill(
                sx,
                frontY,
                sx + sideW,
                frontY + sideH,
                if (mouseButton == 4) 0xFFFB923C.toInt() else 0xFF334155.toInt()
            )
            guiGraphics.fill(
                sx,
                backY,
                sx + sideW,
                backY + sideH,
                if (mouseButton == 3) 0xFFFB923C.toInt() else 0xFF334155.toInt()
            )
        }
    }
}
