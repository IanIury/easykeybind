package org.ian.easykeybind.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface KeyMappingAccessor {

    @Accessor("clickCount")
    int easykeybind$getClickCount();

    @Accessor("clickCount")
    void easykeybind$setClickCount(int clickCount);

    @Accessor("isDown")
    boolean easykeybind$getIsDown();

    @Accessor("isDown")
    void easykeybind$setIsDown(boolean isDown);
}
