package app.pristinepage.core.recipe

import app.pristinepage.core.pipeline.PixelSize
import java.security.MessageDigest

/**
 * Frozen product identity for the bounded, protected GC-only appearance candidate.
 *
 * This object contains no inference runtime and no model bytes. It is the shared
 * identity used by the editor, persistence and export so a recipe cannot silently
 * select a different asset or protection profile. The runtime adapter advertises
 * this same reference only after the exact private GC asset has been verified.
 */
object GcdrNetGc {
    const val PROVIDER_ID = "gcdr_gc"
    const val CONTRACT_VERSION = 1
    const val VARIANT_ID = "gcdr_gc_mobile_protected_v1"
    const val ASSET_ID = "gcdrnet-gcnet"
    const val ASSET_BYTES = 5_958_076L
    const val ASSET_SHA256 = "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3"
    const val RUNTIME = "onnxruntime-android-1.32.0-cpu"
    const val PRECISION = "fp32"
    /** Canonical hash of gcdrnet_gc_protected_profile_v1.json, not a registry status. */
    const val PROFILE_SHA256 = "123ec9c3cd4cd725ec459d6d4455fd57135f50f5371d2f07123035dbf77ca9a5"
    const val WORKING_LONG_EDGE = 512
    const val MIN_DIVISOR = 1.0 / 255.0
    const val MAX_GAIN = 3.0
    const val LIGHT = 0.25
    const val MEDIUM = 0.50
    const val BYTES_PER_PIXEL = 25L
    const val RESERVE_BYTES = 64L * 1024L * 1024L
    const val MAX_PIXELS = 48_000_000L

    /** Rasters above this count use the strip composition instead of the full-frame gain buffer. */
    const val STREAM_PIXELS = 4_000_000L
    /** Row height of one streamed composition strip. The protection halo is added on both sides. */
    const val STREAM_STRIP_ROWS = 64
    /** Admission bound for the strip path: the packed output plus its constructor copy, strip scratch, working raster and model tensors. */
    const val STREAM_BYTES_PER_PIXEL = 8L
    /** ORT/native and object headroom retained by the strip path, separate from the counted raster bytes. */
    const val STREAM_RESERVE_BYTES = 48L * 1024L * 1024L

    val reference: ProviderReference = ProviderReference(PROVIDER_ID, CONTRACT_VERSION, ASSET_SHA256, VARIANT_ID, PROFILE_SHA256)

    fun supports(recipe: AppearanceRecipe.ProviderAppearanceV1): Boolean =
        recipe.providerId == PROVIDER_ID &&
            recipe.contractVersion == CONTRACT_VERSION &&
            recipe.assetSha256 == ASSET_SHA256 &&
            recipe.variantId == VARIANT_ID &&
            recipe.profileSha256 == PROFILE_SHA256

    fun supportedStrength(value: Double): Boolean = value == LIGHT || value == MEDIUM

    /** Half-pixel working-raster dimensions from the accepted profile; never upscales. */
    fun workingSize(width: Int, height: Int): PixelSize {
        require(width > 0 && height > 0) { "GCDRNet dimensions must be positive" }
        val longEdge = maxOf(width, height)
        if (longEdge <= WORKING_LONG_EDGE) return PixelSize(width, height)
        val workingWidth = maxOf(1, (width.toLong() * WORKING_LONG_EDGE / longEdge).toInt())
        val workingHeight = maxOf(1, (height.toLong() * WORKING_LONG_EDGE / longEdge).toInt())
        return PixelSize(workingWidth, workingHeight)
    }

    /**
     * Conservative, non-streaming admission planning bound. It covers the source
     * RGB, a three-channel float field, candidate, output and protection planes
     * at 25 bytes per pixel, plus the separately unmeasured 64 MiB graph reserve.
     */
    fun workspaceBytes(width: Int, height: Int): Long {
        require(width > 0 && height > 0) { "GCDRNet dimensions must be positive" }
        val pixels = width.toLong() * height
        require(pixels <= MAX_PIXELS) { "GCDRNet raster exceeds the admitted pixel cap" }
        return Math.addExact(Math.multiplyExact(pixels, BYTES_PER_PIXEL), RESERVE_BYTES)
    }

    /**
     * Conservative admission for the strip composition used by full-resolution
     * export. It covers the packed result and its RgbImage constructor copy, the
     * per-strip protection scratch, the fixed working raster/tensors and a smaller
     * native/object reserve. A caller must still run the actual strip path at or
     * below this bound.
     */
    fun streamedWorkspaceBytes(width: Int, height: Int): Long {
        require(width > 0 && height > 0) { "GCDRNet dimensions must be positive" }
        val pixels = width.toLong() * height
        require(pixels <= MAX_PIXELS) { "GCDRNet raster exceeds the admitted pixel cap" }
        return Math.addExact(Math.multiplyExact(pixels, STREAM_BYTES_PER_PIXEL), STREAM_RESERVE_BYTES)
    }

    fun profileSha256Of(canonicalJson: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(canonicalJson).joinToString("") { "%02x".format(it.toInt() and 255) }
}
