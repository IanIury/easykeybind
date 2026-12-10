package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.model.BlockCheckMode
import org.ian.easykeybind.core.model.BlockDescriptor
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.EffectDescriptor
import org.ian.easykeybind.core.model.EntityCheckMode
import org.ian.easykeybind.core.model.EntityDescriptor
import org.ian.easykeybind.core.model.HandFilter
import org.ian.easykeybind.core.model.InventoryScope
import org.ian.easykeybind.core.model.ItemDescriptor
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.PlayerStateSnapshot
import org.ian.easykeybind.core.model.RuleGroup
import org.ian.easykeybind.core.model.RuleScope
import org.ian.easykeybind.core.model.ScreenDescriptor
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.model.VisibilityCondition

/**
 * Pure unified target token matcher supporting:
 * - `#any` (matches any non-empty/non-air target present in the evaluated scope)
 * - `#empty` (matches when the evaluated scope is empty / null / air)
 * - `#interactable` (matches right-click interactable blocks or entities)
 * - `#vanilla` (matches namespace `minecraft`)
 * - `#modid` (matches namespace `modid`)
 * - `#tag:path` (matches native Minecraft/NeoForge item, block, or entity tags)
 * - `namespace:id` (exact registry ID match, or class/simple name match for GUI screens)
 */
object TargetMatcher {

    fun matchesItem(item: ItemDescriptor, targets: List<String>): Boolean {
        if (targets.isEmpty()) return false
        for (raw in targets) {
            if (matchesItemToken(item, raw)) return true
        }
        return false
    }

    fun matchesItemToken(item: ItemDescriptor, rawTarget: String): Boolean {
        val token = rawTarget.trim().lowercase()
        if (token.isEmpty() || token == "#empty") return false
        if (token == "#any") return true
        if (token == "#vanilla") {
            return item.modId.equals("minecraft", ignoreCase = true)
        }
        if (token.startsWith("#")) {
            val body = token.removePrefix("#")
            if (body.isEmpty()) return false
            return if (':' in body) {
                item.tags.any { it.removePrefix("#").equals(body, ignoreCase = true) }
            } else {
                item.modId.equals(body, ignoreCase = true)
            }
        }
        return if (':' in token) {
            item.itemId.equals(token, ignoreCase = true)
        } else {
            item.itemId.equals("minecraft:$token", ignoreCase = true) ||
                item.itemId.equals(token, ignoreCase = true)
        }
    }

    fun matchesEntity(entity: EntityDescriptor, targets: List<String>): Boolean {
        if (targets.isEmpty()) return false
        for (raw in targets) {
            if (matchesEntityToken(entity, raw)) return true
        }
        return false
    }

    fun matchesEntityToken(entity: EntityDescriptor, rawTarget: String): Boolean {
        val token = rawTarget.trim().lowercase()
        if (token.isEmpty() || token == "#empty") return false
        if (token == "#any") return true
        if (token == "#interactable") return entity.isInteractable
        if (token == "#vanilla") {
            return entity.modId.equals("minecraft", ignoreCase = true)
        }
        if (token.startsWith("#")) {
            val body = token.removePrefix("#")
            if (body.isEmpty()) return false
            return if (':' in body) {
                entity.tags.any { it.removePrefix("#").equals(body, ignoreCase = true) }
            } else {
                entity.modId.equals(body, ignoreCase = true)
            }
        }
        return if (':' in token) {
            entity.entityId.equals(token, ignoreCase = true)
        } else {
            entity.entityId.equals("minecraft:$token", ignoreCase = true) ||
                entity.entityId.equals(token, ignoreCase = true)
        }
    }

    fun matchesBlock(block: BlockDescriptor, targets: List<String>): Boolean {
        if (targets.isEmpty() || block.isAir) return false
        for (raw in targets) {
            if (matchesBlockToken(block, raw)) return true
        }
        return false
    }

