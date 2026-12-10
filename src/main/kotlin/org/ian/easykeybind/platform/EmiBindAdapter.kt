package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.neoforged.fml.ModList
import net.neoforged.neoforge.client.ClientHooks
import org.ian.easykeybind.EasyKeybind
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.lwjgl.glfw.GLFW
import java.lang.reflect.Array as JReflectArray
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.roundToInt

/**
 * Soft-dependency reflection bridge for EMI (`dev.emi.emi`) internal keybinds (`EmiBind`).
 * Zero compile-time dependency on EMI; remains dormant when EMI is not installed.
 */
object EmiBindAdapter : ExternalBindAdapter {
    override val adapterId: String = "emi"

    private const val EMI_MOD_ID = "emi"
    private const val EMI_DISPLAY_NAME = "EMI"
    private const val EMI_CATEGORY = "key.categories.emi"

    private class EmiReflectionHandles(
        val controlMask: Int,
        val altMask: Int,
        val shiftMask: Int,
        val bindFields: List<Field>,
        val translationKeyField: Field,
        val boundKeysField: Field,
        val defaultKeysField: Field,
        val setBindMethod: Method,
        val setBindsMethod: Method,
        val setToDefaultMethod: Method,
        val modifiedKeyClass: Class<*>,
        val modifiedKeyCtor: Constructor<*>,
        val modifiedKeyKeyMethod: Method,
        val modifiedKeyModifiersMethod: Method,
        val writeConfigMethod: Method,
        val getCurrentModifiersMethod: Method,
        val maskFromCodeMethod: Method,
        val lastMouseXField: Field?,
        val lastMouseYField: Field?,
        val screenManagerKeyPressedMethod: Method?,
        val screenManagerMouseClickedMethod: Method?,
        val screenManagerMouseReleasedMethod: Method?
    )

    @Volatile
    private var handlesInitAttempted = false

    @Volatile
    private var cachedHandles: EmiReflectionHandles? = null

    @Volatile
    private var cachedModDisplayName: String? = null

    override fun isAvailable(): Boolean {
        return runCatching { ModList.get().isLoaded(EMI_MOD_ID) }.getOrDefault(false)
    }

