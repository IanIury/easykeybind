package org.ian.easykeybind.platform

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.OptionsList
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.options.controls.ControlsScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.resources.ResourceLocation
import net.neoforged.neoforge.client.ClientHooks
import net.neoforged.neoforge.client.event.ScreenEvent
import net.neoforged.neoforge.client.gui.IConfigScreenFactory
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.client.settings.KeyModifier
import org.ian.easykeybind.EasyKeybind
import org.ian.easykeybind.client.ui.ModernUiRenderer
import org.ian.easykeybind.client.ui.UiTheme
import org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
import org.lwjgl.opengl.GL11
import thedarkcolour.kotlinforforge.neoforge.forge.LOADING_CONTEXT
import java.util.function.Supplier

/**
 * Isolates loader-specific (NeoForge) client integration hooks from `client/ui` screens
 * so UI components remain portable across Minecraft versions and mod loaders.
 */
object ClientPlatformAdapter {

    private val ICON_TEXTURE: ResourceLocation = ResourceLocation.fromNamespaceAndPath(
        EasyKeybind.ID,
        "textures/gui/easykeybind_icon.png"
    )

    private var configFactoryRegistered = false

    fun registerModConfigScreen() {
        if (configFactoryRegistered) return
        configFactoryRegistered = true
        LOADING_CONTEXT.registerExtensionPoint(
            IConfigScreenFactory::class.java,
            Supplier {
                IConfigScreenFactory { _, modListScreen ->
                    VisualKeybindManagerScreen(KeyConflictResolver.bridge, modListScreen)
                }
            }
        )
    }

    fun onScreenInitPost(event: ScreenEvent.Init.Post) {
        val controlsScreen = event.screen as? ControlsScreen ?: return
        val optionsList = controlsScreen.children().firstOrNull { it is OptionsList } as? OptionsList ?: return
        val keyBindsButton = findKeyBindsButton(optionsList) ?: return

        // Avoid duplicate injection if Init.Post fires without recreating the button
        if (event.listenersList.any { it is ControlsEasyKeybindButton }) return

        if (keyBindsButton.width >= 140) {
            keyBindsButton.width = (keyBindsButton.width - 24).coerceAtLeast(80)
        }

        val tooltipText = Component.translatable("easykeybind.controls.open_manager_tooltip")
        val quickButton = ControlsEasyKeybindButton(
            controlsScreen = controlsScreen,
            optionsList = optionsList,
            keyBindsButton = keyBindsButton,
            tooltipComponent = tooltipText
        )
        quickButton.setPosition(
            keyBindsButton.x + keyBindsButton.width + 4,
            keyBindsButton.y
        )
        event.addListener(quickButton)
    }

    fun dispatchBackgroundScreenMouseReleased(
        screen: Screen,
        mouseX: Double,
        mouseY: Double,
        button: Int
    ) {
        if (!ClientHooks.onScreenMouseReleasedPre(screen, mouseX, mouseY, button)) {
            if (!screen.mouseReleased(mouseX, mouseY, button)) {
                ClientHooks.onScreenMouseReleasedPost(screen, mouseX, mouseY, button, false)
            }
        }
    }

    fun dispatchBackgroundScreenKeyReleased(
        screen: Screen,
        keyCode: Int,
        scanCode: Int,
        modifiers: Int
    ) {
        if (!ClientHooks.onScreenKeyReleasedPre(screen, keyCode, scanCode, modifiers)) {
            if (!screen.keyReleased(keyCode, scanCode, modifiers)) {
                ClientHooks.onScreenKeyReleasedPost(screen, keyCode, scanCode, modifiers)
            }
        }
    }

    fun isMappingModifierActive(mapping: KeyMapping): Boolean {
        return mapping.keyModifier == KeyModifier.NONE ||
            mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
    }

    private fun findKeyBindsButton(optionsList: OptionsList): AbstractWidget? {
        val localizedFallback = Component.translatable("controls.keybinds").string
        val entries: List<*> = (optionsList as ContainerObjectSelectionList<*>).children()
        for (entry in entries) {
            val container = entry as? ContainerEventHandler ?: continue
            for (child in container.children()) {
                val widget = child as? AbstractWidget ?: continue
                val msg = widget.message
                val contents = msg.contents
                if (contents is TranslatableContents && contents.key == "controls.keybinds") {
                    return widget
                }
                if (msg.string == localizedFallback) {
                    return widget
                }
            }
        }
        return null
    }

