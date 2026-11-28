package org.ian.easykeybind.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.platform.CombatMouseAccess;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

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
            KeyConflictResolver.INSTANCE.onModShortcutMouseReleased(window, button);
            if (SimulatedKeyDispatcher.handlePhysicalMouseRelease(window, button, modifiers)) {
                ci.cancel();
            }
            return;
        }

        if (action == GLFW.GLFW_PRESS) {
            KeyConflictResolver.INSTANCE.recordMouseButton(button);

            if (this.minecraft.screen instanceof RadialKeybindScreen radialScreen && radialScreen.isTriggeredByMouseTrigger(button)) {
                if (!radialScreen.tryHandleDoubleTapTrigger()) {
                    radialScreen.onClose();
                }
                ci.cancel();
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

            if (this.minecraft.screen == null) {
                KeyConflictResolver.INSTANCE.trackModShortcutMousePressIfMatched(window, button);
            }
        }
    }
}