    private fun resolveModDisplayName(): String {
        cachedModDisplayName?.let { return it }
        val name = runCatching {
            ModList.get().getModContainerById(EMI_MOD_ID).orElse(null)?.modInfo?.displayName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: EMI_DISPLAY_NAME
        cachedModDisplayName = name
        return name
    }

    @Synchronized
    private fun getHandles(): EmiReflectionHandles? {
        if (!isAvailable()) return null
        if (handlesInitAttempted) return cachedHandles
        handlesInitAttempted = true

        cachedHandles = runCatching {
            val emiConfigClass = Class.forName("dev.emi.emi.config.EmiConfig")
            val emiBindClass = Class.forName("dev.emi.emi.input.EmiBind")
            val modifiedKeyClass = Class.forName("dev.emi.emi.input.EmiBind\$ModifiedKey")
            val emiInputClass = Class.forName("dev.emi.emi.input.EmiInput")
            val emiScreenManagerClass = runCatching { Class.forName("dev.emi.emi.screen.EmiScreenManager") }.getOrNull()

            val controlMask = runCatching { emiInputClass.getField("CONTROL_MASK").getInt(null) }.getOrDefault(1)
            val altMask = runCatching { emiInputClass.getField("ALT_MASK").getInt(null) }.getOrDefault(2)
            val shiftMask = runCatching { emiInputClass.getField("SHIFT_MASK").getInt(null) }.getOrDefault(4)

            val bindFields = emiConfigClass.fields.filter { field ->
                Modifier.isStatic(field.modifiers) && emiBindClass.isAssignableFrom(field.type)
            }

            val translationKeyField = emiBindClass.getField("translationKey")
            val boundKeysField = emiBindClass.getField("boundKeys")
            val defaultKeysField = emiBindClass.getField("defaultKeys")
            val setBindMethod = emiBindClass.getMethod("setBind", Int::class.javaPrimitiveType, modifiedKeyClass)
            val modifiedKeyArrayClass = JReflectArray.newInstance(modifiedKeyClass, 0).javaClass
            val setBindsMethod = emiBindClass.getMethod("setBinds", modifiedKeyArrayClass)
            val setToDefaultMethod = emiBindClass.getMethod("setToDefault")

            val modifiedKeyCtor = modifiedKeyClass.getConstructor(
                InputConstants.Key::class.java,
                Int::class.javaPrimitiveType
            )
            val modifiedKeyKeyMethod = modifiedKeyClass.getMethod("key")
            val modifiedKeyModifiersMethod = modifiedKeyClass.getMethod("modifiers")

            val writeConfigMethod = emiConfigClass.getMethod("writeConfig")
            val getCurrentModifiersMethod = emiInputClass.getMethod("getCurrentModifiers")
            val maskFromCodeMethod = emiInputClass.getMethod("maskFromCode", Int::class.javaPrimitiveType)

            val lastMouseXField = runCatching { emiScreenManagerClass?.getField("lastMouseX") }.getOrNull()
            val lastMouseYField = runCatching { emiScreenManagerClass?.getField("lastMouseY") }.getOrNull()
            val smKeyPressed = runCatching {
                emiScreenManagerClass?.getMethod(
                    "keyPressed",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()
            val smMouseClicked = runCatching {
                emiScreenManagerClass?.getMethod(
                    "mouseClicked",
                    Double::class.javaPrimitiveType,
                    Double::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()
            val smMouseReleased = runCatching {
                emiScreenManagerClass?.getMethod(
                    "mouseReleased",
                    Double::class.javaPrimitiveType,
                    Double::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()

            EmiReflectionHandles(
                controlMask = controlMask,
                altMask = altMask,
                shiftMask = shiftMask,
                bindFields = bindFields,
                translationKeyField = translationKeyField,
                boundKeysField = boundKeysField,
                defaultKeysField = defaultKeysField,
                setBindMethod = setBindMethod,
                setBindsMethod = setBindsMethod,
                setToDefaultMethod = setToDefaultMethod,
                modifiedKeyClass = modifiedKeyClass,
                modifiedKeyCtor = modifiedKeyCtor,
                modifiedKeyKeyMethod = modifiedKeyKeyMethod,
                modifiedKeyModifiersMethod = modifiedKeyModifiersMethod,
                writeConfigMethod = writeConfigMethod,
                getCurrentModifiersMethod = getCurrentModifiersMethod,
                maskFromCodeMethod = maskFromCodeMethod,
                lastMouseXField = lastMouseXField,
                lastMouseYField = lastMouseYField,
                screenManagerKeyPressedMethod = smKeyPressed,
                screenManagerMouseClickedMethod = smMouseClicked,
                screenManagerMouseReleasedMethod = smMouseReleased
            )
        }.onFailure { err ->
            EasyKeybind.LOGGER.warn("Failed to initialize EMI soft-dependency reflection handles; EMI keybinds disabled.", err)
        }.getOrNull()

        return cachedHandles
    }

    private fun resolveBindInstances(handles: EmiReflectionHandles): Map<String, Any> {
        val result = LinkedHashMap<String, Any>(handles.bindFields.size)
        for (field in handles.bindFields) {
            val bindObj = runCatching { field.get(null) }.getOrNull() ?: continue
            val id = runCatching { handles.translationKeyField.get(bindObj) as? String }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: continue
            result.putIfAbsent(id, bindObj)
        }
        return result
    }

    private fun extractKeyAndMod(
        handles: EmiReflectionHandles,
        modifiedKey: Any?
    ): Pair<InputConstants.Key, KeyModifierType> {
        if (modifiedKey == null) return InputConstants.UNKNOWN to KeyModifierType.NONE
        val key = runCatching {
            handles.modifiedKeyKeyMethod.invoke(modifiedKey) as? InputConstants.Key
        }.getOrNull() ?: InputConstants.UNKNOWN
        if (key == InputConstants.UNKNOWN || key.value < 0) {
            return InputConstants.UNKNOWN to KeyModifierType.NONE
        }
        val mask = runCatching {
            handles.modifiedKeyModifiersMethod.invoke(modifiedKey) as? Int
        }.getOrNull() ?: 0
        return key to emiMaskToStandardModifier(handles, mask)
    }

    private fun emiMaskToStandardModifier(handles: EmiReflectionHandles, mask: Int): KeyModifierType {
        return when {
            (mask and handles.controlMask) != 0 -> KeyModifierType.CONTROL
            (mask and handles.shiftMask) != 0 -> KeyModifierType.SHIFT
            (mask and handles.altMask) != 0 -> KeyModifierType.ALT
            else -> KeyModifierType.NONE
        }
    }

    private fun standardModifierToEmiMask(handles: EmiReflectionHandles, modifier: KeyModifierType): Int {
        return when (modifier) {
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> handles.controlMask
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> handles.shiftMask
            KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> handles.altMask
            KeyModifierType.NONE -> 0
        }
    }

    override fun readAllBinds(): List<ExternalBindEntry> {
        val handles = getHandles() ?: return emptyList()
        val displayName = resolveModDisplayName()
        val binds = resolveBindInstances(handles)
        if (binds.isEmpty()) return emptyList()

        val result = ArrayList<ExternalBindEntry>(binds.size)
        for ((id, bindObj) in binds) {
            val boundList = runCatching { handles.boundKeysField.get(bindObj) as? List<*> }.getOrNull()
            val defaultList = runCatching { handles.defaultKeysField.get(bindObj) as? List<*> }.getOrNull()
            val (key, stdMod) = extractKeyAndMod(handles, boundList?.firstOrNull())
            val (defKey, defStdMod) = extractKeyAndMod(handles, defaultList?.firstOrNull())

            result.add(
                ExternalBindEntry(
                    id = id,
                    categoryId = EMI_CATEGORY,
                    modId = EMI_MOD_ID,
                    modDisplayName = displayName,
                    key = key,
                    standardModifier = stdMod,
                    defaultKey = defKey,
                    defaultStandardModifier = defStdMod,
                    defaultContext = KeyContextType.GUI,
                    adapterId = adapterId
                )
            )
        }
        return result
    }

    override fun rebind(id: String, key: InputConstants.Key, modifier: KeyModifierType): Boolean {
        val handles = getHandles() ?: return false
        val bindObj = resolveBindInstances(handles)[id] ?: return false
        return runCatching {
            if (key == InputConstants.UNKNOWN || key.value < 0) {
                return@runCatching unbind(id, clearAllSlots = true)
            }
            val emiMask = standardModifierToEmiMask(handles, modifier)
            val modifiedKey = handles.modifiedKeyCtor.newInstance(key, emiMask)
            val currentList = handles.boundKeysField.get(bindObj) as? List<*>
            if (currentList == null || currentList.isEmpty()) {
                val arr = JReflectArray.newInstance(handles.modifiedKeyClass, 1)
                JReflectArray.set(arr, 0, modifiedKey)
                handles.setBindsMethod.invoke(bindObj, arr)
            } else {
                handles.setBindMethod.invoke(bindObj, 0, modifiedKey)
            }
            true
        }.getOrDefault(false)
    }

    override fun unbind(id: String, clearAllSlots: Boolean): Boolean {
        val handles = getHandles() ?: return false
        val bindObj = resolveBindInstances(handles)[id] ?: return false
        return runCatching {
            val unknownMk = handles.modifiedKeyCtor.newInstance(InputConstants.UNKNOWN, 0)
            if (clearAllSlots) {
                val arr = JReflectArray.newInstance(handles.modifiedKeyClass, 1)
                JReflectArray.set(arr, 0, unknownMk)
                handles.setBindsMethod.invoke(bindObj, arr)
            } else {
                val currentList = handles.boundKeysField.get(bindObj) as? List<*>
                if (currentList == null || currentList.isEmpty()) {
                    val arr = JReflectArray.newInstance(handles.modifiedKeyClass, 1)
                    JReflectArray.set(arr, 0, unknownMk)
                    handles.setBindsMethod.invoke(bindObj, arr)
                } else {
                    handles.setBindMethod.invoke(bindObj, 0, unknownMk)
                }
            }
            true
        }.getOrDefault(false)
    }

    override fun resetToDefault(id: String): Boolean {
        val handles = getHandles() ?: return false
        val bindObj = resolveBindInstances(handles)[id] ?: return false
        return runCatching {
            handles.setToDefaultMethod.invoke(bindObj)
            true
        }.getOrDefault(false)
    }

    override fun saveConfig(): Boolean {
        val handles = getHandles() ?: return false
        return runCatching {
            handles.writeConfigMethod.invoke(null)
            true
        }.onFailure { err ->
            EasyKeybind.LOGGER.warn("Failed to persist EMI config via EmiConfig.writeConfig().", err)
        }.getOrDefault(false)
    }

    override fun dispatchInScreen(
        id: String,
        targetScreen: Screen,
        scaledMouseX: Double,
        scaledMouseY: Double,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        val handles = getHandles() ?: return false
        val allBinds = resolveBindInstances(handles)
        val targetBind = allBinds[id] ?: return false

        val currentList = runCatching { handles.boundKeysField.get(targetBind) as? List<*> }.getOrNull()
        val (primaryKey, _) = extractKeyAndMod(handles, currentList?.firstOrNull())
        val fallbackKey = KeyConflictResolver.bridge.toInputKey(physicalKey)
        val dispatchKey = if (primaryKey != InputConstants.UNKNOWN && primaryKey.value >= 0) {
            primaryKey
        } else {
            fallbackKey
        }
        if (dispatchKey == InputConstants.UNKNOWN || dispatchKey.value < 0) return false

        val mc = Minecraft.getInstance()
        val isMouse = dispatchKey.type == InputConstants.Type.MOUSE
        val keyCode = when {
            isMouse -> GLFW.GLFW_KEY_UNKNOWN
            dispatchKey.type == InputConstants.Type.KEYSYM -> dispatchKey.value
            physicalKey.type == KeyInputType.KEYBOARD && !physicalKey.isUnknown -> physicalKey.value
            else -> GLFW.GLFW_KEY_UNKNOWN
        }
        val effectiveScanCode = when {
            isMouse -> 0
            dispatchKey.type == InputConstants.Type.SCANCODE -> dispatchKey.value
            scanCode != 0 && dispatchKey == fallbackKey -> scanCode
            physicalKey.type == KeyInputType.SCANCODE && !physicalKey.isUnknown -> physicalKey.value
            keyCode != GLFW.GLFW_KEY_UNKNOWN -> GLFW.glfwGetKeyScancode(keyCode).coerceAtLeast(0)
            else -> 0
        }
        if (!isMouse && keyCode == GLFW.GLFW_KEY_UNKNOWN && effectiveScanCode <= 0) return false

        // Save all boundKeys lists so ONLY targetBind matches during dispatch
        val savedBoundLists = IdentityHashMapCompat<Any, Any?>(allBinds.size)
        for (bindObj in allBinds.values) {
            savedBoundLists[bindObj] = runCatching { handles.boundKeysField.get(bindObj) }.getOrNull()
        }

        val success = runCatching {
            val currentEmiMods = handles.getCurrentModifiersMethod.invoke(null) as? Int ?: 0
            val selfMask = if (dispatchKey.type == InputConstants.Type.KEYSYM) {
                handles.maskFromCodeMethod.invoke(null, dispatchKey.value) as? Int ?: 0
            } else {
                0
            }
            val tempMk = handles.modifiedKeyCtor.newInstance(dispatchKey, currentEmiMods xor selfMask)

            // Sync EMI hovered mouse coordinates before running EmiScreenManager handlers
            runCatching {
                handles.lastMouseXField?.setInt(null, scaledMouseX.roundToInt())
                handles.lastMouseYField?.setInt(null, scaledMouseY.roundToInt())
            }

            for (bindObj in allBinds.values) {
                if (bindObj === targetBind) {
                    handles.boundKeysField.set(bindObj, listOf(tempMk))
                } else {
                    handles.boundKeysField.set(bindObj, emptyList<Any>())
                }
            }

            if (isMouse) {
                val button = dispatchKey.value
                var handled = false
                Screen.wrapScreenError({
                    targetScreen.afterMouseAction()
                    handled = ClientHooks.onScreenMouseClickedPre(targetScreen, scaledMouseX, scaledMouseY, button)
                    if (!handled && targetScreen is AbstractContainerScreen<*> && handles.screenManagerMouseClickedMethod != null) {
                        handled = handles.screenManagerMouseClickedMethod.invoke(null, scaledMouseX, scaledMouseY, button) as? Boolean ?: false
                    }
                    if (!handled) {
                        handled = targetScreen.mouseClicked(scaledMouseX, scaledMouseY, button)
                    }
                    if (!handled && targetScreen !is AbstractContainerScreen<*> && handles.screenManagerMouseClickedMethod != null) {
                        handled = handles.screenManagerMouseClickedMethod.invoke(null, scaledMouseX, scaledMouseY, button) as? Boolean ?: false
                    }
                    if (!handled) {
                        ClientHooks.onScreenMouseClickedPost(targetScreen, scaledMouseX, scaledMouseY, button, false)
                    }
                }, "mouseClicked event handler", targetScreen.javaClass.canonicalName)
                if (mc.screen === targetScreen) {
                    Screen.wrapScreenError({
                        var relHandled = ClientHooks.onScreenMouseReleasedPre(targetScreen, scaledMouseX, scaledMouseY, button)
                        if (!relHandled && targetScreen is AbstractContainerScreen<*> && handles.screenManagerMouseReleasedMethod != null) {
                            relHandled = handles.screenManagerMouseReleasedMethod.invoke(null, scaledMouseX, scaledMouseY, button) as? Boolean ?: false
                        }
                        if (!relHandled) {
                            relHandled = targetScreen.mouseReleased(scaledMouseX, scaledMouseY, button)
                        }
                        if (!relHandled) {
                            ClientHooks.onScreenMouseReleasedPost(targetScreen, scaledMouseX, scaledMouseY, button, false)
                        }
                    }, "mouseReleased event handler", targetScreen.javaClass.canonicalName)
                }
            } else {
                var handled = false
                Screen.wrapScreenError({
                    targetScreen.afterKeyboardAction()
                    handled = ClientHooks.onScreenKeyPressedPre(targetScreen, keyCode, effectiveScanCode, modifiers)
                    if (!handled && targetScreen is AbstractContainerScreen<*> && handles.screenManagerKeyPressedMethod != null) {
                        handled = handles.screenManagerKeyPressedMethod.invoke(null, keyCode, effectiveScanCode, modifiers) as? Boolean ?: false
                    }
                    if (!handled) {
                        handled = targetScreen.keyPressed(keyCode, effectiveScanCode, modifiers)
                    }
                    if (!handled && targetScreen !is AbstractContainerScreen<*> && handles.screenManagerKeyPressedMethod != null) {
                        handled = handles.screenManagerKeyPressedMethod.invoke(null, keyCode, effectiveScanCode, modifiers) as? Boolean ?: false
                    }
                    if (!handled) {
                        ClientHooks.onScreenKeyPressedPost(targetScreen, keyCode, effectiveScanCode, modifiers)
                    }
                }, "keyPressed event handler", targetScreen.javaClass.canonicalName)
                if (mc.screen === targetScreen) {
                    Screen.wrapScreenError({
                        var relHandled = ClientHooks.onScreenKeyReleasedPre(targetScreen, keyCode, effectiveScanCode, modifiers)
                        if (!relHandled) {
                            relHandled = targetScreen.keyReleased(keyCode, effectiveScanCode, modifiers)
                        }
                        if (!relHandled) {
                            ClientHooks.onScreenKeyReleasedPost(targetScreen, keyCode, effectiveScanCode, modifiers)
                        }
                    }, "keyReleased event handler", targetScreen.javaClass.canonicalName)
                }
            }
            true
        }.onFailure { err ->
            EasyKeybind.LOGGER.warn("Failed to dispatch EMI bind '$id' in screen ${targetScreen.javaClass.simpleName}.", err)
        }.getOrDefault(false)

        for ((bindObj, origList) in savedBoundLists.entries) {
            runCatching { handles.boundKeysField.set(bindObj, origList) }
        }
        return success
    }

    private class IdentityHashMapCompat<K : Any, V>(expectedSize: Int) {
        val map = java.util.IdentityHashMap<K, V>(expectedSize)
        operator fun set(key: K, value: V) {
            map[key] = value
        }
        val entries: Set<Map.Entry<K, V>>
            get() = map.entries
    }
}
