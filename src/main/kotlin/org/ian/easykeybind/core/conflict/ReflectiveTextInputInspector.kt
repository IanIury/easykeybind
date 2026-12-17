package org.ian.easykeybind.core.conflict

import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure JVM (zero Minecraft/NeoForge/LWJGL imports) cached reflective text-input focus inspector.
 *
 * Inspects FTB Library / FTB Quests UI trees (`ScreenWrapper` -> `BaseScreen` -> `modalPanels`,
 * `focusedWidget`, `widgets` -> `TextBox` / `MultilineTextBox` / `NumberTextBox`) as well as
 * generic modded UI widgets (Cloth Config, YACL, owo-lib, Create, Curios, etc.) and tracks
 * the `charTyped` consumption fallback window.
 */
object ReflectiveTextInputInspector {

    const val MAX_GENERIC_DEPTH = 4
    const val MAX_FTB_DEPTH = 8
    const val MAX_VISITED_NODES = 192
    const val CHAR_TYPED_ACTIVE_WINDOW_MS = 2_000L

    private const val SCREEN_BASE_CLASS_NAME = "net.minecraft.client.gui.screens.Screen"
    private const val GUI_LISTENER_INTERFACE_NAME = "net.minecraft.client.gui.components.events.GuiEventListener"

    private val TEXT_WIDGET_NAME_TOKENS = arrayOf(
        "textbox",
        "textfield",
        "editbox",
        "textinput",
        "searchbox",
        "searchfield",
        "inputfield",
        "inputbox",
        "multilinetext",
        "textarea",
        "searchbar",
        "stringfield",
        "numberfield",
        "numericfield",
        "filterfield",
        "stringcontrollerelement"
    )

    private val TEXT_WIDGET_EXCLUDED_SUFFIXES = arrayOf(
        "screen",
        "panel",
        "menu",
        "button",
        "listentry",
        "container",
        "manager"
    )

    private val TEXT_ONLY_DIALOG_NAME_TOKENS = arrayOf(
        "editstring",
        "inputscreen",
        "texteditor",
        "signedit",
        "bookedit",
        "anvil",
        "commandblock",
        "rename",
        "chatscreen"
    )

    private val FOCUS_METHOD_NAMES = arrayOf(
        "canConsumeInput",
        "isFocused",
        "hasKeyboardFocus",
        "isEditing",
        "isInputFocused",
        "isTextFocused",
        "isTyping"
    )

    private val FOCUS_FIELD_NAMES = arrayOf(
        "isFocused",
        "focused",
        "inputFieldFocused",
        "editing",
        "typing"
    )

    private val VISIBILITY_METHOD_NAMES = arrayOf(
        "isVisible",
        "isEnabled"
    )

    private val VISIBILITY_FIELD_NAMES = arrayOf(
        "visible",
        "isVisible"
    )

    private val FTB_GUI_METHOD_NAMES = arrayOf("getGui", "getWrappedGui")
    private val FTB_GUI_FIELD_NAMES = arrayOf("wrappedGui", "gui")

    private val FTB_DIRECT_FOCUS_METHOD_NAMES = arrayOf(
        "getFocusedWidget",
        "getFocused",
        "getFocusedTextBox"
    )
    private val FTB_DIRECT_FOCUS_FIELD_NAMES = arrayOf(
        "focusedWidget",
        "focused",
        "focusedTextBox",
        "textBox",
        "searchBox"
    )

    private val FTB_MODAL_METHOD_NAMES = arrayOf(
        "getModalPanels",
        "getContextMenu"
    )
    private val FTB_MODAL_FIELD_NAMES = arrayOf(
        "modalPanels",
        "modalPanel",
        "contextMenu",
        "openContextMenu"
    )

    private val FTB_CHILD_METHOD_NAMES = arrayOf(
        "getWidgets",
        "children"
    )
    private val FTB_CHILD_FIELD_NAMES = arrayOf(
        "widgets",
        "children"
    )

    private val BACK_REFERENCE_FIELD_NAMES = setOf(
        "parent",
        "parentscreen",
        "lastscreen",
        "previousscreen",
        "prevscreen",
        "prevgui",
        "previousgui",
        "minecraft",
        "mc",
        "font",
        "owner",
        "root",
        "screen"
    )

