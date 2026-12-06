package app.pristinepage.image.provider

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.InputStream
import java.nio.FloatBuffer
import java.nio.file.Path

/**
 * Debug-only ORT bridge for the private GCDRNet candidate qualification.
 *
 * This class is deliberately not a provider: it has no registry entry, no UI
 * action and no recipe. It owns a private ModelAssetStore lease for each graph,
 * opens one short-lived CPU session per graph, and exposes the composed result
 * only to the instrumentation witness. The release variant has no equivalent
 * class, so default APK behavior is unchanged.
 */
class GcdrNetQualificationCpu(root: Path) : AutoCloseable {
    data class PageResult(
        val output: ByteArray,
        val padTop: Int,
        val padLeft: Int,
        val paddedWidth: Int,
        val paddedHeight: Int,
        val gcMillis: Long,
        val drMillis: Long,
        val totalMillis: Long,
        val gcInput: FloatArray,
        val shadow: FloatArray,
        val corrected: FloatArray,
        val drInput: FloatArray,
        val restored: FloatArray,
    )

    private val store = ModelAssetStore(root).also { it.removeInterruptedInstalls() }
    private var gcLease: ModelAssetStore.Lease? = null
    private var drLease: ModelAssetStore.Lease? = null
    private var environment: OrtEnvironment? = null
    private var gcSession: OrtSession? = null
    private var drSession: OrtSession? = null
    var coldLoadMillis: Long = -1
        private set

    fun installGc(source: () -> InputStream) {
        store.install(GC_SPEC, source = source)
    }

    fun installDr(source: () -> InputStream) {
        store.install(DR_SPEC, source = source)
    }

    fun installed(): Boolean =
        store.status(GC_SPEC) == ModelAssetStatus.VERIFIED && store.status(DR_SPEC) == ModelAssetStatus.VERIFIED

    @Synchronized
    fun compose(rgb: ByteArray, width: Int, height: Int): PageResult {
        val started = System.nanoTime()
        openSessions()
        val padding = GcdrNetAdapter.padding(width, height)
        val gcInput = GcdrNetAdapter.toBgrNchw(rgb, width, height)
        val paddedHeight = padding.paddedHeight
        val paddedWidth = padding.paddedWidth

        val gcStarted = System.nanoTime()
        val shadow = run(gcSession!!, 3, 3, gcInput, paddedHeight, paddedWidth)
        val gcMillis = (System.nanoTime() - gcStarted) / 1_000_000

        val corrected = GcdrNetAdapter.corrected(gcInput, shadow)
        val drInput = GcdrNetAdapter.drInput(gcInput, corrected)
        val drStarted = System.nanoTime()
        val restored = run(drSession!!, 6, 3, drInput, paddedHeight, paddedWidth)
        val drMillis = (System.nanoTime() - drStarted) / 1_000_000
        val output = GcdrNetAdapter.cropToRgb(restored, width, height, padding)
        return PageResult(
            output = output,
            padTop = padding.top,
            padLeft = padding.left,
            paddedWidth = padding.paddedWidth,
            paddedHeight = padding.paddedHeight,
            gcMillis = gcMillis,
            drMillis = drMillis,
            totalMillis = (System.nanoTime() - started) / 1_000_000,
            gcInput = gcInput,
            shadow = shadow,
            corrected = corrected,
            drInput = drInput,
            restored = restored,
        )
    }

