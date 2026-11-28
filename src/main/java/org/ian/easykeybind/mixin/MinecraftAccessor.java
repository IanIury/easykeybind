package org.ian.easykeybind.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface MinecraftAccessor {

    @Accessor("missTime")
    void easykeybind$setMissTime(int missTime);

    @Accessor("screen")
    void easykeybind$setScreenField(@Nullable Screen screen);
}
