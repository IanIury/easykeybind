package org.ian.easykeybind.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {

    @Accessor("xpos")
    void easykeybind$setXpos(double xpos);

    @Accessor("ypos")
    void easykeybind$setYpos(double ypos);

    @Accessor("isLeftPressed")
    void easykeybind$setLeftPressed(boolean isLeftPressed);

    @Accessor("isRightPressed")
    void easykeybind$setRightPressed(boolean isRightPressed);

    @Accessor("isMiddlePressed")
    void easykeybind$setMiddlePressed(boolean isMiddlePressed);
}
