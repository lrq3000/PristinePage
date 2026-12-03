package app.pristinepage.export

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import app.pristinepage.PristinePageApplication
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.NamedExportTicket
import kotlinx.coroutines.CancellationException

internal class NamedExportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val ticket = NamedExportWake.decode(inputData) ?: return Result.failure()
        if (!NamedExportWake.automaticProductionQualified) return Result.success()
        val services = (applicationContext as? PristinePageApplication)?.services ?: return Result.failure()
        return try {
            if (services.executeDefaultNamedExport(ticket)) Result.success() else retryWhileTransient()
        } catch (canceled: CancellationException) {
            throw canceled // Scheduler interruption is recorded by the Room attempt, not translated into explicit cancel.
        } catch (failure: RepositoryFailure) {
            val error = failure.error
            when {
                error.retryable -> retryWhileTransient()
                error.code in setOf(OperationErrorCode.CANCELED, OperationErrorCode.SOURCE_UNAVAILABLE) -> Result.success()
                else -> Result.failure()
            }
        }
    }

    private fun retryWhileTransient(): Result = if (runAttemptCount < 2) Result.retry() else Result.failure()
}

internal object NamedExportWake {
    // Enable only after the named-export low-storage and interrupted-production device witnesses qualify this path.
    const val automaticProductionQualified = false
    private const val LIBRARY = "library"
    private const val ACTIVATION = "activation"
    private const val JOB = "job"
    private val fields = setOf(LIBRARY, ACTIVATION, JOB)

    fun encode(ticket: NamedExportTicket): Data = Data.Builder()
        .putString(LIBRARY, ticket.activation.libraryId)
        .putLong(ACTIVATION, ticket.activation.number)
        .putString(JOB, ticket.jobId.value)
        .build()

    fun decode(data: Data): NamedExportTicket? {
        if (data.keyValueMap.keys != fields) return null
        val library = data.getString(LIBRARY) ?: return null
        val activation = data.getLong(ACTIVATION, 0)
        val job = data.getString(JOB) ?: return null
        return try { NamedExportTicket(LibraryActivation(library, activation), JobId(job)) }
        catch (_: IllegalArgumentException) { null }
    }

    fun name(ticket: NamedExportTicket): String =
        "named-export-v1/${ticket.activation.libraryId}/${ticket.activation.number}/${ticket.jobId.value}"

    /** A failed or canceled offer cannot roll back the committed Room intent. */
    suspend fun offer(context: Context, ticket: NamedExportTicket) {
        if (!automaticProductionQualified) return
        val request = OneTimeWorkRequestBuilder<NamedExportWorker>().setInputData(encode(ticket)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(ticket), ExistingWorkPolicy.KEEP, request).await()
    }
}
