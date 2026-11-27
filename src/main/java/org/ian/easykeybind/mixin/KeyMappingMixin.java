package org.ian.easykeybind.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.platform.ExclusiveDispatchContext;
import org.ian.easykeybind.platform.KeyBindingIndex;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.RightAltRegistry;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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

    @Inject(
        method = "set(Lcom/mojang/blaze3d/platform/InputConstants$Key;Z)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void easykeybind$onSetHead(InputConstants.Key key, boolean held, CallbackInfo ci) {
        if (!held) return;
        if (Minecraft.getInstance().screen instanceof RadialKeybindScreen radial) {
            if (!KeyConflictResolver.INSTANCE.isAllowedMovementInputKey(key) || radial.isTriggeredByInputKey(key)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "isDown()Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onIsDown(CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        if (Minecraft.getInstance().screen instanceof RadialKeybindScreen radial && radial.isTriggeredByMapping(self)) {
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
        }
    }

    @Inject(method = "consumeClick()Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onConsumeClick(CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        KeyMapping activeExclusive = ExclusiveDispatchContext.getActiveMapping();
        if (activeExclusive != null && self != activeExclusive) {
            cir.setReturnValue(false);
            return;
        }
        if (Minecraft.getInstance().screen instanceof RadialKeybindScreen radial && radial.isTriggeredByMapping(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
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
        KeyMapping activeExclusive = ExclusiveDispatchContext.getActiveMapping();
        if (activeExclusive != null && self != activeExclusive) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "matchesMouse(I)Z", at = @At("HEAD"), cancellable = true)
    private void easykeybind$onMatchesMouse(int button, CallbackInfoReturnable<Boolean> cir) {
        KeyMapping self = (KeyMapping) (Object) this;
        KeyMapping activeExclusive = ExclusiveDispatchContext.getActiveMapping();
        if (activeExclusive != null && self != activeExclusive) {
            cir.setReturnValue(false);
            return;
        }
        if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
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

    @Inject(method = "setAll()V", at = @At("TAIL"))
    private static void easykeybind$onSetAllTail(CallbackInfo ci) {
        SimulatedKeyDispatcher.reapplyOnSetAll();
    }

    @Inject(method = "resetMapping()V", at = @At("TAIL"))
    private static void easykeybind$onResetMappingTail(CallbackInfo ci) {
        KeyBindingIndex.rebuild(ALL.values());
    }
}
