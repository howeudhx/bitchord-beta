package com.music.bitchord.data.remote

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ListeningStats
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Embedded covers for remote tracks, extracted lazily and cached.
 *
 * Listings never touch audio bytes, so a track whose art lives inside the
 * file arrives with no thumbnail. The first surface that wants to draw it —
 * a row, an album card, the player — asks here instead: memory first, then
 * a disk cache of extracted pictures, then the encrypted copy a track earns
 * after being played through [PLAYS_TO_KEEP] times, and only then the bounded
 * ranged reads that pull the picture out of the file. Concurrent asks for one
 * track share a single extraction.
 *
 * The last two are both disk, and only one of them is durable: the cache lives
 * in `cacheDir`, which Android clears whenever it wants the space, and
 * [EncryptedArtworkVault] lives in `filesDir` so a track someone actually
 * listens to does not cost a ranged read per row every month.
 *
 * Disk names are content-blind hashes of the track id: ids embed full URLs
 * with slashes and escapes that must never reach the filesystem. A
 * server-side overwrite keeps serving the stale copy — accepted, since
 * revalidating would cost a request per row per list.
 */
object RemoteArtworkStore {

    private const val MAX_DIR_BYTES = 100L * 1024 * 1024

    /** Whole plays before a track's embedded art is worth keeping encrypted on disk. */
    private const val PLAYS_TO_KEEP = 3

    private val memory = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val claimed = ConcurrentHashMap.newKeySet<String>()
    private val inFlightLock = Mutex()
    private val vaultLock = Any()
    @Volatile private var vault: EncryptedArtworkVault? = null

    /**
     * A drawable art URI for [song]: its own thumbnail when it has one, else
     * the extracted embedded picture, else null. Never throws.
     */
    suspend fun resolveArt(context: Context, song: Song): String? {
        song.thumbnailUrl?.let { return it }
        val key = song.videoId
        memory[key]?.let { return it }
        val appContext = context.applicationContext
        diskHit(appContext, key)?.let {
            memory[key] = it
            return it
        }
        val job = inFlightLock.withLock {
            inFlight.getOrPut(key) { CompletableDeferred() }
        }
        if (claimed.add(key)) {
            try {
                job.complete(extractAndStore(appContext, song, key))
            } catch (e: Throwable) {
                job.completeExceptionally(e)
                throw e
            } finally {
                claimed.remove(key)
                inFlightLock.withLock {
                    inFlight.remove(key, job)
                }
            }
        }
        return runCatching { job.await() }.getOrNull()?.also { memory[key] = it }
    }

    private suspend fun extractAndStore(context: Context, song: Song, key: String): String? =
        withContext(Dispatchers.IO) {
            // A cache that Android has cleared can still be answered for a
            // track that earned a copy of its own.
            vaultHit(context, key)?.let { return@withContext it }
            val url = song.localUri?.takeIf { it.startsWith("http") || it.startsWith("smb://") }
                ?: return@withContext null
            val picture = RemoteArtReader.picture(url, url.startsWith("smb://"))
                ?: return@withContext null
            val dir = remoteArtDir(context)
            val file = File(dir, "${cacheKey(key)}.${extensionFor(picture.mime)}")
            runCatching {
                file.outputStream().use { it.write(picture.bytes) }
                evict(dir)
            }.getOrNull() ?: return@withContext null
            keepIfEarned(context, key, picture.bytes)
            Uri.fromFile(file).toString()
        }

    /**
     * Writes the picture into the encrypted vault once the track has been
     * played whole [PLAYS_TO_KEEP] times, so a track on repeat survives the
     * cache being cleared instead of costing a ranged read per row per month.
     *
     * Failures are silent: the cache file is already in place and the vault is
     * only ever the second copy.
     */
    private suspend fun keepIfEarned(context: Context, key: String, bytes: ByteArray) {
        if (ListeningStats.playsFor(key) < PLAYS_TO_KEEP) return
        vaultFor(context).put(key, bytes)
    }

    /** Reads [key] back out of the vault into the cache directory, if it is there. */
    private fun vaultHit(context: Context, key: String): String? {
        val vault = vaultFor(context)
        val bytes = vault.get(key) ?: return null
        val dir = remoteArtDir(context)
        val file = File(dir, "${cacheKey(key)}.bin")
        return runCatching {
            file.outputStream().use { it.write(bytes) }
            evict(dir)
            Uri.fromFile(file).toString()
        }.getOrNull()
    }

    private fun vaultFor(context: Context): EncryptedArtworkVault {
        vault?.let { return it }
        return synchronized(vaultLock) {
            vault ?: EncryptedArtworkVault(
                directory = File(context.filesDir, "artwork_vault"),
                keys = AndroidArtworkKeys,
            ).also {
                // Drops anything an earlier format left behind, and half-written
                // files, before the first read trusts the directory.
                it.migrate()
                vault = it
            }
        }
    }

    private fun remoteArtDir(context: Context): File =
        File(context.cacheDir, "remote_art").apply { mkdirs() }

    private fun diskHit(context: Context, key: String): String? {
        val dir = File(context.cacheDir, "remote_art")
        if (!dir.isDirectory) return null
        // The extension depends on the sniffed mime, so match by stem.
        val match = dir.listFiles { _, name -> name.startsWith("${cacheKey(key)}.") }
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.lastModified() }
        return match?.let { Uri.fromFile(it).toString() }
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        else -> "bin"
    }

    private fun cacheKey(videoId: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        return digest.digest(videoId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun evict(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DIR_BYTES) return
        files.sortedBy { it.lastModified() }.forEach {
            if (total <= MAX_DIR_BYTES) return
            total -= it.length()
            it.delete()
        }
    }
}
