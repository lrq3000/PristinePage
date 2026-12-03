package app.pristinepage.data

import app.pristinepage.data.journal.*
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class IngestStageReclaimCodecTest {
    @Test fun v1BindingMatchesTheIndependentBigEndianVector() {
        val bytes = IngestStageReclaimCodec.encode(binding())
        assertEquals(1584, bytes.size)
        assertEquals("e6784e9efd0962758cc9ed6d739cf895c1232ce2b1131343ee84f5f80a2ff31b",
            IngestStageReclaimCodec.digest(bytes))
    }

    @Test fun canonicalRecordPreservesAbsentCheckedNullAndPresentProjections() {
        val name = EvidenceDigest(11, "d".repeat(64))
        val variants = listOf(
            Triple(1L, CaptureDayEvidence.Legacy, null),
            Triple(2L, CaptureDayEvidence.Checked(null), null),
            Triple(3L, CaptureDayEvidence.Legacy, ReclaimName(name, name)),
            Triple(3L, CaptureDayEvidence.Checked(0), ReclaimName(name, name)),
        )
        val digests = variants.map { (version, day, filename) ->
            val base = binding()
            val record = base.copy(receipt = base.receipt.copy(version = version, captureDay = day, name = filename))
            val bytes = IngestStageReclaimCodec.encode(record)
            assertEquals(record, IngestStageReclaimCodec.decode(bytes))
            assertArrayEquals(bytes, IngestStageReclaimCodec.encode(IngestStageReclaimCodec.decode(bytes)))
            val independentDigest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals(independentDigest, IngestStageReclaimCodec.digest(bytes))
            independentDigest
        }
        assertEquals(4, digests.toSet().size)
    }

    @Test fun invalidFramingUnknownVersionsAndMalformedIdentityRefuse() {
        val bytes = IngestStageReclaimCodec.encode(binding())
        val tagSize = "ingest-stage-reclaim-v1".length
        val versionLastByte = 4 + tagSize + 7
        val firstId = versionLastByte + 1 + 4
        val invalid = listOf(
            bytes + 0, bytes.copyOf(bytes.size - 1), ByteArray(16 * 1024 + 1),
            bytes.copyOf().apply { this[versionLastByte] = 2 },
            bytes.copyOf().apply { this[firstId] = 0 },
            bytes.copyOf().apply { this[firstId] = 0xff.toByte() },
        )
        invalid.forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) { IngestStageReclaimCodec.decode(bad) }
        }
    }

    @Test fun bindingDetachesTheOrderedBatchAndRefusesAliasedPayloads() {
        val initial = binding()
        val children = initial.ingest.batch.items.toMutableList()
        val immutable = ReclaimBatch(initial.ingest.batch.id, children)
        val record = initial.copy(ingest = initial.ingest.copy(batch = immutable))
        val bytes = IngestStageReclaimCodec.encode(record)
        children.clear()
        assertArrayEquals(bytes, IngestStageReclaimCodec.encode(record))
        assertThrows(IllegalArgumentException::class.java) {
            initial.copy(files = initial.files.copy(final = initial.files.stage))
        }
        assertThrows(IllegalArgumentException::class.java) {
            initial.copy(catalog = initial.catalog.copy(storedRefs = 2, actualRefs = 3))
        }
    }

    @Test fun moveWitnessIsExactAndTimestampsAreAuditData() {
        val base = binding()
        val digest = IngestStageReclaimCodec.digest(IngestStageReclaimCodec.encode(base))
        val witness = ReclaimMoveWitness(base.id, digest, base.files.stageParent, node(14), base.files.stage)
        val packed = IngestStageReclaimCodec.encodeMove(witness)
        assertEquals(witness, IngestStageReclaimCodec.decodeMove(packed))
        val intent = ReclaimRecord.Intent(base)
        val moved = ReclaimRecord.Moved(base, movedAt = -4, witness = witness)
        val committed = ReclaimRecord.Committed(base, movedAt = -4, witness = witness, committedAt = -5)
        assertEquals(listOf(1L, 2L, 3L), listOf(intent.generation, moved.generation, committed.generation))
        assertThrows(IllegalArgumentException::class.java) {
            moved.copy(witness = witness.copy(quarantined = witness.quarantined.copy(node = node(15))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            moved.copy(witness = witness.copy(bindingSha256 = "e".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java) { IngestStageReclaimCodec.decodeMove(packed + 0) }
        assertThrows(IllegalArgumentException::class.java) { IngestStageReclaimCodec.decodeMove(ByteArray(1025)) }
    }

    @Test fun namespaceObservationCannotEnrollAnExistingOrSubstitutedPair() {
        val original = binding().issuer.pair
        assertTrue(IngestStageReclaimCodec.decodePair(IngestStageReclaimCodec.encodePair(original)) == original)
        assertFalse(ReclaimPairState.Legacy.proves(original))
        assertFalse(ReclaimPairState.Unavailable.proves(original))
        assertFalse(ReclaimPairState.Required(original).proves(null))
        assertFalse(ReclaimPairState.Required(original).proves(original.copy(database = node(40))))
        assertTrue(ReclaimPairState.Required(original).proves(original))
    }

    private fun binding(): IngestStageReclaimBinding {
        val record = EvidenceDigest(72, "a".repeat(64))
        val payload = EvidenceDigest(8, "b".repeat(64))
        val pair = ReclaimNamespacePair(id(2), 1, node(1), node(2), node(3), node(4))
        return IngestStageReclaimBinding(
            id(1), ReclaimIssuer(pair, 5, "e".repeat(64), node(5)),
            ReclaimIngest(id(3), 2, id(4), id(5), 110, 4,
                ReclaimBatch(id(6), listOf(ReclaimBatchItem(id(4), id(7))))),
            ReclaimProducer(id(8), record, 2, 8),
            ReclaimReceipt(2, record, record, record, CaptureDayEvidence.Checked(null), null),
            ReclaimCatalog(id(9), id(10), 3, 3, 1, 1),
            ReclaimFiles(node(6), node(7), node(8), node(9),
                ReclaimFile(node(10), payload, 1), ReclaimFile(node(11), payload, 1), ReclaimFile(node(12), record, 1)),
            reservedAt = 101,
        )
    }

    private fun id(number: Int) = "aaaaaaaa-aaaa-4aaa-8aaa-${number.toString().padStart(12, '0')}"
    private fun node(inode: Long) = ReclaimNode(1, inode, 1)
}
