package org.ian.easykeybind.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.ClientHooks;
import org.ian.easykeybind.client.TextInputFocusDetector;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.mixin.MinecraftAccessor;
import org.ian.easykeybind.platform.CombatMouseAccess;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin implements CombatMouseAccess {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private boolean mouseGrabbed;

    @Shadow
    private boolean ignoreFirstMove;

    @Shadow
    private double xpos;

    @Shadow
    private double ypos;

    @Shadow
    private boolean isLeftPressed;

    @Shadow
    private boolean isMiddlePressed;

    @Shadow
    private boolean isRightPressed;

    @Override
    public void easykeybind$ensureGrabbedForCombatRadial() {
        if (!this.minecraft.isWindowActive() || this.mouseGrabbed) {
            return;
        }
        this.mouseGrabbed = true;
        this.xpos = (double) (this.minecraft.getWindow().getScreenWidth() / 2);
        this.ypos = (double) (this.minecraft.getWindow().getScreenHeight() / 2);
        InputConstants.grabOrReleaseMouse(this.minecraft.getWindow().getWindow(), 212995, this.xpos, this.ypos);
        this.ignoreFirstMove = true;
    }

    @Unique
    private void easykeybind$forwardCombatGameplayMouse(
        RadialKeybindScreen radialScreen,
        int button,
        int action,
        int modifiers
    ) {
        boolean pressed = (action == GLFW.GLFW_PRESS);
        if (pressed && radialScreen.isCombatMouseGrabActive()) {
            this.easykeybind$ensureGrabbedForCombatRadial();
        }
        Screen previousScreen = this.minecraft.screen;
        MinecraftAccessor mcAccessor = (MinecraftAccessor) this.minecraft;
        KeyConflictResolver.INSTANCE.setMaskedRadialScreen(radialScreen);
        mcAccessor.easykeybind$setScreenField(null);
        try {
            if (ClientHooks.onMouseButtonPre(button, action, modifiers)) {
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                this.isLeftPressed = pressed;
            } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                this.isRightPressed = pressed;
            } else if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
                this.isMiddlePressed = pressed;
            }
            InputConstants.Key mouseKey = InputConstants.Type.MOUSE.getOrCreate(button);
            KeyMapping.set(mouseKey, pressed);
            if (pressed) {
                if (this.minecraft.player != null
                    && this.minecraft.player.isSpectator()
                    && button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
                    this.minecraft.gui.getSpectatorGui().onMouseMiddleClick();
                } else {
                    KeyMapping.click(mouseKey);
                }
            }
            KeyConflictResolver.INSTANCE.applyCombatGameplayMouseState(mouseKey, pressed, false);
            if (!pressed && this.minecraft.player != null && this.minecraft.gameMode != null) {
                if (this.minecraft.options.keyAttack.matchesMouse(button) || button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    mcAccessor.easykeybind$continueAttack(false);
                }
            }
            ClientHooks.onMouseButtonPost(button, action, modifiers);
        } finally {
            KeyConflictResolver.INSTANCE.setMaskedRadialScreen(null);
            if (this.minecraft.screen == null) {
                mcAccessor.easykeybind$setScreenField(previousScreen);
            } else if (this.minecraft.screen != previousScreen) {
                previousScreen.removed();
            }
        }
    }

    @Inject(
        method = "releaseMouse()V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void easykeybind$onReleaseMouseHead(CallbackInfo ci) {
        if (this.minecraft.screen instanceof RadialKeybindScreen radial && radial.isCombatMouseGrabActive()) {
            ci.cancel();
        }
    }

    @Inject(
        method = "releaseMouse()V",
        at = @At("TAIL")
    )
    private void easykeybind$onReleaseMouseTail(CallbackInfo ci) {
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null) {
            radial.restorePreHeldMouseHandlerButtons();
        }
    }

    @Inject(
        method = "isMouseGrabbed()Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void easykeybind$onIsMouseGrabbedHead(CallbackInfoReturnable<Boolean> cir) {
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null
            && this.minecraft.getOverlay() == null
            && radial.getParentScreenOrNull() == null
            && radial.hasAnyPhysicallyHeldPreHeldButton()) {
            cir.setReturnValue(true);
        }
    }

    @WrapOperation(
        method = "handleAccumulatedMovement()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z"
        )
    )
    private boolean easykeybind$wrapIsMouseGrabbedInMove(MouseHandler instance, Operation<Boolean> original) {
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null && !radial.isCombatMouseGrabActive()) {
            return this.mouseGrabbed;
        }
        return original.call(instance);
    }

    @Inject(
        method = "onScroll(JDD)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void easykeybind$onScrollHead(long windowPointer, double xOffset, double yOffset, CallbackInfo ci) {
        if (windowPointer == this.minecraft.getWindow().getWindow()
            && this.minecraft.screen instanceof RadialKeybindScreen radial
            && radial.isCombatScrollActive()) {
            if (radial.handleCombatScroll(yOffset)) {
                ci.cancel();
            }
        }
    }

    @Inject(
        method = "onPress(JIII)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void easykeybind$onMousePressHead(
        long window,
        int button,
        int action,
        int modifiers,
        CallbackInfo ci
    ) {
        if (action == GLFW.GLFW_RELEASE) {
            SimulatedKeyDispatcher.handlePhysicalMouseReleaseForIgnored(window, button, modifiers);
            KeyConflictResolver.INSTANCE.onPhysicalMouseRelease(window, button);
            KeyConflictResolver.INSTANCE.onModShortcutMouseReleased(window, button);
            if (window == this.minecraft.getWindow().getWindow()
                && this.minecraft.screen instanceof RadialKeybindScreen radialScreen) {
                if (radialScreen.isTriggeredByMouseButton(button)) {
                    radialScreen.markTriggerKeyReleased();
                    if (radialScreen.onTriggerMouseReleased(button)) {
                        KeyConflictResolver.INSTANCE.clearKeyMappingDownState(InputConstants.Type.MOUSE.getOrCreate(button));
                        ci.cancel();
                        return;
                    }
                }
                if (radialScreen.consumeUiConsumedMouseRelease(button)) {
                    if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        this.isLeftPressed = false;
                    } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        this.isRightPressed = false;
                    } else if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
                        this.isMiddlePressed = false;
                    }
                    KeyConflictResolver.INSTANCE.clearKeyMappingDownState(InputConstants.Type.MOUSE.getOrCreate(button));
                    ci.cancel();
                    return;
                }
                boolean wasPreHeld = radialScreen.handlePreHeldMouseRelease(button);
                if (this.minecraft.getOverlay() == null
                    && radialScreen.getParentScreenOrNull() == null
                    && !radialScreen.isTriggeredByMouseButton(button)
                    && (radialScreen.isCombatGameplayMouseButton(button) || wasPreHeld)) {
                    this.easykeybind$forwardCombatGameplayMouse(radialScreen, button, action, modifiers);
                    ci.cancel();
                    return;
                }
                if (button >= 2
                    && !radialScreen.isTriggeredByMouseButton(button)
                    && KeyConflictResolver.INSTANCE.onRadialSecondaryMouseReleased(window, radialScreen, button, modifiers)) {
                    ci.cancel();
                    return;
                }
                if (!radialScreen.wasMousePressedInGuiAfterOpen(button)
                    && (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                        || button == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                        || KeyConflictResolver.INSTANCE.getGameplayMouseButtons().contains(button))) {
                    KeyConflictResolver.INSTANCE.clearKeyMappingDownState(InputConstants.Type.MOUSE.getOrCreate(button));
                }
            }
            if (KeyConflictResolver.INSTANCE.tryHandlePendingSoloMouseRelease(window, button, modifiers)) {
                ci.cancel();
                return;
            }
            if (SimulatedKeyDispatcher.handlePhysicalMouseRelease(window, button, modifiers)) {
                ci.cancel();
            }
            return;
        }

        if (action == GLFW.GLFW_PRESS) {
            TextInputFocusDetector.INSTANCE.onMouseClick(this.minecraft.screen);
            KeyConflictResolver.INSTANCE.recordMouseButton(button);

            if (window == this.minecraft.getWindow().getWindow()
                && this.minecraft.screen instanceof RadialKeybindScreen radialScreen) {
                if (radialScreen.isTriggeredByMouseTrigger(button)) {
                    KeyConflictResolver.INSTANCE.handleRadialSameMouseRetriggerWithAlwaysOnPress(window, radialScreen, button, modifiers);
                    ci.cancel();
                    return;
                }
                if (KeyConflictResolver.INSTANCE.tryHandleRadialOpenManagerMouseContextMenu(window, radialScreen, button)) {
                    ci.cancel();
                    return;
                }
                if (radialScreen.isUiConsumedMouseButton(button)) {
                    ci.cancel();
                    return;
                }
                if (this.minecraft.getOverlay() == null
                    && radialScreen.getParentScreenOrNull() == null
                    && radialScreen.isCombatGameplayMouseButton(button)) {
                    this.easykeybind$forwardCombatGameplayMouse(radialScreen, button, action, modifiers);
                    ci.cancel();
                    return;
                }
                boolean handleSecondaryMouse = button >= 3
                    || (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE
                        && !radialScreen.isModalTextInputActive()
                        && !radialScreen.isMouseOverBlockingOverlayAtCurrentPos()
                        && !radialScreen.willMiddleClickConfirmSlice());
                if (handleSecondaryMouse && KeyConflictResolver.INSTANCE.tryHandleHeldRadialChordMousePress(window, radialScreen, button, modifiers)) {
                    ci.cancel();
                    return;
                }
                if (handleSecondaryMouse && !radialScreen.isModalTextInputActive()) {
                    KeyConflictResolver.INSTANCE.tryHandleRadialSecondaryMousePress(window, radialScreen, button, modifiers);
                    ci.cancel();
                    return;
                }
                radialScreen.onRawMouseButtonPress(button);
            }

            if (!KeyConflictResolver.INSTANCE.isInWorldGameplayContext(this.minecraft, this.minecraft.screen)) {
                if (KeyConflictResolver.INSTANCE.tryHandleOpenManagerMouseOutsideWorld(window, button)) {
                    ci.cancel();
                    return;
                }
                KeyConflictResolver.INSTANCE.cancelModShortcutTap();
                return;
            }

            if (this.minecraft.screen == null && KeyConflictResolver.INSTANCE.tryHandleModShortcutMouseForceOpen(window, button, modifiers)) {
                ci.cancel();
                return;
            }

            KeyConflictResolver.INSTANCE.cancelModShortcutTap();

            if (KeyConflictResolver.INSTANCE.tryHandleMouseButtonHead(window, button, modifiers)) {
                ci.cancel();
                return;
            }

            KeyConflictResolver.INSTANCE.trackModShortcutMousePressIfMatched(window, button);
        }
    }
}
