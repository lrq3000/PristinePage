package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.DefaultLibraryImportBinding
import app.pristinepage.data.library.DefaultLibraryImportIntent
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalDefaultImportPayloads
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDefaultImportPayloadsTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()

    private val bytes = "abc".encodeToByteArray()
    private val original = ObjectId("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3)
    private val catalog = ObjectId("a".repeat(64), 4096)
    private val binding = DefaultLibraryImportBinding(id(1), LibraryActivation(id(2), 2),
        LibraryGeneration(id(3), id(4), null, 8, catalog), catalog)
    private val first = id(5)
    private val second = id(6)

    @Test fun onlyExactCanonicalIntentsCanIdentifyAnInterruptedDefaultCopy() {
        val root = temporary.newFolder().canonicalFile
        val payloads = LocalDefaultImportPayloads(root, DirectorySync { true })
        payloads.copy(binding, "b".repeat(64), mapOf(second to original, first to original), {}, { bytes.inputStream() })
        val raw = File(root, "library-default-import-intents/${binding.operationId}/intent").readBytes()
        val text = raw.toString(Charsets.US_ASCII)
        // Independent 671-byte v1 fixture, using the original writer's field order and final LF.
        assertEquals("0e79550840fe4e9d3c336efa6de4f4d94f19aabd5f62cf6e8be901ce0beffdc0",
            MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) })
        val expected = DefaultLibraryImportIntent.read(raw)
        assertEquals(binding, expected.binding)
        assertEquals("b".repeat(64), expected.sourceRootKey)
        assertEquals(listOf(first, second), expected.originals.keys.toList())
        assertEquals(original, expected.originals[first])
        assertArrayEquals(raw, expected.encode())
        for (bad in listOf(text.dropLast(1), text + "\n", text.replace("\n2\n", "\n02\n"),
                text.replace(first, second), text.replace(original.sha256, original.sha256.uppercase()),
                text.replace("\n3\n", "\n104857601\n"), text.replace("\n8\n4096\n", "\n8\n513\n"))) {
            assertThrows(IOException::class.java) { DefaultLibraryImportIntent.read(bad.toByteArray(Charsets.US_ASCII)) }
        }
    }

    @Test fun aSpentOperationCannotAddAnAnchorEvenWithAnOtherwiseVacantOriginal() {
        val root = temporary.newFolder().canonicalFile
        val attempt = File(root, "library-default-import-intents/${binding.operationId}")
        check(attempt.mkdirs())
        val unknown = File(attempt, "intent").apply { writeText("Unknown prior evidence") }
        val imports = LocalDefaultImportPayloads(root, DirectorySync { true })
        var hookRan = false
        assertThrows(IOException::class.java) {
            imports.copy(binding, "b".repeat(64), mapOf(first to original), {},
                { error("A spent operation cannot open a different original") }, beforeIntent = { hookRan = true })
        }
        assertFalse(hookRan)
        assertEquals("Unknown prior evidence", unknown.readText())
        assertFalse(File(root, "library-default-import-stages").exists())
        assertFalse(stored(root, first).parentFile!!.exists())
    }

    @Test fun retainedAttemptReadbackNeedsBothExactRecordsAndMakesNoWrites() {
        val root = temporary.newFolder().canonicalFile
        val selected = File(root, "copy-input.sqlite").apply { writeBytes(ByteArray(4096) { 25 }) }
        val exact = binding.copy(candidate = ObjectId(MessageDigest.getInstance("SHA-256")
            .digest(selected.readBytes()).joinToString("") { "%02x".format(it) }, 4096))
        val read = LocalLibraryDirectory(root, DirectorySync { error("Read-only discovery must not force or create evidence") })
        // The Windows JVM may not expose a file key; the test can identify its own nodes by creation time.
        fun observe() = read.observeDefaultImport(exact.operationId, nodeIdentity = { _, attrs -> attrs.fileKey() ?: attrs.creationTime() })
        val journal = LocalLibraryDirectory(root, DirectorySync { true })
        assertNull(observe())
        journal.retainDefaultImportCatalog(exact.operationId, selected.toPath()) {}
        assertThrows(IOException::class.java) { observe() }
        val stage = File(root, "library-default-import-stages/${exact.operationId}/candidate.sqlite")
        val intent = DefaultLibraryImportIntent(exact, "b".repeat(64), mapOf(first to original))
        journal.beginDefaultImportIntent(exact.operationId, intent.encode()) {}
        assertTrue(selected.delete())
        val observed = observe()
        assertArrayEquals(intent.encode(), checkNotNull(observed).encode())
        val record = File(root, "library-default-import-intents/${exact.operationId}/intent")
        val sidecar = File(stage.parentFile, "candidate.sqlite-wal").apply { writeText("retained") }
        assertThrows(IOException::class.java) { observe() }
        assertEquals("retained", sidecar.readText())
        assertTrue(sidecar.delete())
        stage.writeBytes(ByteArray(4096) { 24 })
        assertThrows(IOException::class.java) { observe() }
        assertArrayEquals(intent.encode(), record.readBytes())
        assertArrayEquals(ByteArray(4096) { 24 }, stage.readBytes())
        assertFalse(stored(root, first).parentFile!!.exists())
    }

    @Test fun aReadbackCannotAdoptAnIntentWithAnotherOperationId() {
        val root = temporary.newFolder().canonicalFile
        val selected = File(root, "copy-input.sqlite").apply { writeBytes(ByteArray(4096) { 31 }) }
        val exact = binding.copy(candidate = ObjectId(MessageDigest.getInstance("SHA-256")
            .digest(selected.readBytes()).joinToString("") { "%02x".format(it) }, 4096))
        val journal = LocalLibraryDirectory(root, DirectorySync { true })
        journal.retainDefaultImportCatalog(exact.operationId, selected.toPath()) {}
        val foreign = DefaultLibraryImportIntent(exact.copy(operationId = id(7)), "b".repeat(64), emptyMap()).encode()
        journal.beginDefaultImportIntent(exact.operationId, foreign) {}
        assertThrows(IOException::class.java) {
            journal.observeDefaultImport(exact.operationId, nodeIdentity = { _, attrs -> attrs.fileKey() ?: attrs.creationTime() })
        }
        assertArrayEquals(foreign, File(root, "library-default-import-intents/${exact.operationId}/intent").readBytes())
    }

    @Test fun readbackRefusesAByteIdenticalReplacementWhileCheckingTheFinalAuthority() {
        val root = temporary.newFolder().canonicalFile
        val selected = File(root, "copy-input.sqlite").apply { writeBytes(ByteArray(4096) { 19 }) }
        val exact = binding.copy(candidate = ObjectId(MessageDigest.getInstance("SHA-256")
            .digest(selected.readBytes()).joinToString("") { "%02x".format(it) }, 4096))
        val journal = LocalLibraryDirectory(root, DirectorySync { true })
        journal.retainDefaultImportCatalog(exact.operationId, selected.toPath()) {}
        val bytes = DefaultLibraryImportIntent(exact, "b".repeat(64), emptyMap()).encode()
        journal.beginDefaultImportIntent(exact.operationId, bytes) {}
        val record = File(root, "library-default-import-intents/${exact.operationId}/intent").toPath()
        val original = File(root, "test-owned-old-intent").toPath()
        val catalog = File(root, "library-default-import-stages/${exact.operationId}/candidate.sqlite").toPath()
        Files.createLink(original, record)
        var catalogObservations = 0
        var replaced = false
        assertThrows(IOException::class.java) {
            journal.observeDefaultImport(exact.operationId, requireCurrent = {
                if (catalogObservations >= 2 && !replaced) {
                    Files.delete(record)
                    Files.write(record, bytes, CREATE_NEW)
                    replaced = true
                }
            }, nodeIdentity = { path, attrs ->
                if (path == catalog) catalogObservations++
                if (path == record) Files.isSameFile(path, original) else attrs.fileKey() ?: attrs.creationTime()
            })
        }
        assertTrue(replaced)
        assertFalse(Files.isSameFile(record, original))
        assertArrayEquals(bytes, Files.readAllBytes(record))
        assertArrayEquals(bytes, Files.readAllBytes(original))
    }

    @Test fun defaultImportInventorySeesOneSidedEvidenceAndRefusesUnexplainedChildrenOrExcess() {
        val root = temporary.newFolder().canonicalFile
        val journal = LocalLibraryDirectory(root, DirectorySync { error("Enumeration is observational") })
        fun ids(limit: Int) = journal.retainedDefaultImportIds(limit, {}, nodeIdentity = { _, attrs ->
            attrs.fileKey() ?: attrs.creationTime()
        })
        assertEquals(emptySet<String>(), ids(2))
        val intents = File(root, "library-default-import-intents").apply { check(mkdir()) }
        val stages = File(root, "library-default-import-stages").apply { check(mkdir()) }
        val both = binding.operationId
        File(intents, both).apply { check(mkdir()) }
        File(stages, both).apply { check(mkdir()) }
        File(stages, first).apply { check(mkdir()) }
        assertEquals(setOf(both, first), ids(2))
        assertThrows(IOException::class.java) { ids(1) }
        val unexplained = File(intents, "unexplained").apply { writeText("retained") }
        assertThrows(IOException::class.java) { ids(3) }
        assertEquals("retained", unexplained.readText())
    }

    @Test fun aStableInventoryIsNotDeliveredAfterLosingAuthorityDuringItsSecondScan() {
        val root = temporary.newFolder().canonicalFile
        val path = File(root, "library-default-import-intents/${binding.operationId}").apply { check(mkdirs()) }.toPath()
        val inventory = LocalLibraryDirectory(root, DirectorySync { error("The observer cannot mutate evidence") })
        var sightings = 0
        fun current() {
            if (sightings >= 2) throw IOException("The exact library owner is no longer current")
        }
        assertThrows(IOException::class.java) {
            inventory.retainedDefaultImportIds(2, ::current) { observed, attrs ->
                if (observed == path) sightings++
                attrs.fileKey() ?: attrs.creationTime()
            }
        }
        assertEquals(2, sightings)
        assertTrue(Files.isDirectory(path))
    }

    @Test fun aCatalogGrowingAfterAdmissionIsRefusedBeforeTheHashLoop() {
        val root = temporary.newFolder().canonicalFile
        val selected = File(root, "copy-input.sqlite").apply { writeBytes(ByteArray(4096) { 19 }) }
        val exact = binding.copy(candidate = fingerprintClosedLibraryCatalog(selected) {})
        val journal = LocalLibraryDirectory(root, DirectorySync { true })
        journal.retainDefaultImportCatalog(exact.operationId, selected.toPath()) {}
        val bytes = DefaultLibraryImportIntent(exact, "b".repeat(64), emptyMap()).encode()
        journal.beginDefaultImportIntent(exact.operationId, bytes) {}
        var growthAdmitted = false
        var checkpointsAfterGrowth = 0
        assertThrows(IOException::class.java) {
            journal.withObservedDefaultImport(exact.operationId, {
                if (growthAdmitted) checkpointsAfterGrowth++
            }, { _, attrs -> attrs.fileKey() ?: attrs.creationTime() }, { admitted ->
                assertEquals(4096L + bytes.size, admitted)
                selected.appendBytes(ByteArray(65_536))
                growthAdmitted = true
            }) { error("A grown file cannot yield a verified receipt") }
        }
        assertTrue(growthAdmitted)
        assertEquals(0, checkpointsAfterGrowth)
        assertEquals(4096L + 65_536, selected.length())
    }

    @Test fun aDurableIntentPrecedesOriginalCopyAndTheSameOperationNeverCopiesAgain() {
        val root = temporary.newFolder().canonicalFile
        val imports = LocalDefaultImportPayloads(root, DirectorySync { true })
        val closedStage = File(root, "closed-stage.sqlite").apply { writeBytes(ByteArray(4096) { 19 }) }
        val retainedStage = File(root, "library-default-import-stages/${binding.operationId}/candidate.sqlite")
        fun copy() = imports.copy(binding, "b".repeat(64), mapOf(first to original, second to original), {}, {
            assertTrue(File(root, "library-default-import-intents/${binding.operationId}/intent").isFile)
            assertTrue(java.nio.file.Files.isSameFile(retainedStage.toPath(), closedStage.toPath()))
            assertEquals(original, it)
            bytes.inputStream()
        }, beforeIntent = {
            LocalLibraryDirectory(root, DirectorySync { true }).retainDefaultImportCatalog(binding.operationId, closedStage.toPath()) {}
        })
        copy()
        val path = stored(root, first)
        val alias = stored(root, second)
        assertArrayEquals(bytes, path.readBytes())
        assertTrue(java.nio.file.Files.isSameFile(path.toPath(), alias.toPath()))
        val intent = File(root, "library-default-import-intents/${binding.operationId}/intent")
        val retained = intent.readBytes()
        assertTrue(retained.toString(Charsets.US_ASCII).contains("$first\n3\n${original.sha256}\n"))
        assertTrue(retained.toString(Charsets.US_ASCII).contains("$second\n3\n${original.sha256}\n"))
        assertThrows(IOException::class.java) { copy() }
        assertTrue(java.nio.file.Files.isSameFile(path.toPath(), alias.toPath()))
        assertArrayEquals(retained, intent.readBytes())
        assertTrue(closedStage.delete())
        assertArrayEquals(ByteArray(4096) { 19 }, retainedStage.readBytes())
    }

    @Test fun failedIntentDurabilityCannotOpenAnOriginalOrMakeTheSameOperationFresh() {
        val root = temporary.newFolder().canonicalFile
        val operation = File(root, "library-default-import-intents/${binding.operationId}")
        val intent = File(operation, "intent")
        val imports = LocalDefaultImportPayloads(root, DirectorySync { directory -> directory != operation || !intent.exists() })
        fun copy(writer: LocalDefaultImportPayloads) = writer.copy(binding, "b".repeat(64), mapOf(first to original), {},
            { error("No source stream is allowed without the intent barrier") })
        assertThrows(IOException::class.java) { copy(imports) }
        assertTrue(intent.isFile)
        assertFalse(stored(root, first).exists())
        assertThrows(IOException::class.java) { copy(LocalDefaultImportPayloads(root, DirectorySync { true })) }
    }

    @Test fun anOccupiedPrivateLocatorIsNotAnOwnedImportEvenWhenItsBytesMatch() {
        val root = temporary.newFolder().canonicalFile
        val occupied = stored(root, first)
        assertTrue(occupied.parentFile!!.mkdirs())
        occupied.writeBytes(bytes)
        val imports = LocalDefaultImportPayloads(root, DirectorySync { true })
        assertThrows(IOException::class.java) {
            imports.copy(binding, "b".repeat(64), mapOf(first to original), {}, { error("The occupied locator blocks preflight") })
        }
        assertFalse(File(root, "library-default-import-intents/${binding.operationId}").exists())
        assertArrayEquals(bytes, occupied.readBytes())
    }

    @Test fun publicationNoticeIsNotSentWhenNoPrivateIntentCanStart() {
        val root = temporary.newFolder().canonicalFile
        val occupied = stored(root, first)
        assertTrue(occupied.parentFile!!.mkdirs())
        val imports = LocalDefaultImportPayloads(root, DirectorySync { true })
        var mayHaveWritten = false
        assertThrows(IOException::class.java) {
            imports.copy(binding, "b".repeat(64), mapOf(first to original), {},
                { error("An occupied blob must never open its source") }, beforeIntent = { mayHaveWritten = true })
        }
        assertFalse(mayHaveWritten)
    }

    @Test fun anUncertainCopyOwnsItsBlobDirectoryEvenWithoutAnOriginalLeaf() {
        val root = temporary.newFolder().canonicalFile
        val imports = LocalDefaultImportPayloads(root, DirectorySync { true })
        assertThrows(IOException::class.java) {
            imports.copy(binding, "b".repeat(64), mapOf(first to original), {}, {
                object : InputStream() {
                    override fun read(): Int = throw IOException("Lost synthetic original stream")
                }
            })
        }
        val originalPath = stored(root, first)
        assertFalse(originalPath.exists())
        val partials = originalPath.parentFile!!.list()!!.toSet()
        assertTrue(partials.single().endsWith(".part"))
        val newcomer = binding.copy(operationId = id(7))
        var sourceOpened = false
        assertThrows(IOException::class.java) {
            imports.copy(newcomer, "b".repeat(64), mapOf(first to original), {}, {
                sourceOpened = true
                bytes.inputStream()
            })
        }
        assertFalse(sourceOpened)
        assertFalse(File(root, "library-default-import-intents/${newcomer.operationId}").exists())
        assertEquals(partials, originalPath.parentFile!!.list()!!.toSet())
        assertFalse(originalPath.exists())
    }

    private fun id(n: Int) = "a0000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun stored(root: File, blob: String) = File(root, "sources/$blob/original.bin")
}
