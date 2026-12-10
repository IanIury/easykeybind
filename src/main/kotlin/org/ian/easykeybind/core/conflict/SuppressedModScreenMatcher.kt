package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.model.ScreenDescriptor

/**
 * Pure Kotlin helper for matching whether a newly opening GUI screen belongs to a mod/package
 * whose keybindings on a still-held trigger key were suppressed in favor of a different chosen action.
 */
object SuppressedModScreenMatcher {

    data class SuppressedModScope(
        val allowedModIds: Set<String> = emptySet(),
        val allowedTokens: Set<String> = emptySet(),
        val suppressedModIds: Set<String> = emptySet(),
        val suppressedTokens: Set<String> = emptySet()
    )

    private val GENERIC_TOKENS = setOf(
        "key", "keys", "keybind", "keybinds", "keybinding", "keybindings",
        "categories", "category", "minecraft", "vanilla", "neoforge", "forge", "fabric",
        "client", "common", "server", "gui", "screen", "screens", "menu", "menus",
        "radial", "wheel", "hud", "overlay", "ui", "open", "close", "toggle",
        "hold", "press", "click", "action", "actions", "misc", "gameplay",
        "movement", "inventory", "multiplayer", "interface", "controls", "control",
        "input", "inputs", "system", "manager", "config", "settings", "window", "panel",
        "com", "net", "org", "io", "dev", "nl", "de", "me", "mod", "mods",
        "unknown", "default", "desc", "title", "tooltip", "scroll", "modifier",
        "main", "sub", "data", "util", "utils", "core", "api", "impl", "internal"
    )

    fun normalizeToken(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    fun extractDistinctiveTokens(vararg sources: String?): Set<String> {
        val tokens = LinkedHashSet<String>()
        for (source in sources) {
            if (source.isNullOrBlank()) continue
            val lower = source.lowercase()
            for (part in lower.split('.', ':', '/', '_', '-', '$', ' ')) {
                val clean = normalizeToken(part)
                if (clean.length >= 4 && clean !in GENERIC_TOKENS) {
                    tokens.add(clean)
                }
            }
            val joined = normalizeToken(lower)
            if (joined.length >= 6 && joined !in GENERIC_TOKENS && !lower.contains('.')) {
                tokens.add(joined)
            }
        }
        return tokens
    }

    fun shouldBlockScreenOpening(
        screen: ScreenDescriptor,
        scopes: Collection<SuppressedModScope>
    ): Boolean {
        if (scopes.isEmpty()) return false
        val screenModRaw = screen.modId.trim().lowercase()
        val screenModId = if (screenModRaw.isNotEmpty() && screenModRaw != "unknown") screenModRaw else ""
        val screenModNorm = normalizeToken(screenModId)
        val screenClassLower = screen.className.lowercase()
        val screenClassNorm = normalizeToken(screenClassLower)
        val screenPkgTokens = extractDistinctiveTokens(screenClassLower)

        for (scope in scopes) {
            if (scope.suppressedModIds.isEmpty() && scope.suppressedTokens.isEmpty()) continue

            val matchesAllowedMod =
                (screenModId.isNotEmpty() && (screenModId in scope.allowedModIds || screenModNorm in scope.allowedModIds)) ||
                    (screenModNorm.length >= 4 && screenModNorm in scope.allowedTokens) ||
                    screenPkgTokens.any { it in scope.allowedTokens }
            if (matchesAllowedMod) {
                continue
            }

            val matchesSuppressedMod =
                (screenModId.isNotEmpty() && (screenModId in scope.suppressedModIds || screenModNorm in scope.suppressedModIds)) ||
                    (screenModNorm.length >= 4 && screenModNorm in scope.suppressedTokens) ||
                    screenPkgTokens.any { it in scope.suppressedTokens } ||
                    scope.suppressedModIds.any { it.length >= 4 && screenClassNorm.contains(it) } ||
                    scope.suppressedTokens.any { it.length >= 5 && screenClassNorm.contains(it) }

            if (matchesSuppressedMod) {
                return true
            }
        }
        return false
    }
}
