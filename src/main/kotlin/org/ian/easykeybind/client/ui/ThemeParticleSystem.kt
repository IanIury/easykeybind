package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeParticleEffect
import org.ian.easykeybind.core.theme.UiThemeProfile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zero-allocation, O(1) batched 2D particle engine for EasyKeybind themes (<= 24 particles max).
 * Supports built-in FALLING_PETALS, RISING_EMBERS, FLOATING_RUNES, SCULK_PULSE,
 * and optional custom `particle.png` sprites.
 */
class ThemeParticleSystem {

    private class ParticleSlot {
        var active: Boolean = false
        var x: Float = 0f
        var y: Float = 0f
        var vx: Float = 0f
        var vy: Float = 0f
        var size: Float = 3f
        var phase: Float = 0f
        var speed: Float = 1f
        var alphaMax: Float = 0.65f
        var life: Float = 0f
        var maxLife: Float = 5f
        var useSecondary: Boolean = false
    }

    private val pool = Array(UiThemeProfile.MAX_PARTICLE_COUNT) { ParticleSlot() }
    private var lastEffect: ThemeParticleEffect = ThemeParticleEffect.NONE
    private var sculkRingTime: Float = 0f

    fun reset() {
        for (slot in pool) {
            slot.active = false
        }
        sculkRingTime = 0f
    }

    fun updateAndRender(
        guiGraphics: GuiGraphics,
        screenWidth: Int,
        screenHeight: Int,
        centerX: Float,
        centerY: Float,
        outerRadius: Float,
        dt: Float
    ) {
        if (!UiTheme.PARTICLES_ENABLED ||
            UiTheme.PARTICLE_EFFECT == ThemeParticleEffect.NONE ||
            UiTheme.PARTICLE_COUNT <= 0
        ) {
            lastEffect = ThemeParticleEffect.NONE
            return
        }

        val effect = UiTheme.PARTICLE_EFFECT
        val targetCount = UiTheme.PARTICLE_COUNT.coerceIn(1, UiThemeProfile.MAX_PARTICLE_COUNT)
        if (effect != lastEffect) {
            reset()
            lastEffect = effect
        }

        // 1. Optional Sculk expanding concentric pulse rings (O(1) cost, 2 soft rings)
        if (effect == ThemeParticleEffect.SCULK_PULSE && outerRadius > 16f) {
            sculkRingTime = (sculkRingTime + dt * 0.42f) % 1.0f
            val r1Progress = sculkRingTime
            val r2Progress = (sculkRingTime + 0.5f) % 1.0f
            drawSculkPulseRing(guiGraphics, centerX, centerY, outerRadius, r1Progress)
            drawSculkPulseRing(guiGraphics, centerX, centerY, outerRadius, r2Progress)
        }

        // 2. Step pre-allocated particle pool (<= 24 slots)
        for (i in 0 until targetCount) {
            val slot = pool[i]
            if (!slot.active || slot.life >= slot.maxLife) {
                spawnSlot(
                    slot = slot,
                    effect = effect,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    centerX = centerX,
                    centerY = centerY,
                    outerRadius = outerRadius,
                    initialScatter = !slot.active
                )
            } else {
                slot.life += dt
                slot.phase += dt * slot.speed
                when (effect) {
                    ThemeParticleEffect.FALLING_PETALS -> {
                        slot.x += (slot.vx + sin(slot.phase.toDouble()).toFloat() * 14f) * dt
                        slot.y += slot.vy * dt
                    }
                    ThemeParticleEffect.RISING_EMBERS -> {
                        slot.x += (slot.vx + sin(slot.phase.toDouble()).toFloat() * 10f) * dt
                        slot.y += slot.vy * dt
                    }
                    ThemeParticleEffect.FLOATING_RUNES,
                    ThemeParticleEffect.SCULK_PULSE -> {
                        slot.x += slot.vx * dt
                        slot.y += (slot.vy + sin(slot.phase.toDouble()).toFloat() * 6f) * dt
                    }
                    ThemeParticleEffect.NONE -> Unit
                }
            }
        }
        for (i in targetCount until pool.size) {
            pool[i].active = false
        }

        val customSprite = ThemeTextureCache.getTexture(UiTheme.ACTIVE_THEME.baseThemeId, ThemeTextureSlot.PARTICLE)
        val primaryRgb = UiTheme.ACCENT_COLOR
        val secondaryRgb = UiTheme.SECONDARY_COLOR

        if (customSprite != null) {
            for (i in 0 until targetCount) {
                val slot = pool[i]
                if (!slot.active) continue
                val alpha = computeSlotAlpha(slot, effect)
                if (alpha <= 0.02f) continue
                val tint = if (slot.useSecondary) secondaryRgb else primaryRgb
                val r = ((tint ushr 16) and 0xFF) / 255f
                val g = ((tint ushr 8) and 0xFF) / 255f
                val b = (tint and 0xFF) / 255f
                val drawSize = (slot.size * 2.4f).coerceIn(6f, 22f)
                ThemeTextureCache.blitCentered(
                    guiGraphics = guiGraphics,
                    tex = customSprite,
                    centerX = slot.x,
                    centerY = slot.y,
                    targetWidth = drawSize,
                    targetHeight = drawSize,
                    alpha = alpha,
                    red = r,
                    green = g,
                    blue = b
                )
            }
            return
        }

        // Single-batch procedural quad pass (zero draw-call overhead)
        guiGraphics.flush()
        val matrix = guiGraphics.pose().last().pose()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        val quads = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR)
        var emittedVertices = 0
        for (i in 0 until targetCount) {
            val slot = pool[i]
            if (!slot.active) continue
            val alpha = computeSlotAlpha(slot, effect)
            if (alpha <= 0.02f) continue

            val baseRgb = if (slot.useSecondary) secondaryRgb else primaryRgb
            val color = ThemeColorUtils.withAlpha(baseRgb, alpha)
            val s = slot.size

            when (effect) {
                ThemeParticleEffect.FALLING_PETALS -> {
                    // Gently rotating/tilted petal quad
                    val angle = slot.phase * 0.9f
                    val c = cos(angle.toDouble()).toFloat()
                    val sn = sin(angle.toDouble()).toFloat()
                    val rx = s * 1.15f
                    val ry = s * 0.62f
                    addRotatedQuad(quads, matrix, slot.x, slot.y, rx, ry, c, sn, color)
                }
                ThemeParticleEffect.RISING_EMBERS,
                ThemeParticleEffect.FLOATING_RUNES -> {
                    // Crisp 45-degree diamond spark/rune
                    quads.addVertex(matrix, slot.x, slot.y - s, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x - s, slot.y, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x, slot.y + s, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x + s, slot.y, 0f).setColor(color)
                }
                ThemeParticleEffect.SCULK_PULSE -> {
                    // Soft square wisp
                    quads.addVertex(matrix, slot.x - s, slot.y - s, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x - s, slot.y + s, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x + s, slot.y + s, 0f).setColor(color)
                    quads.addVertex(matrix, slot.x + s, slot.y - s, 0f).setColor(color)
                }
                ThemeParticleEffect.NONE -> Unit
            }
            emittedVertices += 4
        }

