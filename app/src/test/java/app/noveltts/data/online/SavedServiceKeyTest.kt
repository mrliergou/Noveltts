package app.noveltts.data.online

import org.junit.Assert.*
import org.junit.Test

class SavedServiceKeyTest {
    private var current: OnlineService? = OnlineService(id = "service-example", revision = "r1")
    private var cipher: String? = "fake-ciphertext"
    private var plain: String? = "test-only-key"
    private var decryptions = 0
    private val identity get() = SavedKeyIdentity.from(requireNotNull(current))
    private fun access(onDecrypt: () -> Unit = {}) = SavedServiceKeyAccess(
        { id -> current?.takeIf { it.id == id } }, { cipher }, { decryptions++; onDecrypt(); plain },
    )

    @Test fun metadataDoesNotDecryptAndReadingDoesNotChangeStamp() {
        val access = access()
        val info = access.inspect(identity)
        assertEquals(SavedKeyStatus.SAVED, info.status)
        assertEquals(0, decryptions)
        assertEquals(plain, access.read(identity, requireNotNull(info.stamp)).value)
        assertEquals(1, decryptions)
        assertEquals(info, access.inspect(identity))
    }
    @Test fun disabledServiceStillAllowsOwnerToRetrieveKey() {
        current = current!!.copy(enabled = false)
        val access = access()
        assertEquals(plain, access.read(identity, access.inspect(identity).stamp!!).value)
    }
    @Test fun wrongServiceRevisionOriginOrAuthCannotRead() {
        val access = access()
        val stamp = access.inspect(identity).stamp!!
        listOf(identity.copy(serviceId = "service-other"), identity.copy(revision = "old"),
            identity.copy(origin = "https://example.org"), identity.copy(auth = "bearer")).forEach {
            assertEquals(SavedKeyStatus.STALE, access.read(it, stamp).status)
        }
        assertEquals(0, decryptions)
    }
    @Test fun absenceAndFailedDecryptionHaveDifferentStates() {
        val access = access()
        val id = identity
        val stamp = access.inspect(id).stamp!!
        plain = null
        assertEquals(SavedKeyStatus.UNREADABLE, access.read(id, stamp).status)
        assertEquals("fake-ciphertext", cipher)
        cipher = null
        assertEquals(SavedKeyStatus.MISSING, access.read(id, stamp).status)
    }
    @Test fun replacementBetweenInspectAndReadRejectsOldStamp() {
        val access = access()
        val stamp = access.inspect(identity).stamp!!
        cipher = "replacement-ciphertext"
        assertEquals(SavedKeyStatus.STALE, access.read(identity, stamp).status)
        assertEquals(0, decryptions)
    }
    @Test fun deletionRejectsOldRequest() {
        val access = access()
        val id = identity
        val stamp = access.inspect(id).stamp!!
        current = null
        assertEquals(SavedKeyStatus.STALE, access.read(id, stamp).status)
        assertEquals(0, decryptions)
    }
    @Test fun changeDuringReadDiscardsValue() {
        val id = identity
        val access = access { current = current!!.copy(revision = "r2") }
        val result = access.read(id, access.inspect(id).stamp!!)
        assertEquals(SavedKeyStatus.STALE, result.status)
        assertNull(result.value)
    }
    @Test fun loadFailureDoesNotPretendKeyIsMissing() {
        val access = SavedServiceKeyAccess({ throw IllegalStateException("test") }, { cipher }, { plain })
        assertEquals(SavedKeyStatus.UNAVAILABLE, access.inspect(identity).status)
    }
    @Test fun decryptionExceptionHasNoSecretInResult() {
        val access = SavedServiceKeyAccess({ current }, { cipher }, { throw IllegalStateException("test-only-key") })
        val result = access.read(identity, access.inspect(identity).stamp!!)
        assertEquals(SavedKeyStatus.UNREADABLE, result.status)
        assertFalse(result.toString().contains("test-only-key"))
        assertFalse(SavedKeyResult(SavedKeyStatus.SAVED, "test-only-key").toString().contains("test-only-key"))
    }
    @Test fun equivalentEndpointPathsShareOriginButPortsDoNot() {
        val origin = identity
        assertEquals(origin, SavedKeyIdentity.from(current!!.copy(endpoint = "https://api.xiaomimimo.com/")))
        assertNotEquals(origin, SavedKeyIdentity.from(current!!.copy(endpoint = "https://api.xiaomimimo.com:8443/")))
    }
    @Test fun hideCloseOrBackgroundInvalidatesPendingResult() {
        val gate = SavedKeyReadGate()
        val reading = gate.next()
        gate.invalidate()
        assertFalse(gate.accepts(reading))
        val fresh = gate.next()
        assertTrue(gate.accepts(fresh))
        assertFalse(gate.accepts(reading))
    }
    @Test fun newerRequestWinsOverLateEarlierResult() {
        val gate = SavedKeyReadGate()
        val first = gate.next()
        val second = gate.next()
        assertFalse(gate.accepts(first))
        assertTrue(gate.accepts(second))
    }
}
