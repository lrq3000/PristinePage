package app.pristinepage.data.library

import java.io.IOException
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DefaultSourceScopeTest {
    @Test fun overlappingReadersUseOneNativeChannelAndCancellationReleasesTheLastBorrow() = fixture { root ->
        val opens = AtomicInteger()
        val first = scope(root, opens)
        val second = scope(root, opens)
        val entered = CompletableDeferred<Unit>()
        val other = launch(start = CoroutineStart.UNDISPATCHED) {
            first.read { entered.complete(Unit); awaitCancellation() }
        }
        entered.await()
        second.read { lease ->
            lease.requireCurrent()
            other.cancelAndJoin()
            lease.requireCurrent()
            assertEquals(1, opens.get())
        }
        second.exclusive { assertEquals(2, opens.get()) }
    }

    @Test fun nestedReaderUsesItsTokenAndRejectsAnUpgradeOrAReopen() = fixture { root ->
        val opens = AtomicInteger()
        val fence = scope(root, opens)
        lateinit var expired: DefaultSourceScope.Lease
        fence.read { held ->
            expired = held
            fence.read(held) { assertSame(held, it) }
            refuses { fence.exclusive { fail("A read upgraded to exclusive") } }
            refuses { fence.read { fail("A nested reader opened a second channel") } }
            assertEquals(1, opens.get())
        }
        refuses { expired.requireCurrent() }
    }

    @Test fun foreignNativeReaderExcludesCutoverUntilItsProcessDies() = fixture { root ->
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val classpath = listOf(Child::class.java, Unit::class.java).joinToString(File.pathSeparator) {
            Path.of(it.protectionDomain.codeSource.location.toURI()).toString()
        }
        val child = ProcessBuilder(java, "-XX:-UsePerfData", "-cp", classpath, Child::class.java.name, root.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            child.inputStream.bufferedReader().use { output ->
                // The child acknowledges only after taking a real kernel shared lock, then waits for stdin.
                while (!output.ready() && child.isAlive) delay(10)
                assertEquals("held", output.readLine())
                val fence = scope(root)
                fence.read { it.requireCurrent() }
                refuses { fence.exclusive { fail("Cutover entered while a foreign reader held the file") } }
                child.destroyForcibly()
                assertTrue("The reader process did not exit", child.waitFor(10, TimeUnit.SECONDS))
                // Windows may release kernel handles shortly after the process handle signals.
                while (true) {
                    try {
                        fence.exclusive { it.requireCurrent() }
                        break
                    } catch (_: DefaultSourceScopeBusy) {
                        delay(10)
                    }
                }
            }
        } finally {
            if (child.isAlive) {
                child.destroyForcibly()
                assertTrue(child.waitFor(10, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun subordinateLaneCannotAcquireAnIndependentScopeButCanConsumeAnExplicitLoan() = fixture { root ->
        val fence = scope(root)
        withContext(DefaultSourceSubordinateLane) { refuses { fence.read { fail("Acquired below a queue") } } }
        fence.read { held ->
            withContext(DefaultSourceSubordinateLane) { fence.read(held) { assertSame(held, it) } }
        }
    }

    private inline fun <T> fixture(crossinline block: suspend kotlinx.coroutines.CoroutineScope.(Path) -> T) {
        val root = Files.createTempDirectory("pristinepage-source-scope-")
        try {
            runBlocking { withTimeout(10_000) { block(root) } }
        } finally {
            Files.deleteIfExists(root.resolve("marker"))
            Files.delete(root)
            assertFalse(Files.exists(root, NOFOLLOW_LINKS))
        }
    }

    private fun scope(root: Path, opens: AtomicInteger = AtomicInteger()): DefaultSourceScope =
        DefaultSourceScope(root, { root }, {
            opens.incrementAndGet()
            val channel = FileChannel.open(root.resolve("marker"), CREATE, READ, WRITE, NOFOLLOW_LINKS)
            DefaultSourceScope.Marker(channel, root) { check(channel.isOpen) }
        })

    private suspend fun refuses(block: suspend () -> Unit) {
        try { block(); fail("Expected the scope to refuse") } catch (_: IOException) { }
    }

    object Child {
        @JvmStatic fun main(args: Array<String>) {
            val path = Path.of(args.single()).resolve("marker")
            FileChannel.open(path, CREATE, READ, WRITE, NOFOLLOW_LINKS).use { channel ->
                channel.lock(0, 1, true).use {
                    check(it.isShared)
                    println("held")
                    System.out.flush()
                    System.`in`.read()
                }
            }
        }
    }
}
