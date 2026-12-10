package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.ResourceLocation
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeRepository
import org.ian.easykeybind.core.theme.UiThemeProfile
import org.lwjgl.opengl.GL11
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class ThemeTextureSlot(val fileName: String) {
    RADIAL_OVERLAY("radial_overlay.png"),
    CENTER_FRAME("center_frame.png"),
    PARTICLE("particle.png")
}

data class CachedThemeTexture(
    val textureId: ResourceLocation,
    val width: Int,
    val height: Int
)

/**
 * Lazy-loads and caches custom PNG theme textures (`radial_overlay.png`, `center_frame.png`, `particle.png`)
 * from `config/easykeybind/themes/<theme_id>/` or Resource Packs (`assets/easykeybind/themes/<theme_id>/`)
 * without any per-frame disk I/O.
 */
object ThemeTextureCache {

    private data class CacheKey(
        val themeId: String,
        val slot: ThemeTextureSlot
    )

    private val cache = ConcurrentHashMap<CacheKey, Optional<CachedThemeTexture>>()

    @Volatile
    private var configThemesDir: Path? = null

    fun attachThemesDirectory(themesDir: Path) {
        configThemesDir = themesDir
    }

    fun getTexture(themeId: String, slot: ThemeTextureSlot): CachedThemeTexture? {
        val cleanId = ThemeColorUtils.sanitizeThemeId(themeId)
        val key = CacheKey(cleanId, slot)
        val cached = cache[key]
        if (cached != null) {
            return cached.orElse(null)
        }
        val loaded = loadTexture(cleanId, slot)
        cache[key] = Optional.ofNullable(loaded)
        return loaded
    }

    fun hasAnyCustomTexture(themeId: String): Boolean {
        return getTexture(themeId, ThemeTextureSlot.RADIAL_OVERLAY) != null ||
            getTexture(themeId, ThemeTextureSlot.CENTER_FRAME) != null ||
            getTexture(themeId, ThemeTextureSlot.PARTICLE) != null
    }

    fun clearAndRelease() {
        val mc = Minecraft.getInstance()
        val tm = mc.textureManager
        for (entry in cache.values) {
            entry.ifPresent { tex ->
                runCatching { tm.release(tex.textureId) }
            }
        }
        cache.clear()
    }

    fun discoverResourcePackThemes(repo: ThemeRepository): List<UiThemeProfile> {
        val mc = Minecraft.getInstance()
        val rm = mc.resourceManager ?: return emptyList()
        val found = ArrayList<UiThemeProfile>()
        runCatching {
            val resources = rm.listResources("themes") { loc ->
                loc.namespace == "easykeybind" && loc.path.endsWith("/theme.json")
            }
            for ((loc, resource) in resources) {
                // Expected path: themes/<theme_id>/theme.json
                val parts = loc.path.split('/')
                if (parts.size != 3) continue
                val folderId = parts[1]
                if (folderId.startsWith("_") || folderId.startsWith(".")) continue
                runCatching {
                    resource.open().bufferedReader(Charsets.UTF_8).use { reader ->
                        val json = reader.readText()
                        repo.parseThemeJson(json, fallbackId = folderId, sourceLabel = "resource_pack")?.let {
                            found += it
                        }
                    }
                }
            }
        }
        return found
    }

    fun blitCentered(
        guiGraphics: GuiGraphics,
        tex: CachedThemeTexture,
        centerX: Float,
        centerY: Float,
        targetWidth: Float,
        targetHeight: Float,
        alpha: Float = 1.0f,
        red: Float = 1f,
        green: Float = 1f,
        blue: Float = 1f
    ) {
        val w = targetWidth.roundToInt().coerceAtLeast(1)
        val h = targetHeight.roundToInt().coerceAtLeast(1)
        val drawX = (centerX - w * 0.5f).roundToInt()
        val drawY = (centerY - h * 0.5f).roundToInt()

        guiGraphics.flush()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()

        val glTex = Minecraft.getInstance().textureManager.getTexture(tex.textureId)
        RenderSystem.bindTexture(glTex.id)
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)

        guiGraphics.setColor(red, green, blue, alpha.coerceIn(0f, 1f))
        guiGraphics.blit(
            tex.textureId,
            drawX,
            drawY,
            w,
            h,
            0f,
            0f,
            tex.width,
            tex.height,
            tex.width,
            tex.height
        )
        guiGraphics.flush()
        guiGraphics.setColor(1f, 1f, 1f, 1f)
    }

    private fun loadTexture(themeId: String, slot: ThemeTextureSlot): CachedThemeTexture? {
        val image = loadFromConfigDisk(themeId, slot) ?: loadFromResourcePack(themeId, slot) ?: return null
        val w = image.width.coerceAtLeast(1)
        val h = image.height.coerceAtLeast(1)
        val dynamicTex = object : DynamicTexture(image) {
            override fun upload() {
                bind()
                val px = pixels ?: return
                px.upload(0, 0, 0, 0, 0, px.width, px.height, true, false, false, false)
            }
        }
        val safeSlot = slot.name.lowercase()
        val regName = "easykeybind_theme_${themeId}_$safeSlot"
        val location = Minecraft.getInstance().textureManager.register(regName, dynamicTex)
        return CachedThemeTexture(location, w, h)
    }

    private fun loadFromConfigDisk(themeId: String, slot: ThemeTextureSlot): NativeImage? {
        val baseDir = configThemesDir ?: return null
        val file = baseDir.resolve(themeId).resolve(slot.fileName)
        if (!Files.isRegularFile(file)) return null
        return runCatching {
            Files.newInputStream(file).use { stream -> NativeImage.read(stream) }
        }.getOrNull()
    }

    private fun loadFromResourcePack(themeId: String, slot: ThemeTextureSlot): NativeImage? {
        val mc = Minecraft.getInstance()
        val rm = mc.resourceManager ?: return null
        val loc = ResourceLocation.fromNamespaceAndPath("easykeybind", "themes/$themeId/${slot.fileName}")
        val res = rm.getResource(loc).orElse(null) ?: return null
        return runCatching {
            res.open().use { stream -> NativeImage.read(stream) }
        }.getOrNull()
    }
}
