package app.pristinepage.data.library

import java.io.IOException
import java.nio.file.Path

/** Positively observe the existing selection, under the same lane that publishes Move. Catalog backup payloads do not participate in this observation. */
internal suspend fun <T> withDefaultInventoryAdmission(
    files: Path,
    activation: LibraryActivation,
    identity: (Path) -> Any,
    checkpoint: () -> Unit,
    sourceScope: DefaultSourceScope? = null,
    scan: () -> T,
): T = withExistingSelectedLibraryReadLane(files) { lease ->
    val settings = LocalLibrarySettingsBootstrap(files.toFile())
    val expected = ActiveLibraryFence.Identity(activation.libraryId, activation.number)
    val current = LocalSelectedLibraryAuthority.Selected.Default(
        ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Default, expected))
    fun requireLease() {
        checkpoint()
        lease.requireCurrent(files)
    }
    fun requireCurrent() {
        requireLease()
        if (settings.observeExistingDefault() != expected) throw IOException("The issuing Default activation is no longer available")
    }
    requireCurrent()
    LocalMoveToEmptyAttempts(files, identity = identity).requireInventoryClear(current, ::requireLease)
    LocalDefaultPopulatedMoveJournal(files, identity = identity).requireInventoryClear(current, ::requireLease)
    val result = if (sourceScope == null) scan() else sourceScope.read { requireCurrent(); scan() }
    requireCurrent()
    result
}
