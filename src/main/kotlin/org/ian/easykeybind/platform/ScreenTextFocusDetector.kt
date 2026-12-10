package org.ian.easykeybind.platform

import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.BookEditScreen
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent
import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * Detects whether a Screen currently has any active/focused text input consuming keyboard keys,
 * including Vanilla RecipeBook search bars, JEI search bars, EMI search bars, and nested EditBoxes.
 */
object ScreenTextFocusDetector {

    private val editBoxFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()

    private val emiSearchField: Field? by lazy {
        runCatching {
            val cls = Class.forName("dev.emi.emi.screen.EmiScreenManager")
            cls.getDeclaredField("search").apply { isAccessible = true }
        }.getOrNull()
    }

    private val jeiRuntimeMethod: Method? by lazy {
        val candidates = listOf(
            "mezz.jei.common.Internal",
            "mezz.jei.library.startup.JeiStarter"
        )
        for (className in candidates) {
            val method = runCatching {
                val cls = Class.forName(className)
                cls.methods.firstOrNull {
                    Modifier.isStatic(it.modifiers) &&
                        it.parameterCount == 0 &&
                        it.name == "getJeiRuntime"
                }?.apply { isAccessible = true }
            }.getOrNull()
            if (method != null) return@lazy method
        }
        null
    }

    fun isTextInputFocused(screen: Screen?): Boolean {
        if (screen == null) return false
        if (screen is ChatScreen || screen is AbstractSignEditScreen || screen is BookEditScreen) {
            return true
        }

        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        if (hasFocusedEditBoxInContainer(screen, visited)) {
            return true
        }

        if (screen is RecipeUpdateListener) {
            val recipeBook: RecipeBookComponent = screen.recipeBookComponent
            if (hasFocusedEditBoxInFields(recipeBook, visited)) {
                return true
            }
        }

        if (hasFocusedEditBoxInFields(screen, visited)) {
            return true
        }

        if (isEmiSearchFocused() || isJeiSearchFocused()) {
            return true
        }

        return false
    }

    private fun isEditBoxConsumingInput(box: EditBox?): Boolean {
        if (box == null) return false
        return box.canConsumeInput() || (box.isVisible && box.isFocused)
    }

    private fun hasFocusedEditBoxInContainer(
        listener: GuiEventListener?,
        visited: MutableSet<Any>
    ): Boolean {
        if (listener == null || !visited.add(listener)) return false
        if (listener is EditBox && isEditBoxConsumingInput(listener)) {
            return true
        }
        if (listener is ContainerEventHandler) {
            if (hasFocusedEditBoxInContainer(listener.focused, visited)) {
                return true
            }
            for (child in listener.children()) {
                if (hasFocusedEditBoxInContainer(child, visited)) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasFocusedEditBoxInFields(target: Any?, visited: MutableSet<Any>): Boolean {
        if (target == null) return false
        if (target is EditBox) {
            return isEditBoxConsumingInput(target)
        }
        val fields = getEditBoxFields(target.javaClass)
        for (field in fields) {
            val value = runCatching { field.get(target) }.getOrNull() ?: continue
            if (value is EditBox && isEditBoxConsumingInput(value)) {
                return true
            }
            if (value is GuiEventListener && hasFocusedEditBoxInContainer(value, visited)) {
                return true
            }
        }
        return false
    }

    private fun getEditBoxFields(clazz: Class<*>): List<Field> {
        return editBoxFieldsCache.computeIfAbsent(clazz) { cls ->
            val result = ArrayList<Field>()
            var current: Class<*>? = cls
            while (current != null && current != Screen::class.java && current != Any::class.java) {
                for (field in current.declaredFields) {
                    if (Modifier.isStatic(field.modifiers)) continue
                    if (EditBox::class.java.isAssignableFrom(field.type)) {
                        runCatching { field.isAccessible = true }
                        result.add(field)
                    }
                }
                current = current.superclass
            }
            result
        }
    }

    private fun isEmiSearchFocused(): Boolean {
        val field = emiSearchField ?: return false
        return runCatching {
            val searchObj = field.get(null) ?: return false
            if (searchObj is EditBox) {
                return isEditBoxConsumingInput(searchObj)
            }
            val focusedMethod = searchObj.javaClass.methods.firstOrNull {
                it.parameterCount == 0 && (it.name == "isFocused" || it.name == "canConsumeInput")
            }
            (focusedMethod?.invoke(searchObj) as? Boolean) == true
        }.getOrDefault(false)
    }

    private fun isJeiSearchFocused(): Boolean {
        val runtimeMethod = jeiRuntimeMethod ?: return false
        return runCatching {
            val rawRuntime = runtimeMethod.invoke(null) ?: return false
            val runtime: Any = (if (rawRuntime is Optional<*>) rawRuntime.orElse(null) else rawRuntime) ?: return false
            if (hasOverlayKeyboardFocus(runtime, "getIngredientListOverlay")) {
                return true
            }
            if (hasOverlayKeyboardFocus(runtime, "getBookmarkOverlay")) {
                return true
            }
            false
        }.getOrDefault(false)
    }

    private fun hasOverlayKeyboardFocus(runtime: Any, getterName: String): Boolean {
        val getter = runtime.javaClass.methods.firstOrNull {
            it.parameterCount == 0 && it.name == getterName
        } ?: return false
        val overlay = getter.invoke(runtime) ?: return false
        val focusMethod = overlay.javaClass.methods.firstOrNull {
            it.parameterCount == 0 && it.name == "hasKeyboardFocus"
        } ?: return false
        return (focusMethod.invoke(overlay) as? Boolean) == true
    }
}