    private class ControlsEasyKeybindButton(
        private val controlsScreen: ControlsScreen,
        private val optionsList: OptionsList,
        private val keyBindsButton: AbstractWidget,
        tooltipComponent: Component
    ) : Button(
        0,
        0,
        20,
        20,
        tooltipComponent,
        OnPress {
            Minecraft.getInstance().setScreen(
                VisualKeybindManagerScreen(KeyConflictResolver.bridge, controlsScreen)
            )
        },
        DEFAULT_NARRATION
    ) {
        private val frameTimer = ModernUiRenderer.FrameTimer()
        private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 18f)

        init {
            tooltip = Tooltip.create(tooltipComponent)
        }

        private fun isInViewport(): Boolean {
            return keyBindsButton.visible &&
                y + height > optionsList.y &&
                y < optionsList.bottom
        }

        override fun renderString(guiGraphics: GuiGraphics, font: Font, color: Int) {
            // Icon-only square button; logo is drawn in renderWidget
        }

        override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            setPosition(keyBindsButton.x + keyBindsButton.width + 4, keyBindsButton.y)
            val inViewport = isInViewport()
            active = keyBindsButton.active && inViewport
            if (!inViewport) {
                isHovered = false
                return
            }

            val dt = frameTimer.nextDeltaSeconds()
            val hoverT = hoverAnimator.step("controls_btn", active && isHovered, dt)

            guiGraphics.enableScissor(optionsList.x, optionsList.y, optionsList.right, optionsList.bottom)

            val fill = if (!active) {
                0x99111622.toInt()
            } else {
                ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG, UiTheme.CARD_BG_HOVER)
            }
            val border = if (!active) {
                UiTheme.PANEL_BORDER_SUBTLE
            } else {
                ModernUiRenderer.lerpColor(hoverT, UiTheme.PANEL_BORDER, UiTheme.CYAN_ACCENT)
            }
            ModernUiRenderer.drawRoundedBox(
                guiGraphics = guiGraphics,
                x = x.toFloat(),
                y = y.toFloat(),
                w = width.toFloat(),
                h = height.toFloat(),
                radius = UiTheme.RADIUS_BUTTON,
                fillColor = fill,
                borderThickness = if (isHovered && active) 1.25f else 1.0f,
                borderColor = border,
                glowSpread = if (active && hoverT > 0.05f) 2.5f * hoverT else 0f,
                glowColor = if (active && hoverT > 0.05f) ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, 0.25f * hoverT) else 0
            )

            guiGraphics.flush()
            val iconSize = 14
            val iconX = x + (width - iconSize) / 2
            val iconY = y + (height - iconSize) / 2
            val mc = Minecraft.getInstance()
            val glTex = mc.textureManager.getTexture(ICON_TEXTURE)
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.bindTexture(glTex.id)
            RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            if (!active) {
                guiGraphics.setColor(0.6f, 0.6f, 0.6f, alpha * 0.7f)
            } else {
                guiGraphics.setColor(1f, 1f, 1f, alpha)
            }
            guiGraphics.blit(ICON_TEXTURE, iconX, iconY, iconSize, iconSize, 0f, 0f, 1, 1, 1, 1)
            guiGraphics.flush()
            guiGraphics.setColor(1f, 1f, 1f, 1f)
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            guiGraphics.disableScissor()
        }

        override fun isMouseOver(mouseX: Double, mouseY: Double): Boolean {
            if (!isInViewport()) return false
            if (mouseY < optionsList.y || mouseY > optionsList.bottom) return false
            return super.isMouseOver(mouseX, mouseY)
        }

        override fun clicked(mouseX: Double, mouseY: Double): Boolean {
            if (!isInViewport()) return false
            if (mouseY < optionsList.y || mouseY > optionsList.bottom) return false
            return super.clicked(mouseX, mouseY)
        }
    }
}