        if (emittedVertices > 0) {
            BufferUploader.drawWithShader(quads.buildOrThrow())
        }
        RenderSystem.enableCull()
    }

    private fun drawSculkPulseRing(
        guiGraphics: GuiGraphics,
        centerX: Float,
        centerY: Float,
        outerRadius: Float,
        progress: Float
    ) {
        val ringR = outerRadius + 4f + progress * 44f
        val fade = ((1f - progress) * sin((progress * PI).coerceIn(0.0, PI)).toFloat()).coerceIn(0f, 1f)
        if (fade <= 0.02f) return
        val col = ThemeColorUtils.withAlpha(UiTheme.ACCENT_COLOR, fade * 0.42f)
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = centerX,
            centerY = centerY,
            radius = ringR,
            coreThickness = 1.6f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = col
        )
    }

    private fun addRotatedQuad(
        quads: com.mojang.blaze3d.vertex.VertexConsumer,
        matrix: org.joml.Matrix4f,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        cosA: Float,
        sinA: Float,
        color: Int
    ) {
        val x1 = cx + (-rx * cosA - -ry * sinA)
        val y1 = cy + (-rx * sinA + -ry * cosA)
        val x2 = cx + (-rx * cosA - ry * sinA)
        val y2 = cy + (-rx * sinA + ry * cosA)
        val x3 = cx + (rx * cosA - ry * sinA)
        val y3 = cy + (rx * sinA + ry * cosA)
        val x4 = cx + (rx * cosA - -ry * sinA)
        val y4 = cy + (rx * sinA + -ry * cosA)
        quads.addVertex(matrix, x1, y1, 0f).setColor(color)
        quads.addVertex(matrix, x2, y2, 0f).setColor(color)
        quads.addVertex(matrix, x3, y3, 0f).setColor(color)
        quads.addVertex(matrix, x4, y4, 0f).setColor(color)
    }

    private fun computeSlotAlpha(slot: ParticleSlot, effect: ThemeParticleEffect): Float {
        val t = (slot.life / slot.maxLife.coerceAtLeast(0.1f)).coerceIn(0f, 1f)
        val envelope = when {
            t < 0.18f -> t / 0.18f
            t > 0.78f -> (1f - t) / 0.22f
            else -> 1f
        }.coerceIn(0f, 1f)
        val twinkle = if (effect == ThemeParticleEffect.FLOATING_RUNES || effect == ThemeParticleEffect.SCULK_PULSE) {
            (0.65f + 0.35f * sin((slot.phase * 2.4f).toDouble()).toFloat())
        } else {
            1f
        }
        return (slot.alphaMax * envelope * twinkle).coerceIn(0f, 1f)
    }

    private fun spawnSlot(
        slot: ParticleSlot,
        effect: ThemeParticleEffect,
        screenWidth: Int,
        screenHeight: Int,
        centerX: Float,
        centerY: Float,
        outerRadius: Float,
        initialScatter: Boolean
    ) {
        slot.active = true
        slot.phase = Random.nextFloat() * (PI.toFloat() * 2f)
        slot.useSecondary = Random.nextFloat() < 0.32f
        val ringSpan = (outerRadius * 1.45f).coerceAtLeast(48f)

        when (effect) {
            ThemeParticleEffect.FALLING_PETALS -> {
                slot.maxLife = 4.2f + Random.nextFloat() * 3.0f
                slot.life = if (initialScatter) Random.nextFloat() * slot.maxLife else 0f
                slot.x = centerX + (Random.nextFloat() * 2f - 1f) * ringSpan
                slot.y = if (initialScatter) {
                    (centerY - ringSpan) + Random.nextFloat() * (ringSpan * 2f)
                } else {
                    (centerY - ringSpan).coerceAtLeast(6f)
                }
                slot.vx = -6f + Random.nextFloat() * 14f
                slot.vy = 18f + Random.nextFloat() * 16f
                slot.size = 2.6f + Random.nextFloat() * 1.8f
                slot.speed = 1.6f + Random.nextFloat() * 1.4f
                slot.alphaMax = 0.55f + Random.nextFloat() * 0.30f
            }
            ThemeParticleEffect.RISING_EMBERS -> {
                slot.maxLife = 2.8f + Random.nextFloat() * 2.2f
                slot.life = if (initialScatter) Random.nextFloat() * slot.maxLife else 0f
                slot.x = centerX + (Random.nextFloat() * 2f - 1f) * ringSpan
                slot.y = if (initialScatter) {
                    (centerY - ringSpan * 0.8f) + Random.nextFloat() * (ringSpan * 1.6f)
                } else {
                    (centerY + ringSpan * 0.9f).coerceAtMost((screenHeight - 6).toFloat())
                }
                slot.vx = (Random.nextFloat() - 0.5f) * 12f
                slot.vy = -(22f + Random.nextFloat() * 20f)
                slot.size = 1.8f + Random.nextFloat() * 1.6f
                slot.speed = 2.2f + Random.nextFloat() * 1.8f
                slot.alphaMax = 0.65f + Random.nextFloat() * 0.30f
            }
            ThemeParticleEffect.FLOATING_RUNES,
            ThemeParticleEffect.SCULK_PULSE -> {
                val angle = Random.nextFloat() * (PI.toFloat() * 2f)
                val dist = (outerRadius * 0.78f) + Random.nextFloat() * (outerRadius * 0.68f + 12f)
                slot.maxLife = 3.8f + Random.nextFloat() * 2.8f
                slot.life = if (initialScatter) Random.nextFloat() * slot.maxLife else 0f
                slot.x = (centerX + cos(angle.toDouble()).toFloat() * dist).coerceIn(8f, (screenWidth - 8).toFloat())
                slot.y = (centerY + sin(angle.toDouble()).toFloat() * dist).coerceIn(8f, (screenHeight - 8).toFloat())
                slot.vx = (Random.nextFloat() - 0.5f) * 10f
                slot.vy = (Random.nextFloat() - 0.5f) * 10f
                slot.size = 2.0f + Random.nextFloat() * 1.5f
                slot.speed = 1.4f + Random.nextFloat() * 1.5f
                slot.alphaMax = 0.50f + Random.nextFloat() * 0.32f
            }
            ThemeParticleEffect.NONE -> Unit
        }
    }
}
