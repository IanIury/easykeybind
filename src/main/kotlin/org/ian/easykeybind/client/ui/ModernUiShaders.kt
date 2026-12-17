package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import org.apache.logging.log4j.Level
import org.ian.easykeybind.EasyKeybind

/**
 * Manages client-side core shader instances used by [ModernUiRenderer].
 */
object ModernUiShaders {
    private val SDF_ROUNDED_RECT_ID: ResourceLocation =
        ResourceLocation.fromNamespaceAndPath(EasyKeybind.ID, "sdf_rounded_rect")

    @Volatile
    var sdfRoundedRectShader: ShaderInstance? = null
        private set

    fun onRegisterShaders(event: RegisterShadersEvent) {
        try {
            event.registerShader(
                ShaderInstance(
                    event.resourceProvider,
                    SDF_ROUNDED_RECT_ID,
                    DefaultVertexFormat.POSITION_TEX_COLOR
                )
            ) { instance ->
                sdfRoundedRectShader = instance
            }
        } catch (ex: Exception) {
            sdfRoundedRectShader = null
            EasyKeybind.LOGGER.log(
                Level.WARN,
                "Failed to load SDF rounded rect shader; falling back to smooth polygon rendering.",
                ex
            )
        }
    }
}
