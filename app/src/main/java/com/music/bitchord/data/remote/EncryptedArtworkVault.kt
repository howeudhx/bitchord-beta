package com.music.bitchord.data.remote

import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where the vault's AES-256 key comes from.
 *
 * An interface rather than a call to the keystore so the vault itself is plain
 * JVM code: the tests hand it a key they own, the app hands it [AndroidArtworkKeys],
 * and neither has to exist for the other to run.
 */
fun interface ArtworkKeySource {
    /**
     * The key, or null when there is none and none can be made. Never throws:
     * a keystore that has been invalidated by a restore or a lock-screen change
     * is a vault with nothing readable in it, not a crash.
     */
    fun key(): SecretKey?
}

/**
 * Covers for tracks someone actually listens to, kept past the cache Android
 * is free to clear.
 *
 * Coil and [RemoteArtworkStore] both live in `cacheDir`, which the system
 * empties whenever it wants space — so the picture for a track played every
 * day is fetched again every few weeks, over mobile data. A track that has had
 * three whole plays has earned a copy of its own: this writes one into
 * `filesDir`, encrypted, and [RemoteArtworkStore] reads it back when the cache
 * has gone.
 *
 * ## Why encrypted
 *
 * The cache is already plaintext pictures; this copy is the one that *stays*.
 * Left as bytes it would outlive the cache that was allowed to hold them and
 * turn a clearing into a permanent library of artwork on disk. AES-GCM with a
 * device key keeps that from being a store anyone can enumerate, and the entry
 * is bound to its track id as additional data, so a file moved onto another
 * track's name fails to open instead of showing the wrong cover.
 *
 * ## When it cannot work
 *
 * Every read path answers null and every write path answers false rather than
 * throwing: no key, a key the entry was not written with, a truncated or
 * foreign file, a filesystem that refuses the write. The vault is an
 * optimisation, and an optimisation that fails is a redownload.
 *
 * File layout: `BCA` + format byte + 12-byte IV + ciphertext (with the GCM
 * tag). Files are named by a hash of the track id, since ids are URLs.
 */
class EncryptedArtworkVault(
    private val directory: File,
    private val keys: ArtworkKeySource,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {

    /** Whether [trackId] has an entry that is at least the right shape. */
    fun contains(trackId: String): Boolean = fileFor(trackId).let { it.isFile && it.length() > HEADER_BYTES }

    /**
     * Stores [bytes] for [trackId], replacing any earlier entry.
     *
     * False when the vault cannot hold it — no key, a write that failed, an
     * empty payload — in which case nothing is left behind.
     */
    fun put(trackId: String, bytes: ByteArray): Boolean {
        if (trackId.isBlank() || bytes.isEmpty()) return false
        val key = keyOrNull() ?: return false
        val sealed = runCatching { seal(key, trackId, bytes) }.getOrNull() ?: return false
        if (sealed.isEmpty()) return false
        val file = fileFor(trackId)
        val temporary = File(file.parentFile, "${file.name}.tmp")
        val written = runCatching {
            file.parentFile?.mkdirs()
            temporary.writeBytes(sealed)
        }.isSuccess
        if (!written) {
            temporary.delete()
            return false
        }
        // Rename last: a kill mid-write leaves the previous entry, never half
        // of this one.
        val placed = temporary.renameTo(file)
        if (!placed) {
            // renameTo does not replace everywhere; the delete is what keeps a
            // .tmp from being left for every rewrite.
            if (!(file.delete() && temporary.renameTo(file))) {
                temporary.delete()
                return false
            }
        }
        evict()
        return true
    }

    /** The stored bytes for [trackId], or null if there are none this key can open. */
    fun get(trackId: String): ByteArray? {
        if (trackId.isBlank()) return null
        val file = fileFor(trackId)
        if (!file.isFile) return null
        val key = keyOrNull() ?: return null
        val sealed = runCatching { file.readBytes() }.getOrNull() ?: return null
        return open(key, trackId, sealed)
            ?: run {
                // Written with a key this device no longer has, or damaged.
                // Nothing here will ever open again: drop it and let the next
                // play fetch the picture afresh.
                file.delete()
                null
            }
    }

    /** Removes [trackId]'s entry. True when one was there. */
    fun purge(trackId: String): Boolean = fileFor(trackId).delete()

    /** Removes every entry. */
    fun purgeAll() {
        directory.listFiles()?.forEach { it.delete() }
    }

    /**
     * Drops anything the current format cannot read: entries from an older
     * format, files left behind by another writer, and a `.tmp` a killed
     * process never renamed.
     *
     * Run at startup. Returns how many files went, for a log line.
     */
    fun migrate(): Int {
        val files = directory.listFiles()?.filter { it.isFile } ?: return 0
        var dropped = 0
        files.forEach { file ->
            val current = file.name.endsWith(ENTRY_SUFFIX) && readable(file)
            if (!current) {
                file.delete()
                dropped++
            }
        }
        return dropped
    }

    /** Total bytes on disk, for a settings line or a test. */
    fun sizeBytes(): Long = directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    // ── Internals ───────────────────────────────────────────────────────────

    private fun readable(file: File): Boolean {
        val header = ByteArray(HEADER_BYTES)
        val complete = runCatching {
            java.io.DataInputStream(file.inputStream().buffered()).use { it.readFully(header) }
        }.isSuccess
        if (!complete) return false
        if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return false
        return header[MAGIC.size] == FORMAT
    }

    private fun keyOrNull(): SecretKey? = runCatching { keys.key() }.getOrNull()

    private fun seal(key: SecretKey, trackId: String, plain: ByteArray): ByteArray {
        // The IV comes from the cipher, not from here: a keystore key refuses a
        // caller-supplied one unless randomized encryption is switched off, and
        // switching it off to keep our own RNG is the wrong trade.
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(trackId.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        if (iv == null || iv.size != IV_BYTES) return ByteArray(0)
        return MAGIC + byteArrayOf(FORMAT) + iv + cipher.doFinal(plain)
    }

    private fun open(key: SecretKey, trackId: String, sealed: ByteArray): ByteArray? {
        if (sealed.size <= HEADER_BYTES) return null
        if (!sealed.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        if (sealed[MAGIC.size] != FORMAT) return null
        val iv = sealed.copyOfRange(MAGIC.size + 1, HEADER_BYTES)
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(trackId.toByteArray(Charsets.UTF_8))
            cipher.doFinal(sealed, HEADER_BYTES, sealed.size - HEADER_BYTES)
        }.getOrNull()
    }

    /** Keeps the directory under [maxBytes], oldest first; a no-op below the cap. */
    private fun evict() {
        val files = directory.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= maxBytes) return
            total -= file.length()
            file.delete()
        }
    }

    private fun fileFor(trackId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
        val name = digest.digest(trackId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, name + ENTRY_SUFFIX)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
        private val MAGIC = byteArrayOf('B'.code.toByte(), 'C'.code.toByte(), 'A'.code.toByte())
        private const val FORMAT: Byte = 1
        private const val HEADER_BYTES = 3 + 1 + IV_BYTES
        private const val ENTRY_SUFFIX = ".bcav"

        /** Enough for a few thousand covers; a library's worth, not a leak. */
        const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024
    }
}
