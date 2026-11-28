package app.pristinepage.data.library

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Resolve the framework's app-data ancestor alias, not a redirect at the private app directory, database directory or database leaf. */
internal fun requireDefaultMoveDatabasePath(database: Path, files: Path): Path {
    fun unavailable(): Nothing = throw IOException("The Default Move database is unavailable")
    val privateRoot = files.parent ?: unavailable()
    val reportedDirectory = database.parent ?: unavailable()
    val reportedRoot = reportedDirectory.parent ?: unavailable()
    val expected = privateRoot.resolve("databases").resolve("pristinepage.db")
    if (!database.isAbsolute || database.normalize() != database ||
        database != reportedRoot.resolve("databases").resolve("pristinepage.db") ||
        !Files.isDirectory(reportedRoot, NOFOLLOW_LINKS) || reportedRoot.toRealPath() != privateRoot ||
        !Files.isDirectory(reportedDirectory, NOFOLLOW_LINKS) || !Files.isRegularFile(database, NOFOLLOW_LINKS) ||
        database.toRealPath() != expected
    ) unavailable()
    return expected
}
