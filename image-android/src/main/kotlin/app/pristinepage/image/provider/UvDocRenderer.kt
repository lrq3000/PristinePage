package app.pristinepage.image.provider

import app.pristinepage.core.geometry.BilinearSampler
import app.pristinepage.core.geometry.Coordinates
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.ProviderIdentity
import app.pristinepage.core.pipeline.StageRecord
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.GeometryRaster
import java.io.IOException
import java.nio.file.Path

internal fun interface UvDocInference {
    /** Returns a detached, shape-checked BGR float plane set; no map or runtime-owned memory escapes. */
    fun run(asset: Path, input: FloatArray, size: PixelSize, checkpoint: () -> Unit): FloatArray
}

internal fun uvDocFailure(code: OperationErrorCode, key: String): Nothing =
    throw RepositoryFailure(OperationError(code, false, key, null))

internal class UvDocRenderer(private val acquire: (ModelAssetSpec, () -> Unit) -> ModelAssetStore.Lease, private val spec: ModelAssetSpec, private val inference: UvDocInference?) {
    fun acquireFor(recipe: GeometryRecipe.RoughCropDewarp, checkpoint: () -> Unit): ModelAssetStore.Lease {
        if (recipe.provider.assetSha256 != spec.sha256) uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_asset_identity_mismatch")
        if (inference == null || spec.peakInferenceBytes == null) uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_runtime_unavailable")
        return try {
            acquire(spec, checkpoint).also { lease ->
                if (lease.spec != spec) {
                    lease.close()
                    uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_asset_identity_mismatch")
                }
            }
        } catch (_: ModelAssetException) {
            checkpoint()
            uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_model_unavailable")
        } catch (_: IOException) {
            checkpoint()
            uvDocFailure(OperationErrorCode.STORAGE_FAILED, "uvdoc_model_read_failed")
        } catch (_: SecurityException) {
            checkpoint()
            uvDocFailure(OperationErrorCode.STORAGE_FAILED, "uvdoc_model_read_failed")
        }
    }

    fun render(asset: ModelAssetStore.Lease, source: RgbImage, recipe: GeometryRecipe.RoughCropDewarp, output: PixelSize, budget: ImageAllocationBudget, releaseSource: () -> Unit, checkpoint: () -> Unit): GeometryRaster {
        if (asset.spec != spec || recipe.provider.assetSha256 != spec.sha256) {
            uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_asset_identity_mismatch")
        }
        val run = inference ?: uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_runtime_unavailable")
        val nativeBytes = spec.peakInferenceBytes ?: uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_runtime_unavailable")
        val crop = recipe.crop
        val size = PaddleUvDoc.workingSize(recipe)
        val destination = budget.reserve(retainedBytes(output))
        var image: RgbImage? = null
        var transferred = false
        try {
            // The input tensor is the only working plane that must overlap the full authenticated decode.
            budget.reserve(inputBytes(size)).use {
                checkpoint()
                val count = Math.toIntExact(size.pixelCount)
                val bgr = FloatArray(Math.multiplyExact(3, count))
                for (y in 0 until size.height) {
                    checkpoint()
                    val sy = crop.y + Coordinates.halfPixelSource(y.toDouble(), crop.height, size.height)
                    for (x in 0 until size.width) {
                        val sx = crop.x + Coordinates.halfPixelSource(x.toDouble(), crop.width, size.width)
                        for (c in 0..2) {
                            val sample = if (size.width == crop.width && size.height == crop.height)
                                source.getUnsigned(crop.x + x, crop.y + y, 2 - c)
                            else BilinearSampler.resizedRgb(source, sx, sy, 2 - c)
                            bgr[c * count + y * size.width + x] = sample / 255f
                        }
                    }
                }
                releaseSource()
                budget.reserve(nativeBytes + variableScratch(size) - inputBytes(size)).use {
                    checkpoint()
                    val corrected = run.run(asset.path, bgr, size, checkpoint)
                    checkpoint()
                    image = decode(corrected, size, output, checkpoint)
                }
            }
            checkpoint()
            val stage = completedStage(recipe, output)
            return GeometryRaster(checkNotNull(image), null, null, stage, destination).also { transferred = true }
        } catch (_: IOException) {
            checkpoint()
            uvDocFailure(OperationErrorCode.STORAGE_FAILED, "uvdoc_model_read_failed")
        } catch (_: SecurityException) {
            checkpoint()
            uvDocFailure(OperationErrorCode.STORAGE_FAILED, "uvdoc_model_read_failed")
        } catch (failure: RepositoryFailure) {
            checkpoint()
            throw failure
        } finally {
            if (!transferred) try { image?.close() } finally { destination.close() }
        }
    }

    private fun decode(bgr: FloatArray, size: PixelSize, output: PixelSize, checkpoint: () -> Unit): RgbImage {
        val count = Math.toIntExact(size.pixelCount)
        if (bgr.size != count * 3) invalidOutput()
        val bytes = ByteArray(bgr.size)
        for (y in 0 until size.height) {
            checkpoint()
            for (p in y * size.width until (y + 1) * size.width) for (c in 0..2) {
                val value = bgr[(2 - c) * count + p]
                if (!value.isFinite() || value !in -0.000001f..1.000001f) invalidOutput()
                bytes[p * 3 + c] = (value.coerceIn(0f, 1f) * 255f).toInt().toByte()
            }
        }
        val corrected = RgbImage(size.width, size.height, size.width * 3, bytes)
        if (size == output) return corrected
        // OutputSpec reconstruction is an ordinary resize of the decoded, already rectified RGB8 image.
        return corrected.use {
            val pixels = ByteArray(Math.toIntExact(3 * output.pixelCount))
            for (y in 0 until output.height) {
                checkpoint()
                val sy = Coordinates.halfPixelSource(y.toDouble(), size.height, output.height)
                for (x in 0 until output.width) {
                    val sx = Coordinates.halfPixelSource(x.toDouble(), size.width, output.width)
                    for (c in 0..2) pixels[3 * (y * output.width + x) + c] = BilinearSampler.resizedRgb(it, sx, sy, c).toByte()
                }
            }
            RgbImage(output.width, output.height, output.width * 3, pixels)
        }
    }

    companion object {
        fun completedStage(recipe: GeometryRecipe.RoughCropDewarp, output: PixelSize): StageRecord {
            val provider = recipe.provider
            val working = PaddleUvDoc.workingSize(recipe)
            val identity = ProviderIdentity(provider.providerId, provider.contractVersion, provider.assetSha256, PaddleUvDoc.RUNTIME, PaddleUvDoc.PRECISION)
            return StageRecord(provider.providerId, provider.contractVersion, identity, "OK", PixelSize(recipe.crop.width, recipe.crop.height), output,
                listOf("VARIANT_${provider.variantId}", "PROFILE_SHA256_${provider.profileSha256}", "MODEL_INPUT_${working.width}x${working.height}"))
        }

        // Desktop single-threaded CPU measured ~71 MiB above baseline on the marker. Provisional fixed allowance plus explicit source-dependent native/JVM planes, grid and output copies.
        const val NATIVE_BYTES = 88L * 1024 * 1024
        fun inputBytes(size: PixelSize) = 12L * size.pixelCount
        fun variableScratch(size: PixelSize) = 96L * size.pixelCount
        fun retainedBytes(output: PixelSize) = 65536L + 6L * output.pixelCount
        fun invalidOutput(): Nothing = uvDocFailure(OperationErrorCode.PROCESSING_FAILED, "uvdoc_invalid_output")
    }
}
