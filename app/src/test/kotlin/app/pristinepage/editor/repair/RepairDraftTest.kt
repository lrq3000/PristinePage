package app.pristinepage.editor.repair

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RectPx
import app.pristinepage.image.repair.RepairScope
import app.pristinepage.image.repair.RepairSeal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairDraftTest {
    @Test
    fun staleResultAndStaleComparisonNeverAuthorize() {
        val draft = RepairDraft(binding())
        val selected = RepairCandidate(draft.begin("restore", RepairScope.Area(RectPx(0, 0, 1, 1))), "selected", seal("b"), true)
        assertTrue(draft.offer(selected))
        assertNull(draft.acceptance(selected))
        assertTrue(draft.markCompared(selected))
        val staleAuthorization = requireNotNull(draft.acceptance(selected))
        draft.invalidate()

        assertFalse(draft.offer(selected))
        assertFalse(draft.markCompared(selected))
        assertFalse(draft.advance(staleAuthorization))
        val whole = RepairCandidate(draft.begin("restore", RepairScope.Whole), "whole", seal("c"), true)
        assertTrue(draft.offer(whole))
        assertNull(draft.acceptance(whole))
        assertFalse(draft.offer(whole.copy(sealedId = "substitute")))
        assertTrue(draft.markCompared(whole))
        assertTrue(draft.advance(requireNotNull(draft.acceptance(whole))))
        assertEquals(RepairHead("whole", whole.seal), draft.nextInput())
    }

    @Test
    fun aResultCannotCrossAnIssuingDraftEvenForTheSamePage() {
        val binding = binding()
        val left = RepairDraft(binding)
        val right = RepairDraft(binding)
        val old = RepairCandidate(left.begin("restore", RepairScope.Whole), "old", seal("b"), false)
        right.begin("restore", RepairScope.Whole)

        assertFalse(right.offer(old))
        assertEquals(binding.base, right.nextInput())
    }

    @Test
    fun acceptRejectUndoPreserveExactNextInput() {
        val binding = binding()
        val draft = RepairDraft(binding)
        val first = RepairCandidate(draft.begin("restore", RepairScope.Whole), "first", seal("b"), false)
        val firstHead = RepairHead("first", first.seal)
        assertTrue(draft.offer(first))
        assertEquals(binding.base, draft.nextInput())
        val accepted = requireNotNull(draft.acceptance(first))
        assertTrue(draft.advance(accepted))
        assertFalse(draft.advance(accepted))

        val second = RepairCandidate(draft.begin("other-profile", RepairScope.Whole), "second", seal("c"), false)
        assertEquals(firstHead, second.turn.input)
        assertTrue(draft.offer(second))
        assertTrue(draft.reject(second))
        assertEquals(firstHead, draft.nextInput())
        assertEquals(binding.base, draft.undo())
        assertEquals(firstHead, draft.redo())
        assertEquals(binding.base, draft.undo())

        val branch = RepairCandidate(draft.begin("restore", RepairScope.Whole), "branch", first.seal, false)
        assertTrue(draft.offer(branch))
        assertTrue(draft.advance(requireNotNull(draft.acceptance(branch))))
        assertNull(draft.redo())
        assertEquals(RepairHead("branch", first.seal), draft.nextInput())
        assertEquals(binding.base, draft.undo())
    }

    private fun binding(): RepairBinding = RepairBinding(
        activationKey = "issued-library",
        pageKey = "page",
        sourceKey = "source",
        recipeRevision = 1,
        recipeHash = "d".repeat(64),
        baseExecutionSha256 = "e".repeat(64),
        base = RepairHead("base", seal("a")),
        savedPresentationRevision = null,
    )

    private fun seal(digit: String): RepairSeal = RepairSeal(PixelSize(2, 1), 6, digit.repeat(64), 49, digit.repeat(64))
}
