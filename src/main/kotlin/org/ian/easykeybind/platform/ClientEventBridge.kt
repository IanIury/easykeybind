package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.ai.attributes.Attributes
import net.neoforged.bus.api.EventPriority
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent
import net.neoforged.neoforge.client.event.RenderFrameEvent
import net.neoforged.neoforge.client.event.ScreenEvent
import net.neoforged.neoforge.common.NeoForge
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.lwjgl.glfw.GLFW

/**
 * Registers NeoForge client event listeners with EventPriority.HIGHEST where needed,
 * advances SimulatedKeyDispatcher ticks/render-deferred GUI dispatches, and keeps player movement
 * responsive while RadialKeybindScreen is open.
 */
object ClientEventBridge {

    private var registered = false

    fun register() {
        if (registered) return
        registered = true

        val bus = NeoForge.EVENT_BUS

        bus.addListener(EventPriority.HIGHEST, false, ScreenEvent.KeyPressed.Pre::class.java) { event ->
            if (KeyConflictResolver.tryHandleScreenKeyPressedPre(event.screen, event.keyCode, event.scanCode, event.modifiers)) {
                event.isCanceled = true
            }
        }

        bus.addListener(EventPriority.LOWEST, false, ScreenEvent.Render.Post::class.java) { event ->
            SimulatedKeyDispatcher.onScreenRenderPost(event.screen)
        }

        bus.addListener(EventPriority.LOWEST, false, RenderFrameEvent.Post::class.java) { _ ->
            SimulatedKeyDispatcher.onRenderFramePost()
        }

        bus.addListener(EventPriority.HIGHEST, false, ClientTickEvent.Pre::class.java) { _ ->
            if (!KeyConflictResolver.isScreenMaskedForRadial()) {
                KeyConflictResolver.onClientTickPre()
                SimulatedKeyDispatcher.onClientTickPre()
            }
        }

        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post::class.java) { _ ->
            if (!KeyConflictResolver.isScreenMaskedForRadial()) {
                KeyConflictResolver.consumeOpenManagerShortcutClicks()
            }
        }

        bus.addListener(EventPriority.LOWEST, false, ClientTickEvent.Post::class.java) { _ ->
            if (!KeyConflictResolver.isScreenMaskedForRadial()) {
                SimulatedKeyDispatcher.onClientTickPost()
            }
        }

        bus.addListener(EventPriority.NORMAL, false, ClientPlayerNetworkEvent.LoggingOut::class.java) { _ ->
            SimulatedKeyDispatcher.clearAll()
            DoubleTapGraceTracker.clear()
            KeyConflictResolver.resetModShortcutState(clearPhysicalKeys = true)
        }

        bus.addListener(EventPriority.HIGH, false, MovementInputUpdateEvent::class.java) { event ->
            onMovementInputUpdate(event)
        }
    }

    private fun onMovementInputUpdate(event: MovementInputUpdateEvent) {
        val mc = Minecraft.getInstance()
        val radial = (mc.screen as? RadialKeybindScreen)
            ?: KeyConflictResolver.getMaskedRadialScreenOrNull()
            ?: return
        val window = mc.window?.window ?: return
        if (window == 0L) return

        val options = mc.options
        val input = event.input
        val player = event.entity

        val up = !radial.isTriggeredByMapping(options.keyUp) && isPhysicalMappingDown(window, options.keyUp)
        val down = !radial.isTriggeredByMapping(options.keyDown) && isPhysicalMappingDown(window, options.keyDown)
        val left = !radial.isTriggeredByMapping(options.keyLeft) && isPhysicalMappingDown(window, options.keyLeft)
        val right = !radial.isTriggeredByMapping(options.keyRight) && isPhysicalMappingDown(window, options.keyRight)
        val jump = !radial.isTriggeredByMapping(options.keyJump) && isPhysicalMappingDown(window, options.keyJump)
        val sneak = !radial.isTriggeredByMapping(options.keyShift) && isPhysicalMappingDown(window, options.keyShift)
        val sprint = !radial.isTriggeredByMapping(options.keySprint) && isPhysicalMappingDown(window, options.keySprint)

        input.up = up
        input.down = down
        input.left = left
        input.right = right
        input.forwardImpulse = impulse(up, down)
        input.leftImpulse = impulse(left, right)
        input.jumping = jump
        input.shiftKeyDown = sneak

        val movingSlowly = (player as? LocalPlayer)?.isMovingSlowly
            ?: (player.isCrouching || player.isVisuallyCrawling)
        if (movingSlowly) {
            val sneakSpeed = player.getAttributeValue(Attributes.SNEAKING_SPEED).toFloat()
            input.leftImpulse *= sneakSpeed
            input.forwardImpulse *= sneakSpeed
        }

        if (sprint && input.forwardImpulse > 0f && !sneak && !player.isUsingItem && player.foodData.foodLevel > 6) {
            player.isSprinting = true
        }
    }

    private fun isPhysicalMappingDown(window: Long, mapping: KeyMapping): Boolean {
        if (mapping.isUnbound) return false
        val key = mapping.key
        return when (key.type) {
            InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(window, key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
            InputConstants.Type.SCANCODE -> KeyConflictResolver.isScancodePhysicallyDown(window, key.value)
        }
    }

    private fun impulse(positive: Boolean, negative: Boolean): Float = when {
        positive == negative -> 0.0f
        positive -> 1.0f
        else -> -1.0f
    }
}
