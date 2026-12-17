package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.resources.ResourceLocation
import org.ian.easykeybind.EasyKeybind
import org.lwjgl.opengl.GL11

/**
 * High-resolution 64x64 monochromatic white UI icons rendered with linear filtering
 * and dynamic [RenderSystem.setShaderColor] tinting so vector-sharp silhouettes scale smoothly.
 */
object ModernUiIcons {
    val PALETTE: ResourceLocation = icon("palette")
    val BOLT: ResourceLocation = icon("bolt")
    val SPARKLE: ResourceLocation = icon("sparkle")
    val GRIP: ResourceLocation = icon("grip")
    val SEARCH: ResourceLocation = icon("search")

    private fun icon(name: String): ResourceLocation =
        ResourceLocation.fromNamespaceAndPath(EasyKeybind.ID, "textures/gui/icons/$name.png")

    /**
     * Draws [texture] tinted to [tintArgb] centered at ([centerX], [centerY]) with logical size [size]x[size].
     * Always enforces `GL_LINEAR` filtering and clean OpenGL blend/shader-color state restoration.
     */
    fun drawTintedIcon(
        guiGraphics: GuiGraphics,
        texture: ResourceLocation,
        centerX: Float,
        centerY: Float,
        size: Float,
        tintArgb: Int
    ) {
        val alpha = ((tintArgb ushr 24) and 0xFF) / 255f
        if (alpha <= 0.002f || size <= 0f) return
        val r = ((tintArgb ushr 16) and 0xFF) / 255f
        val g = ((tintArgb ushr 8) and 0xFF) / 255f
        val b = (tintArgb and 0xFF) / 255f

        val mc = Minecraft.getInstance()
        val tex = mc.textureManager.getTexture(texture)
        tex.bind()
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)

        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.setShaderColor(r, g, b, alpha)

        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(centerX - size * 0.5f, centerY - size * 0.5f, 0f)
        val scale = size / 16f
        pose.scale(scale, scale, 1f)
        guiGraphics.blit(texture, 0, 0, 0f, 0f, 16, 16, 16, 16)
        pose.popPose()

        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
    }
}
