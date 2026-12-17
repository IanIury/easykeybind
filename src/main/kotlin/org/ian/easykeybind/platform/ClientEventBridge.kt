package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.neoforged.bus.api.EventPriority
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent
import net.neoforged.neoforge.client.event.RenderFrameEvent
import net.neoforged.neoforge.client.event.ScreenEvent
import net.neoforged.neoforge.common.NeoForge
import org.ian.easykeybind.client.TextInputFocusDetector
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.mixin.KeyMappingAccessor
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
            if (!event.isCanceled &&
                event.screen is AbstractContainerScreen<*> &&
                KeyConflictResolver.tryHandleScreenKeyPressedPre(event.screen, event.keyCode, event.scanCode, event.modifiers)
            ) {
                event.isCanceled = true
            }
        }

        bus.addListener(EventPriority.HIGH, false, ScreenEvent.KeyPressed.Post::class.java) { event ->
            if (!event.isCanceled &&
                KeyConflictResolver.tryHandleDeferredScreenKeyPressedPost(
                    event.screen,
                    event.keyCode,
                    event.scanCode,
                    event.modifiers
                )
            ) {
                event.isCanceled = true
            }
        }

        bus.addListener(EventPriority.LOWEST, true, ScreenEvent.CharacterTyped.Pre::class.java) { event ->
            TextInputFocusDetector.onCharTypedPre(event.screen, event.isCanceled)
        }

        bus.addListener(EventPriority.LOWEST, false, ScreenEvent.CharacterTyped.Post::class.java) { event ->
            TextInputFocusDetector.onCharTypedPost(event.screen, canceled = false)
        }

        bus.addListener(EventPriority.LOWEST, false, ScreenEvent.Init.Post::class.java) { event ->
            ClientPlatformAdapter.onScreenInitPost(event)
        }

        bus.addListener(EventPriority.LOWEST, false, ScreenEvent.Render.Post::class.java) { event ->
            SimulatedKeyDispatcher.onScreenRenderPost(event.screen)
        }

        bus.addListener(EventPriority.LOWEST, false, RenderFrameEvent.Post::class.java) { _ ->
            SimulatedKeyDispatcher.onRenderFramePost()
        }

        bus.addListener(EventPriority.HIGHEST, false, ClientTickEvent.Pre::class.java) { _ ->
            if (!KeyConflictResolver.isWindowActiveAndFocused()) {
                KeyConflictResolver.onWindowFocusLostIfNeeded()
                return@addListener
            }
            if (!KeyConflictResolver.isScreenMaskedForRadial()) {
                KeyConflictResolver.onClientTickPre()
            } else {
                KeyConflictResolver.syncSecondaryHeldKeysForRadialIfOpen()
            }
            syncRadialSprintState()
            SimulatedKeyDispatcher.onClientTickPre()
        }

        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post::class.java) { _ ->
            if (!KeyConflictResolver.isScreenMaskedForRadial()) {
                KeyConflictResolver.consumeOpenManagerShortcutClicks()
            }
        }

        bus.addListener(EventPriority.LOWEST, false, ClientTickEvent.Post::class.java) { _ ->
            SimulatedKeyDispatcher.onClientTickPost()
            syncRadialSprintState()
        }

        bus.addListener(EventPriority.HIGHEST, false, ScreenEvent.Opening::class.java) { event ->
            if (KeyConflictResolver.tryBlockSuppressedModScreenOpening(event.newScreen) ||
                KeyConflictResolver.tryInterceptScreenOpeningDuringRadial(event)
            ) {
                event.isCanceled = true
            }
        }

        bus.addListener(EventPriority.LOWEST, false, ScreenEvent.Opening::class.java) { event ->
            TextInputFocusDetector.onScreenChanged(event.newScreen)
            RecentScreenTracker.record(event.newScreen)
            SimulatedKeyDispatcher.onExternalScreenOpenedFromIgnored(event.newScreen)
        }

        bus.addListener(EventPriority.NORMAL, false, ClientPlayerNetworkEvent.LoggingOut::class.java) { _ ->
            TextInputFocusDetector.clearCharTypedFallback()
            SimulatedKeyDispatcher.clearAll(includeIgnored = true)
            DoubleTapGraceTracker.clear()
            RecentScreenTracker.clear()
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

        val up = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyUp, radial) &&
            isPhysicalMappingDown(window, options.keyUp)
        val down = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyDown, radial) &&
            isPhysicalMappingDown(window, options.keyDown)
        val left = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyLeft, radial) &&
            isPhysicalMappingDown(window, options.keyLeft)
        val right = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyRight, radial) &&
            isPhysicalMappingDown(window, options.keyRight)
        val jump = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyJump, radial) &&
            isPhysicalMappingDown(window, options.keyJump)
        val sneak = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyShift, radial) &&
            isPhysicalMappingDown(window, options.keyShift)
        val sprint = SimulatedKeyDispatcher.isActiveWorldIgnoredMapping(options.keySprint) ||
            options.keySprint.isDown || (
                KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keySprint, radial) &&
                    isPhysicalMappingDown(window, options.keySprint)
            )

        input.up = up
        input.down = down
        input.left = left
        input.right = right
        input.forwardImpulse = impulse(up, down)
        input.leftImpulse = impulse(left, right)
        input.jumping = jump
        input.shiftKeyDown = sneak

        val movingForward = input.forwardImpulse > 0f
        val movingSlowly = (player as? LocalPlayer)?.isMovingSlowly
            ?: (player.isCrouching || player.isVisuallyCrawling)
        if (movingSlowly) {
            val sneakSpeed = player.getAttributeValue(Attributes.SNEAKING_SPEED).toFloat()
            input.leftImpulse *= sneakSpeed
            input.forwardImpulse *= sneakSpeed
        }

        applyRadialSprintState(player, options.keySprint, sprint, movingForward, sneak)
    }

    internal fun syncRadialSprintState() {
        val mc = Minecraft.getInstance()
        val radial = (mc.screen as? RadialKeybindScreen)
            ?: KeyConflictResolver.getMaskedRadialScreenOrNull()
            ?: KeyConflictResolver.getActiveOrOpeningRadialScreen()
            ?: return
        if (radial.getParentScreenOrNull() != null) return
        val player = mc.player ?: return
        val window = mc.window?.window ?: return
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return

        val options = mc.options
        val sprintDown = SimulatedKeyDispatcher.isActiveWorldIgnoredMapping(options.keySprint) ||
            options.keySprint.isDown || (
                KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keySprint, radial) &&
                    isPhysicalMappingDown(window, options.keySprint)
            )
        val up = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyUp, radial) &&
            isPhysicalMappingDown(window, options.keyUp)
        val down = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyDown, radial) &&
            isPhysicalMappingDown(window, options.keyDown)
        val sneak = KeyConflictResolver.isMovementMappingAllowedDuringRadial(options.keyShift, radial) &&
            isPhysicalMappingDown(window, options.keyShift)
        val movingForward = (up && !down) || ((player as? LocalPlayer)?.input?.forwardImpulse ?: 0f) > 0f

        applyRadialSprintState(player, options.keySprint, sprintDown, movingForward, sneak)
    }

    private fun applyRadialSprintState(
        player: Player,
        sprintMapping: KeyMapping,
        sprintKeyDown: Boolean,
        movingForward: Boolean,
        sneak: Boolean
    ) {
        if (sprintKeyDown) {
            (sprintMapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
        val canSprint = sprintKeyDown &&
            movingForward &&
            !sneak &&
            !player.isShiftKeyDown &&
            !player.horizontalCollision &&
            !player.isUsingItem &&
            (player.isSprinting || player.foodData.foodLevel > 6 || player.abilities.mayfly)
        if (canSprint) {
            player.isSprinting = true
        }
    }

    private fun isPhysicalMappingDown(window: Long, mapping: KeyMapping): Boolean {
        if (mapping.isUnbound) return false
        val key = mapping.key
        return when (key.type) {
            InputConstants.Type.KEYSYM -> {
                if (key.value == GLFW.GLFW_KEY_LEFT_CONTROL && KeyConflictResolver.isSyntheticLeftCtrlActive()) {
                    false
                } else {
                    InputConstants.isKeyDown(window, key.value)
                }
            }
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
