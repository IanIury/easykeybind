package org.ian.easykeybind.platform

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.PathfinderMob
import net.minecraft.world.entity.animal.horse.AbstractHorse
import net.minecraft.world.entity.TamableAnimal
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.vehicle.AbstractMinecartContainer
import net.minecraft.world.entity.vehicle.Boat
import net.minecraft.world.item.trading.Merchant
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.fml.ModList
import org.ian.easykeybind.core.conflict.TargetMatcher
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.ScreenDescriptor
import java.util.concurrent.ConcurrentHashMap

object SmartRuleRegistryHelper {

    private val blockInteractableClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val entityInteractableClassCache = ConcurrentHashMap<Class<*>, Boolean>()

    @Volatile
    private var lastLevelRef: ClientLevel? = null

    @Volatile
    private var cachedItemTags: List<String> = emptyList()

    @Volatile
    private var cachedBlockTags: List<String> = emptyList()

    @Volatile
    private var cachedEntityTags: List<String> = emptyList()

    @Volatile
    private var cachedItemTagSet: Set<String> = emptySet()

    @Volatile
    private var cachedBlockTagSet: Set<String> = emptySet()

    @Volatile
    private var cachedEntityTagSet: Set<String> = emptySet()

    val loadedNamespaces: Set<String> by lazy {
        val set = LinkedHashSet<String>()
        set += "minecraft"
        ModList.get().mods.forEach { info ->
            val id = info.modId.trim().lowercase()
            if (id.isNotEmpty()) set += id
        }
        set
    }

    private val sortedModTokens: List<String> by lazy {
        loadedNamespaces
            .filter { it != "minecraft" }
            .sorted()
            .map { "#$it" }
    }

    private val itemIds: List<String> by lazy {
        BuiltInRegistries.ITEM.keySet().map { it.toString().lowercase() }.sorted()
    }

    private val blockIds: List<String> by lazy {
        BuiltInRegistries.BLOCK.keySet().map { it.toString().lowercase() }.sorted()
    }

    private val entityIds: List<String> by lazy {
        BuiltInRegistries.ENTITY_TYPE.keySet().map { it.toString().lowercase() }.sorted()
    }

    private val effectIds: List<String> by lazy {
        BuiltInRegistries.MOB_EFFECT.keySet().map { it.toString().lowercase() }.sorted()
    }

    private val commonVanillaScreens: List<String> = listOf(
        "InventoryScreen",
        "CreativeModeInventoryScreen",
        "CraftingScreen",
        "ContainerScreen",
        "FurnaceScreen",
        "BlastFurnaceScreen",
        "SmokerScreen",
        "EnchantmentScreen",
        "AnvilScreen",
        "GrindstoneScreen",
        "SmithingScreen",
        "StonecutterScreen",
        "LoomScreen",
        "CartographyTableScreen",
        "BrewingStandScreen",
        "BeaconScreen",
        "HopperScreen",
        "DispenserScreen",
        "MerchantScreen",
        "HorseInventoryScreen",
        "ShulkerBoxScreen",
        "ChatScreen",
        "PauseScreen"
    )

    private val screenIdentifierRegex = Regex("^[a-zA-Z_$][a-zA-Z0-9_$.]*$")

    fun isBlockInteractable(state: BlockState, level: Level, pos: BlockPos): Boolean {
        if (state.isAir) return false
        val hasMenu = runCatching { state.getMenuProvider(level, pos) != null }.getOrDefault(false)
        if (hasMenu) return true
        return blockInteractableClassCache.computeIfAbsent(state.block.javaClass) { blockClass ->
            var cls: Class<*>? = blockClass
            while (cls != null && cls != BlockBehaviour::class.java && cls != Object::class.java) {
                for (method in cls.declaredMethods) {
                    val name = method.name
                    val paramCount = method.parameterCount
                    if ((name == "useWithoutItem" && paramCount == 5) ||
                        (name == "useItemOn" && paramCount == 7) ||
                        (name == "getMenuProvider" && paramCount == 3)
                    ) {
                        return@computeIfAbsent true
                    }
                }
                cls = cls.superclass
            }
            false
        }
    }

    fun isEntityInteractable(entity: Entity): Boolean {
        if (!entity.isAlive) return false
        if (entity is Merchant ||
            entity is TamableAnimal ||
            entity is AbstractHorse ||
            entity is AbstractMinecartContainer ||
            entity is Boat ||
            entity is ArmorStand
        ) {
            return true
        }
        return entityInteractableClassCache.computeIfAbsent(entity.javaClass) { entityClass ->
            var cls: Class<*>? = entityClass
            while (
                cls != null &&
                cls != Entity::class.java &&
                cls != LivingEntity::class.java &&
                cls != PathfinderMob::class.java &&
                cls != Object::class.java
            ) {
                for (method in cls.declaredMethods) {
                    val name = method.name
                    val paramCount = method.parameterCount
                    if (cls != Mob::class.java && name == "interact" && paramCount == 2) {
                        return@computeIfAbsent true
                    }
                    if (name == "interactAt" && paramCount == 3) {
                        return@computeIfAbsent true
                    }
                    if (cls != Mob::class.java && name == "mobInteract" && paramCount == 2) {
                        return@computeIfAbsent true
                    }
                }
                cls = cls.superclass
            }
            false
        }
    }