    fun matchesBlockToken(block: BlockDescriptor, rawTarget: String): Boolean {
        if (block.isAir) return false
        val token = rawTarget.trim().lowercase()
        if (token.isEmpty() || token == "#empty") return false
        if (token == "#any") return true
        if (token == "#interactable") return block.isInteractable
        if (token == "#vanilla") {
            return block.modId.equals("minecraft", ignoreCase = true)
        }
        if (token.startsWith("#")) {
            val body = token.removePrefix("#")
            if (body.isEmpty()) return false
            return if (':' in body) {
                block.tags.any { it.removePrefix("#").equals(body, ignoreCase = true) }
            } else {
                block.modId.equals(body, ignoreCase = true)
            }
        }
        return if (':' in token) {
            block.blockId.equals(token, ignoreCase = true)
        } else {
            block.blockId.equals("minecraft:$token", ignoreCase = true) ||
                block.blockId.equals(token, ignoreCase = true)
        }
    }

    fun matchesEffect(effect: EffectDescriptor, targets: List<String>): Boolean {
        if (targets.isEmpty()) return false
        for (raw in targets) {
            if (matchesEffectToken(effect, raw)) return true
        }
        return false
    }

    fun matchesEffectToken(effect: EffectDescriptor, rawTarget: String): Boolean {
        val token = rawTarget.trim().lowercase()
        if (token.isEmpty() || token == "#empty") return false
        if (token == "#any") return true
        if (token == "#vanilla") {
            return effect.modId.equals("minecraft", ignoreCase = true)
        }
        if (token.startsWith("#")) {
            val body = token.removePrefix("#")
            if (body.isEmpty()) return false
            return effect.modId.equals(body, ignoreCase = true)
        }
        return if (':' in token) {
            effect.effectId.equals(token, ignoreCase = true)
        } else {
            effect.effectId.equals("minecraft:$token", ignoreCase = true) ||
                effect.effectId.equals(token, ignoreCase = true)
        }
    }

    fun matchesScreen(screen: ScreenDescriptor, targets: List<String>): Boolean {
        if (targets.isEmpty()) return false
        for (raw in targets) {
            if (matchesScreenToken(screen, raw)) return true
        }
        return false
    }

    fun matchesScreenToken(screen: ScreenDescriptor, rawTarget: String): Boolean {
        val token = rawTarget.trim()
        if (token.isEmpty()) return false
        val lower = token.lowercase()
        if (lower == "#empty") return false
        if (lower == "#any") return true
        if (lower == "#vanilla") {
            return screen.modId.equals("minecraft", ignoreCase = true)
        }
        if (lower.startsWith("#")) {
            val body = lower.removePrefix("#")
            if (body.isEmpty()) return false
            return screen.modId.equals(body, ignoreCase = true)
        }
        return screen.className.equals(token, ignoreCase = true) ||
            screen.simpleName.equals(token, ignoreCase = true) ||
            screen.className.endsWith(".$token", ignoreCase = true) ||
            screen.className.endsWith("\$$token", ignoreCase = true)
    }

    val PRIMARY_PLAYER_STATE_TOKENS: List<String> = listOf(
        "standing",
        "walking",
        "sprinting",
        "sneaking",
        "airborne",
        "on_ground",
        "swimming",
        "in_water",
        "in_lava",
        "elytra_flying",
        "climbing",
        "blocking",
        "using_item",
        "riding",
        "crawling"
    )

    val PLAYER_STATE_TOKENS: List<String> = listOf(
        "standing",
        "normal",
        "walking",
        "sprinting",
        "sneaking",
        "crouching",
        "airborne",
        "jumping",
        "on_ground",
        "swimming",
        "in_water",
        "in_lava",
        "elytra_flying",
        "gliding",
        "climbing",
        "blocking",
        "using_item",
        "riding",
        "crawling"
    )

    private val VALID_PLAYER_STATE_TOKEN_SET: Set<String> = PLAYER_STATE_TOKENS.toHashSet()

    fun isValidPlayerStateToken(rawTarget: String): Boolean {
        val token = rawTarget.trim().lowercase()
        return token == "#any" || token == "#empty" || token in VALID_PLAYER_STATE_TOKEN_SET
    }

    fun matchesPlayerState(state: PlayerStateSnapshot, targets: List<String>): Boolean {
        if (targets.isEmpty()) return false
        for (raw in targets) {
            if (matchesPlayerStateToken(state, raw)) return true
        }
        return false
    }

