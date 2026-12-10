package org.ian.easykeybind.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Shadow
    @Nullable
    public Screen screen;

    @Shadow
    @Nullable
    public Overlay overlay;

    @Shadow
    @Nullable
    public LocalPlayer player;

    @Shadow
    @Nullable
    public MultiPlayerGameMode gameMode;

    @Shadow
    @Final
    public Options options;

    @Shadow
    @Final
    public MouseHandler mouseHandler;

    @Shadow
    public int missTime;

    @Shadow
    private int rightClickDelay;

    @Shadow
    protected abstract boolean startAttack();

    @Shadow
    protected abstract void startUseItem();

    @Shadow
    protected abstract void continueAttack(boolean leftClick);

    @Unique
    private void easykeybind$runWithMaskedScreen(RadialKeybindScreen radial, Runnable action) {
        Screen previousScreen = this.screen;
        KeyConflictResolver.INSTANCE.setMaskedRadialScreen(radial);
        this.screen = null;
        try {
            action.run();
        } finally {
            KeyConflictResolver.INSTANCE.setMaskedRadialScreen(null);
            if (this.screen == null) {
                this.screen = previousScreen;
            } else if (this.screen != previousScreen && previousScreen != null) {
                previousScreen.removed();
            }
        }
    }

    @Inject(method = "setWindowActive(Z)V", at = @At("TAIL"))
    private void easykeybind$onSetWindowActiveTail(boolean windowActive, CallbackInfo ci) {
        if (!windowActive) {
            KeyConflictResolver.INSTANCE.onWindowFocusLost(true);
        } else {
            KeyConflictResolver.INSTANCE.onWindowFocusGained();
        }
    }

    @Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onSetScreenHead(@Nullable Screen guiScreen, CallbackInfo ci) {
        if (KeyConflictResolver.INSTANCE.tryInterceptSetScreenDuringRadial(this.screen, guiScreen)) {
            ci.cancel();
        }
    }

    @WrapOperation(
        method = "tick()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/ClientHooks;fireClientTickPre()V"
        )
    )
    private void easykeybind$wrapClientTickPre(Operation<Void> original) {
        if (this.screen instanceof RadialKeybindScreen radial
            && (radial.shouldMaskScreenForGameplayTick()
                || (radial.getParentScreenOrNull() == null
                    && (SimulatedKeyDispatcher.hasActiveWorldIgnoredSession()
                        || KeyConflictResolver.INSTANCE.hasActiveSecondaryRadialHoldKeys(radial))))) {
            boolean syncCombatMouse = radial.shouldMaskScreenForGameplayTick();
            this.easykeybind$runWithMaskedScreen(radial, () -> {
                if (syncCombatMouse) {
                    radial.syncMaskedGameplayMouseMappings();
                }
                original.call();
            });
        } else {
            original.call();
        }
    }

    @WrapOperation(
        method = "tick()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/ClientHooks;fireClientTickPost()V"
        )
    )
    private void easykeybind$wrapClientTickPost(Operation<Void> original) {
        if (this.screen instanceof RadialKeybindScreen radial
            && (radial.shouldMaskScreenForGameplayTick()
                || (radial.getParentScreenOrNull() == null
                    && (SimulatedKeyDispatcher.hasActiveWorldIgnoredSession()
                        || KeyConflictResolver.INSTANCE.hasActiveSecondaryRadialHoldKeys(radial))))) {
            boolean syncCombatMouse = radial.shouldMaskScreenForGameplayTick();
            this.easykeybind$runWithMaskedScreen(radial, () -> {
                if (syncCombatMouse) {
                    radial.syncMaskedGameplayMouseMappings();
                }
                original.call();
            });
        } else {
            original.call();
        }
    }

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void easykeybind$onTickHead(CallbackInfo ci) {
        if (this.screen instanceof RadialKeybindScreen radial
            && radial.getParentScreenOrNull() == null
            && (radial.isCombatMouseGrabActive() || radial.isAttackActionPhysicallyDown())
            && this.missTime > 0) {
            this.missTime = 0;
        }
    }

    @Inject(method = "tick()V", at = @At("TAIL"))
    private void easykeybind$onTickTail(CallbackInfo ci) {
        if (this.screen instanceof RadialKeybindScreen radial
            && radial.getParentScreenOrNull() == null
            && (radial.isCombatMouseGrabActive() || radial.isAttackActionPhysicallyDown())
            && this.missTime > 0) {
            this.missTime = 0;
        }
    }

    @Inject(
        method = "tick()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;showDebugScreen()Z"
        )
    )
    private void easykeybind$onTickRadialGameplay(CallbackInfo ci) {
        if (!(this.screen instanceof RadialKeybindScreen radial)) {
            return;
        }
        if (radial.getParentScreenOrNull() != null || this.overlay != null || this.player == null || this.gameMode == null) {
            return;
        }

        radial.restorePreHeldMouseMappings();
        if (radial.shouldMaskScreenForGameplayTick()) {
            this.easykeybind$runWithMaskedScreen(radial, radial::syncMaskedGameplayMouseMappings);
        }

        boolean combatGrab = radial.isCombatMouseGrabActive();
        boolean preHeldActive = radial.hasAnyPhysicallyHeldPreHeldButton();
        if (combatGrab || preHeldActive) {
            if ((combatGrab || radial.isAttackActionPhysicallyDown()) && this.missTime > 0) {
                this.missTime = 0;
            }
            boolean attackHeld = this.options.keyAttack.isDown()
                || radial.isAttackActionPhysicallyDown()
                || (this.options.keyAttack.matchesMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT) && this.mouseHandler.isLeftPressed());
            boolean useHeld = this.options.keyUse.isDown()
                || radial.isUseActionPhysicallyDown()
                || (this.options.keyUse.matchesMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT) && this.mouseHandler.isRightPressed());
            this.easykeybind$runWithMaskedScreen(radial, () -> {
                boolean attacked = false;
                if (this.player.isUsingItem()) {
                    if (!useHeld) {
                        this.gameMode.releaseUsingItem(this.player);
                    }
                    while (this.options.keyAttack.consumeClick()) {
                    }
                    while (this.options.keyUse.consumeClick()) {
                    }
                    while (this.options.keyPickItem.consumeClick()) {
                    }
                } else {
                    while (this.options.keyAttack.consumeClick()) {
                        attacked |= this.startAttack();
                    }
                    while (this.options.keyUse.consumeClick()) {
                        this.startUseItem();
                    }
                    while (this.options.keyPickItem.consumeClick()) {
                    }
                }

                if (useHeld && this.rightClickDelay == 0 && !this.player.isUsingItem()) {
                    this.startUseItem();
                }

                this.continueAttack(!attacked && attackHeld && this.mouseHandler.isMouseGrabbed());
            });
            if ((combatGrab || radial.isAttackActionPhysicallyDown()) && this.missTime > 0) {
                this.missTime = 0;
            }
        } else {
            if (this.gameMode.isDestroying()) {
                this.gameMode.stopDestroyBlock();
            }
            boolean keyUseDown = this.options.keyUse.isDown();
            if (this.player.isUsingItem()) {
                if (!keyUseDown) {
                    this.easykeybind$runWithMaskedScreen(radial, () -> this.gameMode.releaseUsingItem(this.player));
                }
                while (this.options.keyUse.consumeClick()) {
                }
            } else if (keyUseDown
                && this.rightClickDelay == 0
                && radial.shouldAllowContinuousUseInFreeCursor(this.options.keyUse)) {
                this.easykeybind$runWithMaskedScreen(radial, this::startUseItem);
            }
        }
    }
}
