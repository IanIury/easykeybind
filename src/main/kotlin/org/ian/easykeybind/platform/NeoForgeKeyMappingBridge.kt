package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.gui.screens.options.controls.ControlsScreen
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.neoforged.neoforge.client.gui.ModListScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Pose
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.neoforged.fml.ModList
import net.neoforged.neoforge.client.settings.IKeyConflictContext
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.client.settings.KeyModifier
import org.ian.easykeybind.client.TextInputFocusDetector
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen
import org.ian.easykeybind.client.ui.ThemeTextureCache
import org.ian.easykeybind.client.ui.UiTheme
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.config.PresetDocumentDto
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.conflict.SmartRuleEvaluator
import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.BlockCheckMode
import org.ian.easykeybind.core.model.BlockDescriptor
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.EffectDescriptor
import org.ian.easykeybind.core.model.EntityCheckMode
import org.ian.easykeybind.core.model.EntityDescriptor
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.InventoryScope
import org.ian.easykeybind.core.model.ItemDescriptor
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.PlayerStateSnapshot
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.ScreenDescriptor
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.radial.ActionGroupResolver
import org.ian.easykeybind.core.theme.ResolvedUiThemeProfile
import org.ian.easykeybind.core.theme.ThemeCustomizationState
import org.ian.easykeybind.core.theme.UiThemeProfile
import org.lwjgl.glfw.GLFW
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

