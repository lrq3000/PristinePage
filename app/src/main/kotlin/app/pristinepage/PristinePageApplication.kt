package app.pristinepage

import android.app.Application
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.design.AtelierPreferences
import app.pristinepage.data.model.JobId
import app.pristinepage.export.NamedExportWake
import app.pristinepage.image.BundledOcrRuntime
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
import kotlinx.coroutines.yield

/** Process lifetime owns the service root. No eager camera permission, provider read, database open or background-completion promise is attached to Application.onCreate. */
class PristinePageApplication : Application() {
    val services: ApplicationServices by lazy { ApplicationServices(this) }
    internal val atelierPreferences by lazy { AtelierPreferences(this) }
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
    private val namedExportWalk = Mutex()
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
        backgroundScope.launch {
            try {
                namedExportWalk.withLock {
                    if (services.recordedDefaultActivation() != activation) return@withLock
                    var after: JobId? = null
                    do {
                        val page = services.pendingDefaultNamedExports(activation, after, 32) ?: return@withLock
                        for (ticket in page) NamedExportWake.offer(this@PristinePageApplication, ticket)
                        after = page.lastOrNull()?.jobId
                        yield()
                    } while (page.size == 32)
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                // A failed observation leaves all Room work eligible for a later startup/recovery pass.
            }
        }
    }
}
