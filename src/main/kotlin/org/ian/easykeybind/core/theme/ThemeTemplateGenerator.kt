package org.ian.easykeybind.core.theme

import com.google.gson.GsonBuilder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin generator for custom theme PNG guide templates & `theme_example.json`
 * inside `config/easykeybind/themes/_template/`.
 * Zero AWT / Minecraft / LWJGL dependencies.
 */
object ThemeTemplateGenerator {

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun ensureTemplatesExist(themesDir: Path) {
        val templateDir = themesDir.resolve("_template")
        Files.createDirectories(templateDir)

        val radialFile = templateDir.resolve("radial_overlay_template.png")
        if (!Files.exists(radialFile)) {
            Files.write(radialFile, generateRadialOverlayTemplatePng())
        }

        val centerFile = templateDir.resolve("center_frame_template.png")
        if (!Files.exists(centerFile)) {
            Files.write(centerFile, generateCenterFrameTemplatePng())
        }

        val particleFile = templateDir.resolve("particle_template.png")
        if (!Files.exists(particleFile)) {
            Files.write(particleFile, generateParticleTemplatePng())
        }

        val exampleJsonFile = templateDir.resolve("theme_example.json")
        if (!Files.exists(exampleJsonFile)) {
            Files.writeString(exampleJsonFile, buildExampleThemeJson())
        }
    }

    fun buildExampleThemeJson(): String {
        val dto = UiThemeDto(
            _comment = "Copy this folder to config/easykeybind/themes/<your_theme_id>/, rename this file to theme.json, and customize!",
            _instructions = listOf(
                "Optional custom PNGs in the same folder: radial_overlay.png (512x512), center_frame.png (128x128), particle.png (16x16 or 32x32).",
                "Valid borderStyle values: THIN, MEDIUM, GLOW.",
                "Valid particleEffect values: NONE, FALLING_PETALS, RISING_EMBERS, FLOATING_RUNES, SCULK_PULSE.",
                "panelOpacity range: 0.15 to 1.0. radialQualitySegments range: 128 to 180. particleCount max: 24."
            ),
            id = "my_custom_theme",
            displayName = "My Custom Theme",
            accentColor = "#38BDF8",
            secondaryColor = "#A855F7",
            panelBgColor = "#0D1117",
            panelOpacity = 0.80f,
            borderColor = "#38BDF8",
            borderAlpha = 0.45f,
            borderStyle = ThemeBorderStyle.MEDIUM.name,
            textColor = "#F8FAFC",
            mutedTextColor = "#8B98AC",
            radialQualitySegments = 160,
            pulseAnimation = true,
            particleEffect = ThemeParticleEffect.FLOATING_RUNES.name,
            particleCount = 16
        )
        return gson.toJson(dto)
    }

