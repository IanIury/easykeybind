package org.ian.easykeybind.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.controls.ControlsScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import org.ian.easykeybind.client.TextInputFocusDetector;
import org.ian.easykeybind.client.ui.RadialKeybindScreen;
import org.ian.easykeybind.client.ui.VisualKeybindManagerScreen;
import org.ian.easykeybind.platform.KeyConflictResolver;
import org.ian.easykeybind.platform.SimulatedKeyDispatcher;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    @Inject(
        method = "keyPress(JIIII)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void easykeybind$onKeyPressHead(
        long window,
        int key,
        int scanCode,
        int action,
        int modifiers,
        CallbackInfo ci
    ) {
        if (KeyConflictResolver.INSTANCE.isSystemOrSuperKeyEvent(window, key, action, modifiers)) {
            KeyConflictResolver.INSTANCE.clearFreshScreenKeyPress();
            KeyConflictResolver.INSTANCE.cancelModShortcutTap();
            return;
        }
        if (action == GLFW.GLFW_PRESS) {
            KeyConflictResolver.INSTANCE.onPhysicalKeyPress(window, key, scanCode);
            KeyConflictResolver.INSTANCE.markFreshScreenKeyPress(key, scanCode);
        } else {
            KeyConflictResolver.INSTANCE.clearFreshScreenKeyPress();
            if (action == GLFW.GLFW_RELEASE) {
                SimulatedKeyDispatcher.handlePhysicalKeyReleaseForIgnored(window, key, scanCode, modifiers);
                KeyConflictResolver.INSTANCE.onPhysicalKeyRelease(window, key, scanCode);
                if (key == GLFW.GLFW_KEY_LEFT_CONTROL) {
                    KeyConflictResolver.INSTANCE.onLeftControlReleased(window);
                }
                if (key == GLFW.GLFW_KEY_RIGHT_ALT) {
                    KeyConflictResolver.INSTANCE.onRightAltReleasedForAbnt2(window);
                }
                KeyConflictResolver.INSTANCE.onModShortcutKeyReleased(window, key, scanCode);
                Screen currentScreen = Minecraft.getInstance().screen;
                if (currentScreen instanceof RadialKeybindScreen radialScreen) {
                    if (radialScreen.isTriggeredByKey(key, scanCode)) {
                        radialScreen.markTriggerKeyReleased();
                        if (!radialScreen.onTriggerKeyReleased(key, scanCode)) {
                            KeyConflictResolver.INSTANCE.clearKeyMappingDownState(
                                KeyConflictResolver.INSTANCE.resolveKeyboardInputKey(key, scanCode)
                            );
                        }
                        ci.cancel();
                        return;
                    }
                    if (KeyConflictResolver.INSTANCE.onRadialSecondaryKeyReleased(window, radialScreen, key, scanCode, modifiers)) {
                        ci.cancel();
                        return;
                    }
                }
                if (KeyConflictResolver.INSTANCE.tryHandlePendingSoloRelease(window, key, scanCode, modifiers)) {
                    ci.cancel();
                    return;
                }
                if (SimulatedKeyDispatcher.handlePhysicalKeyRelease(window, key, scanCode, modifiers)) {
                    ci.cancel();
                }
                return;
            }
        }

        Screen currentScreen = Minecraft.getInstance().screen;
        if (currentScreen instanceof RadialKeybindScreen radialScreen) {
            if (action == GLFW.GLFW_REPEAT) {
                if (radialScreen.isTriggeredByKey(key, scanCode)) {
                    ci.cancel();
                    return;
                }
                if (key == GLFW.GLFW_KEY_ESCAPE || radialScreen.isModalTextInputActive()) {
                    return;
                }
                ci.cancel();
                return;
            }
            if (action == GLFW.GLFW_PRESS) {
                if (key == GLFW.GLFW_KEY_LEFT_CONTROL && KeyConflictResolver.INSTANCE.shouldSuppressLeftControlKeyEvent(window)) {
                    ci.cancel();
                    return;
                }
                KeyConflictResolver.INSTANCE.cancelModShortcutTap();
                if (radialScreen.isTriggeredByKey(key, scanCode)) {
                    KeyConflictResolver.INSTANCE.handleRadialSameKeyRetriggerWithAlwaysOnPress(window, radialScreen, key, scanCode, modifiers);
                    ci.cancel();
                    return;
                }
                if (KeyConflictResolver.INSTANCE.tryHandleRadialOpenManagerKeyContextMenu(window, radialScreen, key, scanCode)) {
                    ci.cancel();
                    return;
                }
                if (key != GLFW.GLFW_KEY_ESCAPE
                    && KeyConflictResolver.INSTANCE.tryHandleHeldRadialChordPress(window, radialScreen, key, scanCode, modifiers)) {
                    ci.cancel();
                    return;
                }
                if (key == GLFW.GLFW_KEY_ESCAPE || radialScreen.isModalTextInputActive()) {
                    return;
                }
                KeyConflictResolver.INSTANCE.tryHandleRadialSecondaryKeyPress(window, radialScreen, key, scanCode, modifiers);
                ci.cancel();
            }
            return;
        }

        if (action == GLFW.GLFW_REPEAT) {
            if (key == GLFW.GLFW_KEY_LEFT_CONTROL && KeyConflictResolver.INSTANCE.shouldSuppressLeftControlKeyEvent(window)) {
                ci.cancel();
                return;
            }
            if (KeyConflictResolver.INSTANCE.shouldSuppressModShortcutRepeat(window, key, scanCode)) {
                ci.cancel();
                return;
            }
            if (KeyConflictResolver.INSTANCE.shouldSuppressPendingSoloRepeat(window, key, scanCode)) {
                ci.cancel();
                return;
            }
            if (KeyConflictResolver.INSTANCE.shouldSuppressRepeatOnKey(window, key, scanCode)) {
                ci.cancel();
                return;
            }
            if (SimulatedKeyDispatcher.shouldSuppressRepeat(window, key, scanCode)) {
                ci.cancel();
            }
            return;
        }

        if (action == GLFW.GLFW_PRESS) {
            if (key == GLFW.GLFW_KEY_RIGHT_ALT) {
                KeyConflictResolver.INSTANCE.onRightAltPressedForAbnt2(window);
            }

            if (key == GLFW.GLFW_KEY_LEFT_CONTROL) {
                KeyConflictResolver.INSTANCE.onLeftControlPressed(window);
                if (KeyConflictResolver.INSTANCE.shouldSuppressLeftControlKeyEvent(window)) {
                    ci.cancel();
                    return;
                }
            }

            if (key != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(window, GLFW.GLFW_KEY_F3)) {
                KeyConflictResolver.INSTANCE.cancelModShortcutTap();
                return;
            }

            Minecraft mc = Minecraft.getInstance();
            if (!KeyConflictResolver.INSTANCE.isInWorldGameplayContext(mc, currentScreen)) {
                if (KeyConflictResolver.INSTANCE.tryHandleOpenManagerOutsideWorld(window, key, scanCode)) {
                    ci.cancel();
                    return;
                }
                KeyConflictResolver.INSTANCE.cancelModShortcutTap();
                return;
            }

            if (key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                TextInputFocusDetector.INSTANCE.clearCharTypedFallback();
            }

            if (currentScreen instanceof VisualKeybindManagerScreen
                || currentScreen instanceof KeyBindsScreen
                || currentScreen instanceof OptionsScreen
                || currentScreen instanceof ControlsScreen
                || TextInputFocusDetector.INSTANCE.isTextInputFocused(currentScreen)) {
                KeyConflictResolver.INSTANCE.cancelModShortcutTap();
                return;
            }

            // For non-container screens (e.g. FTB Quests, Cloth Config, YACL, custom mod UIs),
            // defer radial/chord handling to ScreenEvent.KeyPressed.Post so any screen or Pre-event
            // that consumes the key prevents the radial from ever opening.
            if (currentScreen != null && !(currentScreen instanceof AbstractContainerScreen<?>)) {
                KeyConflictResolver.INSTANCE.beginDeferredScreenKeyPress(currentScreen, key, scanCode, modifiers);
                return;
            }

            if (KeyConflictResolver.INSTANCE.tryHandleModShortcutForceOpen(window, key, scanCode, modifiers)) {
                ci.cancel();
                return;
            }

            KeyConflictResolver.INSTANCE.cancelModShortcutTap();

            if (KeyConflictResolver.INSTANCE.tryHandleKeyPressHead(window, key, scanCode, modifiers)) {
                ci.cancel();
                return;
            }

            KeyConflictResolver.INSTANCE.trackModShortcutKeyPressIfMatched(window, key, scanCode);
        }
    }

    @Inject(
        method = "keyPress(JIIII)V",
        at = @At("RETURN")
    )
    private void easykeybind$onKeyPressReturn(
        long window,
        int key,
        int scanCode,
        int action,
        int modifiers,
        CallbackInfo ci
    ) {
        if (action == GLFW.GLFW_PRESS) {
            KeyConflictResolver.INSTANCE.finishDeferredScreenKeyPress(key, scanCode);
        }
    }

    @Inject(
        method = "charTyped(JII)V",
        at = @At("RETURN")
    )
    private void easykeybind$onCharTypedReturn(
        long window,
        int codePoint,
        int modifiers,
        CallbackInfo ci
    ) {
        TextInputFocusDetector.INSTANCE.onCharTypedFinish(Minecraft.getInstance().screen);
    }
}
