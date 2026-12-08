package app.pristinepage.image.provider

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer
import java.nio.file.Path
import app.pristinepage.data.model.OperationErrorCode

/** The CPU bridge is part of the standard app; loading the class does not start ORT. */
internal object DocQuadCpuRuntime {
    val supportedBuild get() = NeuralDeviceCapability.supported

    // Provisional admission reservation: 35 MiB host cold peak above baseline, doubled plus
    // 10 MiB. The Android witness measures functional use only; this is not a measured
    // native-peak bound or a performance claim.
    const val reservation = 80L * 1024 * 1024

    private fun environment(): OrtEnvironment = try { OrtEnvironment.getEnvironment() } catch (failure: IllegalStateException) {
        if (failure.cause !is OrtException) throw failure
        throw DocQuadInferenceFailure(DocQuadInferenceFailure.Reason.DETECTOR_UNAVAILABLE)
    }.also {
        it.setTelemetry(false)
        if (it.version != "1.32.0" || OrtProvider.CPU !in OrtEnvironment.getAvailableProviders()) {
            throw DocQuadInferenceFailure(DocQuadInferenceFailure.Reason.DETECTOR_UNAVAILABLE)
        }
    }

    fun available(): Boolean {
        if (!supportedBuild) return false
        return try { environment(); true }
        catch (_: LinkageError) { false }
        catch (_: OrtException) { false }
        catch (_: DocQuadInferenceFailure) { false }
        // A failed runtime environment may surface as an unchecked JVM state
        // error rather than OrtException. Availability must degrade to the
        // honest UNAVAILABLE path instead of escaping into the editor.
        catch (_: RuntimeException) { false }
    }

    /** Serialize both models' native work. Each invocation opens and closes its own session before the next request can enter. */
    @Synchronized private fun <T> withSession(asset: Path, format: String, checkpoint: () -> Unit, action: (OrtEnvironment, OrtSession) -> T): T {
        checkpoint()
        val env = environment()
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.load_model_format", format)
            checkpoint()
            env.createSession(asset.toString(), options).use { action(env, it) }
        }
    }

    val inference = DocQuadInference { asset, input, checkpoint ->
        try {
            withSession(asset, "ORT", checkpoint) { env, session ->
                val shape = longArrayOf(1, 3, 256, 256)
                checkTensor(session.inputInfo["input"]?.info as? TensorInfo, shape)
                if (session.inputNames != setOf("input") || session.outputNames != setOf("mask_logits", "corner_heatmaps")) invalid()
                checkpoint()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                    session.run(mapOf("input" to tensor)).use { result ->
                        checkpoint()
                        DocQuadHeads(head(result, "mask_logits", 1), head(result, "corner_heatmaps", 4))
                    }
                }
            }
        } catch (_: OrtException) {
            throw DocQuadInferenceFailure(DocQuadInferenceFailure.Reason.INFERENCE_FAILED)
        } catch (_: LinkageError) {
            throw DocQuadInferenceFailure(DocQuadInferenceFailure.Reason.DETECTOR_UNAVAILABLE)
        }
    }

    val uvdocInference = UvDocInference { asset, input, size, checkpoint ->
        try {
            withSession(asset, "ONNX", checkpoint) { env, session ->
                val shape = longArrayOf(1, 3, size.height.toLong(), size.width.toLong())
                if (session.inputNames != setOf("image") || session.outputNames != setOf("fetch_name_0")) UvDocRenderer.invalidOutput()
                for (port in listOf(session.inputInfo.getValue("image"), session.outputInfo.getValue("fetch_name_0"))) {
                    val info = port.info as? TensorInfo ?: UvDocRenderer.invalidOutput()
                    if (info.type != OnnxJavaType.FLOAT || !info.shape.contentEquals(longArrayOf(-1, 3, -1, -1))) UvDocRenderer.invalidOutput()
                }
                checkpoint()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                    session.run(mapOf("image" to tensor)).use { result ->
                        checkpoint()
                        val corrected = result.get("fetch_name_0").orElse(null) as? OnnxTensor ?: UvDocRenderer.invalidOutput()
                        if (corrected.info.type != OnnxJavaType.FLOAT || !corrected.info.shape.contentEquals(shape)) UvDocRenderer.invalidOutput()
                        val floats = corrected.floatBuffer ?: UvDocRenderer.invalidOutput()
                        if (floats.remaining() != input.size) UvDocRenderer.invalidOutput()
                        FloatArray(input.size).also { floats.get(it) }
                    }
                }
            }
        } catch (_: OrtException) {
            uvDocFailure(OperationErrorCode.PROCESSING_FAILED, "uvdoc_inference_failed")
        } catch (_: LinkageError) {
            uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_runtime_unavailable")
        } catch (_: DocQuadInferenceFailure) {
            uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_runtime_unavailable")
        }
    }

    private fun head(result: OrtSession.Result, name: String, channels: Int): FloatArray {
        val tensor = result.get(name).orElse(null) as? OnnxTensor ?: invalid()
        checkTensor(tensor.info, longArrayOf(1, channels.toLong(), 64, 64))
        val buffer = tensor.floatBuffer ?: invalid()
        if (buffer.remaining() != channels * 64 * 64) invalid()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun checkTensor(info: TensorInfo?, shape: LongArray) {
        if (info?.type != OnnxJavaType.FLOAT || !info.shape.contentEquals(shape)) invalid()
    }

    private fun invalid(): Nothing = throw DocQuadInferenceFailure(DocQuadInferenceFailure.Reason.INVALID_TENSOR)
}
