package org.ian.easykeybind.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.neoforge.client.settings.KeyMappingLookup;
import org.ian.easykeybind.platform.RightAltRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(KeyMappingLookup.class)
public abstract class KeyMappingLookupMixin {

    @Inject(
        method = "getAll(Lcom/mojang/blaze3d/platform/InputConstants$Key;Z)Ljava/util/List;",
        at = @At("RETURN"),
        cancellable = true,
        remap = false
    )
    private void easykeybind$filterRightAltMatches(
        InputConstants.Key keyCode,
        boolean releasing,
        CallbackInfoReturnable<List<KeyMapping>> cir
    ) {
        List<KeyMapping> original = cir.getReturnValue();
        List<KeyMapping> filtered = RightAltRegistry.filterLookupMatches(keyCode, releasing, original);
        if (filtered != original) {
            cir.setReturnValue(filtered);
        }
    }
}