class NeoForgeKeyMappingBridge(
    private val configStore: KeybindConfigStore
) : KeybindPlatformBridge {

    private data class ModEntry(
        val modId: String,
        val displayName: String,
        val normalizedName: String
    )

    private val modOwnerCache = ConcurrentHashMap<String, Pair<String, String>>()
    private val screenModCache = ConcurrentHashMap<Class<*>, String>()
    private val ignoredGenericTokens = setOf(
        "key", "keys", "keybind", "keybinds", "keybinding", "keybindings",
        "category", "categories", "itemgroup", "gui", "desc", "description",
        "open", "toggle", "action", "misc", "general", "controls"
    )

    private val vanillaCategories = setOf(
        KeyMapping.CATEGORY_MOVEMENT,
        KeyMapping.CATEGORY_MISC,
        KeyMapping.CATEGORY_MULTIPLAYER,
        KeyMapping.CATEGORY_GAMEPLAY,
        KeyMapping.CATEGORY_INVENTORY,
        KeyMapping.CATEGORY_INTERFACE,
        KeyMapping.CATEGORY_CREATIVE
    )

    private val vanillaKeys = setOf(
        "key.forward", "key.back", "key.left", "key.right", "key.jump",
        "key.sneak", "key.sprint", "key.attack", "key.use", "key.drop",
        "key.inventory", "key.chat", "key.playerlist", "key.pickItem",
        "key.command", "key.screenshot", "key.togglePerspective",
        "key.smoothCamera", "key.fullscreen", "key.spectatorOutlines",
        "key.swapOffhand", "key.saveToolbarActivator", "key.loadToolbarActivator",
        "key.advancements", "key.socialInteractions", "key.quickActions"
    )

    private val loadedModsSorted: List<ModEntry> by lazy {
        ModList.get().mods
            .filter { it.modId != "minecraft" && it.modId != "neoforge" }
            .map { info ->
                ModEntry(
                    modId = info.modId.lowercase(),
                    displayName = info.displayName,
                    normalizedName = normalizeAlphaNum(info.displayName)
                )
            }
            .sortedByDescending { it.modId.length }
    }

    private val modFileUriToModId: Map<String, String> by lazy {
        val result = HashMap<String, String>()
        runCatching {
            for (modFile in ModList.get().modFiles) {
                val modId = modFile.mods.firstOrNull()?.modId?.lowercase() ?: continue
                val uri = runCatching { modFile.file.filePath.toUri().normalize().toString() }.getOrNull()
                if (uri != null) {
                    result[uri] = modId
                }
            }
        }
        result
    }

    private fun resolveEffectiveGameplayScreen(currentScreen: Screen?): Screen? {
        return when (currentScreen) {
            is RadialKeybindScreen -> currentScreen.getParentScreenOrNull()
            is SmartVisibilityRulesScreen,
            is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen,
            is org.ian.easykeybind.client.ui.FirstRunPresetOverlay -> null
            else -> currentScreen
        }
    }

    private data class RuleContextFetchFlags(
        var heldItems: Boolean = false,
        var inventory: Boolean = false,
        var curios: Boolean = false,
        var hoveredSlot: Boolean = false,
        var riding: Boolean = false,
        var screen: Boolean = false,
        var effects: Boolean = false,
        var lookedAtEntity: Boolean = false,
        var nearbyEntities: Boolean = false,
        var lookedAtBlock: Boolean = false,
        var standingBlock: Boolean = false,
        var nearbyBlocks: Boolean = false,
        var playerState: Boolean = false
    ) {
        fun collectFrom(rule: SmartRuleCondition) {
            if (rule.isEmpty) return
            for (group in rule.groups) {
                for (cond in group.conditions) {
                    when (cond.type) {
                        ConditionType.HOLDING_ITEM -> heldItems = true
                        ConditionType.INVENTORY_CURIOS -> when (cond.inventoryScope) {
                            InventoryScope.ANY_INVENTORY -> inventory = true
                            InventoryScope.CURIOS_EQUIPPED -> curios = true
                            InventoryScope.INVENTORY_AND_CURIOS -> {
                                inventory = true
                                curios = true
                            }
                            InventoryScope.HOVERED_SLOT_GUI -> hoveredSlot = true
                        }
                        ConditionType.RIDING_ENTITY -> riding = true
                        ConditionType.GUI_SCREEN -> screen = true
                        ConditionType.EFFECTS -> effects = true
                        ConditionType.ENTITY_TARGET_NEARBY -> when (cond.entityMode) {
                            EntityCheckMode.LOOKING_AT -> lookedAtEntity = true
                            EntityCheckMode.NEARBY -> nearbyEntities = true
                        }
                        ConditionType.BLOCK -> when (cond.blockMode) {
                            BlockCheckMode.LOOKING_AT -> lookedAtBlock = true
                            BlockCheckMode.STANDING_ON -> standingBlock = true
                            BlockCheckMode.NEARBY -> nearbyBlocks = true
                        }
                        ConditionType.PLAYER_STATE -> playerState = true
                    }
                }
            }
        }

        companion object {
            val FULL = RuleContextFetchFlags(
                heldItems = true,
                inventory = true,
                curios = true,
                hoveredSlot = true,
                riding = true,
                screen = true,
                effects = true,
                lookedAtEntity = true,
                nearbyEntities = true,
                lookedAtBlock = true,
                standingBlock = true,
                nearbyBlocks = true,
                playerState = true
            )
        }
    }

    fun computeRuleContextForIds(
        bindingIds: Iterable<String>,
        currentScreen: Screen?,
        includeGroupRules: Boolean = true
    ): PlayerRuleContext? {
        return computeRuleContextIfNeededByIds(bindingIds, currentScreen, includeGroupRules)
    }

    fun computeRuleContextForGroupRules(
        rules: Iterable<SmartRuleCondition>,
        currentScreen: Screen?
    ): PlayerRuleContext {
        val flags = RuleContextFetchFlags()
        var hasRule = false
        for (rule in rules) {
            if (rule.isEmpty) continue
            hasRule = true
            flags.collectFrom(rule)
        }
        return if (hasRule) getCurrentRuleContext(currentScreen, flags) else PlayerRuleContext(isScreenOpen = resolveEffectiveGameplayScreen(currentScreen) != null)
    }

    private fun computeRuleContextIfNeededByIds(
        bindingIds: Iterable<String>,
        currentScreen: Screen?,
        includeGroupRules: Boolean = true
    ): PlayerRuleContext? {
        if (!configStore.isSmartRulesEnabled()) return null
        var hasRule = false
        val flags = RuleContextFetchFlags()
        for (id in bindingIds) {
            val rule = configStore.getSmartRule(id)?.takeUnless { it.isEmpty } ?: continue
            hasRule = true
            flags.collectFrom(rule)
        }
        if (includeGroupRules) {
            for ((_, rule) in configStore.getGroupSmartRulesSnapshot()) {
                if (rule.isEmpty) continue
                hasRule = true
                flags.collectFrom(rule)
            }
        }
        return if (hasRule) getCurrentRuleContext(currentScreen, flags) else null
    }

    override fun snapshotAllBindings(): List<KeyBindingSnapshot> {
        val mc = Minecraft.getInstance()
        val effectiveScreen = resolveEffectiveGameplayScreen(mc.screen)
        ExternalBindRegistry.invalidateAndRebuild()
        val mappings = mc.options.keyMappings
        val mappingIds = HashSet<String>(mappings.size)
        for (m in mappings) {
            mappingIds.add(m.name)
        }
        val externalEntries = ExternalBindRegistry.getAll().filter { it.id !in mappingIds }
        val allIds = ArrayList<String>(mappings.size + externalEntries.size)
        for (m in mappings) allIds.add(m.name)
        for (e in externalEntries) allIds.add(e.id)

        val ruleContext = computeRuleContextIfNeededByIds(allIds, effectiveScreen)
        val result = ArrayList<KeyBindingSnapshot>(allIds.size)
        for (m in mappings) {
            result.add(toSnapshot(m, effectiveScreen, ruleContext))
        }
        for (e in externalEntries) {
            result.add(toSnapshot(e, effectiveScreen, ruleContext))
        }
        return result
    }

    override fun currentKnownBindingIds(): Set<String> {
        val mappings = Minecraft.getInstance().options.keyMappings
        val external = ExternalBindRegistry.getAll()
        val ids = HashSet<String>(mappings.size + external.size)
        for (m in mappings) ids.add(m.name)
        for (e in external) ids.add(e.id)
        return ids
    }

    override fun getDiscoveredMouseButtons(): Set<Int> {
        return KeyConflictResolver.getDiscoveredMouseButtons()
    }

    fun snapshotBindingsForKey(
        inputKey: InputConstants.Key,
        currentScreen: Screen? = Minecraft.getInstance().screen
    ): List<KeyBindingSnapshot> {
        val mappings = KeyBindingIndex.getByKey(inputKey)
        val externalEntries = ExternalBindRegistry.getByKey(inputKey)
        if (mappings.isEmpty() && externalEntries.isEmpty()) return emptyList()

        val effectiveScreen = resolveEffectiveGameplayScreen(currentScreen)
        val mappingIds = HashSet<String>(mappings.size)
        val allIds = ArrayList<String>(mappings.size + externalEntries.size)
        for (m in mappings) {
            mappingIds.add(m.name)
            allIds.add(m.name)
        }
        val filteredExternal = externalEntries.filter { it.id !in mappingIds }
        for (e in filteredExternal) {
            allIds.add(e.id)
        }

        val ruleContext = computeRuleContextIfNeededByIds(allIds, effectiveScreen)
        val result = ArrayList<KeyBindingSnapshot>(allIds.size)
        for (m in mappings) {
            result.add(toSnapshot(m, effectiveScreen, ruleContext))
        }
        for (e in filteredExternal) {
            result.add(toSnapshot(e, effectiveScreen, ruleContext))
        }
        return result
    }

    override fun getRecentScreens(): List<ScreenDescriptor> {
        return RecentScreenTracker.getRecent()
    }

    fun describeScreen(screen: Screen?): ScreenDescriptor? {
        if (screen == null) return null
        val cls = screen.javaClass
        val modId = screenModCache.computeIfAbsent(cls) { resolveScreenModId(it) }
        return ScreenDescriptor(
            className = cls.name,
            simpleName = cls.simpleName.ifBlank { cls.name.substringAfterLast('.') },
            modId = modId
        )
    }

    private fun resolveScreenModId(cls: Class<*>): String {
        val clsName = cls.name
        if (clsName.startsWith("net.minecraft.") || clsName.startsWith("com.mojang.")) {
            return "minecraft"
        }
        val codeSourceUri = runCatching {
            cls.protectionDomain?.codeSource?.location?.toURI()?.normalize()?.toString()
        }.getOrNull()
        if (codeSourceUri != null) {
            modFileUriToModId[codeSourceUri]?.let { return it }
            val trimmed = codeSourceUri.removeSuffix("/")
            modFileUriToModId[trimmed]?.let { return it }
            for ((uri, modId) in modFileUriToModId) {
                if (trimmed.equals(uri.removeSuffix("/"), ignoreCase = true)) {
                    return modId
                }
            }
        }
        val pkgTokens = clsName.lowercase().split('.', '$', '_')
            .filter { it.length >= 2 && it !in ignoredGenericTokens }
        for (mod in loadedModsSorted) {
            if (mod.modId in pkgTokens) {
                return mod.modId
            }
        }
        val normCls = normalizeAlphaNum(clsName)
        for (mod in loadedModsSorted) {
            val normId = normalizeAlphaNum(mod.modId)
            if (normId.length >= 3 && normCls.contains(normId)) {
                return mod.modId
            }
        }
        return "unknown"
    }

    override fun getCurrentRuleContext(): PlayerRuleContext {
        return getCurrentRuleContext(Minecraft.getInstance().screen, RuleContextFetchFlags.FULL)
    }

    fun getCurrentRuleContext(
        currentScreen: Screen?,
        includeNearbyBlocks: Boolean = true
    ): PlayerRuleContext {
        val flags = if (includeNearbyBlocks) {
            RuleContextFetchFlags.FULL
        } else {
            RuleContextFetchFlags.FULL.copy(nearbyBlocks = false)
        }
        return getCurrentRuleContext(currentScreen, flags)
    }

    private fun getCurrentRuleContext(
        currentScreen: Screen?,
        flags: RuleContextFetchFlags
    ): PlayerRuleContext {
        val mc = Minecraft.getInstance()
        val effectiveScreen = resolveEffectiveGameplayScreen(currentScreen)
        val isScreenOpen = effectiveScreen != null
        val player = mc.player
        val level = mc.level

        fun describeItem(stack: ItemStack): ItemDescriptor? {
            if (stack.isEmpty) return null
            val itemKey = BuiltInRegistries.ITEM.getKey(stack.item)
            val modId = itemKey.namespace.lowercase()
            val tags = HashSet<String>()
            stack.tags.forEach { tagKey ->
                tags.add(tagKey.location().toString().lowercase())
            }
            return ItemDescriptor(
                itemId = itemKey.toString().lowercase(),
                modId = modId,
                tags = tags
            )
        }

        fun describeEntity(entity: Entity, distance: Double = 0.0): EntityDescriptor {
            val entityKey = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)
            val tags = HashSet<String>()
            runCatching {
                BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(entity.type).tags().forEach { tagKey ->
                    tags.add(tagKey.location().toString().lowercase())
                }
            }
            return EntityDescriptor(
                entityId = entityKey.toString().lowercase(),
                modId = entityKey.namespace.lowercase(),
                tags = tags,
                distance = distance,
                isInteractable = SmartRuleRegistryHelper.isEntityInteractable(entity)
            )
        }

        fun describeBlock(
            state: BlockState,
            world: Level,
            pos: BlockPos,
            distance: Double = 0.0
        ): BlockDescriptor {
            if (state.isAir) {
                return BlockDescriptor(
                    blockId = "minecraft:air",
                    modId = "minecraft",
                    tags = emptySet(),
                    isAir = true,
                    isInteractable = false,
                    distance = distance
                )
            }
            val blockKey = BuiltInRegistries.BLOCK.getKey(state.block)
            val tags = HashSet<String>()
            state.tags.forEach { tagKey ->
                tags.add(tagKey.location().toString().lowercase())
            }
            return BlockDescriptor(
                blockId = blockKey.toString().lowercase(),
                modId = blockKey.namespace.lowercase(),
                tags = tags,
                isAir = false,
                isInteractable = SmartRuleRegistryHelper.isBlockInteractable(state, world, pos),
                distance = distance
            )
        }

        val mainHandItem = if (flags.heldItems) player?.mainHandItem?.let(::describeItem) else null
        val offHandItem = if (flags.heldItems) player?.offhandItem?.let(::describeItem) else null

        val inventoryItems = if (flags.inventory && player != null) {
            ArrayList<ItemDescriptor>().also { list ->
                val seenInv = HashSet<String>()
                fun addInv(stack: ItemStack) {
                    val desc = describeItem(stack) ?: return
                    if (seenInv.add(desc.itemId)) list += desc
                }
                for (stack in player.inventory.items) addInv(stack)
                for (stack in player.inventory.armor) addInv(stack)
                for (stack in player.inventory.offhand) addInv(stack)
            }
        } else {
            emptyList()
        }

        val curiosItems = if (flags.curios && player != null) {
            ArrayList<ItemDescriptor>().also { list ->
                val seenCurios = HashSet<String>()
                fun addCurio(stack: ItemStack) {
                    val desc = describeItem(stack) ?: return
                    if (seenCurios.add(desc.itemId)) list += desc
                }
                for (stack in CuriosSoftCompat.getEquippedCuriosStacks(player)) addCurio(stack)
                for (stack in player.inventory.armor) addCurio(stack)
                for (stack in player.inventory.offhand) addCurio(stack)
            }
        } else {
            emptyList()
        }

        val hoveredSlotItem = if (flags.hoveredSlot) {
            (effectiveScreen as? AbstractContainerScreen<*>)?.slotUnderMouse?.let { slot ->
                if (slot.hasItem()) describeItem(slot.item) else null
            }
        } else {
            null
        }

        val ridingEntity = if (flags.riding) {
            player?.vehicle?.let { vehicle -> describeEntity(vehicle, 0.0) }
        } else {
            null
        }

        val screenDescriptor = if (flags.screen) describeScreen(effectiveScreen) else null

        val activeEffects = if (flags.effects && player != null) {
            player.activeEffects.mapNotNull { inst ->
                val loc = inst.effect.unwrapKey().orElse(null)?.location()
                    ?: BuiltInRegistries.MOB_EFFECT.getKey(inst.effect.value())
                    ?: return@mapNotNull null
                EffectDescriptor(
                    effectId = loc.toString().lowercase(),
                    modId = loc.namespace.lowercase()
                )
            }
        } else {
            emptyList()
        }

        val lookedAtEntity = if (flags.lookedAtEntity) {
            (mc.crosshairPickEntity ?: (mc.hitResult as? EntityHitResult)?.entity)
                ?.takeIf { it !== player }
                ?.let { entity ->
                    val dist = player?.distanceTo(entity)?.toDouble() ?: 0.0
                    describeEntity(entity, dist)
                }
        } else {
            null
        }

        val nearbyEntities = if (flags.nearbyEntities && player != null && level != null) {
            level.getEntities(player, player.boundingBox.inflate(32.0))
                .mapNotNull { entity ->
                    if (entity === player || !entity.isAlive) return@mapNotNull null
                    describeEntity(entity, player.distanceTo(entity).toDouble())
                }
        } else {
            emptyList()
        }

        val lookedAtBlock = if (flags.lookedAtBlock && level != null) {
            val hit = mc.hitResult
            if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) {
                val state = level.getBlockState(hit.blockPos)
                val dist = player?.eyePosition?.distanceTo(hit.location) ?: 0.0
                describeBlock(state, level, hit.blockPos, dist)
            } else {
                null
            }
        } else {
            null
        }

        val standingOnBlock = if (flags.standingBlock && player != null && level != null) {
            val primaryPos = BlockPos.containing(player.x, player.boundingBox.minY - 0.1, player.z)
            val primaryState = level.getBlockState(primaryPos)
            if (!primaryState.isAir) {
                describeBlock(primaryState, level, primaryPos, 0.0)
            } else {
                val fallbackPos = player.blockPosition().below()
                val fallbackState = level.getBlockState(fallbackPos)
                describeBlock(fallbackState, level, fallbackPos, 0.0)
            }
        } else {
            null
        }

        val nearbyBlocks = if (flags.nearbyBlocks && player != null && level != null) {
            val center = player.blockPosition()
            val radius = 16
            val minPos = center.offset(-radius, -radius, -radius)
            val maxPos = center.offset(radius, radius, radius)
            val bestByBlock = HashMap<String, BlockDescriptor>()
            val px = player.x
            val py = player.y + player.eyeHeight * 0.5
            val pz = player.z
            val maxDistSq = 16.0 * 16.0
            for (pos in BlockPos.betweenClosed(minPos, maxPos)) {
                val state = level.getBlockState(pos)
                if (state.isAir) continue
                val dx = (pos.x + 0.5) - px
                val dy = (pos.y + 0.5) - py
                val dz = (pos.z + 0.5) - pz
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq > maxDistSq) continue
                val dist = sqrt(distSq)
                val blockKey = BuiltInRegistries.BLOCK.getKey(state.block)
                val interactable = SmartRuleRegistryHelper.isBlockInteractable(state, level, pos)
                val mapKey = "${blockKey}#${if (interactable) '1' else '0'}"
                val prev = bestByBlock[mapKey]
                if (prev == null || dist < prev.distance) {
                    val tags = if (prev != null) {
                        prev.tags
                    } else {
                        HashSet<String>().also { set ->
                            state.tags.forEach { t -> set.add(t.location().toString().lowercase()) }
                        }
                    }
                    bestByBlock[mapKey] = BlockDescriptor(
                        blockId = blockKey.toString().lowercase(),
                        modId = blockKey.namespace.lowercase(),
                        tags = tags,
                        isAir = false,
                        isInteractable = interactable,
                        distance = dist
                    )
                }
            }
            bestByBlock.values.toList()
        } else {
            emptyList()
        }

        val playerState = if (flags.playerState && player != null) {
            val dm = player.deltaMovement
            val horizontalSpeedSq = dm.x * dm.x + dm.z * dm.z
            val hasMoveInput = player.input.forwardImpulse != 0.0f || player.input.leftImpulse != 0.0f
            val inWater = player.isInWater
            PlayerStateSnapshot(
                onGround = player.onGround(),
                isMoving = horizontalSpeedSq > 1.0E-5 || hasMoveInput,
                isSprinting = player.isSprinting,
                isCrouching = player.isCrouching || player.isShiftKeyDown,
                isSwimming = player.isSwimming,
                isInWater = inWater,
                isInLava = player.isInLava,
                isFallFlying = player.isFallFlying,
                onClimbable = player.onClimbable(),
                isBlocking = player.isBlocking,
                isUsingItem = player.isUsingItem,
                isPassenger = player.isPassenger,
                isCrawling = !inWater && player.pose == Pose.SWIMMING
            )
        } else {
            null
        }

        return PlayerRuleContext(
            isScreenOpen = isScreenOpen,
            mainHandItem = mainHandItem,
            offHandItem = offHandItem,
            inventoryItems = inventoryItems,
            curiosItems = curiosItems,
            hoveredSlotItem = hoveredSlotItem,
            ridingEntity = ridingEntity,
            currentScreen = screenDescriptor,
            activeEffects = activeEffects,
            lookedAtEntity = lookedAtEntity,
            nearbyEntities = nearbyEntities,
            lookedAtBlock = lookedAtBlock,
            standingOnBlock = standingOnBlock,
            nearbyBlocks = nearbyBlocks,
            playerState = playerState
        )
    }

    fun toSnapshot(
        mapping: KeyMapping,
        currentScreen: Screen? = Minecraft.getInstance().screen,
        precomputedRuleContext: PlayerRuleContext? = null
    ): KeyBindingSnapshot {
        val effectiveScreen = resolveEffectiveGameplayScreen(currentScreen)
        val (modId, modDisplay) = resolveModOwner(mapping)
        val customMod = RightAltRegistry.getCustomModifier(mapping)
        val effectiveModifier = if (customMod != null) KeyModifierType.NONE else resolveEffectiveModifier(mapping)
        val contextOverride = configStore.getContextOverride(mapping.name)
        val conflictContext = mapping.keyConflictContext
        val contextType = mapContext(conflictContext)
        val contextLabel = when (contextOverride) {
            ContextOverrideMode.DEFAULT -> mapContextLabel(conflictContext)
            else -> contextOverride.badgeLabel
        }

        val mc = Minecraft.getInstance()
        val isExplicitInGameOverride = contextOverride == ContextOverrideMode.IN_GAME
        val isContainerCloseException = !isExplicitInGameOverride &&
            effectiveScreen is AbstractContainerScreen<*> &&
            !TextInputFocusDetector.isTextInputFocused(effectiveScreen) &&
            mapping === mc.options.keyInventory

        val isActive = if (effectiveScreen != null) {
            isContainerCloseException || contextType != KeyContextType.IN_GAME
        } else {
            contextType != KeyContextType.GUI
        }

        val defaultKeyCode = toKeyCode(mapping.defaultKey)
        val isAtDefault = mapping.isDefault &&
            RightAltRegistry.getRequiredRightSideModifier(mapping) == null &&
            customMod == null

        val smartRule = configStore.getSmartRule(mapping.name)
        val matchesSmartRule = if (configStore.isSmartRulesEnabled() && smartRule != null && !smartRule.isEmpty) {
            val ctx = precomputedRuleContext ?: getCurrentRuleContext(effectiveScreen)
            SmartRuleEvaluator.evaluate(smartRule, ctx)
        } else {
            true
        }

        return KeyBindingSnapshot(
            id = mapping.name,
            categoryId = mapping.category,
            modId = modId,
            modDisplayName = modDisplay,
            key = toKeyCode(mapping.key),
            modifier = effectiveModifier,
            context = contextType,
            contextLabel = contextLabel,
            isActiveInCurrentState = isActive,
            isIgnored = configStore.isIgnored(mapping.name),
            isDefault = isAtDefault,
            allowWhenScreenOpen = isContainerCloseException,
            defaultKey = defaultKeyCode,
            defaultModifier = mapNeoModifier(mapping.defaultKeyModifier),
            customModifier = customMod,
            contextOverride = contextOverride,
            ignoreTiming = configStore.getIgnoreTiming(mapping.name),
            smartRule = smartRule,
            matchesSmartRuleInCurrentState = matchesSmartRule
        )
    }

    fun toSnapshot(
        entry: ExternalBindEntry,
        currentScreen: Screen? = Minecraft.getInstance().screen,
        precomputedRuleContext: PlayerRuleContext? = null
    ): KeyBindingSnapshot {
        val effectiveScreen = resolveEffectiveGameplayScreen(currentScreen)
        val customMod = RightAltRegistry.getCustomModifier(entry)
        val effectiveModifier = if (customMod != null) KeyModifierType.NONE else resolveEffectiveModifier(entry)
        val contextOverride = configStore.getContextOverride(entry.id)
        val effectiveContext = when (contextOverride) {
            ContextOverrideMode.DEFAULT -> entry.defaultContext
            ContextOverrideMode.UNIVERSAL -> KeyContextType.UNIVERSAL
            ContextOverrideMode.IN_GAME -> KeyContextType.IN_GAME
            ContextOverrideMode.GUI -> KeyContextType.GUI
        }
        val contextLabel = when (contextOverride) {
            ContextOverrideMode.DEFAULT -> entry.defaultContext.name
            else -> contextOverride.badgeLabel
        }
        val isActive = if (effectiveScreen != null) {
            effectiveContext != KeyContextType.IN_GAME
        } else {
            effectiveContext != KeyContextType.GUI
        }

        val defaultKeyCode = toKeyCode(entry.defaultKey)
        val isAtDefault = entry.isAtDefaultRaw &&
            RightAltRegistry.getRequiredRightSideModifier(entry) == null &&
            customMod == null

        val smartRule = configStore.getSmartRule(entry.id)
        val matchesSmartRule = if (configStore.isSmartRulesEnabled() && smartRule != null && !smartRule.isEmpty) {
            val ctx = precomputedRuleContext ?: getCurrentRuleContext(effectiveScreen)
            SmartRuleEvaluator.evaluate(smartRule, ctx)
        } else {
            true
        }

        return KeyBindingSnapshot(
            id = entry.id,
            categoryId = entry.categoryId,
            modId = entry.modId,
            modDisplayName = entry.modDisplayName,
            key = toKeyCode(entry.key),
            modifier = effectiveModifier,
            context = effectiveContext,
            contextLabel = contextLabel,
            isActiveInCurrentState = isActive,
            isIgnored = configStore.isIgnored(entry.id),
            isDefault = isAtDefault,
            allowWhenScreenOpen = false,
            defaultKey = defaultKeyCode,
            defaultModifier = entry.defaultStandardModifier,
            customModifier = customMod,
            contextOverride = contextOverride,
            ignoreTiming = configStore.getIgnoreTiming(entry.id),
            smartRule = smartRule,
            matchesSmartRuleInCurrentState = matchesSmartRule
        )
    }

    fun findKeyMapping(keyId: String): KeyMapping? {
        return KeyBindingIndex.getById(keyId)
            ?: Minecraft.getInstance().options.keyMappings.firstOrNull { it.name == keyId }
    }

    fun findDefaultBindingsForKey(keyCode: KeyCode): List<KeyBindingSnapshot> {
        if (keyCode.isUnknown) return emptyList()
        val mc = Minecraft.getInstance()
        val effectiveScreen = resolveEffectiveGameplayScreen(mc.screen)
        val inputKey = toInputKey(keyCode)
        val mappings = KeyBindingIndex.getByDefaultKey(inputKey)
        val externalEntries = ExternalBindRegistry.getByDefaultKey(inputKey)
        if (mappings.isEmpty() && externalEntries.isEmpty()) return emptyList()

        val mappingIds = HashSet<String>(mappings.size)
        val allIds = ArrayList<String>(mappings.size + externalEntries.size)
        for (m in mappings) {
            mappingIds.add(m.name)
            allIds.add(m.name)
        }
        val filteredExternal = externalEntries.filter { it.id !in mappingIds }
        for (e in filteredExternal) {
            allIds.add(e.id)
        }
        val ruleContext = computeRuleContextIfNeededByIds(allIds, effectiveScreen)
        val result = ArrayList<KeyBindingSnapshot>(allIds.size)
        for (m in mappings) {
            result.add(toSnapshot(m, effectiveScreen, ruleContext))
        }
        for (e in filteredExternal) {
            result.add(toSnapshot(e, effectiveScreen, ruleContext))
        }
        return result
    }

    override fun resolveKeyboardKey(glfwKey: Int, scanCode: Int): KeyCode {
        val inputKey = KeyConflictResolver.resolveKeyboardInputKey(glfwKey, scanCode)
        return toKeyCode(inputKey)
    }

    override fun resolveMouseKey(button: Int): KeyCode {
        if (button < 0) return KeyCode.UNKNOWN
        KeyConflictResolver.recordMouseButton(button)
        return toKeyCode(InputConstants.Type.MOUSE.getOrCreate(button))
    }

    override fun unbind(keyId: String) {
        val mapping = findKeyMapping(keyId)
        if (mapping != null) {
            mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
            RightAltRegistry.setRightSideModifier(keyId, null)
            RightAltRegistry.setCustomModifier(keyId, null)
            commitOptionsChange()
            return
        }
        if (ExternalBindRegistry.isExternalId(keyId)) {
            ExternalBindRegistry.unbind(keyId, clearAllSlots = true)
            RightAltRegistry.setRightSideModifier(keyId, null)
            RightAltRegistry.setCustomModifier(keyId, null)
            commitOptionsChange()
        }
    }

    override fun setExclusive(keepKeyId: String, conflictingKeyIds: List<String>) {
        var changed = false
        for (otherId in conflictingKeyIds) {
            if (otherId == keepKeyId) continue
            val mapping = findKeyMapping(otherId)
            if (mapping != null) {
                mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
                RightAltRegistry.setRightSideModifier(otherId, null)
                RightAltRegistry.setCustomModifier(otherId, null)
                changed = true
            } else if (ExternalBindRegistry.isExternalId(otherId)) {
                if (ExternalBindRegistry.unbind(otherId, clearAllSlots = true)) {
                    changed = true
                }
                RightAltRegistry.setRightSideModifier(otherId, null)
                RightAltRegistry.setCustomModifier(otherId, null)
            }
        }
        if (changed) {
            commitOptionsChange()
        }
    }

    override fun rebind(keyId: String, key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode?) {
        if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(key)) return
        val cleanCustom = customModifier?.takeUnless { QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) }
        val mapping = findKeyMapping(keyId)
        if (mapping != null) {
            applyRebindInternal(mapping, key, modifier, cleanCustom)
            commitOptionsChange()
            return
        }
        if (ExternalBindRegistry.isExternalId(keyId)) {
            applyExternalRebindInternal(keyId, key, modifier, cleanCustom)
            commitOptionsChange()
        }
    }

    override fun moveOrSwapKeyBindings(
        sourceKey: KeyCode,
        targetKey: KeyCode,
        modifier: KeyModifierType,
        swap: Boolean,
        customModifier: KeyCode?
    ) {
        if (sourceKey.isUnknown || targetKey.isUnknown) return
        if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(targetKey)) return
        if (sourceKey.type == targetKey.type && sourceKey.value == targetKey.value) return
        val cleanCustom = customModifier?.takeUnless {
            it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it)
        }
        if (cleanCustom != null && cleanCustom.type == targetKey.type && cleanCustom.value == targetKey.value) {
            return
        }

        val srcInputKey = toInputKey(sourceKey)
        val dstInputKey = toInputKey(targetKey)
        val sourceMappings = KeyBindingIndex.getByKey(srcInputKey)
            .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        val sourceExternal = ExternalBindRegistry.getByKey(srcInputKey)
            .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        if (sourceMappings.isEmpty() && sourceExternal.isEmpty()) return

        val targetMappings = if (swap) {
            KeyBindingIndex.getByKey(dstInputKey)
                .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        } else {
            emptyList()
        }
        val targetExternal = if (swap) {
            ExternalBindRegistry.getByKey(dstInputKey)
                .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        } else {
            emptyList()
        }

        for (mapping in sourceMappings) {
            applyRebindInternal(mapping, targetKey, modifier, cleanCustom)
        }
        for (ext in sourceExternal) {
            applyExternalRebindInternal(ext.id, targetKey, modifier, cleanCustom)
        }
        for (mapping in targetMappings) {
            applyRebindInternal(mapping, sourceKey, modifier, cleanCustom)
        }
        for (ext in targetExternal) {
            applyExternalRebindInternal(ext.id, sourceKey, modifier, cleanCustom)
        }
        commitOptionsChange()
    }

    override fun restoreDefaultsForKey(key: KeyCode): Int {
        if (key.isUnknown) return 0
        val mcKey = toInputKey(key)
        var restored = 0
        for (mapping in KeyBindingIndex.getByDefaultKey(mcKey)) {
            mapping.setToDefault()
            RightAltRegistry.setRightSideModifier(mapping.name, null)
            RightAltRegistry.setCustomModifier(mapping.name, null)
            restored++
        }
        for (ext in ExternalBindRegistry.getByDefaultKey(mcKey)) {
            if (ExternalBindRegistry.resetToDefault(ext.id)) {
                RightAltRegistry.setRightSideModifier(ext.id, null)
                RightAltRegistry.setCustomModifier(ext.id, null)
                restored++
            }
        }
        if (restored > 0) {
            commitOptionsChange()
        }
        return restored
    }

    override fun unbindAllForKey(key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode?): Int {
        if (key.isUnknown) return 0
        val cleanCustom = customModifier?.takeUnless { it.isUnknown }
        val mcKey = toInputKey(key)
        var unbound = 0
        for (mapping in KeyBindingIndex.getByKey(mcKey)) {
            if (matchesModifierFilter(mapping, modifier, cleanCustom)) {
                mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
                RightAltRegistry.setRightSideModifier(mapping.name, null)
                RightAltRegistry.setCustomModifier(mapping.name, null)
                unbound++
            }
        }
        for (ext in ExternalBindRegistry.getByKey(mcKey)) {
            if (matchesModifierFilter(ext, modifier, cleanCustom)) {
                if (ExternalBindRegistry.unbind(ext.id, clearAllSlots = true)) {
                    RightAltRegistry.setRightSideModifier(ext.id, null)
                    RightAltRegistry.setCustomModifier(ext.id, null)
                    unbound++
                }
            }
        }
        if (unbound > 0) {
            commitOptionsChange()
        }
        return unbound
    }

    override fun applyBatchRebinds(rebinds: List<RebindSpec>) {
        if (rebinds.isEmpty()) return
        var changed = false
        for (spec in rebinds) {
            val mapping = findKeyMapping(spec.keyId)
            if (mapping != null) {
                applyRebindInternal(mapping, spec.key, spec.modifier, spec.customModifier)
                changed = true
            } else if (ExternalBindRegistry.isExternalId(spec.keyId)) {
                applyExternalRebindInternal(spec.keyId, spec.key, spec.modifier, spec.customModifier)
                changed = true
            }
        }
        if (changed) {
            commitOptionsChange()
        }
    }

    private fun applyRebindInternal(
        mapping: KeyMapping,
        key: KeyCode,
        modifier: KeyModifierType,
        customModifier: KeyCode? = null
    ) {
        if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(key)) return
        val mcKey = toInputKey(key)
        val cleanCustom = customModifier?.takeUnless {
            it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) || (it.type == key.type && it.value == key.value)
        }
        if (cleanCustom != null && !key.isUnknown) {
            mapping.setKeyModifierAndCode(KeyModifier.NONE, mcKey)
            RightAltRegistry.setRightSideModifier(mapping.name, null)
            RightAltRegistry.setCustomModifier(mapping.name, cleanCustom)
            return
        }

        val neoModifier = when (modifier) {
            KeyModifierType.NONE -> KeyModifier.NONE
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> KeyModifier.SHIFT
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> KeyModifier.CONTROL
            KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> KeyModifier.ALT
        }
        mapping.setKeyModifierAndCode(neoModifier, mcKey)
        RightAltRegistry.setCustomModifier(mapping.name, null)
        RightAltRegistry.setRightSideModifier(mapping.name, if (key.isUnknown) null else modifier)
    }

    private fun applyExternalRebindInternal(
        keyId: String,
        key: KeyCode,
        modifier: KeyModifierType,
        customModifier: KeyCode? = null
    ) {
        if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(key)) return
        val mcKey = toInputKey(key)
        if (key.isUnknown || mcKey == InputConstants.UNKNOWN) {
            ExternalBindRegistry.unbind(keyId, clearAllSlots = true)
            RightAltRegistry.setCustomModifier(keyId, null)
            RightAltRegistry.setRightSideModifier(keyId, null)
            return
        }
        val cleanCustom = customModifier?.takeUnless {
            it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) || (it.type == key.type && it.value == key.value)
        }
        if (cleanCustom != null) {
            ExternalBindRegistry.rebind(keyId, mcKey, KeyModifierType.NONE)
            RightAltRegistry.setRightSideModifier(keyId, null)
            RightAltRegistry.setCustomModifier(keyId, cleanCustom)
            return
        }

        val baseModifier = when (modifier) {
            KeyModifierType.NONE -> KeyModifierType.NONE
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> KeyModifierType.SHIFT
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> KeyModifierType.CONTROL
            KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> KeyModifierType.ALT
        }
        ExternalBindRegistry.rebind(keyId, mcKey, baseModifier)
        RightAltRegistry.setCustomModifier(keyId, null)
        RightAltRegistry.setRightSideModifier(keyId, modifier)
    }

    override fun resetToDefault(keyId: String) {
        val mapping = findKeyMapping(keyId)
        if (mapping != null) {
            mapping.setToDefault()
            RightAltRegistry.setRightSideModifier(keyId, null)
            RightAltRegistry.setCustomModifier(keyId, null)
            commitOptionsChange()
            return
        }
        if (ExternalBindRegistry.isExternalId(keyId)) {
            ExternalBindRegistry.resetToDefault(keyId)
            RightAltRegistry.setRightSideModifier(keyId, null)
            RightAltRegistry.setCustomModifier(keyId, null)
            commitOptionsChange()
        }
    }

    override fun toggleIgnored(keyId: String): Boolean {
        val result = configStore.toggleIgnored(keyId)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
        return result
    }

    override fun setIgnored(keyId: String, ignored: Boolean) {
        configStore.setIgnored(keyId, ignored)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun setIgnoredWithTiming(keyId: String, ignored: Boolean, timing: IgnoreExecutionTiming) {
        configStore.setIgnoredWithTiming(keyId, ignored, timing)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun setIgnoreTiming(keyId: String, timing: IgnoreExecutionTiming) {
        configStore.setIgnoreTiming(keyId, timing)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun getIgnoreTiming(keyId: String): IgnoreExecutionTiming {
        return configStore.getIgnoreTiming(keyId)
    }

    override fun setIgnoredWithTimingBatch(
        keyIds: List<String>,
        ignored: Boolean,
        timing: IgnoreExecutionTiming
    ) {
        if (keyIds.isEmpty()) return
        configStore.setIgnoredWithTimingBatch(keyIds, ignored, timing)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun unignoreAll(keyIds: List<String>) {
        if (keyIds.isEmpty()) return
        configStore.setIgnoredBatch(keyIds, false)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun isIgnored(keyId: String): Boolean {
        return configStore.isIgnored(keyId)
    }

    override fun getContextOverride(keyId: String): ContextOverrideMode {
        return configStore.getContextOverride(keyId)
    }

    override fun setContextOverride(keyId: String, mode: ContextOverrideMode) {
        configStore.setContextOverride(keyId, mode)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun getSmartRule(keyId: String): SmartRuleCondition? {
        return configStore.getSmartRule(keyId)
    }

    override fun getSmartRulesSnapshot(): Map<String, SmartRuleCondition> {
        return configStore.getSmartRulesSnapshot()
    }

    override fun setSmartRule(keyId: String, rule: SmartRuleCondition?) {
        configStore.setSmartRule(keyId, rule)
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = false)
    }

    override fun collectHiddenBindingIdsByGroupSmartRules(
        triggerKey: String,
        bindings: List<KeyBindingSnapshot>,
        ruleContext: PlayerRuleContext?
    ): Set<String> {
        if (bindings.size < 2 || !configStore.isSmartRulesEnabled()) return emptySet()
        val groupRules = configStore.getGroupSmartRulesSnapshot()
        if (groupRules.isEmpty()) return emptySet()
        val effectiveScreen = resolveEffectiveGameplayScreen(Minecraft.getInstance().screen)
        val ctx = ruleContext ?: computeRuleContextForGroupRules(groupRules.values, effectiveScreen)
        val knownIds = currentKnownBindingIds()
        return ActionGroupResolver.collectHiddenBindingIdsByGroupSmartRules(
            triggerKey = triggerKey,
            bindings = bindings,
            savedCustomGroups = configStore.getActionGroups(triggerKey, knownIds),
            suppressedAutoGroups = configStore.getSuppressedAutoGroupsSnapshot(),
            autoGroupSameModDefaultKey = configStore.isAutoGroupSameModDefaultKey(),
            groupSmartRules = groupRules,
            ruleContext = ctx
        )
    }

    override fun getSelectedPresetProfile(): FirstRunPresetChoice {
        return configStore.getSelectedPresetProfile()
    }

    override fun setSelectedPresetProfile(choice: FirstRunPresetChoice) {
        configStore.setSelectedPresetProfile(choice)
    }

    override fun applyRecommendedPreset(): Int {
        val doc = loadBuiltInRecommendedPreset() ?: PresetDocumentDto(
            schemaVersion = 1,
            name = "Recommended Preset",
            replaceBinds = false,
            replaceContextOverrides = false,
            replaceIgnored = false
        )
        configStore.setSelectedPresetProfile(FirstRunPresetChoice.RECOMMENDED)
        val count = applyPresetDocument(doc)
        configStore.applyAutoIgnoreRules(snapshotAllBindings())
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
        return count
    }

    override fun saveCurrentPreset(name: String): String {
        val cleanName = name.ifBlank { "Custom Preset" }
        val doc = configStore.buildPresetDocument(
            name = cleanName,
            allBindings = snapshotAllBindings()
        )
        return configStore.savePresetFile(cleanName, doc)
    }

    override fun loadSavedPreset(name: String): Int? {
        val doc = configStore.loadPresetFile(name) ?: return null
        return applyPresetDocument(doc)
    }

    override fun deleteSavedPreset(name: String): Boolean {
        return configStore.deletePresetFile(name)
    }

    override fun listSavedPresets(): List<String> {
        return configStore.listPresetNames()
    }

    override fun exportCurrentPresetJson(name: String): String {
        val doc = configStore.buildPresetDocument(
            name = name.ifBlank { "Exported Preset" },
            allBindings = snapshotAllBindings()
        )
        return configStore.exportPresetToJson(doc)
    }

    override fun importPresetFromJson(json: String): Int? {
        val doc = configStore.parsePresetFromJson(json) ?: return null
        return applyPresetDocument(doc)
    }

    override fun getPresetsDirectoryPath(): String {
        return configStore.getPresetsDirectory().toAbsolutePath().toString()
    }

    override fun getAvailableThemes(): List<UiThemeProfile> {
        return configStore.getAvailableThemes()
    }

    override fun getThemeCustomizationState(): ThemeCustomizationState {
        return configStore.getThemeCustomizationState()
    }

    override fun getResolvedActiveTheme(): ResolvedUiThemeProfile {
        return configStore.getResolvedActiveTheme()
    }

    override fun selectTheme(themeId: String): ResolvedUiThemeProfile {
        val resolved = configStore.selectTheme(themeId)
        UiTheme.applyTheme(resolved)
        return resolved
    }

    override fun updateThemeCustomization(state: ThemeCustomizationState): ResolvedUiThemeProfile {
        val resolved = configStore.updateThemeCustomization(state)
        UiTheme.applyTheme(resolved)
        return resolved
    }

    override fun resetThemeOverrides(): ResolvedUiThemeProfile {
        val resolved = configStore.resetThemeOverrides()
        UiTheme.applyTheme(resolved)
        return resolved
    }

    override fun saveCustomTheme(displayName: String): UiThemeProfile {
        val saved = configStore.saveCurrentAsCustomTheme(displayName)
        UiTheme.applyTheme(configStore.getResolvedActiveTheme())
        return saved
    }

    override fun reloadThemes(): List<UiThemeProfile> {
        ThemeTextureCache.clearAndRelease()
        ThemeTextureCache.attachThemesDirectory(configStore.getThemesDirectory())
        val resourcePackThemes = runCatching {
            ThemeTextureCache.discoverResourcePackThemes(configStore.themeRepository)
        }.getOrDefault(emptyList())
        val themes = configStore.reloadThemes(resourcePackThemes)
        UiTheme.applyTheme(configStore.getResolvedActiveTheme())
        return themes
    }

    override fun getThemesDirectoryPath(): String {
        return configStore.getThemesDirectory().toAbsolutePath().toString()
    }

    override fun hasCustomThemeAssets(themeId: String): Boolean {
        return ThemeTextureCache.hasAnyCustomTexture(themeId)
    }

    private fun loadBuiltInRecommendedPreset(): PresetDocumentDto? {
        val paths = listOf(
            "/assets/easykeybind/presets/recommended_preset.json",
            "assets/easykeybind/presets/recommended_preset.json"
        )
        for (path in paths) {
            val stream = NeoForgeKeyMappingBridge::class.java.getResourceAsStream(path)
                ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(path.removePrefix("/"))
                ?: continue
            val parsed = runCatching {
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    configStore.parsePresetFromJson(reader.readText())
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun applyPresetDocument(doc: PresetDocumentDto): Int {
        val mc = Minecraft.getInstance()
        ExternalBindRegistry.invalidateAndRebuild()
        val mappingById = mc.options.keyMappings.associateBy { it.name }
        val externalById = ExternalBindRegistry.getAll().associateBy { it.id }
        val knownIds = mappingById.keys + externalById.keys
        var appliedCount = 0

        if (doc.replaceBinds && doc.binds.isNotEmpty()) {
            for ((keyId, bindDto) in doc.binds) {
                val mapping = mappingById[keyId]
                val isExternal = mapping == null && keyId in externalById
                if (mapping == null && !isExternal) continue

                val keyCode = if (bindDto.keyValue < 0) {
                    KeyCode.UNKNOWN
                } else {
                    val inputType = runCatching { KeyInputType.valueOf(bindDto.inputType) }
                        .getOrDefault(KeyInputType.KEYBOARD)
                    val raw = KeyCode(inputType, bindDto.keyValue, "", bindDto.keyValue.toString())
                    toKeyCode(toInputKey(raw))
                }
                val modifier = runCatching { KeyModifierType.valueOf(bindDto.modifier) }
                    .getOrDefault(KeyModifierType.NONE)
                val customMod = if (!bindDto.customModifierType.isNullOrBlank() && bindDto.customModifierValue >= 0) {
                    val customType = runCatching { KeyInputType.valueOf(bindDto.customModifierType) }
                        .getOrDefault(KeyInputType.KEYBOARD)
                    val rawCustom = KeyCode(
                        type = customType,
                        value = bindDto.customModifierValue,
                        nameKey = bindDto.customModifierNameKey ?: "key.unknown",
                        displayLabel = bindDto.customModifierLabel ?: bindDto.customModifierValue.toString()
                    )
                    toKeyCode(toInputKey(rawCustom))
                } else {
                    null
                }
                if (mapping != null) {
                    applyRebindInternal(mapping, keyCode, modifier, customMod)
                } else {
                    applyExternalRebindInternal(keyId, keyCode, modifier, customMod)
                }
                appliedCount++
            }
        }

        if (doc.replaceContextOverrides || doc.contextOverrides.isNotEmpty() || doc.modContextOverrides.isNotEmpty()) {
            val parsedOverrides = HashMap<String, ContextOverrideMode>(
                doc.contextOverrides.size + doc.modContextOverrides.size * 4
            )
            if (doc.modContextOverrides.isNotEmpty()) {
                val modOverridesNormalized = HashMap<String, ContextOverrideMode>(doc.modContextOverrides.size)
                for ((modKey, modeName) in doc.modContextOverrides) {
                    val mode = runCatching { ContextOverrideMode.valueOf(modeName.trim().uppercase()) }
                        .getOrNull() ?: continue
                    val norm = normalizeAlphaNum(modKey)
                    if (norm.isNotBlank()) {
                        modOverridesNormalized[norm] = mode
                    }
                }
                if (modOverridesNormalized.isNotEmpty()) {
                    for (mapping in mc.options.keyMappings) {
                        if (mapping.name in doc.contextOverrides) continue
                        val (ownerId, _) = resolveModOwner(mapping)
                        val mode = modOverridesNormalized[normalizeAlphaNum(ownerId)] ?: continue
                        parsedOverrides[mapping.name] = mode
                        if (mode != ContextOverrideMode.DEFAULT) {
                            appliedCount++
                        }
                    }
                    for ((extId, ext) in externalById) {
                        if (extId in mappingById || extId in doc.contextOverrides) continue
                        val mode = modOverridesNormalized[normalizeAlphaNum(ext.modId)] ?: continue
                        parsedOverrides[extId] = mode
                        if (mode != ContextOverrideMode.DEFAULT) {
                            appliedCount++
                        }
                    }
                }
            }
            for ((keyId, modeName) in doc.contextOverrides) {
                if (keyId !in knownIds) continue
                val mode = runCatching { ContextOverrideMode.valueOf(modeName.trim().uppercase()) }
                    .getOrNull() ?: continue
                val hadModEntry = keyId in parsedOverrides
                parsedOverrides[keyId] = mode
                if (mode != ContextOverrideMode.DEFAULT && !hadModEntry) {
                    appliedCount++
                }
            }
            configStore.applyContextOverridesBatch(
                overrides = parsedOverrides,
                replaceExisting = doc.replaceContextOverrides,
                knownIds = knownIds
            )
        }

        if (doc.replaceIgnored || doc.ignoredKeyMappings.isNotEmpty() || doc.ignoreTimings.isNotEmpty()) {
            val parsedTimings = HashMap<String, IgnoreExecutionTiming>(doc.ignoreTimings.size)
            for ((keyId, timingName) in doc.ignoreTimings) {
                if (keyId !in knownIds) continue
                val timing = runCatching { IgnoreExecutionTiming.valueOf(timingName) }.getOrNull() ?: continue
                parsedTimings[keyId] = timing
            }
            val validIgnored = doc.ignoredKeyMappings.filter { it in knownIds }
            appliedCount += validIgnored.size
            configStore.applyIgnoreConfigBatch(
                ignoredFromPreset = validIgnored,
                timingsFromPreset = parsedTimings,
                replaceExisting = doc.replaceIgnored,
                knownIds = knownIds
            )
        }

        if (doc.replaceSmartRules || doc.smartRules.isNotEmpty()) {
            val parsedRules = HashMap<String, SmartRuleCondition?>(doc.smartRules.size)
            for ((keyId, ruleDto) in doc.smartRules) {
                if (!KeybindConfigStore.isGroupSmartRuleKey(keyId) && keyId !in knownIds) continue
                val condition = ruleDto.toCondition()
                parsedRules[keyId] = condition
                if (condition != null) {
                    appliedCount++
                }
            }
            configStore.applySmartRulesBatch(
                rulesFromPreset = parsedRules,
                replaceExisting = doc.replaceSmartRules,
                knownIds = knownIds
            )
        }

        if (!doc.customSliceOrderByTrigger.isNullOrEmpty()) {
            configStore.applyCustomSliceOrdersBatch(
                orders = doc.customSliceOrderByTrigger,
                replaceExisting = doc.replaceBinds,
                knownIds = knownIds
            )
        } else if (doc.replaceBinds && doc.customSliceOrderByTrigger != null) {
            configStore.applyCustomSliceOrdersBatch(
                orders = emptyMap(),
                replaceExisting = true,
                knownIds = knownIds
            )
        }

        doc.autoGroupSameModDefaultKey?.let { configStore.setAutoGroupSameModDefaultKey(it) }
        if (doc.actionGroupsByTrigger != null || doc.suppressedAutoGroups != null) {
            val parsedGroups = LinkedHashMap<String, List<ActionGroupDefinition>>()
            doc.actionGroupsByTrigger?.forEach { (trigger, dtos) ->
                val defs = dtos.mapNotNull { it.toDefinition() }
                if (defs.isNotEmpty()) {
                    parsedGroups[trigger] = defs
                }
            }
            configStore.applyActionGroupsBatch(
                groupsByTrigger = parsedGroups,
                suppressed = doc.suppressedAutoGroups,
                replaceExisting = doc.replaceBinds,
                knownIds = knownIds
            )
        }

        if (doc.themeConfig != null) {
            ThemeTextureCache.clearAndRelease()
            val resolvedTheme = configStore.applyThemePreset(doc.themeConfig)
            UiTheme.applyTheme(resolvedTheme)
        }

        if (doc.replaceBinds && doc.binds.isNotEmpty()) {
            mc.options.save()
            ExternalBindRegistry.saveAllConfigs()
        }
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
        return appliedCount
    }

    override fun isCombatScrollMode(): Boolean {
        return configStore.isCombatScrollMode()
    }

    override fun toggleCombatScrollMode(): Boolean {
        return configStore.toggleCombatScrollMode()
    }

    override fun isRememberChoice(): Boolean {
        return configStore.isRememberChoice()
    }

    override fun toggleRememberChoice(): Boolean {
        val enabled = configStore.toggleRememberChoice()
        if (!enabled) {
            DoubleTapGraceTracker.clear()
        }
        return enabled
    }

    override fun isSmartRulesEnabled(): Boolean {
        return configStore.isSmartRulesEnabled()
    }

    override fun setSmartRulesEnabled(enabled: Boolean) {
        configStore.setSmartRulesEnabled(enabled)
        DoubleTapGraceTracker.clear()
    }

    override fun toggleSmartRulesEnabled(): Boolean {
        val enabled = configStore.toggleSmartRulesEnabled()
        DoubleTapGraceTracker.clear()
        return enabled
    }

    override fun isAutoGroupSameModDefaultKey(): Boolean {
        return configStore.isAutoGroupSameModDefaultKey()
    }

    override fun toggleAutoGroupSameModDefaultKey(): Boolean {
        val enabled = configStore.toggleAutoGroupSameModDefaultKey()
        DoubleTapGraceTracker.clear()
        return enabled
    }

    override fun getRememberedSliceIndex(key: KeyCode, sliceCount: Int): Int? {
        return KeyConflictResolver.getRememberedSliceIndex(toInputKey(key), sliceCount)
    }

    override fun recordRememberedSliceIndex(key: KeyCode, sliceIndex: Int) {
        KeyConflictResolver.recordLastSelectedIndex(toInputKey(key), sliceIndex)
    }

    override fun getRememberedChoice(triggerKey: String): String? {
        return KeyConflictResolver.getRememberedChoice(triggerKey)
    }

    override fun recordRememberedChoice(
        triggerKey: String,
        choiceId: String,
        legacyKey: KeyCode,
        legacySliceIndex: Int
    ) {
        KeyConflictResolver.recordRememberedChoice(
            triggerKey = triggerKey,
            choiceId = choiceId,
            legacyKey = if (legacyKey.isUnknown) InputConstants.UNKNOWN else toInputKey(legacyKey),
            legacySliceIndex = legacySliceIndex
        )
    }

    override fun getCustomSliceOrder(triggerKey: String): List<String> {
        return configStore.getCustomSliceOrder(triggerKey)
    }

    override fun setCustomSliceOrder(triggerKey: String, orderedIds: List<String>) {
        configStore.setCustomSliceOrder(triggerKey, orderedIds)
    }

    override fun getActionGroups(triggerKey: String): List<ActionGroupDefinition> {
        return configStore.getActionGroups(triggerKey, currentKnownBindingIds())
    }

    override fun resolveRadialEntries(triggerKey: String, bindings: List<KeyBindingSnapshot>): List<RadialEntry> {
        val knownIds = currentKnownBindingIds()
        return ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = bindings,
            savedCustomGroups = configStore.getActionGroups(triggerKey, knownIds),
            suppressedAutoGroups = configStore.getSuppressedAutoGroupsSnapshot(),
            autoGroupSameModDefaultKey = configStore.isAutoGroupSameModDefaultKey(),
            savedOrder = configStore.getCustomSliceOrder(triggerKey)
        )
    }

    override fun mergeRadialEntriesIntoGroup(
        triggerKey: String,
        sourceEntry: RadialEntry,
        targetEntry: RadialEntry,
        visibleEntryIds: List<String>
    ): ActionGroupDefinition? {
        return configStore.mergeEntriesIntoGroup(triggerKey, sourceEntry, targetEntry, visibleEntryIds)
    }

    override fun saveOrUpdateCustomGroup(
        triggerKey: String,
        group: ActionGroupDefinition,
        suppressAutoSignatures: Collection<String>
    ) {
        configStore.saveOrUpdateCustomGroup(triggerKey, group, suppressAutoSignatures)
    }

    override fun ungroupRadialEntry(triggerKey: String, entry: RadialEntry) {
        configStore.ungroupEntry(triggerKey, entry)
    }

    override fun resetAllModSettings() {
        val mc = Minecraft.getInstance()
        for (mapping in mc.options.keyMappings) {
            mapping.setKeyModifierAndCode(mapping.defaultKeyModifier, mapping.defaultKey)
        }
        for (ext in ExternalBindRegistry.getAll()) {
            ExternalBindRegistry.resetToDefault(ext.id)
        }
        RightAltRegistry.invalidateCaches()
        configStore.resetAllToDefaults(snapshotAllBindings())
        ThemeTextureCache.clearAndRelease()
        UiTheme.applyTheme(configStore.getResolvedActiveTheme())
        mc.options.save()
        ExternalBindRegistry.saveAllConfigs()
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
    }

    override fun triggerSingleBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType,
        activeCustomModifier: KeyCode?,
        scanCode: Int,
        modifiers: Int,
        recordGrace: Boolean,
        forceSinglePulse: Boolean,
        holdPhysicalKey: KeyCode
    ) {
        val target = findKeyMapping(keyId) ?: return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
            .ifEmpty { listOf(target) }

        if (recordGrace) {
            DoubleTapGraceTracker.recordChoice(
                key = physicalKey,
                modifier = activeModifier,
                targetMapping = target,
                conflictingMappings = conflictingMappings,
                customModifier = activeCustomModifier
            )
        }

        SimulatedKeyDispatcher.triggerImmediateIsolated(
            targetMapping = target,
            allConflictingMappings = conflictingMappings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers,
            forceSinglePulse = forceSinglePulse,
            holdPhysicalKey = holdPhysicalKey
        )
    }

    override fun triggerGroupBinding(
        orderedKeyIds: List<String>,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType,
        activeCustomModifier: KeyCode?,
        scanCode: Int,
        modifiers: Int,
        recordGrace: Boolean,
        forceSinglePulse: Boolean,
        holdPhysicalKey: KeyCode
    ) {
        val orderedTargets = orderedKeyIds.mapNotNull { findKeyMapping(it) }
        if (orderedTargets.isEmpty()) return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
            .ifEmpty { orderedTargets }

        if (recordGrace) {
            DoubleTapGraceTracker.recordChoice(
                key = physicalKey,
                modifier = activeModifier,
                targetMapping = orderedTargets.first(),
                conflictingMappings = conflictingMappings,
                customModifier = activeCustomModifier
            )
        }

        SimulatedKeyDispatcher.triggerGroupImmediateIsolated(
            orderedTargets = orderedTargets,
            allConflictingMappings = conflictingMappings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers,
            forceSinglePulse = forceSinglePulse,
            holdPhysicalKey = holdPhysicalKey
        )
    }

    override fun triggerScreenBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        val screen = parentScreen as? Screen ?: return
        val target = findKeyMapping(keyId)
        if (target != null) {
            val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
                .ifEmpty { listOf(target) }
            SimulatedKeyDispatcher.triggerInScreen(
                targetMapping = target,
                allConflictingMappings = conflictingMappings,
                parentScreen = screen,
                physicalKey = physicalKey,
                scanCode = scanCode,
                modifiers = modifiers
            )
            return
        }
        val externalTarget = ExternalBindRegistry.getById(keyId) ?: return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
        SimulatedKeyDispatcher.triggerExternalInScreen(
            externalBind = externalTarget,
            allConflictingMappings = conflictingMappings,
            parentScreen = screen,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    override fun triggerGroupScreenBinding(
        orderedKeyIds: List<String>,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        val screen = parentScreen as? Screen ?: return
        if (orderedKeyIds.isEmpty()) return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
        SimulatedKeyDispatcher.triggerGroupInScreen(
            orderedIds = orderedKeyIds,
            allConflictingMappings = conflictingMappings,
            parentScreen = screen,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    override fun triggerIgnoredBindings(
        bindings: List<KeyBindingSnapshot>,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int,
        parentScreen: Any?,
        allowHold: Boolean,
        holdPhysicalKey: KeyCode
    ) {
        SimulatedKeyDispatcher.triggerIgnoredBindings(
            ignoredBindings = bindings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers,
            parentScreen = parentScreen as? Screen,
            allowHold = allowHold,
            maskOpenRadialAsNull = false,
            holdPhysicalKey = holdPhysicalKey
        )
    }

    override fun isKeyCodePhysicallyDown(key: KeyCode): Boolean {
        if (key.isUnknown) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return false
        return KeyConflictResolver.isInputKeyPhysicallyDown(window, toInputKey(key))
    }

    fun commitOptionsChange() {
        KeyConflictResolver.invalidateBindingCaches(rebuildIndexAndMapping = true)
        Minecraft.getInstance().options.save()
        ExternalBindRegistry.saveAllConfigs()
    }

    fun getActiveModifiers(): Set<KeyModifierType> {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        val active = mutableSetOf<KeyModifierType>()
        if (window != 0L) {
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_ALT)) {
                active += KeyModifierType.RIGHT_ALT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_ALT)) {
                active += KeyModifierType.ALT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                active += KeyModifierType.RIGHT_SHIFT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)) {
                active += KeyModifierType.SHIFT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL)) {
                active += KeyModifierType.RIGHT_CONTROL
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL) &&
                !KeyConflictResolver.isSyntheticLeftCtrlActive()
            ) {
                active += KeyModifierType.CONTROL
            }
        }
        return active
    }

    fun getActiveModifiersForKey(inputKey: InputConstants.Key): Set<KeyModifierType> {
        val active = getActiveModifiers().toMutableSet()
        val mappings = KeyBindingIndex.getByKey(inputKey)
        val externalEntries = ExternalBindRegistry.getByKey(inputKey)
        if (KeyModifierType.RIGHT_SHIFT in active && KeyModifierType.SHIFT !in active) {
            val hasRightShiftMapping = mappings.any {
                RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_SHIFT &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(it)
            } || externalEntries.any {
                RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_SHIFT &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(it)
            }
            if (!hasRightShiftMapping) {
                active += KeyModifierType.SHIFT
            }
        }
        if (KeyModifierType.RIGHT_CONTROL in active && KeyModifierType.CONTROL !in active) {
            val hasRightCtrlMapping = mappings.any {
                RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_CONTROL &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(it)
            } || externalEntries.any {
                RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_CONTROL &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(it)
            }
            if (!hasRightCtrlMapping) {
                active += KeyModifierType.CONTROL
            }
        }
        return active
    }

    fun isBlockedNonGameplayScreen(screen: Screen?): Boolean {
        if (screen == null) return false
        return screen is RadialKeybindScreen ||
            screen is SmartVisibilityRulesScreen ||
            screen is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen ||
            screen is org.ian.easykeybind.client.ui.FirstRunPresetOverlay ||
            screen is TitleScreen ||
            screen is SelectWorldScreen ||
            screen is JoinMultiplayerScreen ||
            screen is OptionsScreen ||
            screen is ControlsScreen ||
            screen is KeyBindsScreen ||
            screen is ModListScreen
    }

    fun screenAllowsExecution(screen: Screen?): Boolean {
        val mc = Minecraft.getInstance()
        if (mc.level == null || mc.player == null) return false
        if (isBlockedNonGameplayScreen(screen)) return false
        if (TextInputFocusDetector.isTextInputFocused(screen)) return false
        return true
    }

    fun toKeyCode(key: InputConstants.Key): KeyCode {
        if (key == InputConstants.UNKNOWN || key.value < 0) return KeyCode.UNKNOWN
        val type = when (key.type) {
            InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
            InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
            InputConstants.Type.MOUSE -> KeyInputType.MOUSE
        }
        val displayLabel = org.ian.easykeybind.client.ui.KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(key)
        return KeyCode(
            type = type,
            value = key.value,
            nameKey = key.name,
            displayLabel = displayLabel
        )
    }

    fun toInputKey(key: KeyCode): InputConstants.Key {
        if (key.isUnknown) return InputConstants.UNKNOWN
        val type = when (key.type) {
            KeyInputType.KEYBOARD -> InputConstants.Type.KEYSYM
            KeyInputType.SCANCODE -> InputConstants.Type.SCANCODE
            KeyInputType.MOUSE -> InputConstants.Type.MOUSE
        }
        return type.getOrCreate(key.value)
    }

    private fun matchesModifierFilter(
        mapping: KeyMapping,
        modifier: KeyModifierType,
        customModifier: KeyCode?
    ): Boolean {
        val mappingCustom = RightAltRegistry.getCustomModifier(mapping)
        return if (customModifier != null && !customModifier.isUnknown) {
            mappingCustom != null &&
                mappingCustom.type == customModifier.type &&
                mappingCustom.value == customModifier.value
        } else {
            mappingCustom == null && resolveEffectiveModifier(mapping) == modifier
        }
    }

    private fun matchesModifierFilter(
        entry: ExternalBindEntry,
        modifier: KeyModifierType,
        customModifier: KeyCode?
    ): Boolean {
        val entryCustom = RightAltRegistry.getCustomModifier(entry)
        return if (customModifier != null && !customModifier.isUnknown) {
            entryCustom != null &&
                entryCustom.type == customModifier.type &&
                entryCustom.value == customModifier.value
        } else {
            entryCustom == null && resolveEffectiveModifier(entry) == modifier
        }
    }

    private fun resolveEffectiveModifier(mapping: KeyMapping): KeyModifierType {
        RightAltRegistry.getRequiredRightSideModifier(mapping)?.let { return it }
        return mapNeoModifier(mapping.keyModifier)
    }

    private fun mapNeoModifier(modifier: KeyModifier): KeyModifierType {
        return when (modifier) {
            KeyModifier.NONE -> KeyModifierType.NONE
            KeyModifier.SHIFT -> KeyModifierType.SHIFT
            KeyModifier.CONTROL -> KeyModifierType.CONTROL
            KeyModifier.ALT -> KeyModifierType.ALT
        }
    }

    private fun resolveEffectiveModifier(entry: ExternalBindEntry): KeyModifierType {
        RightAltRegistry.getRequiredRightSideModifier(entry)?.let { return it }
        return entry.standardModifier
    }

    private fun mapContext(ctx: IKeyConflictContext): KeyContextType {
        return when (ctx) {
            KeyConflictContext.IN_GAME -> KeyContextType.IN_GAME
            KeyConflictContext.GUI -> KeyContextType.GUI
            KeyConflictContext.UNIVERSAL -> KeyContextType.UNIVERSAL
            else -> {
                val conflictsInGame = ctx.conflicts(KeyConflictContext.IN_GAME)
                val conflictsGui = ctx.conflicts(KeyConflictContext.GUI)
                when {
                    conflictsInGame && !conflictsGui -> KeyContextType.IN_GAME
                    conflictsGui && !conflictsInGame -> KeyContextType.GUI
                    else -> KeyContextType.UNIVERSAL
                }
            }
        }
    }

    private fun mapContextLabel(ctx: IKeyConflictContext): String {
        return when (ctx) {
            KeyConflictContext.IN_GAME -> "IN_GAME"
            KeyConflictContext.GUI -> "GUI"
            KeyConflictContext.UNIVERSAL -> "UNIVERSAL"
            else -> ctx::class.java.simpleName.ifBlank { "CUSTOM" }
        }
    }

    fun resolveMappingModId(mapping: KeyMapping): String {
        val (ownerId, _) = resolveModOwner(mapping)
        val cleanOwner = ownerId.trim().lowercase()
        if (cleanOwner.isNotEmpty() && cleanOwner != "unknown") {
            return cleanOwner
        }
        if (mapping.javaClass != KeyMapping::class.java) {
            val classModId = resolveScreenModId(mapping.javaClass).trim().lowercase()
            if (classModId.isNotEmpty() && classModId != "unknown") {
                return classModId
            }
        }
        return "unknown"
    }

    private fun resolveModOwner(mapping: KeyMapping): Pair<String, String> {
        return modOwnerCache.computeIfAbsent(mapping.name) {
            detectModOwner(mapping)
        }
    }

    private fun detectModOwner(mapping: KeyMapping): Pair<String, String> {
        val name = mapping.name.lowercase()
        val category = mapping.category.lowercase()

        if (name in vanillaKeys || name.startsWith("key.hotbar.") || category in vanillaCategories) {
            return "minecraft" to "Minecraft"
        }

        val tokens = (name.split('.', ':', '/', '_', '-') + category.split('.', ':', '/', '_', '-'))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in ignoredGenericTokens }

        // 1. Exact modId match on tokens
        for (mod in loadedModsSorted) {
            if (mod.modId in tokens) {
                return mod.modId to mod.displayName
            }
        }

        // 2. Normalized modId or displayName match against category / name
        val normName = normalizeAlphaNum(name)
        val normCat = normalizeAlphaNum(category)
        val translatedCat = normalizeAlphaNum(Component.translatable(mapping.category).string)

        for (mod in loadedModsSorted) {
            val normId = normalizeAlphaNum(mod.modId)
            if (normId.length >= 3 && (normName.contains(normId) || normCat.contains(normId) || translatedCat.contains(normId))) {
                return mod.modId to mod.displayName
            }
            if (mod.normalizedName.length >= 4 && (normCat.contains(mod.normalizedName) || translatedCat.contains(mod.normalizedName))) {
                return mod.modId to mod.displayName
            }
        }

        if (name.startsWith("key.") && category.startsWith("key.categories.")) {
            val guess = category.removePrefix("key.categories.")
            val matched = loadedModsSorted.firstOrNull { it.modId.startsWith(guess) || guess.startsWith(it.modId) }
            if (matched != null) return matched.modId to matched.displayName
        }

        val fallbackLabel = Component.translatable(mapping.category).string
            .ifBlank { "Mod" }
        return "unknown" to fallbackLabel
    }

    private fun normalizeAlphaNum(input: String): String =
        input.lowercase().replace(Regex("[^a-z0-9]"), "")
}
