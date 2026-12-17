package org.ian.easykeybind.client

import net.minecraft.client.gui.components.AbstractSelectionList
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.AnvilScreen
import net.minecraft.client.gui.screens.inventory.BookEditScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.JigsawBlockEditScreen
import net.minecraft.client.gui.screens.inventory.StructureBlockEditScreen
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent
import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener
import net.minecraft.world.item.CreativeModeTab
import org.ian.easykeybind.client.ui.FirstRunPresetOverlay
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen
import org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
import org.ian.easykeybind.core.conflict.ReflectiveTextInputInspector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Universal, zero-input-lag text input focus detector for Vanilla, FTB Library / FTB Quests,
 * and third-party modded screens (Cloth Config, YACL, owo-lib, EMI, JEI, REI, Curios, Create, etc.).
 *
 * Delegates cached reflective inspection and `charTyped` fallback tracking to
 * [ReflectiveTextInputInspector] while adding Minecraft-native widget & overlay checks.
 */
object TextInputFocusDetector {

    private val creativeSelectedTabField: Field? by lazy {
        runCatching {
            CreativeModeInventoryScreen::class.java.declaredFields.firstOrNull { field ->
                Modifier.isStatic(field.modifiers) &&
                    CreativeModeTab::class.java.isAssignableFrom(field.type)
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    private val creativeSearchBoxField: Field? by lazy {
        runCatching {
            CreativeModeInventoryScreen::class.java.declaredFields.firstOrNull { field ->
                !Modifier.isStatic(field.modifiers) &&
                    EditBox::class.java.isAssignableFrom(field.type)
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    private val emiSearchField: Field? by lazy {
        runCatching {
            val cls = Class.forName("dev.emi.emi.screen.EmiScreenManager")
            cls.getDeclaredField("search").apply { isAccessible = true }
        }.getOrNull()
    }

    private val jeiRuntimeMethod: Method? by lazy {
        val candidates = arrayOf(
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

    private val reiRuntimeInstanceMethod: Method? by lazy {
        runCatching {
            val cls = Class.forName("me.shedaniel.rei.api.client.REIRuntime")
            cls.methods.firstOrNull {
                Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.name == "getInstance"
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    fun isTextInputFocused(screen: Screen?): Boolean {
        if (screen == null) return false
        if (isOwnModScreen(screen)) return false

        // 0. Fallback: recent charTyped consumed by this exact screen instance
        if (ReflectiveTextInputInspector.isRecentCharTypedActive(screen)) {
            return true
        }

        // 1. Vanilla text-only screens
        if (screen is ChatScreen ||
            screen is AbstractSignEditScreen ||
            screen is BookEditScreen ||
            screen is AbstractCommandBlockEditScreen ||
            screen is StructureBlockEditScreen ||
            screen is JigsawBlockEditScreen ||
            screen is AnvilScreen
        ) {
            return true
        }

        // 1b. Vanilla CreativeModeInventoryScreen with active search bar
        if (screen is CreativeModeInventoryScreen && isCreativeSearchActive(screen)) {
            return true
        }

        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

        // 1c. Vanilla focused EditBox / MultiLineEditBox / AbstractSelectionList / ContainerEventHandler
        if (hasFocusedVanillaTextInput(screen, visited, depth = 0)) {
            return true
        }

        if (screen is RecipeUpdateListener) {
            val recipeBook: RecipeBookComponent = screen.recipeBookComponent
            if (ReflectiveTextInputInspector.inspectObjectTree(
                    target = recipeBook,
                    visited = visited,
                    depth = 0,
                    maxDepth = ReflectiveTextInputInspector.MAX_GENERIC_DEPTH,
                    ftbMode = false,
                    customNodeCheck = ::isVanillaTextWidgetConsumingInput,
                    customChildrenProvider = ::extractVanillaContainerChildren
                )
            ) {
                return true
            }
        }

        // 2 & 3. FTB Library / FTB Quests + Generic modded screen & widget inspection
        if (ReflectiveTextInputInspector.isTextInputFocusedObject(
                screen = screen,
                visited = visited,
                customNodeCheck = ::isVanillaTextWidgetConsumingInput,
                customChildrenProvider = ::extractVanillaContainerChildren
            )
        ) {
            return true
        }

        // 3b. Global search overlays (EMI, JEI, REI)
        if (isEmiSearchFocused() || isJeiSearchFocused() || isReiSearchFocused()) {
            return true
        }

        return false
    }

    fun onCharTypedPre(screen: Any?, canceled: Boolean) {
        ReflectiveTextInputInspector.onCharTypedPre(screen, canceled)
    }

    fun onCharTypedPost(screen: Any?, canceled: Boolean) {
        ReflectiveTextInputInspector.onCharTypedPost(screen, canceled)
    }

    fun onCharTypedFinish(screen: Any?) {
        ReflectiveTextInputInspector.onCharTypedFinish(screen)
    }

    fun recordCharTypedConsumed(screen: Any?) {
        ReflectiveTextInputInspector.recordCharTypedConsumed(screen)
    }

    fun onMouseClick(screen: Any?) {
        ReflectiveTextInputInspector.onMouseClick(screen)
    }

    fun onScreenChanged(newScreen: Any?) {
        ReflectiveTextInputInspector.onScreenChanged(newScreen)
    }

    fun clearCharTypedFallback() {
        ReflectiveTextInputInspector.clearCharTypedFallback()
    }

    private fun isOwnModScreen(screen: Screen): Boolean {
        return screen is RadialKeybindScreen ||
            screen is VisualKeybindManagerScreen ||
            screen is SmartVisibilityRulesScreen ||
            screen is FirstRunPresetOverlay
    }

    private fun isVanillaTextWidgetConsumingInput(node: Any): Boolean {
        return when (node) {
            is EditBox -> isEditBoxConsumingInput(node)
            is MultiLineEditBox -> isMultiLineEditBoxConsumingInput(node)
            else -> false
        }
    }

    private fun extractVanillaContainerChildren(node: Any): Iterable<Any?>? {
        if (node !is ContainerEventHandler) return null
        val out = ArrayList<Any?>()
        runCatching { node.focused }.getOrNull()?.let(out::add)
        runCatching { node.children() }.getOrNull()?.let(out::addAll)
        if (node is AbstractSelectionList<*>) {
            runCatching { node.selected }.getOrNull()?.let(out::add)
        }
        return out
    }

    private fun isEditBoxConsumingInput(box: EditBox?): Boolean {
        if (box == null) return false
        return box.canConsumeInput() || (box.isVisible && box.isFocused)
    }

    private fun isMultiLineEditBoxConsumingInput(box: MultiLineEditBox?): Boolean {
        if (box == null) return false
        return box.visible && box.isFocused
    }

    private fun isCreativeSearchActive(screen: CreativeModeInventoryScreen): Boolean {
        val searchBox = runCatching { creativeSearchBoxField?.get(screen) as? EditBox }.getOrNull()
        if (searchBox != null && isEditBoxConsumingInput(searchBox)) {
            return true
        }
        val selectedTab = runCatching { creativeSelectedTabField?.get(null) as? CreativeModeTab }.getOrNull()
        if (selectedTab != null && selectedTab.hasSearchBar()) {
            return searchBox == null || searchBox.isVisible
        }
        return false
    }

    private fun hasFocusedVanillaTextInput(
        listener: GuiEventListener?,
        visited: MutableSet<Any>,
        depth: Int
    ): Boolean {
        if (listener == null ||
            depth > ReflectiveTextInputInspector.MAX_FTB_DEPTH ||
            visited.size >= ReflectiveTextInputInspector.MAX_VISITED_NODES
        ) {
            return false
        }
        if (!visited.add(listener)) return false

        if (listener is EditBox && isEditBoxConsumingInput(listener)) {
            return true
        }
        if (listener is MultiLineEditBox && isMultiLineEditBoxConsumingInput(listener)) {
            return true
        }
        if (ReflectiveTextInputInspector.isTextWidgetAndFocused(listener)) {
            return true
        }

        if (listener is ContainerEventHandler) {
            val focused = runCatching { listener.focused }.getOrNull()
            if (focused != null && hasFocusedVanillaTextInput(focused, visited, depth + 1)) {
                return true
            }
            val children = runCatching { listener.children() }.getOrNull()
            if (children != null) {
                for (child in children) {
                    if (hasFocusedVanillaTextInput(child, visited, depth + 1)) {
                        return true
                    }
                }
            }
            if (listener is AbstractSelectionList<*>) {
                val selected = runCatching { listener.selected }.getOrNull()
                if (selected != null && ReflectiveTextInputInspector.inspectObjectTree(
                        target = selected,
                        visited = visited,
                        depth = depth + 1,
                        maxDepth = ReflectiveTextInputInspector.MAX_GENERIC_DEPTH,
                        ftbMode = false,
                        customNodeCheck = ::isVanillaTextWidgetConsumingInput,
                        customChildrenProvider = ::extractVanillaContainerChildren
                    )
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun isEmiSearchFocused(): Boolean {
        val field = emiSearchField ?: return false
        return runCatching {
            val searchObj = field.get(null) ?: return false
            if (searchObj is EditBox) {
                return isEditBoxConsumingInput(searchObj)
            }
            ReflectiveTextInputInspector.isWidgetFocusedByReflection(searchObj)
        }.getOrDefault(false)
    }

    private fun isJeiSearchFocused(): Boolean {
        val runtimeMethod = jeiRuntimeMethod ?: return false
        return runCatching {
            val rawRuntime = runtimeMethod.invoke(null) ?: return false
            val runtime: Any = ReflectiveTextInputInspector.unwrapOptional(rawRuntime) ?: return false
            hasOverlayKeyboardFocus(runtime, "getIngredientListOverlay") ||
                hasOverlayKeyboardFocus(runtime, "getBookmarkOverlay")
        }.getOrDefault(false)
    }

    private fun hasOverlayKeyboardFocus(runtime: Any, getterName: String): Boolean {
        val getter = ReflectiveTextInputInspector.getCachedZeroArgMethod(runtime.javaClass, getterName) ?: return false
        val overlay = ReflectiveTextInputInspector.invokeZeroArg(getter, runtime) ?: return false
        val focusMethod = ReflectiveTextInputInspector.getCachedZeroArgMethod(overlay.javaClass, "hasKeyboardFocus")
            ?: return false
        return (ReflectiveTextInputInspector.invokeZeroArg(focusMethod, overlay) as? Boolean) == true
    }

    private fun isReiSearchFocused(): Boolean {
        val instanceMethod = reiRuntimeInstanceMethod ?: return false
        return runCatching {
            val runtime = instanceMethod.invoke(null) ?: return false
            val searchGetter = ReflectiveTextInputInspector.getCachedZeroArgMethod(runtime.javaClass, "getSearchTextField")
                ?: return false
            val searchField = ReflectiveTextInputInspector.invokeZeroArg(searchGetter, runtime) ?: return false
            ReflectiveTextInputInspector.isWidgetFocusedByReflection(searchField)
        }.getOrDefault(false)
    }
}
