package app.pristinepage.image.render

import app.pristinepage.core.image.*
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.StageRecord
import app.pristinepage.core.pipeline.StageRecords
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.ProviderIdentity
import app.pristinepage.core.pipeline.RenderAccounting
import app.pristinepage.core.recipe.*
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/** The final packed image does not borrow the caller's possibly padded source storage. Its conservative peak reservation can be settled to the retained raster once the render returns. */
class AppearanceRaster internal constructor(
    val image: RgbImage, stages: List<StageRecord>, private val budget: ImageAllocationBudget,
    private var reservation: AutoCloseable, val failure: OperationError? = null,
) : RenderAccounting {
    val stages: List<StageRecord> = StageRecords.snapshot(stages)
    private val closed = AtomicBoolean(false)
    private val settled = AtomicBoolean(false)

    /**
     * After the render's scratch is gone, only the packed image remains. Replace
     * the conservative multi-stage peak with that retained size so a downstream
     * JPEG encode does not double-count work that no longer exists. A failure to
     * reserve the smaller charge closes the image rather than leaving it uncharged.
     */
    @Synchronized
    override fun settle(retainedBytes: Long) {
        require(retainedBytes > 0) { "Retained appearance accounting must be positive" }
        if (closed.get() || !settled.compareAndSet(false, true)) return
        reservation.close()
        reservation = try { budget.reserve(retainedBytes) } catch (failure: Throwable) {
            image.close()
            throw failure
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) try { image.close() } finally { reservation.close() }
    }
}

/** Synchronous off-UI-thread consumer of an ALREADY geometrically completed raster. Existing adapters own candidate clipping and the single blend; this layer preflights, orders, accounts, snapshots and detaches, never rotates or blends their output again. */
class AppearanceEngine(internal val budget: ImageAllocationBudget, internal val provider: ProviderAppearanceRuntime? = null) {
    /** Preserve the existing one-argument JVM constructor used by host fixtures. */
    constructor(budget: ImageAllocationBudget) : this(budget, null)
    fun render(input: RgbImage, recipe: Recipe, protection: ProtectionMask?, checkpoint: () -> Unit): AppearanceRaster {
        return render(input, recipe, protection, FallbackPolicy.FAIL, checkpoint)
    }

    /** Opt-in fallback retains the exact input of the FIRST failed internal stage. The default entry still fails without pixels, and caller input ownership is never transferred through this overload. */
    fun render(input: RgbImage, recipe: Recipe, protection: ProtectionMask?, fallback: FallbackPolicy, checkpoint: () -> Unit): AppearanceRaster {
        checkpoint()
        val size = PixelSize(input.width, input.height)
        try {
            require(protection == null || (protection.width == input.width && protection.height == input.height))
            input.getUnsigned(0, 0, 0); protection?.sample(0, 0)
        } catch (_: IllegalArgumentException) { refuse(OperationErrorCode.INVALID_INPUT, "invalid_appearance_graph") }
        catch (_: IllegalStateException) { refuse(OperationErrorCode.INVALID_INPUT, "closed_appearance_input") }
        val n = checkedPixels(size)
        preflight(recipe, protection != null, fallback, provider)
        val steps = steps(recipe, size)
        val reservation = budget.reserve(charge(n, steps))
        var current = input
        var intermediate: RgbImage? = null
        var detached: RgbImage? = null
        var delivered = false
        try {
            val records = ArrayList<StageRecord>(steps.size)
            var failure: OperationError? = null
            for ((index, step) in steps.withIndex()) {
                checkpoint()
                if (step.kind != Kind.NONE) {
                    val next = try { step.apply(current, recipe, protection, provider, checkpoint) }
                    catch (error: Exception) {
                        failure = StageFallback.failure(error, fallback, "appearance_processing_failed")
                        records.add(StageRecord(step.id, 1, step.provider, "FAILED_${failure.code.name}", size, size, step.warnings + failure.safeMessageKey))
                        for (skipped in steps.drop(index + 1)) records.add(StageRecord(skipped.id, 1, skipped.provider, "SKIPPED_AFTER_STAGE_FAILURE", size, size, emptyList()))
                        break
                    }
                    val old = intermediate
                    intermediate = next
                    current = next
                    old?.close()
                }
                checkpoint()
                records.add(StageRecord(step.id, 1, step.provider, step.outcome, size, size, step.warnings))
            }
            // A provider that returns a new packed image and is the only non-identity
            // step already owns a detached result. Transfer that image directly
            // instead of allocating a second packed copy and a third constructor
            // copy; the provider output remains owned by the AppearanceRaster.
            // A KEEP_STAGE_INPUT fallback has no provider output: `current` is the
            // caller's borrowed input, so it must go through the ordinary detached
            // packing path below. The ownership flag is a provider success contract,
            // not permission to adopt a fallback input.
            if (failure == null && current !== input && steps.size == 1 &&
                steps[0].kind == Kind.PROVIDER && provider?.returnsDetachedImage == true
            ) {
                checkpoint()
                val output = current
                // Construct first; if construction throws, `intermediate` still
                // owns the provider output and the finally block closes it.
                val raster = AppearanceRaster(output, records, budget, reservation, failure)
                // The delivered image is the intermediate reference; clear it so
                // the failure path does not close the transferred lease.
                intermediate = null
                delivered = true
                return raster
            }
            // Core exact-off/flat paths may legally retain their input. Always detach the final packed image so an AppearanceRaster cannot outlive an untransferred decoder/geometry permit or retain arbitrary row padding behind a3N charge.
            val packed = ByteArray((3L * n).toInt())
            for (y in 0 until size.height) {
                checkpoint()
                for (x in 0 until size.width) for (c in 0..2) packed[3 * (y * size.width + x) + c] = current.getUnsigned(x, y, c).toByte()
            }
            detached = RgbImage(size.width, size.height, size.width * 3, packed)
            checkpoint()
            return AppearanceRaster(detached, records, budget, reservation, failure).also { delivered = true }
        } finally {
            try { intermediate?.close(); if (!delivered) detached?.close() } finally { if (!delivered) reservation.close() }
        }
    }