    /**
     * 512x512 transparent RGBA guide template for `radial_overlay.png`:
     * - Clean outer ring guide (r=236..244)
     * - Inner hub safe cutout ring guide (r=74..78)
     * - 8 faint radial 45-degree alignment tick marks
     */
    fun generateRadialOverlayTemplatePng(): ByteArray {
        val size = 512
        val pixels = IntArray(size * size)
        val cx = (size - 1) * 0.5f
        val cy = (size - 1) * 0.5f

        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = x - cx
                val dy = y - cy
                val dist = hypot(dx, dy)

                var alpha = 0f
                var color = 0xFFFFFF

                // Outer silhouette border ring guide (r = 240, width = 3.2px)
                val outerRingDist = abs(dist - 240f)
                if (outerRingDist < 2.2f) {
                    val a = (1f - outerRingDist / 2.2f) * 0.72f
                    alpha = max(alpha, a)
                    color = 0x38BDF8
                }

                // Secondary decorative inner boundary guide (r = 226)
                val innerTrimDist = abs(dist - 226f)
                if (innerTrimDist < 1.3f) {
                    val a = (1f - innerTrimDist / 1.3f) * 0.35f
                    if (a > alpha) {
                        alpha = a
                        color = 0xCBD5E1
                    }
                }

                // Center hub cutout safe ring (r = 74)
                val hubDist = abs(dist - 74f)
                if (hubDist < 1.8f) {
                    val a = (1f - hubDist / 1.8f) * 0.65f
                    if (a > alpha) {
                        alpha = a
                        color = 0xF48FB1
                    }
                }

                // 8 radial compass alignment ticks between r=216 and r=248
                if (dist in 216f..248f) {
                    val angle = atan2(dy.toDouble(), dx.toDouble())
                    val step = PI / 4.0
                    val mod = abs(((angle % step) + step) % step)
                    val nearestAxisDistRad = min(mod, step - mod)
                    val arcPx = (nearestAxisDistRad * dist).toFloat()
                    if (arcPx < 1.4f) {
                        val a = (1f - arcPx / 1.4f) * 0.60f
                        if (a > alpha) {
                            alpha = a
                            color = 0xFFFFFF
                        }
                    }
                }

                if (alpha > 0.01f) {
                    val aByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
                    pixels[y * size + x] = (aByte shl 24) or color
                }
            }
        }
        return encodePngRgba(size, size, pixels)
    }

    /**
     * 128x128 transparent RGBA guide template for `center_frame.png`:
     * - Circular/octagonal decorative rim guide (r=50..56)
     * - Inner keycap safe-zone outline (42x42)
     */
    fun generateCenterFrameTemplatePng(): ByteArray {
        val size = 128
        val pixels = IntArray(size * size)
        val cx = (size - 1) * 0.5f
        val cy = (size - 1) * 0.5f

        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = x - cx
                val dy = y - cy
                val dist = hypot(dx, dy)

                var alpha = 0f
                var color = 0xFFFFFF

                // Decorative outer frame rim (r = 53)
                val ringDist = abs(dist - 53f)
                if (ringDist < 2.2f) {
                    alpha = (1f - ringDist / 2.2f) * 0.78f
                    color = 0x38BDF8
                }

                // 4 cardinal accent notches (r = 53..61)
                if (dist in 52f..61f && (abs(dx) < 1.5f || abs(dy) < 1.5f)) {
                    val notchDist = min(abs(dx), abs(dy))
                    val a = (1f - notchDist / 1.5f) * 0.70f
                    if (a > alpha) {
                        alpha = a
                        color = 0xFFFFFF
                    }
                }

                // Faint safe box for central keycap/mouse icon (44x44)
                val boxDist = max(abs(dx), abs(dy))
                val safeBorderDist = abs(boxDist - 22f)
                if (safeBorderDist < 1.0f) {
                    val a = 0.30f * (1f - safeBorderDist)
                    if (a > alpha) {
                        alpha = a
                        color = 0xCBD5E1
                    }
                }

                if (alpha > 0.01f) {
                    val aByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
                    pixels[y * size + x] = (aByte shl 24) or color
                }
            }
        }
        return encodePngRgba(size, size, pixels)
    }

    /**
     * 32x32 transparent RGBA sprite guide template for `particle.png`:
     * - Clean soft 4-point star / sparkle centered in 32x32
     */
    fun generateParticleTemplatePng(): ByteArray {
        val size = 32
        val pixels = IntArray(size * size)
        val cx = (size - 1) * 0.5f
        val cy = (size - 1) * 0.5f

        for (y in 0 until size) {
            for (x in 0 until size) {
                val ax = abs(x - cx)
                val ay = abs(y - cy)
                val dist = hypot(ax, ay)
                val starCore = max(0f, 1f - dist / 9f)
                val horizontalRay = max(0f, 1f - ax / 13f) * max(0f, 1f - ay / 2.4f)
                val verticalRay = max(0f, 1f - ay / 13f) * max(0f, 1f - ax / 2.4f)
                val alpha = max(starCore * starCore, max(horizontalRay, verticalRay)).coerceIn(0f, 1f)
                if (alpha > 0.01f) {
                    val aByte = (alpha * 255f).roundToInt().coerceIn(0, 255)
                    pixels[y * size + x] = (aByte shl 24) or 0xFFFFFF
                }
            }
        }
        return encodePngRgba(size, size, pixels)
    }

    /**
     * Encodes ARGB `IntArray` into a standard RGBA PNG byte array using pure JVM zlib (`Deflater`).
     */
    fun encodePngRgba(width: Int, height: Int, argbPixels: IntArray): ByteArray {
        require(width > 0 && height > 0)
        require(argbPixels.size == width * height)

        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        // PNG Signature
        data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        // IHDR
        val ihdr = ByteArrayOutputStream(13)
        DataOutputStream(ihdr).use { h ->
            h.writeInt(width)
            h.writeInt(height)
            h.writeByte(8) // bit depth
            h.writeByte(6) // color type 6 = RGBA
            h.writeByte(0) // compression
            h.writeByte(0) // filter
            h.writeByte(0) // interlace
        }
        writeChunk(data, "IHDR", ihdr.toByteArray())

        // Raw scanlines (filter byte 0 + RGBA bytes)
        val rawBytes = ByteArray(height * (1 + width * 4))
        var offset = 0
        for (y in 0 until height) {
            rawBytes[offset++] = 0 // filter None
            val rowStart = y * width
            for (x in 0 until width) {
                val argb = argbPixels[rowStart + x]
                rawBytes[offset++] = ((argb ushr 16) and 0xFF).toByte() // R
                rawBytes[offset++] = ((argb ushr 8) and 0xFF).toByte()  // G
                rawBytes[offset++] = (argb and 0xFF).toByte()           // B
                rawBytes[offset++] = ((argb ushr 24) and 0xFF).toByte() // A
            }
        }

        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        DeflaterOutputStream(compressed, deflater).use { def ->
            def.write(rawBytes)
        }
        deflater.end()

        writeChunk(data, "IDAT", compressed.toByteArray())
        writeChunk(data, "IEND", ByteArray(0))
        data.flush()
        return out.toByteArray()
    }

    private fun writeChunk(out: DataOutputStream, type: String, payload: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(payload.size)
        out.write(typeBytes)
        if (payload.isNotEmpty()) {
            out.write(payload)
        }
        val crc = CRC32()
        crc.update(typeBytes)
        if (payload.isNotEmpty()) {
            crc.update(payload)
        }
        out.writeInt(crc.value.toInt())
    }
}
