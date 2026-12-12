package com.music.bitchord

import com.music.bitchord.data.remote.ArtworkKeySource
import com.music.bitchord.data.remote.EncryptedArtworkVault
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The artwork vault is the copy of a cover that outlives the cache, so the
 * things worth pinning are the ones a cleared or restored device will hit:
 * what comes back, what must not come back, and that none of it throws.
 */
class EncryptedArtworkVaultTest {

    private val root: File = Files.createTempDirectory("artwork-vault").toFile()
    private val keyA = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val keyB = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")

    private fun vault(
        key: javax.crypto.SecretKey? = keyA,
        maxBytes: Long = EncryptedArtworkVault.DEFAULT_MAX_BYTES,
        source: ArtworkKeySource = ArtworkKeySource { key },
    ) = EncryptedArtworkVault(File(root, "vault"), source, maxBytes)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun `a stored cover comes back byte for byte and is not left in the clear`() {
        val store = vault()
        val cover = ByteArray(2048) { (it % 251).toByte() }
        assertTrue(store.put("remote:track-1", cover))
        assertArrayEquals(cover, store.get("remote:track-1"))

        val onDisk = File(root, "vault").listFiles()!!.single { it.isFile }.readBytes()
        assertFalse(
            "the picture must not be readable in the file",
            String(onDisk, Charsets.ISO_8859_1).contains(String(cover, Charsets.ISO_8859_1)),
        )
        assertEquals("BCA", String(onDisk.copyOfRange(0, 3), Charsets.US_ASCII))
    }

    @Test
    fun `a cover written with another key opens nothing and is dropped`() {
        assertTrue(vault(keyA).put("remote:track-1", byteArrayOf(1, 2, 3, 4)))
        val restored = vault(keyB)
        assertNull(restored.get("remote:track-1"))
        assertFalse("an entry that can never open again must not stay", restored.contains("remote:track-1"))
    }

    @Test
    fun `an entry copied onto another track's name does not open`() {
        val store = vault()
        assertTrue(store.put("remote:track-1", byteArrayOf(9, 8, 7)))
        val one = File(root, "vault").listFiles()!!.single { it.isFile }
        val sealedOne = one.readBytes()
        assertTrue(store.put("remote:track-2", byteArrayOf(6, 5, 4)))
        val two = File(root, "vault").listFiles()!!.single { it.isFile && it != one }
        two.writeBytes(sealedOne)

        // Same bytes, different track id: the id is additional data, so the tag
        // no longer matches and the cover cannot be swapped between tracks.
        assertNull(store.get("remote:track-2"))
        assertArrayEquals(byteArrayOf(9, 8, 7), store.get("remote:track-1"))
    }

    @Test
    fun `purge drops one entry and purgeAll drops the rest`() {
        val store = vault()
        assertTrue(store.put("a", byteArrayOf(1)))
        assertTrue(store.put("b", byteArrayOf(2)))
        assertTrue(store.purge("a"))
        assertFalse(store.purge("a"))
        assertNull(store.get("a"))
        assertArrayEquals(byteArrayOf(2), store.get("b"))

        store.purgeAll()
        assertNull(store.get("b"))
        assertEquals(0L, store.sizeBytes())
    }

    @Test
    fun `a key source that fails leaves the vault switched off rather than throwing`() {
        val broken = vault(source = ArtworkKeySource { throw IllegalStateException("keystore invalidated") })
        assertFalse(broken.put("track", byteArrayOf(5)))
        assertNull(broken.get("track"))

        val missing = vault(key = null)
        assertFalse(missing.put("track", byteArrayOf(5)))
        assertNull(missing.get("track"))
    }

    @Test
    fun `migrate drops foreign files and a half-written entry but keeps real ones`() {
        val store = vault()
        assertTrue(store.put("keep", byteArrayOf(4, 5, 6)))
        val dir = File(root, "vault")
        File(dir, "from-an-older-build.bin").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "deadbeef.bcav.tmp").writeBytes(byteArrayOf(1, 2))
        File(dir, "short.bcav").writeBytes(byteArrayOf(66, 67))

        assertEquals(3, store.migrate())
        assertArrayEquals(byteArrayOf(4, 5, 6), store.get("keep"))
    }

    @Test
    fun `a truncated entry reads as nothing instead of crashing`() {
        val store = vault()
        assertTrue(store.put("track", byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))
        val entry = File(root, "vault").listFiles()!!.single { it.isFile }
        entry.writeBytes(entry.readBytes().copyOf(18))
        assertNull(store.get("track"))
    }

    @Test
    fun `only the newest entries survive the size cap`() {
        val store = vault(maxBytes = 700)
        repeat(4) { i ->
            assertTrue(store.put("track-$i", ByteArray(200) { it.toByte() }))
            // Distinct mtimes: eviction goes oldest first, so an equal stamp
            // would leave the order to the filesystem.
            File(root, "vault").listFiles()!!.forEach { it.setLastModified(1_000L + i * 1_000L) }
        }
        assertTrue("kept ${store.sizeBytes()} bytes over a 700-byte cap", store.sizeBytes() <= 700)
        assertTrue(store.contains("track-3"))
    }

    /**
     * The vault reads its IV back out of the header. A wrong tag length or a
     * swapped IV gives a tag failure, which must stay a null, not an exception.
     */
    @Test
    fun `a corrupted body is a miss, not a throw`() {
        val store = vault()
        assertTrue(store.put("track", byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))
        val entry = File(root, "vault").listFiles()!!.single { it.isFile }
        val bytes = entry.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 0xFF).toByte()
        entry.writeBytes(bytes)

        assertNull(store.get("track"))
    }

    /** What the header is for: the IV really is read from the file. */
    @Test
    fun `the stored header carries the iv the cipher used`() {
        val store = vault()
        assertTrue(store.put("track", byteArrayOf(1)))
        val bytes = File(root, "vault").listFiles()!!.single { it.isFile }.readBytes()

        val iv = bytes.copyOfRange(4, 16)
        assertEquals(12, iv.size)
        val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, keyA, GCMParameterSpec(128, iv))
            updateAAD("track".toByteArray(Charsets.UTF_8))
            doFinal(bytes, 16, bytes.size - 16)
        }
        assertArrayEquals(byteArrayOf(1), plain)
    }
}
