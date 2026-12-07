package app.pristinepage.provider

import kotlin.math.abs
import kotlin.math.min

/**
 * Deterministic integer-only synthetic page shared by the desktop probe and the
 * Android witness. The formulas must remain byte-for-byte identical to
 * validation/providers/probe_gcdrnet_cpu.py; the test compares their SHA-256.
 */
internal object GcdrNetSyntheticPage {
    fun rgb(width: Int, height: Int, kind: String): ByteArray {
        require(width > 0 && height > 0) { "Synthetic page needs positive extents" }
        val rgb = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val shade = when (kind) {
                    "soft-vertical" -> 60 + (195 * y) / maxOf(1, height - 1)
                    "hard-edge" -> if (25 * width / 100 <= x && x < 38 * width / 100) 70 else 228
                    "diagonal" -> 80 + (175 * (x + y)) / maxOf(1, width + height - 2)
                    "spot" -> {
                        val dx = abs(x - width / 3) * 100 / maxOf(1, width)
                        val dy = abs(y - height / 2) * 100 / maxOf(1, height)
                        65 + min(160, (dx + dy) * 2)
                    }
                    "control" -> 242
                    else -> error("Unknown synthetic page kind: $kind")
                }
                var r = (238 * shade) / 255
                var g = (235 * shade) / 255
                var b = (226 * shade) / 255
                val row = y * 20 / maxOf(1, height)
                if (y * 20 % maxOf(1, height) < maxOf(1, height) / 40 && row in 2..6) {
                    val start = width * 12 / 100
                    val end = min(width - width * 8 / 100, start + width * (70 - 7 * row) / 100)
                    if (x >= start && x < end) {
                        r = 42
                        g = 38
                        b = 34
                    }
                }
                if (y == height / 2 + 3 && x >= width * 20 / 100 && x < width * 80 / 100) {
                    r = 212
                    g = 207
                    b = 198
                }
                if (y >= height * 70 / 100 && y < height * 82 / 100 && x >= width * 62 / 100 && x < width * 78 / 100) {
                    when {
                        x < width * 67 / 100 -> {
                            r = 220
                            g = 45
                            b = 40
                        }
                        x < width * 72 / 100 -> {
                            r = 40
                            g = 190
                            b = 70
                        }
                        else -> {
                            r = 45
                            g = 70
                            b = 215
                        }
                    }
                }
                val base = (y * width + x) * 3
                rgb[base] = r.toByte()
                rgb[base + 1] = g.toByte()
                rgb[base + 2] = b.toByte()
            }
        }
        return rgb
    }
}