    private val SKIPPED_FIELD_PACKAGE_PREFIXES = arrayOf(
        "java.lang.",
        "java.math.",
        "java.nio.",
        "java.io.",
        "java.time.",
        "java.util.UUID",
        "java.util.Random",
        "java.util.function.",
        "com.mojang.blaze3d.",
        "com.mojang.math.",
        "org.joml.",
        "org.slf4j.",
        "net.minecraft.resources.",
        "net.minecraft.network.",
        "net.minecraft.world.",
        "net.minecraft.sounds.",
        "net.minecraft.core."
    )

    private val MOD_UI_PACKAGE_PREFIXES = arrayOf(
        "dev.ftb.mods.",
        "me.shedaniel.",
        "dev.isxander.yacl",
        "io.wispforest.owo.",
        "dev.emi.emi.",
        "mezz.jei.",
        "top.theillusivec4.curios.",
        "com.simibubi.create.",
        "net.createmod.",
        "appeng.",
        "mekanism.",
        "net.p3pp3rf1y.",
        "com.refinedmods.",
        "com.hollingsworth.arsnouveau."
    )

    data class ClassInspectionPlan(
        val isFtbClass: Boolean,
        val isTextOnlyDialogClass: Boolean,
        val isTextWidgetClass: Boolean,
        val focusMethods: List<Method>,
        val focusFields: List<Field>,
        val visibilityMethods: List<Method>,
        val visibilityFields: List<Field>,
        val ftbGuiGetters: List<Method>,
        val ftbGuiFields: List<Field>,
        val ftbFocusGetters: List<Method>,
        val ftbFocusFields: List<Field>,
        val ftbModalGetters: List<Method>,
        val ftbModalFields: List<Field>,
        val ftbChildGetters: List<Method>,
        val ftbChildFields: List<Field>,
        val inspectableFields: List<Field>
    )

    private data class CachedMethodHandle(val method: Method?)

    private val classPlanCache = ConcurrentHashMap<Class<*>, ClassInspectionPlan>()
    private val runtimeMethodCache = ConcurrentHashMap<Pair<Class<*>, String>, CachedMethodHandle>()

    @Volatile
    private var pendingCharTypedScreenRef: WeakReference<Any>? = null

    @Volatile
    private var pendingCharTypedConsumed: Boolean = false

    @Volatile
    private var lastCharTypedConsumedScreenRef: WeakReference<Any>? = null

    @Volatile
    private var lastCharTypedConsumedAtMs: Long = 0L

