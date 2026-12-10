package org.ian.easykeybind.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.settings.IKeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.platform.ExclusiveDispatchContext;
import org.ian.easykeybind.platform.KeyBindingIndex;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.RightAltRegistry;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

@Mixin(KeyMapping.class)
public abstract class KeyMappingMixin {

    @Shadow
    @Final
    private static Map<String, KeyMapping> ALL;

    @Unique
    private static boolean easykeybind$shouldBlockSetDown(KeyMapping self, boolean value) {
        if (SimulatedKeyDispatcher.isInternalSetDownBypassActive(self)) {
            return false;
        }
        if (SimulatedKeyDispatcher.isActiveIgnoredMapping(self)) {
            return !value;
        }
        if (ExclusiveDispatchContext.isAnyActive()) {
            return !ExclusiveDispatchContext.isMappingAllowed(self);
        }
        if (value) {
            if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
                return true;
            }
            if (KeyConflictResolver.INSTANCE.isMappingSuppressedUntilPhysicalRelease(self)) {
                return true;
            }
            RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
            if (radial != null && radial.isTriggeredByMapping(self)) {
                return true;
            }
            if (KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(self.getKey())) {
                return true;
            }
            if (KeyConflictResolver.INSTANCE.isPendingSoloReleaseKey(self.getKey())) {
                return true;
            }
            return false;
        }
        if (SimulatedKeyDispatcher.isForcedDown(self)) {
            return true;
        }
        if (KeyConflictResolver.INSTANCE.isSecondaryRadialHoldMapping(self)) {
            return true;
        }
        if (KeyConflictResolver.INSTANCE.isPendingSoloHoldMapping(self)) {
            return true;
        }
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        return (radial != null && radial.shouldPreserveHeldMouseMapping(self))
            || KeyConflictResolver.INSTANCE.shouldPreservePostCloseHeldMouseMapping(self);
    }

    @Inject(
        method = "getKeyConflictContext()Lnet/neoforged/neoforge/client/settings/IKeyConflictContext;",
        at = @At("HEAD"),
        cancellable = true,
        remap = false
    )
    private void easykeybind$onGetKeyConflictContext(CallbackInfoReturnable<IKeyConflictContext> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        IKeyConflictContext overridden = KeyConflictResolver.INSTANCE.getOverriddenConflictContext(self);
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null
            && radial.getParentScreenOrNull() == null
            && overridden != KeyConflictContext.GUI
            && SimulatedKeyDispatcher.isActiveWorldIgnoredMapping(self)) {
            cir.setReturnValue(KeyConflictContext.UNIVERSAL);
            return;
        }
        if (overridden != null) {
            cir.setReturnValue(overridden);
        }
    }

    @WrapOperation(
        method = {
            "setAll()V",
            "set(Lcom/mojang/blaze3d/platform/InputConstants$Key;Z)V"
        },
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;setDown(Z)V"
        )
    )
    private static void easykeybind$wrapStaticSetDown(
        KeyMapping instance,
        boolean value,
        Operation<Void> original
    ) {
        if (easykeybind$shouldBlockSetDown(instance, value)) {
            return;
        }
        original.call(instance, value);
    }

    @WrapOperation(
        method = "releaseAll()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;release()V"
        )
    )
    private static void easykeybind$wrapReleaseAllRelease(
        KeyMapping instance,
        Operation<Void> original
    ) {
        if (KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen() != null
            && SimulatedKeyDispatcher.shouldPreserveInReleaseAll(instance)) {
            return;
        }
        original.call(instance);
    }

    @Inject(method = "release()V", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onReleaseHead(CallbackInfo ci) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (SimulatedKeyDispatcher.isInternalSetDownBypassActive(self)) {
            return;
        }
        if (SimulatedKeyDispatcher.isActiveIgnoredMapping(self)
            || SimulatedKeyDispatcher.isForcedDown(self)
            || KeyConflictResolver.INSTANCE.isSecondaryRadialHoldMapping(self)
            || KeyConflictResolver.INSTANCE.isPendingSoloHoldMapping(self)
            || KeyConflictResolver.INSTANCE.shouldPreservePostCloseHeldMouseMapping(self)) {
            ci.cancel();
            return;
        }
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null && radial.shouldPreserveHeldMouseMapping(self)) {
            ci.cancel();
        }
    }

    @WrapOperation(
        method = "release()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;setDown(Z)V"
        )
    )
    private void easykeybind$wrapReleaseSetDown(
        KeyMapping instance,
        boolean value,
        Operation<Void> original
    ) {
        if (easykeybind$shouldBlockSetDown(instance, value)) {
            return;
        }
        original.call(instance, value);
    }

    @Inject(
        method = "set(Lcom/mojang/blaze3d/platform/InputConstants$Key;Z)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void easykeybind$onSetHead(InputConstants.Key key, boolean held, CallbackInfo ci) {
        if (ExclusiveDispatchContext.isAnyActive()) {
            return;
        }
        if (held && KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(key)) {
            ci.cancel();
            return;
        }
        if (held && KeyConflictResolver.INSTANCE.isPendingSoloReleaseKey(key)) {
            ci.cancel();
            return;
        }
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (!held) {
            if (radial != null && radial.shouldPreserveHeldMouseButton(key)) {
                ci.cancel();
            }
            return;
        }
        if (radial != null) {
            if (radial.isTriggeredByInputKey(key)) {
                ci.cancel();
                return;
            }
            if (!radial.allowsSecondaryKeyPassThrough()
                && !KeyConflictResolver.INSTANCE.isAllowedMovementInputKey(key)
                && !radial.isCombatGameplayMouseKey(key)
                && !radial.shouldPreserveHeldMouseButton(key)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "setDown(Z)V", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onSetDownHead(boolean value, CallbackInfo ci) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (easykeybind$shouldBlockSetDown(self, value)) {
            ci.cancel();
        }
    }

    @Inject(method = "isDown()Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onIsDown(CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (KeyConflictResolver.INSTANCE.isMappingSuppressedUntilPhysicalRelease(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isActiveWorldIgnoredMapping(self)
            && !ExclusiveDispatchContext.isStrictExclusive()) {
            cir.setReturnValue(true);
            return;
        }
        if (ExclusiveDispatchContext.isAnyActive()) {
            if (!ExclusiveDispatchContext.isMappingAllowed(self)) {
                if (!ExclusiveDispatchContext.isStrictExclusive()
                    && !ExclusiveDispatchContext.sharesPhysicalKeyWithAnyActive(self)
                    && (SimulatedKeyDispatcher.isActiveIgnoredMapping(self)
                        || KeyConflictResolver.INSTANCE.isSecondaryRadialHoldMapping(self))) {
                    cir.setReturnValue(true);
                    return;
                }
                cir.setReturnValue(false);
                return;
            }
        }
        if (SimulatedKeyDispatcher.isActiveIgnoredMapping(self)) {
            cir.setReturnValue(true);
            return;
        }
        if (KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(self.getKey())) {
            cir.setReturnValue(false);
            return;
        }
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null && radial.isTriggeredByMapping(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isForcedDown(self)) {
            cir.setReturnValue(true);
            return;
        }
        if (!RightAltRegistry.isModifierAndChordSatisfied(self)
            || RightAltRegistry.isSuppressedByActiveChordOrRightSide(self)) {
            cir.setReturnValue(false);
            return;
        }
        if ((radial != null && radial.shouldPreserveHeldMouseMapping(self))
            || KeyConflictResolver.INSTANCE.shouldPreservePostCloseHeldMouseMapping(self)
            || KeyConflictResolver.INSTANCE.isPendingSoloHoldMapping(self)
            || KeyConflictResolver.INSTANCE.isSecondaryRadialHoldMapping(self)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "consumeClick()Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onConsumeClick(CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (KeyConflictResolver.INSTANCE.isMappingSuppressedUntilPhysicalRelease(self)) {
            cir.setReturnValue(false);
            return;
        }
        boolean exclusiveActive = ExclusiveDispatchContext.isAnyActive();
        boolean exclusiveAllowed = exclusiveActive && ExclusiveDispatchContext.isMappingAllowed(self);
        if (exclusiveActive && !exclusiveAllowed) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isActiveIgnoredMapping(self)) {
            return;
        }
        if (KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(self.getKey())) {
            cir.setReturnValue(false);
            return;
        }
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null && radial.isTriggeredByMapping(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (exclusiveAllowed || SimulatedKeyDispatcher.isForcedDown(self)) {
            return;
        }
        if (KeyConflictResolver.INSTANCE.isPendingSoloReleaseKey(self.getKey())) {
            cir.setReturnValue(false);
            return;
        }
        if (!RightAltRegistry.isModifierAndChordSatisfied(self)
            || RightAltRegistry.isSuppressedByActiveChordOrRightSide(self)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "matches(II)Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onMatches(int keysym, int scancode, CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (ExclusiveDispatchContext.isAnyActive() && !ExclusiveDispatchContext.isMappingAllowed(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)
            || KeyConflictResolver.INSTANCE.isMappingSuppressedUntilPhysicalRelease(self)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "matchesMouse(I)Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onMatchesMouse(int button, CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (ExclusiveDispatchContext.isAnyActive() && !ExclusiveDispatchContext.isMappingAllowed(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)
            || KeyConflictResolver.INSTANCE.isMappingSuppressedUntilPhysicalRelease(self)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getTranslatedKeyMessage()Lnet/minecraft/network/chat/Component;", at = @At("RETURN"), cancellable = true)
    private void easykeybind$onTranslatedKeyMessage(CallbackInfoReturnable<Component> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        Component formatted = RightAltRegistry.formatTranslatedMessage(self);
        if (formatted != null) {
            cir.setReturnValue(formatted);
        }
    }

    @Inject(method = "releaseAll()V", at = @At("TAIL"))
    private static void easykeybind$onReleaseAllTail(CallbackInfo ci) {
        SimulatedKeyDispatcher.reapplyOnSetAll();
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null) {
            KeyConflictResolver.INSTANCE.resyncMovementKeys();
            KeyConflictResolver.INSTANCE.resyncSecondaryHeldKeysIfRadialOpen();
            radial.restorePreHeldMouseMappings();
        } else {
            KeyConflictResolver.INSTANCE.restorePostCloseHeldMouseButtonsIfAny();
        }
        KeyConflictResolver.INSTANCE.restorePendingSoloHoldIfAny();
    }

    @Inject(method = "setAll()V", at = @At("TAIL"))
    private static void easykeybind$onSetAllTail(CallbackInfo ci) {
        SimulatedKeyDispatcher.reapplyOnSetAll();
        RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
        if (radial != null) {
            KeyConflictResolver.INSTANCE.resyncMovementKeys();
            KeyConflictResolver.INSTANCE.resyncSecondaryHeldKeysIfRadialOpen();
            radial.restorePreHeldMouseMappings();
        } else {
            KeyConflictResolver.INSTANCE.restorePostCloseHeldMouseButtonsIfAny();
        }
        KeyConflictResolver.INSTANCE.restorePendingSoloHoldIfAny();
    }

    @Inject(method = "resetMapping()V", at = @At("TAIL"))
    private static void easykeybind$onResetMappingTail(CallbackInfo ci) {
        KeyBindingIndex.rebuild(ALL.values());
        RightAltRegistry.invalidateCaches();
        KeyConflictResolver.INSTANCE.onMappingsReset();
    }
}