    private enum class Kind { NONE, PAPER, NATURAL, DOCUMENT_COLOR, PAPER_SHADOW, COLOR_BOOST, BILATERAL, DETAIL, GRAYSCALE, SAUVOLA, PROVIDER, UNAVAILABLE }
    private class Step(val kind: Kind, val id: String, val workspace: Long, val outcome: String = "OK", val warnings: List<String> = emptyList(), val provider: ProviderIdentity? = null) {
        fun apply(input: RgbImage, recipe: Recipe, protection: ProtectionMask?, runtime: ProviderAppearanceRuntime?, checkpoint: () -> Unit): RgbImage = when (kind) {
            Kind.PAPER -> PaperGain.apply(input, recipe.appearance as AppearanceRecipe.PaperGainV1, protection, checkpoint)
            Kind.NATURAL -> NaturalLightness.apply(input, recipe.appearance as AppearanceRecipe.NaturalLV1, protection, checkpoint)
            Kind.DOCUMENT_COLOR -> DocumentColor.apply(input, recipe.appearance as AppearanceRecipe.DocumentColorV1, protection, checkpoint)
            Kind.PAPER_SHADOW -> PaperShadow.apply(input, recipe.appearance as AppearanceRecipe.PaperShadowV1, protection, checkpoint)
            Kind.COLOR_BOOST -> ColorBoost.apply(input, recipe.appearance as AppearanceRecipe.ColorBoostV1, protection, checkpoint)
            Kind.BILATERAL -> LumaDenoise.apply(input, recipe.denoise as DenoiseRecipe.BilateralLumaV1, protection, checkpoint)
            Kind.DETAIL -> LumaDetail.apply(input, recipe.detail as DetailRecipe.LumaDetail7V1, protection, checkpoint)
            Kind.GRAYSCALE -> Grayscale.apply(input, protection, checkpoint)
            Kind.SAUVOLA -> Sauvola.apply(input, recipe.binary as BinaryRecipe.SauvolaV1, protection, checkpoint)
            Kind.NONE -> error("Identity is recorded without an intermediate allocation")
            Kind.PROVIDER -> {
                val active = runtime ?: refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_runtime_unavailable")
                try {
                    active.render(input, recipe.appearance as AppearanceRecipe.ProviderAppearanceV1, protection, checkpoint)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (failure: RepositoryFailure) {
                    when (failure.error.code) {
                        OperationErrorCode.PROVIDER_UNAVAILABLE, OperationErrorCode.PROCESSING_FAILED,
                        OperationErrorCode.INVALID_MAP, OperationErrorCode.CANCELED,
                        OperationErrorCode.RESOURCE_LIMIT, OperationErrorCode.INVALID_INPUT -> throw failure
                        else -> refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_runtime_unavailable")
                    }
                } catch (_: Exception) {
                    // Model-store, ORT session and native inference failures are
                    // provider availability failures, not generic processing errors.
                    refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_runtime_unavailable")
                }
            }
            Kind.UNAVAILABLE -> refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "appearance_method_not_implemented")
        }
    }

