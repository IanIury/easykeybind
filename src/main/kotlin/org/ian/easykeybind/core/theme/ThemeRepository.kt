package org.ian.easykeybind.core.theme

import com.google.gson.GsonBuilder
import java.nio.file.Files
import java.nio.file.Path

/**
 * Pure Kotlin repository for loading, saving, and reloading EasyKeybind UI themes
 * from `config/easykeybind/themes/<theme_id>/theme.json`, built-in presets, and resource packs.
 */
class ThemeRepository(private val configDir: Path) {

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    val themesDir: Path = configDir.resolve("themes")

    @Volatile
    private var cachedThemes: List<UiThemeProfile> = BuiltInThemes.ALL

    @Volatile
    private var lastResourcePackThemes: List<UiThemeProfile> = emptyList()

    fun ensureTemplates() {
        Files.createDirectories(themesDir)
        ThemeTemplateGenerator.ensureTemplatesExist(themesDir)
    }

    fun getThemes(): List<UiThemeProfile> = cachedThemes

    fun findById(themeId: String): UiThemeProfile? {
        val cleanId = ThemeColorUtils.sanitizeThemeId(themeId)
        return cachedThemes.firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
            ?: cachedThemes.firstOrNull { it.id.equals(themeId.trim(), ignoreCase = true) }
    }

    @Synchronized
    fun reload(resourcePackThemes: List<UiThemeProfile> = lastResourcePackThemes): List<UiThemeProfile> {
        lastResourcePackThemes = resourcePackThemes
        ensureTemplates()

        val byId = LinkedHashMap<String, UiThemeProfile>()
        for (builtIn in BuiltInThemes.ALL) {
            byId[builtIn.id] = builtIn
        }
        for (rp in resourcePackThemes) {
            val clean = rp.copy(isBuiltIn = false, sourceLabel = "resource_pack").normalized()
            byId[clean.id] = clean
        }

        val customDiskThemes = loadDiskThemes()
        for (disk in customDiskThemes) {
            byId[disk.id] = disk
        }

        // Order: Built-in canonical order first, then custom themes sorted alphabetically
        val builtInOrdered = BuiltInThemes.ALL.mapNotNull { byId[it.id] }
        val builtInIds = BuiltInThemes.BY_ID.keys
        val extrasOrdered = byId.values
            .filter { it.id !in builtInIds }
            .sortedBy { it.displayName.lowercase() }

        val merged = builtInOrdered + extrasOrdered
        cachedThemes = merged
        return merged
    }

    @Synchronized
    fun saveCustomTheme(profile: UiThemeProfile): UiThemeProfile {
        ensureTemplates()
        val rawId = ThemeColorUtils.sanitizeThemeId(profile.id.ifBlank { profile.displayName })
        val safeId = if (rawId in BuiltInThemes.BY_ID) "${rawId}_custom" else rawId
        val normalized = profile.copy(
            id = safeId,
            displayName = profile.displayName.trim().ifBlank { safeId },
            isBuiltIn = false,
            sourceLabel = "config"
        ).normalized()

        val themeFolder = themesDir.resolve(normalized.id)
        Files.createDirectories(themeFolder)
        val themeFile = themeFolder.resolve("theme.json")
        val dto = UiThemeDto.fromProfile(normalized)
        Files.writeString(themeFile, gson.toJson(dto))
        reload(lastResourcePackThemes)
        return findById(normalized.id) ?: normalized
    }

    fun parseThemeJson(json: String, fallbackId: String, sourceLabel: String): UiThemeProfile? {
        if (json.isBlank()) return null
        return runCatching {
            val dto = gson.fromJson(json, UiThemeDto::class.java) ?: return null
            dto.toProfile(fallbackId = fallbackId, sourceLabel = sourceLabel)
        }.getOrNull()
    }

    fun hasCustomPngFiles(themeId: String): Boolean {
        val dir = themesDir.resolve(ThemeColorUtils.sanitizeThemeId(themeId))
        if (!Files.isDirectory(dir)) return false
        return Files.exists(dir.resolve("radial_overlay.png")) ||
            Files.exists(dir.resolve("center_frame.png")) ||
            Files.exists(dir.resolve("particle.png"))
    }

    private fun loadDiskThemes(): List<UiThemeProfile> {
        if (!Files.isDirectory(themesDir)) return emptyList()
        val result = ArrayList<UiThemeProfile>()
        runCatching {
            Files.list(themesDir).use { stream ->
                stream.filter { Files.isDirectory(it) }
                    .forEach { dir ->
                        val folderName = dir.fileName.toString()
                        if (folderName.startsWith("_") || folderName.startsWith(".")) return@forEach
                        val themeJsonPath = dir.resolve("theme.json")
                        if (!Files.isRegularFile(themeJsonPath)) return@forEach
                        runCatching {
                            val json = Files.readString(themeJsonPath)
                            val parsed = parseThemeJson(json, fallbackId = folderName, sourceLabel = "config")
                            if (parsed != null) {
                                result += parsed
                            }
                        }
                    }
            }
        }
        return result
    }
}
