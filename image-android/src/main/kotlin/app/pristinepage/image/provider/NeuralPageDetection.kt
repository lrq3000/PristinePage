package app.pristinepage.image.provider

import android.content.Context
import android.graphics.Bitmap
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.DetectionProposal
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.DecodeAdmission
import app.pristinepage.image.decode.sourceParserBytes
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.core.pipeline.Recipe
import java.nio.file.Path
import java.io.InputStream
import app.pristinepage.image.render.GeometryEngine
import app.pristinepage.image.render.ClassicalRecipeAdmission
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.GeometryRecipe
import kotlinx.coroutines.CancellationException

/** Private optional asset; one store and one detector serialize leases and inference across all editors in the process. All I/O and bitmap work is called off Main. */
class NeuralPageDetection internal constructor(modelsDirectory: () -> Path, private val budget: ImageAllocationBudget,
    private val supportedBuild: () -> Boolean, cpuAvailable: () -> Boolean,
    private val appearanceRuntime: ProviderAppearanceRuntime? = null,
    detectionManifest: ProviderManifest = ProviderRegistry.docQuad,
    private val provisionBundledModels: ((ModelAssetStore) -> Unit)? = null) {
    enum class Availability { UNSUPPORTED, NEEDS_MODEL, INVALID_MODEL, INSUFFICIENT_MEMORY, READY, UNAVAILABLE }

    private val store by lazy {
        ModelAssetStore(modelsDirectory()).also {
            it.removeInterruptedInstalls()
            provisionBundledModels?.invoke(it)
        }
    }
    private val manifest = detectionManifest.let { it.copy(asset = it.asset.copy(peakInferenceBytes = DocQuadCpuRuntime.reservation)) }
    private val registry by lazy { ProviderRegistry(store, listOf(manifest), cpuAvailable) }
    private val detector by lazy { DocQuadDetector(store, manifest.asset, budget, DocQuadCpuRuntime.inference) }
    private val curved = ProviderRegistry.uvDoc.let { it.copy(asset = it.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)) }
    private val curvedRegistry by lazy { ProviderRegistry(store, listOf(curved), cpuAvailable) }
    private val curvedRenderer by lazy { UvDocRenderer({ spec, checkpoint -> store.acquire(spec, checkpoint) }, curved.asset, DocQuadCpuRuntime.uvdocInference) }

    fun geometryEngine() = GeometryEngine(budget, if (supportedBuild()) curvedRenderer else null)
    fun recipeAdmission() = ClassicalRecipeAdmission(appearanceRuntime) { curvedAvailability() == Availability.READY }
    fun availability(checkpoint: () -> Unit = {}) = availability(manifest) { registry.states(checkpoint).single() }
    fun curvedAvailability(checkpoint: () -> Unit = {}) = availability(curved) { curvedRegistry.states(checkpoint).single() }
    fun appearanceRuntime(): ProviderAppearanceRuntime? = appearanceRuntime
    fun appearanceReference(): app.pristinepage.core.recipe.ProviderReference? = appearanceRuntime?.reference
    fun appearanceAvailability(checkpoint: () -> Unit = {}): Availability =
        when (appearanceRuntime?.availability(checkpoint)) {
            ProviderAppearanceRuntime.Availability.READY -> Availability.READY
            ProviderAppearanceRuntime.Availability.NEEDS_MODEL -> Availability.NEEDS_MODEL
            ProviderAppearanceRuntime.Availability.INVALID_MODEL -> Availability.INVALID_MODEL
            ProviderAppearanceRuntime.Availability.INSUFFICIENT_MEMORY -> Availability.INSUFFICIENT_MEMORY
            ProviderAppearanceRuntime.Availability.UNAVAILABLE -> Availability.UNAVAILABLE
            ProviderAppearanceRuntime.Availability.UNSUPPORTED, null -> Availability.UNSUPPORTED
        }
    fun importAppearanceModel(checkpoint: () -> Unit, source: () -> InputStream) =
        (appearanceRuntime ?: throw java.io.IOException("appearance_runtime_unavailable")).importModel(checkpoint, source)

    val availableBytes get() = budget.availableBytes
    val capacityBytes get() = budget.capacityBytes

    /** Snapshot, not a reservation. The longer possible encoded row covers both EXIF orientations. */
    fun curvedPreviewRequirement(draft: Recipe, encodedBytes: Long?): Long? {
        val source = draft.geometry.source
        val short = minOf(source.sourceSize.width, source.sourceSize.height)
        val long = maxOf(source.sourceSize.width, source.sourceSize.height)
        if (short < 2 || encodedBytes == null) return null
        val selected = draft.geometry as? GeometryRecipe.RoughCropDewarp
        val recipe = selected?.takeIf { it.provider == PaddleUvDoc.reference } ?: PaddleUvDoc.fullPage(source)
        return try {
            val size = GeometrySizing.output(recipe, RenderPurpose.PREVIEW, 1024).size
            val decode = DecodeAdmission.estimate(encodedBytes, long.toLong(), short.toLong(), 1).bytes
            val appearance = AppearanceEngine.ordinaryCharge(draft.copy(geometry = recipe), size)
            maxOf(sourceParserBytes(encodedBytes), GeometryEngine.uvDocRenderPeak(recipe, size, decode, appearance))
        } catch (_: IllegalArgumentException) { null } catch (_: RepositoryFailure) { null }
    }

    private fun availability(manifest: ProviderManifest, inspect: () -> ProviderCandidateState): Availability {
        if (!supportedBuild()) return Availability.UNSUPPORTED
        val state = try { inspect() } catch (_: java.io.IOException) { return Availability.UNAVAILABLE }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: SecurityException) { return Availability.UNAVAILABLE }
            // An unchecked provider/probe failure is not a missing or damaged
            // asset. Keep the editor alive and report the runtime unavailable.
            catch (_: RuntimeException) { return Availability.UNAVAILABLE }
        return when {
            state.selectable && budget.capacityBytes >= (manifest.asset.peakInferenceBytes ?: Long.MAX_VALUE) -> Availability.READY
            state.selectable -> Availability.INSUFFICIENT_MEMORY
            state.assetStatus == ModelAssetStatus.ABSENT -> Availability.NEEDS_MODEL
            state.assetStatus == ModelAssetStatus.INVALID -> Availability.INVALID_MODEL
            else -> Availability.UNAVAILABLE
        }
    }

    fun importModel(checkpoint: () -> Unit, source: () -> InputStream) =
        store.install(manifest.asset, checkpoint, repairInvalid = true, source = source)
    fun importCurvedModel(checkpoint: () -> Unit, source: () -> InputStream) = store.install(curved.asset, checkpoint, repairInvalid = true, source = source)

    /** Same detector on a borrowed oriented preview already owned by a pipeline caller; corners are pixels of this image. */
    fun detect(rgb: RgbImage, checkpoint: () -> Unit = {}): DetectionProposal = detector.detect(rgb, checkpoint)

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

        /**
         * Application acquisition with the exact appearance runtime that the UI and renderer already use.
         * The first successful acquisition establishes the process singleton; a later caller with a different
         * runtime is a composition error, not permission to swap providers behind live sessions.
         *
         * Known limit: that mismatch path throws IllegalStateException from the Compose `remember` in
         * NeuralFrameAction. No shipped caller supplies a different runtime; every production caller passes
         * services.providerAppearanceRuntime(). Change this contract before adding a caller with another runtime.
         */
        @Synchronized fun open(context: Context, budget: ImageAllocationBudget,
            appearanceRuntime: ProviderAppearanceRuntime): NeuralPageDetection {
            val existing = instance
            if (existing != null) {
                check(existing.appearanceRuntime() === appearanceRuntime) {
                    "The process neural detector was opened with a different appearance runtime; acquire it once with services.providerAppearanceRuntime()"
                }
                return existing
            }
            return create(context, budget, appearanceRuntime)
        }

        /** Test and isolated-host composition with no appearance provider installed. */
        @Synchronized fun openWithoutAppearance(context: Context, budget: ImageAllocationBudget): NeuralPageDetection =
            instance ?: create(context, budget, null)

        private fun create(context: Context, budget: ImageAllocationBudget,
            appearanceRuntime: ProviderAppearanceRuntime?): NeuralPageDetection {
            val app = context.applicationContext
            val bundled = BundledModelAssets(app.assets)
            return NeuralPageDetection({ app.noBackupFilesDir.toPath().resolve("geometry-models") }, budget,
                { DocQuadCpuRuntime.supportedBuild }, DocQuadCpuRuntime::available, appearanceRuntime,
                provisionBundledModels = bundled::provisionGeometry).also { instance = it }
        }
    }
}
