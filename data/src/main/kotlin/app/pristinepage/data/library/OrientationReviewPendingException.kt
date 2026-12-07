package app.pristinepage.data.library

import java.io.IOException

/**
 * A portable catalog cannot represent the private page-level orientation stop yet. Until the coordinator chooses a
 * portable v9 representation or an import-time orientation re-evaluation, a backup, move or retirement must refuse
 * rather than restore an unresolved page as an ordinary OCR input.
 */
class OrientationReviewPendingException :
    IOException("The library has a page awaiting orientation review")
