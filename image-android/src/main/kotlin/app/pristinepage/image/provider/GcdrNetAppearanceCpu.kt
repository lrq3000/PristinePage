package app.pristinepage.image.provider

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import app.pristinepage.core.image.GcdrNetGcField
import app.pristinepage.core.image.ProtectionMask
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.ProviderReference
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import java.io.InputStream
import java.nio.FloatBuffer
import java.nio.file.Path
import kotlinx.coroutines.CancellationException

/**
 * CPU runtime for the private protected GC candidate.
 *
 * The class is compiled into the standard app. It opens the runtime only after
 * the exact asset, the private store, the arm64/API device predicate and the
 * image ledger admit the request. It loads only the private, hash-verified GC
 * graph; it does not bundle bytes, download a model or open a network path.
 * The shared pure field adapter owns all source-resolution arithmetic and
 * blending. Provider acceptance and representative-page quality remain open,
 * so the UI labels this candidate honestly.
 */
class GcdrNetAppearanceCpu(
    root: Path,
    private val supportedDevice: () -> Boolean = { NeuralDeviceCapability.supported },
) : ProviderAppearanceRuntime, AutoCloseable {
    private val store = ModelAssetStore(root)
    private var lease: ModelAssetStore.Lease? = null
    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    @Volatile private var cachedAvailability: ProviderAppearanceRuntime.Availability? = null
    @Volatile private var storePrepared = false
    @Volatile private var storePreparationFailed = false
    private var storeCleanup: (ModelAssetStore) -> Unit = { it.removeInterruptedInstalls() }
    private var bundledModels: BundledModelAssets? = null

    internal constructor(
        root: Path,
        supportedDevice: () -> Boolean,
        cleanup: (ModelAssetStore) -> Unit,
    ) : this(root, supportedDevice) {
        storeCleanup = cleanup
    }

    internal constructor(
        root: Path,
        supportedDevice: () -> Boolean,
        bundledModels: BundledModelAssets,
    ) : this(root, supportedDevice) {
        this.bundledModels = bundledModels
    }

    /**
     * Interrupted-stage cleanup performs private-directory I/O and may delete
     * files, so it must not run from the constructor on the Compose main
     * thread. A cleanup failure is a runtime/storage failure, not evidence
     * that the model is missing; the caller sees UNAVAILABLE and a later
     * availability check retries the cleanup.
     */
    private fun prepareStore() {
        if (storePrepared) return
        try {
            storeCleanup(store)
            bundledModels?.provisionAppearance(store)
            storePrepared = true
            storePreparationFailed = false
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            storePreparationFailed = true
        }
    }

    override val reference: ProviderReference get() = GcdrNetGc.reference
    override val runtime: String get() = GcdrNetGc.RUNTIME
    override val precision: String get() = GcdrNetGc.PRECISION
    override val assetBytes: Long get() = GcdrNetGc.ASSET_BYTES
    override val returnsDetachedImage: Boolean get() = true

    override fun availability(checkpoint: () -> Unit): ProviderAppearanceRuntime.Availability {
        checkpoint()
        cachedAvailability?.let { return it }
        val computed = computeAvailability(checkpoint)
        // A store/runtime failure can be transient. Do not cache UNAVAILABLE:
        // the next lifecycle or import check must be able to retry rather
        // than leaving the panel stuck until process restart.
        if (computed != ProviderAppearanceRuntime.Availability.UNAVAILABLE) cachedAvailability = computed
        return computed
    }

    @Synchronized
    private fun computeAvailability(checkpoint: () -> Unit): ProviderAppearanceRuntime.Availability {
        if (!supportedDevice()) return ProviderAppearanceRuntime.Availability.UNSUPPORTED
        prepareStore()
        if (storePreparationFailed) return ProviderAppearanceRuntime.Availability.UNAVAILABLE
        val status = try {
            store.status(GC_SPEC, checkpoint)
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            return ProviderAppearanceRuntime.Availability.UNAVAILABLE
        }
        when (status) {
            ModelAssetStatus.ABSENT -> return ProviderAppearanceRuntime.Availability.NEEDS_MODEL
            ModelAssetStatus.INVALID -> return ProviderAppearanceRuntime.Availability.INVALID_MODEL
            ModelAssetStatus.VERIFIED -> Unit
        }
        return try {
            val ort = OrtEnvironment.getEnvironment()
            ort.setTelemetry(false)
            if (ort.version != "1.32.0" || OrtProvider.CPU !in OrtEnvironment.getAvailableProviders()) {
                // A mismatched runtime or missing CPU provider is a runtime
                // failure, not evidence that the device cannot run the
                // provider. Reserve UNSUPPORTED for the device predicate.
                ProviderAppearanceRuntime.Availability.UNAVAILABLE
            } else {
                ProviderAppearanceRuntime.Availability.READY
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Throwable) {
            ProviderAppearanceRuntime.Availability.UNAVAILABLE
        }
    }

    override fun importModel(checkpoint: () -> Unit, source: () -> InputStream) {
        store.install(GC_SPEC, checkpoint, repairInvalid = true, source = source)
        // A successful install proves the store is writable again; retry the
        // interrupted-stage cleanup on the next availability check.
        storePrepared = false
        storePreparationFailed = false
        cachedAvailability = null
    }

    override fun workspaceBytes(width: Int, height: Int): Long =
        if (width.toLong() * height > GcdrNetGc.STREAM_PIXELS) GcdrNetGc.streamedWorkspaceBytes(width, height)
        else GcdrNetGc.workspaceBytes(width, height)

    @Synchronized
    override fun render(
        input: RgbImage,
        recipe: AppearanceRecipe.ProviderAppearanceV1,
        protection: ProtectionMask?,
        checkpoint: () -> Unit,
    ): RgbImage {
        if (!supportedDevice()) fail("gcdr_device_unsupported")
        if (!GcdrNetGc.supports(recipe)) fail("gcdr_asset_identity_mismatch")
        if (!GcdrNetGc.supportedStrength(recipe.strength)) fail("gcdr_strength_unsupported")
        checkpoint()
        val active = openSession()
        val working = GcdrNetGc.workingSize(input.width, input.height)
        // Sample the working raster directly from the source lease. Copying the
        // full packed source first would add another 3N allocation on a 12 MP page.
        val workingRgb = GcdrNetGcField.resizeRgb8(input, working.width, working.height)
        val padding = GcdrNetAdapter.padding(working.width, working.height)
        val tensor = GcdrNetAdapter.toBgrNchw(workingRgb, working.width, working.height)
        val shadow = run(active, tensor, padding.paddedHeight, padding.paddedWidth)
        checkpoint()
        for (value in shadow) if (!value.isFinite() || value !in 0f..1f) fail("gcdr_field_invalid")
        val field = FloatArray(3 * working.width * working.height)
        val plane = padding.paddedWidth * padding.paddedHeight
        for (y in 0 until working.height) for (x in 0 until working.width) {
            val source = (y + padding.top) * padding.paddedWidth + (x + padding.left)
            val destination = (y * working.width + x) * 3
            field[destination] = shadow[2 * plane + source]
            field[destination + 1] = shadow[plane + source]
            field[destination + 2] = shadow[source]
        }
        var output: RgbImage? = null
        try {
            output = if (input.width.toLong() * input.height > GcdrNetGc.STREAM_PIXELS) {
                GcdrNetGcField.composeStriped(
                    input, field, working.width, working.height, recipe.strength, protection, autoProtect = true,
                    rowsPerStrip = GcdrNetGc.STREAM_STRIP_ROWS, checkpoint = checkpoint,
                )
            } else {
                GcdrNetGcField.compose(
                    input, field, working.width, working.height, recipe.strength, protection, autoProtect = true,
                    checkpoint = checkpoint,
                )
            }
            checkpoint()
            return output.also { output = null }
        } finally {
            output?.close()
        }
    }

    private fun openSession(): OrtSession {
        session?.let { return it }
        val acquired = store.acquire(GC_SPEC)
        var openedSession: OrtSession? = null
        var openedEnvironment: OrtEnvironment? = null
        var options: OrtSession.SessionOptions? = null
        try {
            options = OrtSession.SessionOptions()
            val ort = OrtEnvironment.getEnvironment()
            ort.setTelemetry(false)
            check(ort.version == "1.32.0") { "Unexpected ONNX Runtime ${ort.version}" }
            check(OrtProvider.CPU in OrtEnvironment.getAvailableProviders()) { "CPU provider is unavailable" }
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.load_model_format", "ONNX")
            openedSession = ort.createSession(acquired.path.toString(), options)
            validatePorts(openedSession)
            openedEnvironment = ort
            lease = acquired
            environment = openedEnvironment
            session = openedSession
            return openedSession
        } catch (failure: Throwable) {
            // The lease must be released even when closing a partially opened
            // session fails; otherwise a later repair/replacement is refused
            // with IN_USE for the process lifetime.
            try { openedSession?.close() } catch (_: Exception) { } catch (_: LinkageError) { }
            finally { acquired.close() }
            throw failure
        } finally {
            try { options?.close() } catch (_: Exception) { } catch (_: LinkageError) { }
        }
    }

    private fun validatePorts(session: OrtSession) {
        val inputs = session.inputInfo
        val outputs = session.outputInfo
        check(inputs.keys == setOf("input")) { "Unexpected input ports ${inputs.keys}" }
        check(outputs.keys == setOf("output")) { "Unexpected output ports ${outputs.keys}" }
        val input = inputs.getValue("input").info as? TensorInfo ?: error("Input is not a tensor")
        val output = outputs.getValue("output").info as? TensorInfo ?: error("Output is not a tensor")
        check(input.type == OnnxJavaType.FLOAT && input.shape.size == 4 && input.shape[0] == 1L && input.shape[1] == 3L) {
            "Unexpected GC input contract ${input.type} ${input.shape.joinToString()}"
        }
        check(output.type == OnnxJavaType.FLOAT && output.shape.size == 4 && output.shape[0] == 1L && output.shape[1] == 3L) {
            "Unexpected GC output contract ${output.type} ${output.shape.joinToString()}"
        }
    }

    private fun run(session: OrtSession, input: FloatArray, height: Int, width: Int): FloatArray {
        val shape = longArrayOf(1, 3, height.toLong(), width.toLong())
        val ort = checkNotNull(environment)
        return try {
            OnnxTensor.createTensor(ort, FloatBuffer.wrap(input), shape).use { tensor ->
                session.run(mapOf("input" to tensor)).use { result ->
                    val output = result.get("output").orElse(null) as? OnnxTensor ?: error("Missing GC output")
                    val info = output.info
                    check(info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(shape)) {
                        "Unexpected GC output extent ${info.shape.joinToString()} for ${shape.joinToString()}"
                    }
                    val buffer = output.floatBuffer ?: error("GC output is not float32")
                    check(buffer.remaining() == 3 * height * width) {
                        "GC output has ${buffer.remaining()} values, expected ${3 * height * width}"
                    }
                    FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            }
        } catch (failure: OrtException) {
            throw IllegalStateException("GCDRNet GC CPU inference failed", failure)
        }
    }

    /** Drop the native session and its asset lease independently; a close failure must not retain the lease. */
    private fun releaseNative() {
        val currentSession = session
        val currentLease = lease
        session = null
        lease = null
        environment = null
        try {
            try { currentSession?.close() } catch (_: Exception) { } catch (_: LinkageError) { }
        } finally {
            try { currentLease?.close() } catch (_: Exception) { } catch (_: LinkageError) { }
        }
    }

    @Synchronized
    override fun releaseMemory() {
        // The private model remains installed and selectable. Only the native
        // session/lease are dropped before a large encoder allocation; a later
        // render calls openSession() again.
        releaseNative()
    }

    @Synchronized
    override fun close() {
        releaseNative()
        cachedAvailability = null
    }

    private fun fail(key: String): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, key, null))

    companion object {
        /** Publication composition: the same runtime seeds its private store from release-bundled assets first. */
        fun withBundledModels(
            context: Context,
            root: Path,
            supportedDevice: () -> Boolean = { NeuralDeviceCapability.supported },
        ): GcdrNetAppearanceCpu = GcdrNetAppearanceCpu(root, supportedDevice, BundledModelAssets(context.assets))

        private val GC_SPEC = GcdrNetModels.GC
    }
}
