package app.pristinepage.image.provider

import android.content.Context
import android.graphics.Bitmap
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.DetectionProposal
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.InputStream
import app.pristinepage.image.render.GeometryEngine
import app.pristinepage.image.render.ClassicalRecipeAdmission
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.SourceBinding

/** Private optional asset; one store and one detector serialize leases and inference across all editors in the process. All I/O and bitmap work is called off Main. */
class NeuralPageDetection private constructor(context: Context, private val budget: ImageAllocationBudget) {
    enum class Availability { UNSUPPORTED, NEEDS_MODEL, INVALID_MODEL, READY, UNAVAILABLE }

    private val privateContext = context.applicationContext
    private val store by lazy {
        ModelAssetStore(privateContext.noBackupFilesDir.toPath().resolve("geometry-models")).also { it.removeInterruptedInstalls() }
    }
    private val manifest = ProviderRegistry.docQuad.let { it.copy(asset = it.asset.copy(peakInferenceBytes = DocQuadCpuRuntime.reservation)) }
    private val registry by lazy { ProviderRegistry(store, listOf(manifest), DocQuadCpuRuntime::available) }
    private val detector by lazy { DocQuadDetector(store, manifest.asset, budget, DocQuadCpuRuntime.inference) }
    private val curved = ProviderRegistry.uvDoc.let { it.copy(asset = it.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)) }
    private val curvedRegistry by lazy { ProviderRegistry(store, listOf(curved), DocQuadCpuRuntime::available) }
    private val curvedRenderer by lazy { UvDocRenderer({ store }, curved.asset, DocQuadCpuRuntime.uvdocInference) }

    fun geometryEngine() = GeometryEngine(budget, if (DocQuadCpuRuntime.supportedBuild) curvedRenderer else null)
    fun recipeAdmission() = ClassicalRecipeAdmission { curvedAvailability() == Availability.READY }
    fun availability(checkpoint: () -> Unit = {}) = availability(manifest) { registry.states(checkpoint).single() }
    fun curvedAvailability(checkpoint: () -> Unit = {}) = availability(curved) { curvedRegistry.states(checkpoint).single() }

    /** Geometry-stage feasibility for this editor's actual Result preview. The original decode and concurrent reservations remain independently guarded. */
    fun curvedPreviewFits(source: SourceBinding): Boolean {
        if (minOf(source.sourceSize.width, source.sourceSize.height) < 2) return false
        val recipe = PaddleUvDoc.fullPage(source)
        val output = try { GeometrySizing.output(recipe, RenderPurpose.PREVIEW, 1024) } catch (_: IllegalArgumentException) { return false }
        return GeometryEngine.ordinaryCharge(recipe, output.size) <= budget.capacityBytes
    }

    private fun availability(manifest: ProviderManifest, inspect: () -> ProviderCandidateState): Availability {
        if (!DocQuadCpuRuntime.supportedBuild) return Availability.UNSUPPORTED
        val state = try { inspect() } catch (_: java.io.IOException) { return Availability.UNAVAILABLE }
            catch (_: SecurityException) { return Availability.UNAVAILABLE }
        return when {
            state.selectable && budget.capacityBytes >= (manifest.asset.peakInferenceBytes ?: Long.MAX_VALUE) -> Availability.READY
            state.assetStatus == ModelAssetStatus.ABSENT -> Availability.NEEDS_MODEL
            state.assetStatus == ModelAssetStatus.INVALID && manifest == curved -> Availability.INVALID_MODEL
            else -> Availability.UNAVAILABLE
        }
    }

    fun importModel(checkpoint: () -> Unit, source: () -> InputStream) = store.install(manifest.asset, checkpoint, source = source)
    fun importCurvedModel(checkpoint: () -> Unit, source: () -> InputStream) = store.install(curved.asset, checkpoint, repairInvalid = true, source = source)

    /** Output corners are pixels of the passed oriented preview. The editor converts them to source-normalized recipe coordinates exactly once. */
    fun detect(bitmap: Bitmap, checkpoint: () -> Unit): DetectionProposal {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 2 || h < 2) return DetectionProposal(null, null, false, "INVALID_GEOMETRY")
        val rgbBytes = w.toLong() * h * 3
        if (rgbBytes > Int.MAX_VALUE) return DetectionProposal(null, null, false, "RESOURCE_LIMIT")
        return try {
            // RgbImage defensively copies. Retain the borrowed bitmap, one ARGB row and both RGB arrays while native inference owns a separate reservation.
            budget.reserve(bitmap.allocationByteCount.toLong() + 4L * w + 2 * rgbBytes).use {
                val pixels = ByteArray(rgbBytes.toInt())
                val row = IntArray(w)
                var index = 0
                for (y in 0 until h) {
                    checkpoint()
                    bitmap.getPixels(row, 0, w, 0, y, w, 1)
                    for (color in row) {
                        pixels[index++] = (color ushr 16).toByte()
                        pixels[index++] = (color ushr 8).toByte()
                        pixels[index++] = color.toByte()
                    }
                }
                RgbImage(w, h, w * 3, pixels).use { detector.detect(it, checkpoint) }
            }
        } catch (failure: RepositoryFailure) {
            if (failure.error.code != OperationErrorCode.RESOURCE_LIMIT) throw failure
            DetectionProposal(null, null, false, "RESOURCE_LIMIT")
        } catch (_: OutOfMemoryError) {
            DetectionProposal(null, null, false, "RESOURCE_LIMIT")
        }
    }

    companion object {
        private var instance: NeuralPageDetection? = null
        @Synchronized fun open(context: Context, budget: ImageAllocationBudget): NeuralPageDetection =
            instance ?: NeuralPageDetection(context.applicationContext, budget).also { instance = it }
    }
}
