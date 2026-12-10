package org.ian.easykeybind.platform

import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.neoforged.fml.ModList
import java.lang.reflect.Method
import java.util.Optional

/**
 * Safe reflection-based integration with Curios API (NeoForge 1.21.1).
 * Never requires Curios at compile-time or runtime; degrades cleanly to an empty list when absent.
 */
object CuriosSoftCompat {

    private var initialized = false
    private var available = false
    private var getCuriosInventoryMethod: Method? = null
    private var getEquippedCuriosMethod: Method? = null
    private var getSlotsMethod: Method? = null
    private var getStackInSlotMethod: Method? = null

    private fun ensureInitialized() {
        if (initialized) return
        initialized = true
        if (!ModList.get().isLoaded("curios")) {
            available = false
            return
        }
        runCatching {
            val apiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi")
            val getInv = apiClass.getMethod("getCuriosInventory", LivingEntity::class.java)
            val handlerClass = Class.forName("top.theillusivec4.curios.api.type.capability.ICuriosItemHandler")
            val getEquipped = handlerClass.getMethod("getEquippedCurios")
            val itemHandlerClass = Class.forName("net.neoforged.neoforge.items.IItemHandler")
            val getSlots = itemHandlerClass.getMethod("getSlots")
            val getStack = itemHandlerClass.getMethod("getStackInSlot", Int::class.javaPrimitiveType)

            getCuriosInventoryMethod = getInv
            getEquippedCuriosMethod = getEquipped
            getSlotsMethod = getSlots
            getStackInSlotMethod = getStack
            available = true
        }.onFailure {
            available = false
        }
    }

    fun getEquippedCuriosStacks(entity: LivingEntity): List<ItemStack> {
        ensureInitialized()
        if (!available) return emptyList()
        val getInv = getCuriosInventoryMethod ?: return emptyList()
        val getEquipped = getEquippedCuriosMethod ?: return emptyList()
        val getSlots = getSlotsMethod ?: return emptyList()
        val getStack = getStackInSlotMethod ?: return emptyList()

        return runCatching {
            val opt = getInv.invoke(null, entity) as? Optional<*> ?: return emptyList()
            if (!opt.isPresent) return emptyList()
            val handler = opt.get() ?: return emptyList()
            val equipped = getEquipped.invoke(handler) ?: return emptyList()
            val slots = (getSlots.invoke(equipped) as? Int) ?: 0
            if (slots <= 0) return emptyList()
            val stacks = ArrayList<ItemStack>(slots)
            for (i in 0 until slots) {
                val stack = getStack.invoke(equipped, i) as? ItemStack
                if (stack != null && !stack.isEmpty) {
                    stacks += stack
                }
            }
            stacks
        }.getOrDefault(emptyList())
    }
}