    fun matchesPlayerStateToken(state: PlayerStateSnapshot, rawTarget: String): Boolean {
        val token = rawTarget.trim().lowercase()
        if (token.isEmpty() || token == "#empty") return false
        if (token == "#any") return true
        return when (token) {
            "standing", "normal" -> state.isStanding
            "walking" -> state.isWalking
            "sprinting" -> state.isSprinting
            "sneaking", "crouching" -> state.isCrouching
            "swimming" -> state.isSwimming
            "in_water" -> state.isInWater
            "in_lava" -> state.isInLava
            "airborne", "jumping" -> state.isAirborne
            "on_ground" -> state.onGround
            "elytra_flying", "gliding" -> state.isFallFlying
            "climbing" -> state.onClimbable
            "blocking" -> state.isBlocking
            "using_item" -> state.isUsingItem
            "riding" -> state.isPassenger
            "crawling" -> state.isCrawling
            else -> false
        }
    }
}

/**
 * Pure evaluator for advanced multi-group Smart Visibility Rules.
 * Decoupled from Minecraft/NeoForge/LWJGL APIs.
 *
 * Evaluation semantics:
 * - No groups (or all groups empty) => visible (`true`).
 * - A `RuleGroup` is evaluated only when its `RuleScope` matches `context.isScreenOpen`.
 * - Within a `RuleGroup`, all conditions must be true (`AND`).
 * - Across groups, at least one scope-compatible `RuleGroup` must evaluate to true (`OR`).
 */
object SmartRuleEvaluator {

    fun evaluate(rule: SmartRuleCondition?, context: PlayerRuleContext): Boolean {
        if (rule == null || rule.isEmpty) return true
        val activeGroups = rule.groups.filter { !it.isEmpty }
        if (activeGroups.isEmpty()) return true
        return activeGroups.any { evaluateGroup(it, context) }
    }

    fun evaluateGroup(group: RuleGroup, context: PlayerRuleContext): Boolean {
        if (group.isEmpty) return false
        if (!matchesScope(group.scope, context.isScreenOpen)) return false
        return group.conditions.all { evaluateCondition(it, context) }
    }

    fun matchesScope(scope: RuleScope, isScreenOpen: Boolean): Boolean = when (scope) {
        RuleScope.ANY -> true
        RuleScope.IN_GAME -> !isScreenOpen
        RuleScope.GUI -> isScreenOpen
    }

