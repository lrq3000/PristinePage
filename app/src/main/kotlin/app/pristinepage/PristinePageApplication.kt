package app.pristinepage

import android.app.Application
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.design.AtelierPreferences
import app.pristinepage.export.NamedExportRecovery
import app.pristinepage.export.NamedExportWake
import app.pristinepage.image.BundledOcrRuntime
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.provider.GcdrNetAppearanceCpu
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.ocr.SavedOcrAppSignals
import app.pristinepage.ocr.SavedOcrApplication
import app.pristinepage.ocr.SavedOcrScheduling
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process lifetime owns the service root. No eager camera permission, provider read, database open or background-completion promise is attached to Application.onCreate. */
open class PristinePageApplication : Application() {
    /**
     * The private GC illumination candidate is part of the standard composition.
     * Whether a page can actually use it is decided later by the exact model asset
     * in no-backup storage, the arm64/API device predicate and the image ledger.
     * The classical pipeline remains the default.
     */
    protected open fun appearanceFactory(): (android.content.Context, ImageAllocationBudget) -> ProviderAppearanceRuntime? =
        { context, _ ->
            GcdrNetAppearanceCpu.withBundledModels(context, context.noBackupFilesDir.toPath().resolve("appearance-models"))
        }

    open val services: ApplicationServices by lazy { ApplicationServices(this, appearanceFactory()) }
    internal val atelierPreferences by lazy { AtelierPreferences(this) }
    internal val automaticRecipes by lazy { AutomaticRecipePreferences(this) }
    private val runtimeReady = MutableStateFlow(false)
    internal val ocrRuntimeReady = runtimeReady.asStateFlow()

    private val ocrInitialization = Mutex()
    private var verifiedRuntime: SavedOcrApplication.Runtime? = null

    private suspend fun installedSavedOcrRuntime(): SavedOcrApplication.Runtime? = ocrInitialization.withLock {
        verifiedRuntime ?: BundledOcrRuntime.open(this, services.budget)?.let { installed ->
            SavedOcrApplication.Runtime(installed.sessions, installed::configurationFor).also { verifiedRuntime = it }
        }
    }

    internal val savedOcr by lazy {
        SavedOcrApplication(
            installed = { installedSavedOcrRuntime().also { runtimeReady.value = it != null } },
            defaults = {
                val settings = atelierPreferences.settings.value
                SavedOcrApplication.Defaults(settings.ocrLanguages.map { it.packCode }, settings.ocrLayout)
            },
            graph = { SavedOcrApplication.bind(services, services.imports().activation) },
            currentActivation = services::recordedDefaultActivation,
            graphForActivation = { SavedOcrApplication.bind(services, it) },
        )
    }
    private val backgroundScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val namedExportWalk by lazy {
        NamedExportRecovery(backgroundScope, services::recordedDefaultActivation, { activation, after, through, limit ->
            services.pendingDefaultNamedExports(activation, after, through, limit)?.let {
                NamedExportRecovery.Window(it.tickets, it.continuation, it.through)
            }
        }, services::offerPendingDefaultNamedExport)
    }
    internal val savedOcrSignals by lazy {
        SavedOcrAppSignals(backgroundScope, SavedOcrScheduling.withWorkManager(this, savedOcr::reconciliation))
    }

    internal fun onDefaultMoveSettled(activation: LibraryActivation) {
        backgroundScope.launch {
            try { services.resumeDeferredDefaultRecovery(activation) }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { /* A later open can retry the still-deferred recovery. The private Move decision remains committed. */ }
        }
        savedOcrSignals.requireStartupReconciliation(activation)
        savedOcrSignals.onStartup(activation)
        onNamedExportStartup(activation)
    }

    internal fun onNamedExportStartup(activation: LibraryActivation) {
        if (NamedExportWake.automaticProductionQualified) namedExportWalk.request(activation)
    }
}
