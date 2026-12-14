package app.pristinepage.editor.repair

import app.pristinepage.image.repair.RepairScope
import app.pristinepage.image.repair.RepairSeal
import java.util.UUID

internal enum class RepairMedia { Photo, Scan, Unknown }

internal data class RepairHead(val id: String, val seal: RepairSeal)

internal data class RepairBinding(
    val activationKey: String,
    val pageKey: String,
    val sourceKey: String,
    val recipeRevision: Long,
    val recipeHash: String,
    val baseExecutionSha256: String,
    val base: RepairHead,
    val savedPresentationRevision: Long?,
)

internal data class RepairTurn(
    val attemptId: String,
    val generation: Long,
    val binding: RepairBinding,
    val input: RepairHead,
    val profileId: String,
    val scope: RepairScope,
)

internal data class RepairCandidate(
    val turn: RepairTurn,
    val sealedId: String,
    val seal: RepairSeal,
    val needsScanReview: Boolean,
)

internal class RepairAcceptance

/**
 * In-memory state for one issuing page. Only the serialized caller may mutate this state and owns
 * all raster handles. Advancing here neither journals a result nor publishes a library edit.
 */
internal class RepairDraft(private val binding: RepairBinding) {
    private val history = mutableListOf(binding.base)
    private var cursor = 0
    private var generation = 0L
    private var issued: RepairTurn? = null
    private var pending: RepairCandidate? = null
    private var compared = false
    private var authorization: RepairAcceptance? = null

    fun nextInput(): RepairHead = history[cursor]

    fun begin(profileId: String, scope: RepairScope): RepairTurn {
        require(profileId.isNotBlank())
        val head = nextInput()
        if (scope is RepairScope.Area) {
            val rect = scope.rect
            require(rect.x.toLong() + rect.width <= head.seal.size.width &&
                rect.y.toLong() + rect.height <= head.seal.size.height
            ) { "Repair selection is outside the current input" }
        }
        invalidate()
        return RepairTurn(UUID.randomUUID().toString(), generation, binding, head, profileId, scope).also { issued = it }
    }

    fun offer(candidate: RepairCandidate): Boolean {
        if (candidate.turn !== issued || pending != null || candidate.seal.size != nextInput().seal.size ||
            candidate.sealedId.isBlank() || history.any { it.id == candidate.sealedId }
        ) return false
        pending = candidate
        return true
    }

    fun markCompared(candidate: RepairCandidate): Boolean {
        if (pending !== candidate) return false
        compared = true
        return true
    }

    fun acceptance(candidate: RepairCandidate): RepairAcceptance? {
        if (pending !== candidate || (candidate.needsScanReview && !compared)) return null
        return authorization ?: RepairAcceptance().also { authorization = it }
    }

    fun advance(accepted: RepairAcceptance): Boolean {
        if (authorization !== accepted) return false
        val candidate = checkNotNull(pending)
        invalidate()
        history.subList(cursor + 1, history.size).clear()
        history.add(RepairHead(candidate.sealedId, candidate.seal))
        cursor = history.lastIndex
        return true
    }

    fun reject(candidate: RepairCandidate): Boolean {
        if (pending !== candidate) return false
        invalidate()
        return true
    }

    fun invalidate() {
        generation = Math.incrementExact(generation)
        issued = null
        pending = null
        compared = false
        authorization = null
    }

    fun undo(): RepairHead? {
        invalidate()
        if (cursor == 0) return null
        cursor--
        return nextInput()
    }

    fun redo(): RepairHead? {
        invalidate()
        if (cursor == history.lastIndex) return null
        cursor++
        return nextInput()
    }
}
