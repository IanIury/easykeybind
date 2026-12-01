package org.ian.easykeybind.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.neoforge.client.extensions.IKeyMappingExtension;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.platform.ExclusiveDispatchContext;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.RightAltRegistry;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = IKeyMappingExtension.class, remap = false)
public interface IKeyMappingExtensionMixin {

    @Inject(
        method = "isActiveAndMatches(Lcom/mojang/blaze3d/platform/InputConstants$Key;)Z",
        at = @At("HEAD"),
        cancellable = true,
        remap = false
    )
    private void easykeybind$onIsActiveAndMatches(
        InputConstants.Key keyCode,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if ((Object) this instanceof KeyMapping self) {
            KeyMapping activeExclusive = ExclusiveDispatchContext.getActiveMapping();
            if (activeExclusive != null) {
                if (self != activeExclusive) {
                    cir.setReturnValue(false);
                    return;
                }
                if (keyCode != InputConstants.UNKNOWN
                    && self.getKey().equals(keyCode)
                    && self.getKeyConflictContext().isActive()) {
                    cir.setReturnValue(true);
                    return;
                }
            }
            if (KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(self.getKey())) {
                cir.setReturnValue(false);
                return;
            }
            if (SimulatedKeyDispatcher.isSuppressedConflicting(self)) {
                cir.setReturnValue(false);
                return;
            }
            if (SimulatedKeyDispatcher.isForcedTargetKeyMatch(self, keyCode)) {
                cir.setReturnValue(true);
                return;
            }
            if (!RightAltRegistry.isModifierAndChordSatisfied(self)
                || RightAltRegistry.isSuppressedByActiveChordOrRightSide(self)) {
                cir.setReturnValue(false);
                return;
            }
            RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
            if (radial != null
                && keyCode != InputConstants.UNKNOWN
                && self.getKey().equals(keyCode)
                && radial.shouldPreserveHeldMouseMapping(self)) {
                cir.setReturnValue(true);
                return;
            }
            if (keyCode != InputConstants.UNKNOWN
                && self.getKey().equals(keyCode)
                && KeyConflictResolver.INSTANCE.isPendingSoloHoldMapping(self)) {
                cir.setReturnValue(true);
            }
        }
    }

    @Inject(
        method = "isConflictContextAndModifierActive()Z",
        at = @At("HEAD"),
        cancellable = true,
        remap = false
    )
    private void easykeybind$onIsConflictContextAndModifierActive(
        CallbackInfoReturnable<Boolean> cir
    ) {
        if ((Object) this instanceof KeyMapping self) {
            KeyMapping activeExclusive = ExclusiveDispatchContext.getActiveMapping();
            if (activeExclusive != null) {
                if (self != activeExclusive) {
                    cir.setReturnValue(false);
                    return;
                }
                cir.setReturnValue(self.getKeyConflictContext().isActive());
                return;
            }
            if (KeyConflictResolver.INSTANCE.isKeySuppressedDuringCloseTransition(self.getKey())) {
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
            RadialKeybindScreen radial = KeyConflictResolver.INSTANCE.getActiveOrOpeningRadialScreen();
            if (radial != null && radial.shouldPreserveHeldMouseMapping(self)) {
                cir.setReturnValue(true);
                return;
            }
            if (KeyConflictResolver.INSTANCE.isPendingSoloHoldMapping(self)) {
                cir.setReturnValue(true);
            }
        }
    }
}
