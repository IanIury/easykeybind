package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.PackSource
import net.neoforged.fml.ModList
import net.neoforged.neoforge.resource.ResourcePackLoader
import java.nio.file.Files
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class CachedModIcon(
    val textureId: ResourceLocation,
    val width: Int,
    val height: Int,
    val isFallback: Boolean
)

/**
 * Extracts official mod logos from mods.toml (via ModList + ResourcePackLoader / IModFile),
 * registers them as DynamicTextures on Minecraft's TextureManager, and caches a sleek
 * procedural fallback icon if a mod does not ship a logoFile.
 */
object ModIconCache {

    private val cache = ConcurrentHashMap<String, CachedModIcon>()

    fun getIcon(modId: String): CachedModIcon {
        val normalizedId = modId.ifBlank { "unknown" }
        return cache.computeIfAbsent(normalizedId) { loadOrGenerateIcon(it) }
    }

    fun clear() {
        val mc = Minecraft.getInstance()
        val tm = mc.textureManager
        cache.values.forEach { entry ->
            runCatching { tm.release(entry.textureId) }
        }
        cache.clear()
    }

    private fun loadOrGenerateIcon(modId: String): CachedModIcon {
        val mc = Minecraft.getInstance()
        val tm = mc.textureManager

        val loaded = when (modId) {
            ResourceLocation.DEFAULT_NAMESPACE -> loadMinecraftIcon()
            else -> loadModLogoImage(modId)
        }

        if (loaded != null) {
            val (image, blur) = loaded
            val width = image.width.coerceAtLeast(1)
            val height = image.height.coerceAtLeast(1)
            val dynamicTexture = object : DynamicTexture(image) {
                override fun upload() {
                    bind()
                    val px = pixels ?: return
                    px.upload(0, 0, 0, 0, 0, px.width, px.height, blur, false, false, false)
                }
            }
            val safeName = "easykeybind_logo_${sanitizePath(modId)}"
            val location = tm.register(safeName, dynamicTexture)
            return CachedModIcon(location, width, height, isFallback = false)
        }

        val fallbackImage = buildFallbackBadge(modId)
        val fallbackTex = DynamicTexture(fallbackImage)
        val location = tm.register("easykeybind_fallback_${sanitizePath(modId)}", fallbackTex)
        return CachedModIcon(location, fallbackImage.width, fallbackImage.height, isFallback = true)
    }

    private fun loadMinecraftIcon(): Pair<NativeImage, Boolean>? {
        return runCatching {
            val pack = Minecraft.getInstance().vanillaPackResources
            val rootStream = pack.getRootResource("pack.png")
                ?: pack.getResource(PackType.CLIENT_RESOURCES, ResourceLocation.withDefaultNamespace("textures/block/crafting_table_front.png"))
            rootStream?.get()?.use { stream ->
                NativeImage.read(stream) to false
            }
        }.getOrNull()
    }

    private fun loadModLogoImage(modId: String): Pair<NativeImage, Boolean>? {
        val container = ModList.get().getModContainerById(modId).orElse(null) ?: return null
        val modInfo = container.modInfo
        val logoFile = modInfo.logoFile.orElse(null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val segments = logoFile.split('/', '\\').filter { it.isNotEmpty() }.toTypedArray()
        if (segments.isEmpty()) return null

        // Primary path: ModListScreen-compatible ResourcePackLoader lookup
        val fromPack = runCatching {
            val packSupplier = ResourcePackLoader.getPackFor(modId).orElse(null) ?: return@runCatching null
            val info = PackLocationInfo("mod/$modId", Component.empty(), PackSource.BUILT_IN, Optional.empty())
            packSupplier.openPrimary(info).use { packResources: PackResources ->
                val supplier = packResources.getRootResource(*segments) ?: return@use null
                supplier.get().use { stream -> NativeImage.read(stream) }
            }
        }.getOrNull()

        if (fromPack != null) {
            return fromPack to modInfo.logoBlur
        }

        // Secondary path: direct IModFile resource lookup (handles nested/relative paths in dev & jar)
        val fromFile = runCatching {
            val resourcePath = modInfo.owningFile?.file?.findResource(*segments) ?: return@runCatching null
            if (!Files.exists(resourcePath)) return@runCatching null
            Files.newInputStream(resourcePath).use { stream -> NativeImage.read(stream) }
        }.getOrNull()

        return fromFile?.let { it to modInfo.logoBlur }
    }

    /**
     * Builds a crisp 32x32 procedural keycap/emblem badge in ABGR NativeImage format.
     */
    private fun buildFallbackBadge(modId: String): NativeImage {
        val size = 32
        val img = NativeImage(NativeImage.Format.RGBA, size, size, false)

        val hueSeed = abs(modId.hashCode()) % 360
        val accentRgb = hsbToRgb(hueSeed / 360f, 0.58f, 0.90f)
        val bgDark = packAbgr(215, 22, 26, 36)
        val bgInner = packAbgr(230, 32, 38, 52)
        val borderAbgr = rgbToAbgr(240, accentRgb)
        val glyphAbgr = packAbgr(245, 238, 244, 255)

        for (y in 0 until size) {
            for (x in 0 until size) {
                val edgeDist = minOf(x, y, size - 1 - x, size - 1 - y)
                val corner = (x < 3 && y < 3 && x + y < 3) ||
                    (x > size - 4 && y < 3 && (size - 1 - x) + y < 3) ||
                    (x < 3 && y > size - 4 && x + (size - 1 - y) < 3) ||
                    (x > size - 4 && y > size - 4 && (size - 1 - x) + (size - 1 - y) < 3)

                if (corner) {
                    img.setPixelRGBA(x, y, 0)
                } else if (edgeDist <= 1) {
                    img.setPixelRGBA(x, y, borderAbgr)
                } else if (edgeDist <= 4) {
                    img.setPixelRGBA(x, y, bgDark)
                } else {
                    img.setPixelRGBA(x, y, bgInner)
                }
            }
        }

        // Draw a minimal keycap emblem in the center
        for (y in 10..21) {
            for (x in 9..22) {
                val onFrame = x == 9 || x == 22 || y == 10 || y == 21
                val onInner = (x in 13..18 && y in 14..17)
                if (onFrame) {
                    img.setPixelRGBA(x, y, glyphAbgr)
                } else if (onInner) {
                    img.setPixelRGBA(x, y, borderAbgr)
                }
            }
        }
        return img
    }

    private fun sanitizePath(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9_.-]"), "_").ifBlank { "unknown" }

    private fun packAbgr(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((b and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (r and 0xFF)

    private fun rgbToAbgr(a: Int, rgb: Int): Int {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return packAbgr(a, r, g, b)
    }

    private fun hsbToRgb(hue: Float, sat: Float, bri: Float): Int {
        val h = (hue - kotlin.math.floor(hue)) * 6.0f
        val f = h - kotlin.math.floor(h)
        val p = bri * (1.0f - sat)
        val q = bri * (1.0f - sat * f)
        val t = bri * (1.0f - sat * (1.0f - f))
        val (r, g, b) = when (h.toInt()) {
            0 -> Triple(bri, t, p)
            1 -> Triple(q, bri, p)
            2 -> Triple(p, bri, t)
            3 -> Triple(p, q, bri)
            4 -> Triple(t, p, bri)
            else -> Triple(bri, p, q)
        }
        return ((r * 255).toInt() shl 16) or ((g * 255).toInt() shl 8) or (b * 255).toInt()
    }
}