    fun isTextInputFocusedObject(
        screen: Any?,
        visited: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()),
        customNodeCheck: ((Any) -> Boolean)? = null,
        customChildrenProvider: ((Any) -> Iterable<Any?>?)? = null
    ): Boolean {
        if (screen == null) return false

        if (isRecentCharTypedActive(screen)) {
            return true
        }

        val plan = getClassPlan(screen.javaClass)
        if (plan.isTextOnlyDialogClass) {
            return true
        }

        if (plan.isFtbClass || plan.ftbGuiGetters.isNotEmpty() || plan.ftbGuiFields.isNotEmpty()) {
            if (inspectFtbScreen(screen, plan, visited, customNodeCheck, customChildrenProvider)) {
                return true
            }
        }

        return inspectObjectTree(
            target = screen,
            visited = visited,
            depth = 0,
            maxDepth = MAX_GENERIC_DEPTH,
            ftbMode = plan.isFtbClass,
            customNodeCheck = customNodeCheck,
            customChildrenProvider = customChildrenProvider
        )
    }

    fun inspectObjectTree(
        target: Any?,
        visited: MutableSet<Any>,
        depth: Int,
        maxDepth: Int,
        ftbMode: Boolean,
        customNodeCheck: ((Any) -> Boolean)? = null,
        customChildrenProvider: ((Any) -> Iterable<Any?>?)? = null
    ): Boolean {
        if (target == null || depth > maxDepth || visited.size >= MAX_VISITED_NODES) return false
        val unwrapped = unwrapOptional(target) ?: return false

        if (customNodeCheck != null && customNodeCheck(unwrapped)) {
            return true
        }

        if (unwrapped is Collection<*>) {
            for (elem in unwrapped) {
                if (elem != null && inspectObjectTree(elem, visited, depth + 1, maxDepth, ftbMode, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            return false
        }
        if (unwrapped is Array<*>) {
            for (elem in unwrapped) {
                if (elem != null && inspectObjectTree(elem, visited, depth + 1, maxDepth, ftbMode, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            return false
        }

        if (!visited.add(unwrapped)) return false

        val plan = getClassPlan(unwrapped.javaClass)

        if (plan.isTextOnlyDialogClass && isReflectiveWidgetVisible(unwrapped, plan)) {
            return true
        }

        if (plan.isTextWidgetClass && isReflectiveWidgetFocused(unwrapped, plan)) {
            return true
        }

        if (depth >= maxDepth) return false

        val childFtbMode = ftbMode || plan.isFtbClass
        val effectiveMaxDepth = if (childFtbMode) MAX_FTB_DEPTH else maxDepth

        if (childFtbMode) {
            for (getter in plan.ftbFocusGetters) {
                val focused = invokeZeroArg(getter, unwrapped) ?: continue
                if (inspectObjectTree(focused, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            for (field in plan.ftbFocusFields) {
                val focused = readField(field, unwrapped) ?: continue
                if (inspectObjectTree(focused, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            for (getter in plan.ftbModalGetters) {
                val modal = invokeZeroArg(getter, unwrapped) ?: continue
                if (inspectObjectTree(modal, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            for (field in plan.ftbModalFields) {
                val modal = readField(field, unwrapped) ?: continue
                if (inspectObjectTree(modal, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            for (getter in plan.ftbChildGetters) {
                val children = invokeZeroArg(getter, unwrapped) ?: continue
                if (inspectObjectTree(children, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
            for (field in plan.ftbChildFields) {
                val children = readField(field, unwrapped) ?: continue
                if (inspectObjectTree(children, visited, depth + 1, effectiveMaxDepth, true, customNodeCheck, customChildrenProvider)) {
                    return true
                }
            }
        }

        if (customChildrenProvider != null) {
            val extraChildren = customChildrenProvider(unwrapped)
            if (extraChildren != null) {
                for (child in extraChildren) {
                    if (child != null && inspectObjectTree(child, visited, depth + 1, effectiveMaxDepth, childFtbMode, customNodeCheck, customChildrenProvider)) {
                        return true
                    }
                }
            }
        }

        for (field in plan.inspectableFields) {
            val value = readField(field, unwrapped) ?: continue
            if (inspectObjectTree(value, visited, depth + 1, effectiveMaxDepth, childFtbMode, customNodeCheck, customChildrenProvider)) {
                return true
            }
        }

        return false
    }

    fun isWidgetFocusedByReflection(widget: Any): Boolean {
        val plan = getClassPlan(widget.javaClass)
        return isReflectiveWidgetFocused(widget, plan)
    }

    fun isTextWidgetAndFocused(widget: Any): Boolean {
        val plan = getClassPlan(widget.javaClass)
        return plan.isTextWidgetClass && isReflectiveWidgetFocused(widget, plan)
    }

    fun getCachedZeroArgMethod(clazz: Class<*>, name: String): Method? {
        return runtimeMethodCache.computeIfAbsent(clazz to name) { (cls, methodName) ->
            val found = runCatching {
                cls.methods.firstOrNull {
                    !Modifier.isStatic(it.modifiers) &&
                        it.parameterCount == 0 &&
                        it.name == methodName
                }?.apply { isAccessible = true }
            }.getOrNull()
            CachedMethodHandle(found)
        }.method
    }

    fun invokeZeroArg(method: Method, target: Any): Any? {
        return runCatching { method.invoke(target) }.getOrNull()
    }

    fun unwrapOptional(value: Any): Any? {
        return if (value is Optional<*>) value.orElse(null) else value
    }

    fun onCharTypedPre(screen: Any?, canceled: Boolean) {
        if (screen == null || isOwnModObject(screen)) return
        pendingCharTypedScreenRef = WeakReference(screen)
        pendingCharTypedConsumed = true
        if (canceled) {
            recordCharTypedConsumed(screen)
        }
    }

    fun onCharTypedPost(screen: Any?, canceled: Boolean) {
        val pendingScreen = pendingCharTypedScreenRef?.get()
        if (screen != null && pendingScreen === screen) {
            pendingCharTypedConsumed = canceled
            if (canceled && !isOwnModObject(screen)) {
                recordCharTypedConsumed(screen)
            }
        }
    }

    fun onCharTypedFinish(screen: Any?) {
        val pendingScreen = pendingCharTypedScreenRef?.get()
        val consumed = pendingCharTypedConsumed
        pendingCharTypedScreenRef = null
        pendingCharTypedConsumed = false
        if (consumed && screen != null && pendingScreen === screen && !isOwnModObject(screen)) {
            recordCharTypedConsumed(screen)
        }
    }

    fun recordCharTypedConsumed(screen: Any?, nowMs: Long = System.currentTimeMillis()) {
        if (screen == null || isOwnModObject(screen)) return
        lastCharTypedConsumedScreenRef = WeakReference(screen)
        lastCharTypedConsumedAtMs = nowMs
    }

    fun onMouseClick(screen: Any?) {
        clearCharTypedFallback()
    }

    fun onScreenChanged(newScreen: Any?) {
        val last = lastCharTypedConsumedScreenRef?.get()
        if (last == null || last !== newScreen) {
            clearCharTypedFallback()
        }
    }

    fun clearCharTypedFallback() {
        pendingCharTypedScreenRef = null
        pendingCharTypedConsumed = false
        lastCharTypedConsumedScreenRef = null
        lastCharTypedConsumedAtMs = 0L
    }

    fun isRecentCharTypedActive(screen: Any?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (screen == null) return false
        val lastScreen = lastCharTypedConsumedScreenRef?.get() ?: return false
        if (lastScreen !== screen) return false
        val elapsed = nowMs - lastCharTypedConsumedAtMs
        if (elapsed in 0L..CHAR_TYPED_ACTIVE_WINDOW_MS) {
            return true
        }
        clearCharTypedFallback()
        return false
    }

    private val OWN_MOD_SCREEN_CLASS_NAMES = setOf(
        "org.ian.easykeybind.client.ui.RadialKeybindScreen",
        "org.ian.easykeybind.client.ui.VisualKeybindManagerScreen",
        "org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen",
        "org.ian.easykeybind.client.ui.FirstRunPresetOverlay"
    )

    private fun isOwnModObject(obj: Any): Boolean {
        return obj.javaClass.name in OWN_MOD_SCREEN_CLASS_NAMES
    }

    private fun inspectFtbScreen(
        screen: Any,
        screenPlan: ClassInspectionPlan,
        visited: MutableSet<Any>,
        customNodeCheck: ((Any) -> Boolean)?,
        customChildrenProvider: ((Any) -> Iterable<Any?>?)?
    ): Boolean {
        var foundGui = false
        for (getter in screenPlan.ftbGuiGetters) {
            val gui = invokeZeroArg(getter, screen) ?: continue
            foundGui = true
            if (inspectObjectTree(gui, visited, 0, MAX_FTB_DEPTH, true, customNodeCheck, customChildrenProvider)) {
                return true
            }
        }
        for (field in screenPlan.ftbGuiFields) {
            val gui = readField(field, screen) ?: continue
            foundGui = true
            if (inspectObjectTree(gui, visited, 0, MAX_FTB_DEPTH, true, customNodeCheck, customChildrenProvider)) {
                return true
            }
        }
        if (!foundGui && screenPlan.isFtbClass) {
            return inspectObjectTree(screen, visited, 0, MAX_FTB_DEPTH, true, customNodeCheck, customChildrenProvider)
        }
        return false
    }

    private fun isReflectiveWidgetVisible(widget: Any, plan: ClassInspectionPlan): Boolean {
        for (method in plan.visibilityMethods) {
            val result = invokeZeroArg(method, widget)
            if (result is Boolean && !result) {
                return false
            }
        }
        for (field in plan.visibilityFields) {
            val result = readField(field, widget)
            if (result is Boolean && !result) {
                return false
            }
        }
        return true
    }

    private fun isReflectiveWidgetFocused(widget: Any, plan: ClassInspectionPlan): Boolean {
        if (!isReflectiveWidgetVisible(widget, plan)) {
            return false
        }
        for (method in plan.focusMethods) {
            val result = invokeZeroArg(method, widget)
            if (result is Boolean && result) {
                return true
            }
        }
        for (field in plan.focusFields) {
            val result = readField(field, widget)
            if (result is Boolean && result) {
                return true
            }
        }
        return false
    }

    private fun readField(field: Field, target: Any): Any? {
        return runCatching { field.get(target) }.getOrNull()
    }

    fun getClassPlan(clazz: Class<*>): ClassInspectionPlan {
        return classPlanCache.computeIfAbsent(clazz) { buildClassPlan(it) }
    }

    private fun buildClassPlan(clazz: Class<*>): ClassInspectionPlan {
        val isFtb = isFtbHierarchy(clazz)
        val isTextDialog = matchesTextOnlyDialogHierarchy(clazz)
        val isTextWidget = matchesTextWidgetHierarchy(clazz)

        val focusMethods = collectZeroArgMethods(clazz, FOCUS_METHOD_NAMES, requireBooleanReturn = true)
        val focusFields = collectDeclaredFieldsByName(clazz, FOCUS_FIELD_NAMES, requireBooleanType = true)
        val visibilityMethods = collectZeroArgMethods(clazz, VISIBILITY_METHOD_NAMES, requireBooleanReturn = true)
        val visibilityFields = collectDeclaredFieldsByName(clazz, VISIBILITY_FIELD_NAMES, requireBooleanType = true)

        val ftbGuiGetters = collectZeroArgMethods(clazz, FTB_GUI_METHOD_NAMES, requireBooleanReturn = false)
        val ftbGuiFields = collectDeclaredFieldsByName(clazz, FTB_GUI_FIELD_NAMES, requireBooleanType = false)

        val ftbFocusGetters = if (isFtb) collectZeroArgMethods(clazz, FTB_DIRECT_FOCUS_METHOD_NAMES, false) else emptyList()
        val ftbFocusFields = if (isFtb) collectDeclaredFieldsByName(clazz, FTB_DIRECT_FOCUS_FIELD_NAMES, false) else emptyList()
        val ftbModalGetters = if (isFtb) collectZeroArgMethods(clazz, FTB_MODAL_METHOD_NAMES, false) else emptyList()
        val ftbModalFields = if (isFtb) collectDeclaredFieldsByName(clazz, FTB_MODAL_FIELD_NAMES, false) else emptyList()
        val ftbChildGetters = if (isFtb) collectZeroArgMethods(clazz, FTB_CHILD_METHOD_NAMES, false) else emptyList()
        val ftbChildFields = if (isFtb) collectDeclaredFieldsByName(clazz, FTB_CHILD_FIELD_NAMES, false) else emptyList()

        val alreadyTrackedFields = HashSet<Field>()
        alreadyTrackedFields.addAll(ftbGuiFields)
        alreadyTrackedFields.addAll(ftbFocusFields)
        alreadyTrackedFields.addAll(ftbModalFields)
        alreadyTrackedFields.addAll(ftbChildFields)

        val inspectableFields = collectInspectableFields(clazz, alreadyTrackedFields)

        return ClassInspectionPlan(
            isFtbClass = isFtb,
            isTextOnlyDialogClass = isTextDialog,
            isTextWidgetClass = isTextWidget,
            focusMethods = focusMethods,
            focusFields = focusFields,
            visibilityMethods = visibilityMethods,
            visibilityFields = visibilityFields,
            ftbGuiGetters = ftbGuiGetters,
            ftbGuiFields = ftbGuiFields,
            ftbFocusGetters = ftbFocusGetters,
            ftbFocusFields = ftbFocusFields,
            ftbModalGetters = ftbModalGetters,
            ftbModalFields = ftbModalFields,
            ftbChildGetters = ftbChildGetters,
            ftbChildFields = ftbChildFields,
            inspectableFields = inspectableFields
        )
    }

    private fun isFtbHierarchy(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val name = current.name
            if (name.startsWith("dev.ftb.mods.ftblibrary.") ||
                name.startsWith("dev.ftb.mods.ftbquests.") ||
                name.startsWith("dev.ftb.mods.ftbchunks.") ||
                name.startsWith("dev.ftb.mods.ftbteams.")
            ) {
                return true
            }
            for (iface in current.interfaces) {
                if (iface.name.startsWith("dev.ftb.mods.ftblibrary.")) {
                    return true
                }
            }
            current = current.superclass
        }
        return false
    }

    private fun matchesTextOnlyDialogHierarchy(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        while (current != null && current.name != SCREEN_BASE_CLASS_NAME && current != Any::class.java) {
            val simpleLower = current.simpleName.lowercase()
            if (simpleLower.isNotEmpty() && TEXT_ONLY_DIALOG_NAME_TOKENS.any { it in simpleLower }) {
                return true
            }
            current = current.superclass
        }
        return false
    }

    private fun matchesTextWidgetHierarchy(clazz: Class<*>): Boolean {
        val leafLower = clazz.simpleName.lowercase()
        if (leafLower.isNotEmpty() && TEXT_WIDGET_EXCLUDED_SUFFIXES.any { leafLower.endsWith(it) }) {
            return false
        }
        var current: Class<*>? = clazz
        while (current != null && current.name != SCREEN_BASE_CLASS_NAME && current != Any::class.java) {
            val simpleLower = current.simpleName.lowercase()
            if (simpleLower.isNotEmpty()) {
                val excluded = TEXT_WIDGET_EXCLUDED_SUFFIXES.any { simpleLower.endsWith(it) }
                if (!excluded && TEXT_WIDGET_NAME_TOKENS.any { it in simpleLower }) {
                    return true
                }
            }
            current = current.superclass
        }
        return false
    }

    private fun collectZeroArgMethods(
        clazz: Class<*>,
        names: Array<String>,
        requireBooleanReturn: Boolean
    ): List<Method> {
        val result = ArrayList<Method>(names.size)
        val seen = HashSet<String>()
        for (targetName in names) {
            val method = findZeroArgMethod(clazz, targetName, requireBooleanReturn)
            if (method != null && seen.add(method.name)) {
                result.add(method)
            }
        }
        return result
    }

    private fun findZeroArgMethod(
        clazz: Class<*>,
        targetName: String,
        requireBooleanReturn: Boolean
    ): Method? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val declared = runCatching { current.declaredMethods }.getOrNull()
            if (declared != null) {
                for (method in declared) {
                    if (Modifier.isStatic(method.modifiers) || method.parameterCount != 0) continue
                    if (method.name != targetName) continue
                    if (requireBooleanReturn &&
                        method.returnType != Boolean::class.javaPrimitiveType &&
                        method.returnType != java.lang.Boolean::class.java
                    ) {
                        continue
                    }
                    runCatching { method.isAccessible = true }
                    return method
                }
            }
            current = current.superclass
        }
        return runCatching {
            clazz.methods.firstOrNull { method ->
                !Modifier.isStatic(method.modifiers) &&
                    method.parameterCount == 0 &&
                    method.name == targetName &&
                    (!requireBooleanReturn ||
                        method.returnType == Boolean::class.javaPrimitiveType ||
                        method.returnType == java.lang.Boolean::class.java)
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    private fun collectDeclaredFieldsByName(
        clazz: Class<*>,
        names: Array<String>,
        requireBooleanType: Boolean
    ): List<Field> {
        val wanted = names.toSet()
        val result = ArrayList<Field>(names.size)
        val seenNames = HashSet<String>()
        var current: Class<*>? = clazz
        while (current != null && current.name != SCREEN_BASE_CLASS_NAME && current != Any::class.java) {
            val declared = runCatching { current.declaredFields }.getOrNull()
            if (declared != null) {
                for (field in declared) {
                    if (Modifier.isStatic(field.modifiers)) continue
                    if (field.name !in wanted) continue
                    if (requireBooleanType &&
                        field.type != Boolean::class.javaPrimitiveType &&
                        field.type != java.lang.Boolean::class.java
                    ) {
                        continue
                    }
                    if (seenNames.add(field.name)) {
                        runCatching { field.isAccessible = true }
                        result.add(field)
                    }
                }
            }
            current = current.superclass
        }
        return result
    }

    private fun collectInspectableFields(clazz: Class<*>, exclude: Set<Field>): List<Field> {
        val prioritized = ArrayList<Field>()
        val secondary = ArrayList<Field>()
        val rootPackagePrefix = extractRootPackagePrefix(clazz.name)
        var current: Class<*>? = clazz
        while (current != null && current.name != SCREEN_BASE_CLASS_NAME && current != Any::class.java) {
            val declared = runCatching { current.declaredFields }.getOrNull()
            if (declared != null) {
                for (field in declared) {
                    if (Modifier.isStatic(field.modifiers) || field.isSynthetic || field in exclude) continue
                    val fieldNameLower = field.name.lowercase()
                    if (fieldNameLower in BACK_REFERENCE_FIELD_NAMES) continue
                    val type = field.type
                    if (type.isPrimitive || type.isEnum) continue
                    val typeName = type.name
                    if (type != Any::class.java && SKIPPED_FIELD_PACKAGE_PREFIXES.any { typeName.startsWith(it) }) continue

                    val simpleTypeLower = type.simpleName.lowercase()
                    val isVanillaTextName = simpleTypeLower == "editbox" || simpleTypeLower == "multilineeditbox"
                    if (isVanillaTextName) {
                        runCatching { field.isAccessible = true }
                        prioritized.add(field)
                        continue
                    }

                    val isTextNamed = TEXT_WIDGET_NAME_TOKENS.any { it in simpleTypeLower || it in fieldNameLower }
                    val isGuiListener = implementsInterfaceByName(type, GUI_LISTENER_INTERFACE_NAME)
                    val isModUiType = MOD_UI_PACKAGE_PREFIXES.any { typeName.startsWith(it) }
                    val isSameModNonVanilla = rootPackagePrefix != null &&
                        !rootPackagePrefix.startsWith("net.minecraft.") &&
                        typeName.startsWith(rootPackagePrefix)
                    val isUiHintField = isUiCollectionFieldName(fieldNameLower) ||
                        "focus" in fieldNameLower ||
                        "active" in fieldNameLower ||
                        "editor" in fieldNameLower ||
                        "dialog" in fieldNameLower ||
                        "popup" in fieldNameLower ||
                        "text" in fieldNameLower
                    val isCollectionOrOptional = Collection::class.java.isAssignableFrom(type) ||
                        Optional::class.java.isAssignableFrom(type)

                    if (isTextNamed) {
                        runCatching { field.isAccessible = true }
                        prioritized.add(field)
                    } else if (isGuiListener || isModUiType || isSameModNonVanilla || isUiHintField ||
                        (isCollectionOrOptional && isUiCollectionFieldName(fieldNameLower))
                    ) {
                        runCatching { field.isAccessible = true }
                        secondary.add(field)
                    }
                }
            }
            current = current.superclass
        }
        prioritized.addAll(secondary)
        return prioritized
    }

    private fun implementsInterfaceByName(clazz: Class<*>, targetInterfaceName: String): Boolean {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            if (current.name == targetInterfaceName) return true
            for (iface in current.interfaces) {
                if (iface.name == targetInterfaceName || implementsInterfaceByName(iface, targetInterfaceName)) {
                    return true
                }
            }
            current = current.superclass
        }
        return false
    }

    private fun extractRootPackagePrefix(className: String): String? {
        val firstDot = className.indexOf('.')
        if (firstDot <= 0) return null
        val secondDot = className.indexOf('.', firstDot + 1)
        if (secondDot <= 0) return className.substring(0, firstDot + 1)
        return className.substring(0, secondDot + 1)
    }

    private fun isUiCollectionFieldName(fieldNameLower: String): Boolean {
        return "widget" in fieldNameLower ||
            "child" in fieldNameLower ||
            "panel" in fieldNameLower ||
            "modal" in fieldNameLower ||
            "overlay" in fieldNameLower ||
            "element" in fieldNameLower ||
            "entry" in fieldNameLower ||
            "entries" in fieldNameLower ||
            "input" in fieldNameLower ||
            "box" in fieldNameLower ||
            "field" in fieldNameLower ||
            "search" in fieldNameLower
    }
}