    private fun ensureTagCachesCurrent() {
        val currentLevel = Minecraft.getInstance().level
        if (currentLevel !== lastLevelRef ||
            (currentLevel != null && cachedItemTags.isEmpty() && cachedBlockTags.isEmpty())
        ) {
            lastLevelRef = currentLevel
            val iTags = BuiltInRegistries.ITEM.getTagNames()
                .map { "#${it.location().toString().lowercase()}" }
                .sorted()
                .toList()
            val bTags = BuiltInRegistries.BLOCK.getTagNames()
                .map { "#${it.location().toString().lowercase()}" }
                .sorted()
                .toList()
            val eTags = BuiltInRegistries.ENTITY_TYPE.getTagNames()
                .map { "#${it.location().toString().lowercase()}" }
                .sorted()
                .toList()
            cachedItemTags = iTags
            cachedBlockTags = bTags
            cachedEntityTags = eTags
            cachedItemTagSet = iTags.toHashSet()
            cachedBlockTagSet = bTags.toHashSet()
            cachedEntityTagSet = eTags.toHashSet()
        }
    }

    fun isTargetValid(type: ConditionType, rawToken: String): Boolean {
        val token = rawToken.trim()
        if (token.isEmpty()) return false
        val lower = token.lowercase()

        if (type == ConditionType.PLAYER_STATE) {
            return TargetMatcher.isValidPlayerStateToken(lower)
        }

        if (lower == "#any" || lower == "#empty" || lower == "#vanilla") {
            return true
        }
        if (lower == "#interactable") {
            return type == ConditionType.BLOCK || type == ConditionType.ENTITY_TARGET_NEARBY
        }

        if (type == ConditionType.GUI_SCREEN) {
            if (lower.startsWith("#")) {
                val body = lower.removePrefix("#")
                return body.isNotEmpty() && ':' !in body && body in loadedNamespaces
            }
            return screenIdentifierRegex.matches(token)
        }

        if (lower.startsWith("#")) {
            val body = lower.removePrefix("#")
            if (body.isEmpty()) return false
            if (':' !in body) {
                return body in loadedNamespaces
            }
            if (type == ConditionType.EFFECTS) return false
            val colonIdx = body.indexOf(':')
            val ns = body.substring(0, colonIdx)
            val path = body.substring(colonIdx + 1)
            if (ns.isEmpty() || path.isEmpty()) return false
            if (ResourceLocation.tryParse(body) == null) return false

            ensureTagCachesCurrent()
            val tagSet = when (type) {
                ConditionType.HOLDING_ITEM, ConditionType.INVENTORY_CURIOS -> cachedItemTagSet
                ConditionType.BLOCK -> cachedBlockTagSet
                ConditionType.RIDING_ENTITY, ConditionType.ENTITY_TARGET_NEARBY -> cachedEntityTagSet
                ConditionType.EFFECTS, ConditionType.GUI_SCREEN, ConditionType.PLAYER_STATE -> emptySet()
            }
            return if (tagSet.isNotEmpty()) {
                "#$body" in tagSet
            } else {
                ns in loadedNamespaces
            }
        }

        val fullId = if (':' in lower) lower else "minecraft:$lower"
        val rl = ResourceLocation.tryParse(fullId) ?: return false
        return when (type) {
            ConditionType.HOLDING_ITEM, ConditionType.INVENTORY_CURIOS -> containsKey(BuiltInRegistries.ITEM, rl)
            ConditionType.BLOCK -> containsKey(BuiltInRegistries.BLOCK, rl)
            ConditionType.RIDING_ENTITY, ConditionType.ENTITY_TARGET_NEARBY -> containsKey(BuiltInRegistries.ENTITY_TYPE, rl)
            ConditionType.EFFECTS -> containsKey(BuiltInRegistries.MOB_EFFECT, rl)
            ConditionType.GUI_SCREEN -> true
            ConditionType.PLAYER_STATE -> false
        }
    }

    private fun <T> containsKey(registry: Registry<T>, rl: ResourceLocation): Boolean {
        return registry.containsKey(rl)
    }

