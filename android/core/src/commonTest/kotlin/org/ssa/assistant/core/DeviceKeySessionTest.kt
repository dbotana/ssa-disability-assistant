package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.ssa.assistant.core.app.SessionException
import org.ssa.assistant.core.app.SessionGate
import org.ssa.assistant.core.golden.Golden
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.JsonParser
import org.ssa.assistant.core.json.asArray
import org.ssa.assistant.core.json.asObject
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.core.schema.SchemaLoader
import org.ssa.assistant.core.store.Crypto
import org.ssa.assistant.core.store.FileStore
import org.ssa.assistant.core.store.SessionKey
import org.ssa.assistant.core.store.SessionStore
import org.ssa.assistant.core.store.StoreException
import org.ssa.assistant.core.store.StoreFormat

/**
 * A session started without a PIN is kept under the phone's own device key
 * (Android Keystore, iOS Keychain) instead of a PBKDF2 key. This covers the
 * store and Setup's rules for it: the envelope it writes, opening it without a
 * PIN, refusing one it cannot decrypt, and the device key's own absence.
 *
 * The device key never backs up or leaves the device; that property belongs to
 * the platform adapter (AndroidCrypto, CoreCrypto) and its own tests.
 */
class DeviceKeySessionTest {
    private val schema = SchemaLoader.load()
    private val i18n = I18n(schema)
    private val now = 1_758_283_200_000.0

    private val state: Json.Obj =
        Golden.load("store").asObject()!!["payloads"]!!.asArray()!!.items.first()
            .asObject()!!["state"]!!.asObject()!!

    /** The XOR scheme FakeCrypto uses, plus a device key when [deviceKey] is set. */
    private class FakeCrypto(var deviceKey: Byte? = 0x42) : Crypto {
        private class K(val b: Byte) : SessionKey
        private var counter = 0
        override fun randomBytes(size: Int) = ByteArray(size) { (counter++ and 0xff).toByte() }
        override fun deriveKey(pin: String, salt: ByteArray, iterations: Int): SessionKey =
            K((pin.hashCode() xor salt.sum() xor iterations).toByte())
        override fun encrypt(key: SessionKey, iv: ByteArray, plaintext: ByteArray): ByteArray =
            byteArrayOf((key as K).b) + plaintext.map { (it.toInt() xor key.b.toInt()).toByte() }
        override fun decrypt(key: SessionKey, iv: ByteArray, ciphertext: ByteArray): ByteArray? {
            if (ciphertext.isEmpty() || ciphertext[0] != (key as K).b) return null
            return ciphertext.drop(1).map { (it.toInt() xor key.b.toInt()).toByte() }.toByteArray()
        }

        override fun deviceKeyAvailable(): Boolean = deviceKey != null
        override fun encryptWithDeviceKey(iv: ByteArray, plaintext: ByteArray): ByteArray? {
            val k = deviceKey ?: return null
            return byteArrayOf(k) + plaintext.map { (it.toInt() xor k.toInt()).toByte() }
        }
        override fun decryptWithDeviceKey(iv: ByteArray, ciphertext: ByteArray): ByteArray? {
            val k = deviceKey ?: return null
            if (ciphertext.isEmpty() || ciphertext[0] != k) return null
            return ciphertext.drop(1).map { (it.toInt() xor k.toInt()).toByte() }.toByteArray()
        }
        override fun forgetDeviceKey() { deviceKey = null }
    }

    private class MemoryFiles : FileStore {
        val files = mutableMapOf<String, String>()
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) { files[name] = text }
        override fun delete(name: String) { files.remove(name) }
    }

    private fun newStore(files: MemoryFiles, deviceKey: Byte? = 0x42) =
        SessionStore(schema, FakeCrypto(deviceKey), files, { now })

    /**
     * The resumed answers are the saved ones, less the never-saved numbers: an
     * ordinary answer comes back unchanged, and the Social Security number does
     * not come back at all.
     */
    private fun assertAnswersBack(resumed: Json.Obj) {
        val saved = state["answers"]!!.asObject()!!
        val back = resumed["answers"]!!.asObject()!!
        assertEquals(saved["first_name"]!!.asString(), back["first_name"]?.asString())
        assertEquals(saved["date_of_birth"]!!.asString(), back["date_of_birth"]?.asString())
        assertNull(back["ssn"])
    }

    @Test
    fun startingWithoutAPinUsesTheDeviceKey() {
        val files = MemoryFiles()
        val store = newStore(files)
        val opened = SessionGate(schema, store).open(false, "")
        assertNull(opened.saved)
        assertEquals("device", store.protection())
        assertTrue(store.isPersisting())

        assertTrue(store.saveState(state))
        val text = files.files[StoreFormat.STATE_FILE]!!
        val envelope = JsonParser.parse(text).asObject()!!
        val kdf = envelope["kdf"]!!.asObject()!!
        assertEquals("device", kdf["name"]!!.asString())
        assertNull(kdf["salt"], "a device envelope has no salt")
        assertNull(kdf["iterations"], "a device envelope has no iterations")
        assertEquals("device", store.savedProtection())
    }

    @Test
    fun aDeviceSessionResumesWithoutAPin() {
        val files = MemoryFiles()
        val first = newStore(files)
        SessionGate(schema, first).open(false, "")
        assertTrue(first.saveState(state))

        val second = newStore(files)
        val opened = SessionGate(schema, second).open(true, "")
        assertEquals("device", second.protection())
        assertAnswersBack(opened.saved!!.state!!)
    }

    @Test
    fun aChangedDeviceKeyCannotOpenTheFile() {
        val files = MemoryFiles()
        val first = newStore(files)
        SessionGate(schema, first).open(false, "")
        assertTrue(first.saveState(state))

        val wrong = newStore(files, deviceKey = 0x43)
        val error = assertFailsWith<SessionException> { SessionGate(schema, wrong).open(true, "") }
        assertEquals("none", error.kind)
        assertEquals(i18n.message("session_open_failed"), error.message)
    }

    @Test
    fun aTypedPinIsIgnoredForADeviceFile() {
        val files = MemoryFiles()
        val first = newStore(files)
        SessionGate(schema, first).open(false, "")
        assertTrue(first.saveState(state))

        val second = newStore(files)
        val opened = SessionGate(schema, second).open(true, "2468")
        assertEquals("device", second.protection())
        assertAnswersBack(opened.saved!!.state!!)
    }

    @Test
    fun aPhoneWithoutADeviceKeyCannotUseOne() {
        val files = MemoryFiles()
        val store = newStore(files, deviceKey = null)
        val error = assertFailsWith<StoreException> { store.useDeviceKey() }
        assertEquals("unsupported", error.kind)
        assertFalse(store.isPersisting())

        // Setup falls back to nothing being saved, not to a broken state.
        val opened = SessionGate(schema, store).open(false, "")
        assertNull(opened.saved)
        assertEquals("none", store.protection())
        assertFalse(store.isPersisting())
    }

    @Test
    fun unlockRefusesADeviceFile() {
        val files = MemoryFiles()
        val first = newStore(files)
        SessionGate(schema, first).open(false, "")
        assertTrue(first.saveState(state))

        val error = assertFailsWith<StoreException> { newStore(files).unlock("2468") }
        assertEquals("unsupported", error.kind)
    }
}
