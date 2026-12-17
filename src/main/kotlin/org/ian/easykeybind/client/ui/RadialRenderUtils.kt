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
import org.ian.easykeybind.core.theme.ThemeColorUtils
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

    private const val FEATHER_PX = 1.6f

    private fun qualitySegments(): Int = UiTheme.RADIAL_QUALITY_SEGMENTS.coerceIn(128, 180)

    private fun segmentsForSpan(spanRad: Double): Int {
        val fullSegments = qualitySegments()
        val ratio = kotlin.math.abs(spanRad) / (PI * 2.0)
        return (fullSegments * ratio).roundToInt().coerceIn(32, fullSegments)
    }

    /**
     * Draws an anti-aliased annular sector using TRIANGLE_STRIP with configurable smooth resolution
     * (128-180 segments per full circle) and 1.6px alpha-gradient feathering along both inner & outer edges.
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
        val segments = qualitySegments()
        fan.addVertex(matrix, centerX, centerY, 0f).setColor(argbColor)
        for (i in 0..segments) {
            val angle = (PI * 2.0 * i) / segments
            val vx = centerX + cos(angle).toFloat() * coreRadius
            val vy = centerY + sin(angle).toFloat() * coreRadius
            fan.addVertex(matrix, vx, vy, 0f).setColor(argbColor)
        }
        BufferUploader.drawWithShader(fan.buildOrThrow())

        // 1.5px outer anti-aliasing feather
        drawStripBand(matrix, centerX, centerY, coreRadius, radius, 0.0, PI * 2.0, argbColor, zeroAlphaColor, segments)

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
     * Draws an anti-aliased dashed circular ring around a radial disc for Edit Layout Mode feedback.
     */
    fun drawSmoothDashedArcRing(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        radius: Float,
        coreThickness: Float,
        dashCount: Int = 28,
        dutyCycle: Float = 0.52f,
        rotationOffsetRad: Double = 0.0,
        argbColor: Int
    ) {
        if (radius <= 2f || dashCount <= 0) return
        val halfCore = coreThickness * 0.5f
        val innerEdge = max(0f, radius - halfCore - FEATHER_PX)
        val innerCore = max(0f, radius - halfCore)
        val outerCore = radius + halfCore
        val outerEdge = radius + halfCore + FEATHER_PX
        val zeroAlpha = argbColor and 0x00FFFFFF
        val step = (PI * 2.0) / dashCount
        val dashSpan = step * dutyCycle.coerceIn(0.15f, 0.90f)
        val segsPerDash = max(4, (qualitySegments() / dashCount).coerceAtMost(14))

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        for (i in 0 until dashCount) {
            val startAngle = rotationOffsetRad + i * step
            val endAngle = startAngle + dashSpan
            drawStripBand(matrix, centerX, centerY, innerEdge, innerCore, startAngle, endAngle, zeroAlpha, argbColor, segsPerDash)
            drawStripBand(matrix, centerX, centerY, innerCore, outerCore, startAngle, endAngle, argbColor, argbColor, segsPerDash)
            drawStripBand(matrix, centerX, centerY, outerCore, outerEdge, startAngle, endAngle, argbColor, zeroAlpha, segsPerDash)
        }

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

    /**
     * Draws a soft ambient circular drop shadow behind a radial disc so the wheel contrasts cleanly
     * against bright terrain, sky, snow, or GUI backgrounds.
     */
    fun drawRadialDropShadow(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        outerRadius: Float,
        offsetY: Float = 3.0f,
        spread: Float = 14.0f,
        maxAlpha: Int = 0x72
    ) {
        if (outerRadius <= 2f) return
        val sx = centerX
        val sy = centerY + offsetY
        val innerR = max(4f, outerRadius - 3f)
        val midR = outerRadius + spread * 0.42f
        val outerR = outerRadius + spread
        val coreColor = (maxAlpha.coerceIn(0, 255) shl 24)
        val midColor = ((maxAlpha * 0.42f).roundToInt().coerceIn(0, 255) shl 24)
        val zeroColor = 0x00000000
        val segments = qualitySegments()

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val fan = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR)
        fan.addVertex(matrix, sx, sy, 0f).setColor(coreColor)
        for (i in 0..segments) {
            val angle = (PI * 2.0 * i) / segments
            fan.addVertex(matrix, sx + cos(angle).toFloat() * innerR, sy + sin(angle).toFloat() * innerR, 0f)
                .setColor(coreColor)
        }
        BufferUploader.drawWithShader(fan.buildOrThrow())

        drawStripBand(matrix, sx, sy, innerR, midR, 0.0, PI * 2.0, coreColor, midColor, segments)
        drawStripBand(matrix, sx, sy, midR, outerR, 0.0, PI * 2.0, midColor, zeroColor, segments)

        RenderSystem.enableCull()
    }

    /**
     * Draws an anti-aliased line segment between two arbitrary 2D points with start->end color transition.
     */
    fun drawSmoothSegment(
        guiGraphics: GuiGraphics,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        coreThickness: Float,
        startColor: Int,
        endColor: Int
    ) {
        val dx = x2 - x1
        val dy = y2 - y1
        val len = kotlin.math.hypot(dx, dy)
        if (len < 0.5f) return
        val nx = -dy / len
        val ny = dx / len

        val halfCore = coreThickness * 0.5f
        val featherOut = halfCore + 1.1f
        val startZero = startColor and 0x00FFFFFF
        val endZero = endColor and 0x00FFFFFF

        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        drawQuadLineGradient(matrix, x1, y1, x2, y2, nx, ny, -featherOut, -halfCore, startZero, startColor, endZero, endColor)
        drawQuadLineGradient(matrix, x1, y1, x2, y2, nx, ny, -halfCore, halfCore, startColor, startColor, endColor, endColor)
        drawQuadLineGradient(matrix, x1, y1, x2, y2, nx, ny, halfCore, featherOut, startColor, startZero, endColor, endZero)

        RenderSystem.enableCull()
    }

    fun drawSmoothLine(
        guiGraphics: GuiGraphics,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        thickness: Float,
        color: Int
    ) {
        drawSmoothSegment(guiGraphics, x1, y1, x2, y2, thickness, color, color)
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
        drawQuadLineGradient(matrix, x1, y1, x2, y2, nx, ny, offsetA, offsetB, colorA, colorB, colorA, colorB)
    }

    private fun drawQuadLineGradient(
        matrix: org.joml.Matrix4f,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        nx: Float,
        ny: Float,
        offsetA: Float,
        offsetB: Float,
        startColorA: Int,
        startColorB: Int,
        endColorA: Int,
        endColorB: Int
    ) {
        val buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR)
        buffer.addVertex(matrix, x1 + nx * offsetA, y1 + ny * offsetA, 0f).setColor(startColorA)
        buffer.addVertex(matrix, x1 + nx * offsetB, y1 + ny * offsetB, 0f).setColor(startColorB)
        buffer.addVertex(matrix, x2 + nx * offsetA, y2 + ny * offsetA, 0f).setColor(endColorA)
        buffer.addVertex(matrix, x2 + nx * offsetB, y2 + ny * offsetB, 0f).setColor(endColorB)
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
        val r = min(4.0f, min(width, height) * 0.28f)
        ModernUiRenderer.drawRoundedRect(guiGraphics, x, y, width, height, r, fillColor)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, x, y, width, height, r, 1.0f, borderColor)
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
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = width,
            h = height,
            radius = UiTheme.RADIUS_KEYCAP,
            topFill = topLeftFill,
            skirtFill = UiTheme.KEYCAP_FREE_SKIRT,
            borderColor = topLeftBorder,
            isDualSplit = true,
            modTopFill = bottomRightFill,
            modBorderColor = bottomRightBorder
        )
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
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = width,
            h = height,
            radius = UiTheme.RADIUS_CARD,
            fillColor = fillColor,
            borderColor = borderColor,
            shadowSpread = 5f,
            shadowAlpha = 0.28f,
            topHighlight = false
        )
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
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
    }

    fun drawScaledCenteredText(
        guiGraphics: GuiGraphics,
        font: Font,
        text: String,
        centerX: Float,
        centerY: Float,
        scale: Float,
        color: Int,
        shadow: Boolean = false
    ) {
        val sx = centerX.roundToInt().toFloat()
        val sy = centerY.roundToInt().toFloat()
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(sx, sy, 0f)
        pose.scale(scale, scale, 1f)
        val w = font.width(text)
        val drawX = (-w / 2f).roundToInt().toFloat()
        val drawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        guiGraphics.drawString(font, text, drawX, drawY, color, shadow)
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
        shadow: Boolean = false
    ) {
        val sx = centerX.roundToInt().toFloat()
        val sy = centerY.roundToInt().toFloat()
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(sx, sy, 0f)
        pose.scale(scale, scale, 1f)
        val w = font.width(component)
        val drawX = (-w / 2f).roundToInt().toFloat()
        val drawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        guiGraphics.drawString(font, component.visualOrderText, drawX, drawY, color, shadow)
        pose.popPose()
    }

    /**
     * Renders crisp centered text over open 3D world geometry with a subtle soft `0.5px` `#44000000`
     * shadow instead of vanilla Minecraft's heavy 1px offset shadow.
     */
    fun drawCrispShadowedCenteredText(
        guiGraphics: GuiGraphics,
        font: Font,
        text: String,
        centerX: Float,
        centerY: Float,
        scale: Float,
        color: Int
    ) {
        val sx = centerX.roundToInt().toFloat()
        val sy = centerY.roundToInt().toFloat()
        val textAlpha = ((color ushr 24) and 0xFF) / 255f
        val shadowAlpha = (0x44 * textAlpha).roundToInt().coerceIn(0, 255) shl 24
        val w = font.width(text)
        val drawX = (-w / 2f).roundToInt().toFloat()
        val drawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(sx, sy, 0f)
        pose.scale(scale, scale, 1f)
        if (shadowAlpha != 0) {
            guiGraphics.drawString(font, text, drawX + 0.5f, drawY + 0.5f, shadowAlpha, false)
        }
        guiGraphics.drawString(font, text, drawX, drawY, color, false)
        pose.popPose()
    }

    fun drawCrispShadowedCenteredComponent(
        guiGraphics: GuiGraphics,
        font: Font,
        component: net.minecraft.network.chat.Component,
        centerX: Float,
        centerY: Float,
        scale: Float,
        color: Int
    ) {
        val sx = centerX.roundToInt().toFloat()
        val sy = centerY.roundToInt().toFloat()
        val textAlpha = ((color ushr 24) and 0xFF) / 255f
        val shadowAlpha = (0x44 * textAlpha).roundToInt().coerceIn(0, 255) shl 24
        val w = font.width(component)
        val drawX = (-w / 2f).roundToInt().toFloat()
        val drawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(sx, sy, 0f)
        pose.scale(scale, scale, 1f)
        if (shadowAlpha != 0) {
            guiGraphics.drawString(font, component.visualOrderText, drawX + 0.5f, drawY + 0.5f, shadowAlpha, false)
        }
        guiGraphics.drawString(font, component.visualOrderText, drawX, drawY, color, false)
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
     * Wraps a label into 1 or at most 2 balanced lines without adding ellipsis ("...").
     */
    fun wrapTwoLines(font: Font, text: String, maxWidthPx: Int): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (font.width(clean) <= maxWidthPx) return listOf(clean)

        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            var bestIdx = 1
            var bestMaxW = Int.MAX_VALUE
            var bestDiff = Int.MAX_VALUE
            for (i in 1 until words.size) {
                val l1 = words.subList(0, i).joinToString(" ")
                val l2 = words.subList(i, words.size).joinToString(" ")
                val w1 = font.width(l1)
                val w2 = font.width(l2)
                val maxW = max(w1, w2)
                val diff = kotlin.math.abs(w1 - w2)
                if (maxW < bestMaxW || (maxW == bestMaxW && diff < bestDiff)) {
                    bestMaxW = maxW
                    bestDiff = diff
                    bestIdx = i
                }
            }
            return listOf(
                words.subList(0, bestIdx).joinToString(" "),
                words.subList(bestIdx, words.size).joinToString(" ")
            )
        }

        if (font.width(clean) <= (maxWidthPx * 1.35f).roundToInt() || clean.length < 6) {
            return listOf(clean)
        }
        val mid = clean.length / 2
        val splitIdx = (max(2, mid - 2)..min(clean.length - 2, mid + 2))
            .firstOrNull { idx -> clean[idx].isUpperCase() || clean[idx] == '_' || clean[idx] == '-' || clean[idx] == '/' }
            ?: mid
        return listOf(clean.substring(0, splitIdx), clean.substring(splitIdx))
    }

    /**
     * Wraps a label into at most 2 compact lines within [maxWidthPx], truncating the 2nd line with "..."
     * only if the full text cannot fit within 2 lines at that width.
     */
    fun wrapTwoLinesWithEllipsis(font: Font, text: String, maxWidthPx: Int): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (maxWidthPx <= 0) return emptyList()
        if (font.width(clean) <= maxWidthPx) return listOf(clean)

        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            if (font.width(words[0]) <= maxWidthPx) {
                val line1Builder = StringBuilder(words[0])
                var splitIndex = 1
                while (splitIndex < words.size) {
                    val candidate = "$line1Builder ${words[splitIndex]}"
                    if (font.width(candidate) <= maxWidthPx) {
                        line1Builder.append(' ').append(words[splitIndex])
                        splitIndex++
                    } else {
                        break
                    }
                }
                val line1 = line1Builder.toString()
                if (splitIndex >= words.size) {
                    return listOf(line1)
                }
                val remaining = words.subList(splitIndex, words.size).joinToString(" ")
                val line2 = if (font.width(remaining) <= maxWidthPx) {
                    remaining
                } else {
                    ellipsize(font, remaining, maxWidthPx)
                }
                return listOf(line1, line2)
            }
        }

        // Single long token (or first word wider than maxWidthPx): break cleanly into 2 lines
        var breakIdx = clean.length
        while (breakIdx > 1 && font.width(clean.substring(0, breakIdx)) > maxWidthPx) {
            breakIdx--
        }
        val line1 = clean.substring(0, breakIdx).trimEnd()
        val remainder = clean.substring(breakIdx).trimStart()
        if (remainder.isEmpty()) {
            return listOf(line1)
        }
        val line2 = if (font.width(remainder) <= maxWidthPx) {
            remainder
        } else {
            ellipsize(font, remainder, maxWidthPx)
        }
        return listOf(line1, line2)
    }

    /**
     * Draws a stylized physical 3D keycap badge centered at (centerX, centerY) with outer glow,
     * beveled bottom skirt, subtle top highlight, and mode-aware accent (Cyan standard vs Orange Free Look).
     */
    fun drawKeycapBadge(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        capWidth: Float,
        capHeight: Float,
        freeLookActive: Boolean,
        highlightT: Float = 0f,
        highlightColor: Int = UiTheme.GOLD_ACCENT
    ) {
        val w = capWidth.roundToInt().coerceAtLeast(16)
        val h = capHeight.roundToInt().coerceAtLeast(15)
        val x = (centerX - w * 0.5f).roundToInt()
        val y = (centerY - h * 0.5f).roundToInt()
        val clampedT = highlightT.coerceIn(0f, 1f)

        val baseGlow = if (freeLookActive) 0x28FB923C else ThemeColorUtils.withAlpha(UiTheme.CYAN_ACCENT, 0.16f)
        val baseSkirt = if (freeLookActive) 0xFF1B0D06.toInt() else ThemeColorUtils.darken(UiTheme.PANEL_BG_BASE, 0.45f)
        val baseFace = if (freeLookActive) 0xFF2B170B.toInt() else ThemeColorUtils.mixRgb(0.18f, UiTheme.PANEL_BG_BASE, UiTheme.CYAN_ACCENT)
        val baseBorder = if (freeLookActive) UiTheme.AMBER_ACCENT else UiTheme.CYAN_ACCENT

        val glowColor = if (clampedT > 0.01f) {
            ModernUiRenderer.lerpColor(clampedT, baseGlow, ThemeColorUtils.withAlpha(highlightColor, 0.38f))
        } else {
            baseGlow
        }
        val faceFill = if (clampedT > 0.01f) {
            ModernUiRenderer.lerpColor(clampedT, baseFace, ThemeColorUtils.mixRgb(0.24f, baseFace, highlightColor))
        } else {
            baseFace
        }
        val borderColor = if (clampedT > 0.01f) {
            ModernUiRenderer.lerpColor(clampedT, baseBorder, highlightColor)
        } else {
            baseBorder
        }
        val glowPad = 2f + 1.5f * clampedT

        ModernUiRenderer.drawRoundedRect(
            guiGraphics,
            x - glowPad,
            y - glowPad,
            w + glowPad * 2f,
            h + glowPad * 2f,
            UiTheme.RADIUS_KEYCAP + glowPad,
            glowColor
        )
        ModernUiRenderer.drawDropShadow(guiGraphics, x, y, w, h, UiTheme.RADIUS_KEYCAP, spread = 4f + 2f * clampedT, alpha = 0.36f + 0.12f * clampedT)
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = w,
            h = h,
            radius = UiTheme.RADIUS_KEYCAP,
            topFill = faceFill,
            skirtFill = baseSkirt,
            borderColor = borderColor
        )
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
        mouseButton: Int,
        freeLookActive: Boolean = false,
        highlightT: Float = 0f,
        highlightColor: Int = UiTheme.GOLD_ACCENT
    ) {
        val w = (size * 0.72f).roundToInt().coerceAtLeast(14)
        val h = size.roundToInt().coerceAtLeast(20)
        val x = (centerX - w * 0.5f).roundToInt()
        val y = (centerY - h * 0.5f).roundToInt()
        val clampedT = highlightT.coerceIn(0f, 1f)

        val splitY = y + (h * 0.44f).roundToInt()
        val midX = x + w / 2

        val activeFill = if (freeLookActive || mouseButton == 2) UiTheme.AMBER_ACCENT else UiTheme.CYAN_ACCENT
        val activeGlow = if (freeLookActive || mouseButton == 2) UiTheme.AMBER_TEXT else UiTheme.CYAN_TEXT
        val baseBodyFill = if (freeLookActive) 0xFF23140C.toInt() else ThemeColorUtils.mixRgb(0.16f, UiTheme.PANEL_BG_BASE, UiTheme.CYAN_ACCENT)
        val bodyFill = if (clampedT > 0.01f) {
            ModernUiRenderer.lerpColor(clampedT, baseBodyFill, ThemeColorUtils.mixRgb(0.22f, baseBodyFill, highlightColor))
        } else {
            baseBodyFill
        }
        val passiveBtnFill = if (freeLookActive) 0xFF311D12.toInt() else ThemeColorUtils.mixRgb(0.24f, UiTheme.PANEL_BG_BASE, UiTheme.CYAN_ACCENT)
        val baseBorderColor = if (freeLookActive) UiTheme.AMBER_TEXT else UiTheme.CYAN_TEXT
        val borderColor = if (clampedT > 0.01f) {
            ModernUiRenderer.lerpColor(clampedT, baseBorderColor, highlightColor)
        } else {
            baseBorderColor
        }
        val dividerColor = ThemeColorUtils.withAlpha(UiTheme.BORDER_BASE_COLOR, 0.35f)
        val outerR = min(5.0f, w * 0.36f)

        if (clampedT > 0.01f) {
            val glowPad = 2.5f * clampedT
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                x - glowPad,
                y - glowPad,
                w + glowPad * 2f,
                h + glowPad * 2f,
                outerR + glowPad,
                ThemeColorUtils.withAlpha(highlightColor, 0.30f * clampedT)
            )
        }

        // Soft drop shadow + rounded body
        ModernUiRenderer.drawDropShadow(guiGraphics, x, y, w, h, outerR, spread = 4f + 1.5f * clampedT, alpha = 0.34f)
        val bodyBase = if (mouseButton >= 5) activeFill else bodyFill
        ModernUiRenderer.drawRoundedRect(guiGraphics, x, y, w, h, outerR, bodyBase)

        // Top button highlights using anti-aliased rounded sectors inside upper cap
        val btnH = (splitY - y - 1).coerceAtLeast(3)
        val halfBtnW = ((w - 4) * 0.5f).coerceAtLeast(3f)
        val innerR = min(outerR - 1f, halfBtnW * 0.45f).coerceAtLeast(1.5f)
        val lmbFill = if (mouseButton == 0) activeFill else passiveBtnFill
        ModernUiRenderer.drawRoundedRect(guiGraphics, x + 1.5f, y + 1.5f, halfBtnW, btnH.toFloat(), innerR, lmbFill)

        val rmbFill = if (mouseButton == 1) activeFill else passiveBtnFill
        ModernUiRenderer.drawRoundedRect(guiGraphics, midX + 0.5f, y + 1.5f, halfBtnW, btnH.toFloat(), innerR, rmbFill)

        // Crisp anti-aliased button separator lines + rounded outer border
        drawSmoothLine(guiGraphics, x + 1f, splitY.toFloat(), x + w - 1f, splitY.toFloat(), 1.0f, dividerColor)
        drawSmoothLine(guiGraphics, midX.toFloat(), y + 1f, midX.toFloat(), splitY.toFloat(), 1.0f, dividerColor)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, x, y, w, h, outerR, 1.0f + 0.4f * clampedT, borderColor)

        // Center scroll wheel (button == 2)
        val wheelW = max(3, (w * 0.22f).roundToInt())
        val wheelH = max(5, (h * 0.24f).roundToInt())
        val wheelX = midX - wheelW / 2
        val wheelY = y + max(3, ((splitY - y - wheelH) * 0.5f).roundToInt())
        val wheelFill = if (mouseButton == 2) activeFill else ThemeColorUtils.darken(UiTheme.PANEL_BG_BASE, 0.35f)
        val wheelBorder = if (mouseButton == 2) activeGlow else UiTheme.TEXT_MUTED
        ModernUiRenderer.drawRoundedRect(guiGraphics, wheelX, wheelY, wheelW, wheelH, 1.5f, wheelFill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, wheelX, wheelY, wheelW, wheelH, 1.5f, 1.0f, wheelBorder)

        // Side thumb buttons on left edge for M4 (3) and M5 (4)
        if (mouseButton == 3 || mouseButton == 4) {
            val sideW = 3
            val sideH = max(4, (h * 0.16f).roundToInt())
            val sx = x - 2
            val frontY = splitY + 2
            val backY = frontY + sideH + 2
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                sx,
                frontY,
                sideW,
                sideH,
                1.0f,
                if (mouseButton == 4) UiTheme.AMBER_ACCENT else 0xFF334155.toInt()
            )
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                sx,
                backY,
                sideW,
                sideH,
                1.0f,
                if (mouseButton == 3) UiTheme.AMBER_ACCENT else 0xFF334155.toInt()
            )
        }
    }
}