    @Synchronized
    private fun openSessions() {
        if (gcSession != null && drSession != null) return
        val started = System.nanoTime()
        val acquiredGc = store.acquire(GC_SPEC)
        val acquiredDr = store.acquire(DR_SPEC)
        try {
            val ort = OrtEnvironment.getEnvironment()
            ort.setTelemetry(false)
            check(ort.version == "1.32.0") { "Unexpected ONNX Runtime ${ort.version}" }
            check(OrtProvider.CPU in OrtEnvironment.getAvailableProviders()) { "CPU provider is unavailable" }
            val options = OrtSession.SessionOptions()
            try {
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.setCPUArenaAllocator(false)
                options.setMemoryPatternOptimization(false)
                options.addConfigEntry("session.load_model_format", "ONNX")
                val gc = ort.createSession(acquiredGc.path.toString(), options)
                try {
                    validatePorts(gc, 3)
                    val dr = ort.createSession(acquiredDr.path.toString(), options)
                    try {
                        validatePorts(dr, 6)
                        environment = ort
                        gcLease = acquiredGc
                        drLease = acquiredDr
                        gcSession = gc
                        drSession = dr
                    } catch (failure: Throwable) {
                        dr.close()
                        throw failure
                    }
                } catch (failure: Throwable) {
                    gc.close()
                    throw failure
                }
            } finally {
                options.close()
            }
            coldLoadMillis = (System.nanoTime() - started) / 1_000_000
        } catch (failure: Throwable) {
            acquiredGc.close()
            acquiredDr.close()
            throw failure
        }
    }

    private fun validatePorts(session: OrtSession, channels: Int) {
        val inputs = session.inputInfo
        val outputs = session.outputInfo
        check(inputs.keys == setOf("input")) { "Unexpected input ports ${inputs.keys}" }
        check(outputs.keys == setOf("output")) { "Unexpected output ports ${outputs.keys}" }
        val input = inputs.getValue("input").info as? TensorInfo ?: error("Input is not a tensor")
        val output = outputs.getValue("output").info as? TensorInfo ?: error("Output is not a tensor")
        check(input.type == OnnxJavaType.FLOAT && input.shape.size == 4 && input.shape[0] == 1L && input.shape[1] == channels.toLong()) {
            "Unexpected input contract ${input.type} ${input.shape.joinToString()}"
        }
        check(output.type == OnnxJavaType.FLOAT && output.shape.size == 4 && output.shape[0] == 1L && output.shape[1] == 3L) {
            "Unexpected output contract ${output.type} ${output.shape.joinToString()}"
        }
    }

    private fun run(
        session: OrtSession,
        inputChannels: Int,
        outputChannels: Int,
        input: FloatArray,
        height: Int,
        width: Int,
    ): FloatArray {
        val inputShape = longArrayOf(1, inputChannels.toLong(), height.toLong(), width.toLong())
        val outputShape = longArrayOf(1, outputChannels.toLong(), height.toLong(), width.toLong())
        val ort = checkNotNull(environment)
        return try {
            OnnxTensor.createTensor(ort, FloatBuffer.wrap(input), inputShape).use { tensor ->
                session.run(mapOf("input" to tensor)).use { result ->
                    val output = result.get("output").orElse(null) as? OnnxTensor ?: error("Missing DR/GC output")
                    val info = output.info
                    check(info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(outputShape)) {
                        "Unexpected output extent ${info.shape.joinToString()} for ${outputShape.joinToString()}"
                    }
                    val buffer = output.floatBuffer ?: error("Output is not float32")
                    check(buffer.remaining() == outputChannels * height * width) {
                        "Output has ${buffer.remaining()} values, expected ${outputChannels * height * width}"
                    }
                    FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            }
        } catch (failure: OrtException) {
            throw IllegalStateException("GCDRNet CPU inference failed", failure)
        }
    }

    @Synchronized
    override fun close() {
        gcSession?.close()
        drSession?.close()
        gcLease?.close()
        drLease?.close()
        gcSession = null
        drSession = null
        gcLease = null
        drLease = null
        environment = null
    }

    companion object {
        const val GC_BYTES = 5_958_076L
        const val DR_BYTES = 16_015_066L
        const val GC_SHA256 = "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3"
        const val DR_SHA256 = "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94"

        internal val GC_SPEC = ModelAssetSpec("gcdrnet-gcnet", 1, GC_BYTES, GC_SHA256, null)
        internal val DR_SPEC = ModelAssetSpec("gcdrnet-drnet", 1, DR_BYTES, DR_SHA256, null)
    }
}