    /** Reuse the requested graph's stage identities when an upstream geometry failure prevents ALL photometric execution. No stage is run and no success diagnostics are fabricated. */
    internal fun skippedStages(recipe: Recipe, size: PixelSize): List<StageRecord> = steps(recipe, size).map { StageRecord(it.id, 1, it.provider, "SKIPPED_AFTER_STAGE_FAILURE", size, size, emptyList()) }

    private fun steps(recipe: Recipe, size: PixelSize): List<Step> = steps(recipe, size, provider)

    companion object {
        /** Estimate the entire reservation that the ordinary AppearanceRaster retains, not just the size of its packed RGB. The shared request has already checked graph capability. */
        internal fun ordinaryCharge(recipe: Recipe, size: PixelSize, provider: ProviderAppearanceRuntime? = null): Long =
            charge(checkedPixels(size), steps(recipe, size, provider))

        private fun checkedPixels(size: PixelSize): Long {
            val n = size.pixelCount
            if (size.width > 12000 || size.height > 12000 || n > 48_000_000 || n > (Int.MAX_VALUE - 8L) / 3) refuse(OperationErrorCode.RESOURCE_LIMIT, "appearance_raster_extent")
            return n
        }

        private fun charge(n: Long, steps: List<Step>): Long {
            var peak = 6L * n
            var priorOutput = false
            for (step in steps) if (step.kind != Kind.NONE && step.kind != Kind.UNAVAILABLE) {
                peak = maxOf(peak, step.workspace + if (priorOutput) 3L * n else 0L)
                priorOutput = true
            }
            // Each core workspace excludes its stage input and includes working+constructor output copies. Between stages only one packed output survives; final detachment needs that3N plus its own6N copies. Retained pure off/flat leases are still covered by the caller's source allowance during this call; none escapes the final detachment.
            peak = maxOf(peak, 6L * n + if (priorOutput) 3L * n else 0L)
            return Math.addExact(65536L, peak)
        }

        private fun steps(recipe: Recipe, size: PixelSize, provider: ProviderAppearanceRuntime? = null): List<Step> {
            val w = size.width; val h = size.height
            fun outcome(off: Boolean) = if (off) "EXACT_IDENTITY" else "OK"
            val result = ArrayList<Step>(4)
            result.add(when (val appearance = recipe.appearance) {
                AppearanceRecipe.NoneV1 -> Step(Kind.NONE, "none_v1", 0, "EXACT_IDENTITY")
                is AppearanceRecipe.PaperGainV1 -> Step(Kind.PAPER, "paper_gain_v1", PaperGain.workspaceBytes(w, h), outcome(appearance.strength == 0.0))
                is AppearanceRecipe.NaturalLV1 -> Step(Kind.NATURAL, "natural_l_v1", NaturalLightness.workspaceBytes(w, h), outcome(appearance.strength == 0.0 || appearance.lightnessBlend == 0.0))
                is AppearanceRecipe.DocumentColorV1 -> Step(Kind.DOCUMENT_COLOR, "document_color_v1", DocumentColor.workspaceBytes(w, h), outcome(appearance.strength == 0.0))
                is AppearanceRecipe.PaperShadowV1 -> Step(Kind.PAPER_SHADOW, "paper_shadow_v1", PaperShadow.workspaceBytes(w, h), outcome(appearance.strength == 0.0))
                is AppearanceRecipe.ColorBoostV1 -> Step(Kind.COLOR_BOOST, "color_boost_v1", ColorBoost.workspaceBytes(w, h), outcome(appearance.strength == 0.0))
                is AppearanceRecipe.LocalMaxGainV1 -> Step(Kind.UNAVAILABLE, "local_max_gain_v1", 0)
                is AppearanceRecipe.ProviderAppearanceV1 -> {
                    val runtime = provider
                    if (runtime != null && GcdrNetGc.supports(appearance) && GcdrNetGc.supportedStrength(appearance.strength)) {
                        Step(Kind.PROVIDER, "gcdr_gc", runtime.workspaceBytes(w, h), provider = ProviderIdentity(
                            appearance.providerId, appearance.contractVersion, appearance.assetSha256, runtime.runtime, runtime.precision,
                        ))
                    } else {
                        Step(Kind.UNAVAILABLE, "gcdr_gc", 0, provider = ProviderIdentity(
                            appearance.providerId, appearance.contractVersion, appearance.assetSha256, "unavailable", "unavailable",
                        ))
                    }
                }
            })
            recipe.denoise?.let { result.add(Step(Kind.BILATERAL, "bilateral_luma_v1", LumaDenoise.workspaceBytes(w, h), outcome((it as DenoiseRecipe.BilateralLumaV1).strength == 0.0))) }
            recipe.detail?.let { val detail = it as DetailRecipe.LumaDetail7V1; result.add(Step(Kind.DETAIL, "luma_detail7_v1", LumaDetail.workspaceBytes(w, h), outcome(detail.amount == 0.0 || detail.maxDelta == 0 || detail.strength == 0.0))) }
            when (val binary = recipe.binary) {
                null -> Unit
                BinaryRecipe.GrayscaleV1 -> result.add(Step(Kind.GRAYSCALE, "grayscale_v1", Grayscale.workspaceBytes(w, h)))
                is BinaryRecipe.SauvolaV1 -> result.add(Step(Kind.SAUVOLA, "sauvola_v1", Sauvola.workspaceBytes(w, h), warnings = listOf("SAUVOLA_WINDOW_${Sauvola.resolvedWindow(w, h, binary.window)}")))
            }
            return result
        }

        /** Shared graph/capability check before expensive source decode, and again at direct adapter entry. Zero-strength settings do not make an incompatible or unavailable graph valid. Size/buffer admission remains the actual raster consumer's responsibility. */
        fun preflight(recipe: Recipe, protectionPresent: Boolean, fallback: FallbackPolicy = FallbackPolicy.FAIL, provider: ProviderAppearanceRuntime? = null) {
            if (protectionPresent && (recipe.detail != null || recipe.binary != null)) refuse(OperationErrorCode.INVALID_INPUT, "invalid_appearance_graph")
            val appearance = recipe.appearance
            if (appearance is AppearanceRecipe.ProviderAppearanceV1) {
                val finishing = recipe.denoise != null || recipe.detail != null || recipe.binary != null
                val supported = provider != null && GcdrNetGc.supports(appearance) && GcdrNetGc.supportedStrength(appearance.strength)
                if (finishing) {
                    // An unavailable provider may still take the ordinary KEEP_STAGE_INPUT
                    // path and retain its complete input; an available one may not stack
                    // binary/detail after the provider.
                    val available = supported && try {
                        provider.availability() == ProviderAppearanceRuntime.Availability.READY
                    } catch (_: Exception) {
                        false
                    }
                    if (fallback == FallbackPolicy.FAIL || available) refuse(OperationErrorCode.INVALID_INPUT, "provider_finishing_conflict")
                }
                if (fallback == FallbackPolicy.FAIL) {
                    if (!supported) refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_profile_unsupported")
                    val available = try {
                        provider.availability() == ProviderAppearanceRuntime.Availability.READY
                    } catch (_: Exception) {
                        false
                    }
                    if (!available) refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_model_unavailable")
                }
            }
            if (fallback == FallbackPolicy.FAIL && appearance is AppearanceRecipe.LocalMaxGainV1) refuse(OperationErrorCode.PROVIDER_UNAVAILABLE, "appearance_method_not_implemented")
        }
        private fun refuse(code: OperationErrorCode, key: String): Nothing = throw RepositoryFailure(OperationError(code, false, key, null))
    }
}