    fun evaluateCondition(condition: VisibilityCondition, context: PlayerRuleContext): Boolean {
        val cleanTargets = condition.targets.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanTargets.isEmpty()) return true
        val rawMatch = matchesConditionRaw(condition, cleanTargets, context)
        return if (condition.inverted) !rawMatch else rawMatch
    }

    private fun matchesConditionRaw(
        condition: VisibilityCondition,
        targets: List<String>,
        context: PlayerRuleContext
    ): Boolean {
        val hasEmptyToken = targets.any { it.equals("#empty", ignoreCase = true) }
        return when (condition.type) {
            ConditionType.HOLDING_ITEM -> {
                val emptyMatch = hasEmptyToken && when (condition.handFilter) {
                    HandFilter.MAIN_HAND -> context.mainHandItem == null
                    HandFilter.OFF_HAND -> context.offHandItem == null
                    HandFilter.EITHER_HAND -> context.mainHandItem == null && context.offHandItem == null
                }
                val itemMatch = when (condition.handFilter) {
                    HandFilter.MAIN_HAND ->
                        context.mainHandItem?.let { TargetMatcher.matchesItem(it, targets) } == true
                    HandFilter.OFF_HAND ->
                        context.offHandItem?.let { TargetMatcher.matchesItem(it, targets) } == true
                    HandFilter.EITHER_HAND ->
                        (context.mainHandItem?.let { TargetMatcher.matchesItem(it, targets) } == true) ||
                            (context.offHandItem?.let { TargetMatcher.matchesItem(it, targets) } == true)
                }
                emptyMatch || itemMatch
            }
            ConditionType.INVENTORY_CURIOS -> {
                val emptyMatch = hasEmptyToken && when (condition.inventoryScope) {
                    InventoryScope.ANY_INVENTORY -> context.inventoryItems.isEmpty()
                    InventoryScope.CURIOS_EQUIPPED -> context.curiosItems.isEmpty()
                    InventoryScope.INVENTORY_AND_CURIOS ->
                        context.inventoryItems.isEmpty() && context.curiosItems.isEmpty()
                    InventoryScope.HOVERED_SLOT_GUI ->
                        context.isScreenOpen && context.hoveredSlotItem == null
                }
                val itemMatch = when (condition.inventoryScope) {
                    InventoryScope.ANY_INVENTORY ->
                        context.inventoryItems.any { TargetMatcher.matchesItem(it, targets) }
                    InventoryScope.CURIOS_EQUIPPED ->
                        context.curiosItems.any { TargetMatcher.matchesItem(it, targets) }
                    InventoryScope.INVENTORY_AND_CURIOS ->
                        context.inventoryItems.any { TargetMatcher.matchesItem(it, targets) } ||
                            context.curiosItems.any { TargetMatcher.matchesItem(it, targets) }
                    InventoryScope.HOVERED_SLOT_GUI ->
                        context.isScreenOpen &&
                            context.hoveredSlotItem?.let { TargetMatcher.matchesItem(it, targets) } == true
                }
                emptyMatch || itemMatch
            }
            ConditionType.RIDING_ENTITY -> {
                val emptyMatch = hasEmptyToken && context.ridingEntity == null
                val entityMatch = context.ridingEntity?.let { TargetMatcher.matchesEntity(it, targets) } == true
                emptyMatch || entityMatch
            }
            ConditionType.GUI_SCREEN -> {
                val emptyMatch = hasEmptyToken && (!context.isScreenOpen || context.currentScreen == null)
                val screenMatch = context.isScreenOpen &&
                    context.currentScreen?.let { TargetMatcher.matchesScreen(it, targets) } == true
                emptyMatch || screenMatch
            }
            ConditionType.EFFECTS -> {
                val emptyMatch = hasEmptyToken && context.activeEffects.isEmpty()
                val effectMatch = context.activeEffects.any { TargetMatcher.matchesEffect(it, targets) }
                emptyMatch || effectMatch
            }
            ConditionType.ENTITY_TARGET_NEARBY -> {
                when (condition.entityMode) {
                    EntityCheckMode.LOOKING_AT -> {
                        val emptyMatch = hasEmptyToken && context.lookedAtEntity == null
                        val entityMatch =
                            context.lookedAtEntity?.let { TargetMatcher.matchesEntity(it, targets) } == true
                        emptyMatch || entityMatch
                    }
                    EntityCheckMode.NEARBY -> {
                        val maxDist = condition.nearbyRadius.coerceIn(1.0, 32.0)
                        val inRange = context.nearbyEntities.filter { it.distance <= maxDist }
                        val emptyMatch = hasEmptyToken && inRange.isEmpty()
                        val entityMatch = inRange.any { TargetMatcher.matchesEntity(it, targets) }
                        emptyMatch || entityMatch
                    }
                }
            }
            ConditionType.BLOCK -> {
                when (condition.blockMode) {
                    BlockCheckMode.LOOKING_AT -> {
                        val block = context.lookedAtBlock
                        val emptyMatch = hasEmptyToken && (block == null || block.isAir)
                        val blockMatch = block?.let { TargetMatcher.matchesBlock(it, targets) } == true
                        emptyMatch || blockMatch
                    }
                    BlockCheckMode.STANDING_ON -> {
                        val block = context.standingOnBlock
                        val emptyMatch = hasEmptyToken && (block == null || block.isAir)
                        val blockMatch = block?.let { TargetMatcher.matchesBlock(it, targets) } == true
                        emptyMatch || blockMatch
                    }
                    BlockCheckMode.NEARBY -> {
                        val maxDist = condition.nearbyRadius.coerceIn(1.0, 16.0)
                        val nonAirInRange = context.nearbyBlocks.filter { !it.isAir && it.distance <= maxDist }
                        val emptyMatch = hasEmptyToken && nonAirInRange.isEmpty()
                        val blockMatch = nonAirInRange.any { TargetMatcher.matchesBlock(it, targets) }
                        emptyMatch || blockMatch
                    }
                }
            }
            ConditionType.PLAYER_STATE -> {
                val state = context.playerState
                val emptyMatch = hasEmptyToken && state == null
                val stateMatch = state != null && TargetMatcher.matchesPlayerState(state, targets)
                emptyMatch || stateMatch
            }
        }
    }
}