    fun suggestTargets(
        type: ConditionType,
        query: String,
        recentScreens: List<ScreenDescriptor>,
        limit: Int = 50
    ): List<String> {
        if (type == ConditionType.PLAYER_STATE) {
            return suggestPlayerStateTargets(query, limit)
        }

        ensureTagCachesCurrent()
        val wildcards = buildList {
            add("#any")
            add("#empty")
            if (type == ConditionType.BLOCK || type == ConditionType.ENTITY_TARGET_NEARBY) {
                add("#interactable")
            }
            add("#vanilla")
        }

        val tags: List<String>
        val ids: List<String>
        when (type) {
            ConditionType.HOLDING_ITEM, ConditionType.INVENTORY_CURIOS -> {
                tags = cachedItemTags
                ids = itemIds
            }
            ConditionType.BLOCK -> {
                tags = cachedBlockTags
                ids = blockIds
            }
            ConditionType.RIDING_ENTITY, ConditionType.ENTITY_TARGET_NEARBY -> {
                tags = cachedEntityTags
                ids = entityIds
            }
            ConditionType.EFFECTS -> {
                tags = emptyList()
                ids = effectIds
            }
            ConditionType.GUI_SCREEN -> {
                tags = emptyList()
                val screenCandidates = LinkedHashSet<String>()
                recentScreens.forEach { scr ->
                    if (scr.simpleName.isNotBlank()) screenCandidates += scr.simpleName
                }
                commonVanillaScreens.forEach { screenCandidates += it }
                ids = screenCandidates.toList()
            }
            ConditionType.PLAYER_STATE -> {
                tags = emptyList()
                ids = TargetMatcher.PLAYER_STATE_TOKENS
            }
        }

        val q = query.trim().lowercase()
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<String>()

        fun addIfNew(value: String): Boolean {
            val key = value.lowercase()
            if (seen.add(key)) {
                results += value
                if (results.size >= limit) return true
            }
            return false
        }

        if (q.isEmpty()) {
            for (w in wildcards) if (addIfNew(w)) return results
            for (m in sortedModTokens) if (addIfNew(m)) return results
            for (t in tags) if (addIfNew(t)) return results
            for (id in ids) if (addIfNew(id)) return results
            return results
        }

        val qNoHash = q.removePrefix("#")
        val wantsHashOnly = q.startsWith("#")

        // Tier 1: direct prefix match
        for (w in wildcards) {
            if (w.startsWith(q) && addIfNew(w)) return results
        }
        for (m in sortedModTokens) {
            if (m.startsWith(q) && addIfNew(m)) return results
        }
        for (t in tags) {
            if (t.startsWith(q) && addIfNew(t)) return results
        }
        if (!wantsHashOnly) {
            for (id in ids) {
                if (id.lowercase().startsWith(q) && addIfNew(id)) return results
            }
        }

        // Tier 2: path part after ':' starts with query (e.g. "sword" -> "minecraft:diamond_sword" / "#minecraft:swords")
        if (qNoHash.isNotEmpty()) {
            for (t in tags) {
                val path = t.substringAfter(':', "")
                if (path.startsWith(qNoHash) && addIfNew(t)) return results
            }
            if (!wantsHashOnly) {
                for (id in ids) {
                    val lowerId = id.lowercase()
                    val path = lowerId.substringAfter(':', lowerId)
                    if (path.startsWith(qNoHash) && addIfNew(id)) return results
                }
            }
        }

        // Tier 3: substring match
        for (w in wildcards) {
            if (q in w && addIfNew(w)) return results
        }
        for (m in sortedModTokens) {
            if (qNoHash in m && addIfNew(m)) return results
        }
        for (t in tags) {
            if (qNoHash in t && addIfNew(t)) return results
        }
        if (!wantsHashOnly) {
            for (id in ids) {
                if (q in id.lowercase() && addIfNew(id)) return results
            }
        }

        return results
    }

    private fun suggestPlayerStateTargets(query: String, limit: Int): List<String> {
        val wildcards = listOf("#any", "#empty")
        val tokens = TargetMatcher.PLAYER_STATE_TOKENS
        val q = query.trim().lowercase()
        val results = mutableListOf<String>()
        val seen = LinkedHashSet<String>()

        fun addIfNew(v: String): Boolean {
            if (seen.add(v)) {
                results += v
                if (results.size >= limit) return true
            }
            return false
        }

        if (q.isEmpty()) {
            for (t in tokens) if (addIfNew(t)) return results
            for (w in wildcards) if (addIfNew(w)) return results
            return results
        }

        for (w in wildcards) if (w.startsWith(q) && addIfNew(w)) return results
        for (t in tokens) if (t.startsWith(q) && addIfNew(t)) return results
        for (w in wildcards) if (q in w && addIfNew(w)) return results
        for (t in tokens) if (q in t && addIfNew(t)) return results
        return results
    }
}
