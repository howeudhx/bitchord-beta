package com.music.bitchord.data.update

import android.content.Context
import com.music.bitchord.data.Http
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CancellationException

/**
 * The APK transfer itself: a resumable GET into `filesDir/updates`.
 *
 * It lives in the app's own files, not in the cache: Android may empty the
 * cache whenever it likes, and a download the user was told is finished has to
 * still be there after a restart. The `.part` file is what a killed transfer
 * leaves behind, and the next attempt continues from its length with a Range
 * request instead of starting the 48 MB over.
 */
internal object UpdateDownload {

    private const val BUFFER = 64 * 1024

    fun folder(context: Context): File = File(context.filesDir, "updates")

    fun apkFile(context: Context, version: String): File =
        File(folder(context), "Loerka-${safe(version)}.apk")

    fun partialFile(context: Context, version: String): File =
        File(folder(context), "Loerka-${safe(version)}.apk.part")

    /** Whatever a stale release left on disk. */
    fun clear(context: Context, exceptVersion: String? = null) {
        val keep = exceptVersion?.let { safe(it) }
        folder(context).listFiles()?.forEach { file ->
            if (keep == null || !file.name.contains(keep)) {
                runCatching { file.delete() }
            }
        }
    }

    fun fetch(
        context: Context,
        url: String,
        version: String,
        onProgress: (bytes: Long, total: Long) -> Unit,
        shouldContinue: () -> Boolean,
    ): File {
        val target = apkFile(context, version)
        if (target.isFile && target.length() > 0) return target
        folder(context).mkdirs()
        val part = partialFile(context, version)

        var start = if (part.isFile) part.length() else 0L
        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .apply { if (start > 0) header("Range", "bytes=$start-") }
            .build()

        Http.client.newCall(request).execute().use { response ->
            if (response.code == 416) {
                // The partial is longer than the file on the server: start over.
                part.delete()
                return fetch(context, url, version, onProgress, shouldContinue)
            }
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = response.body ?: error("Empty update body")
            val resumed = response.code == 206
            if (!resumed) start = 0L
            if (!resumed && part.isFile) part.delete()
            val total = if (resumed) start + body.contentLength() else body.contentLength()

            FileOutputStream(part, resumed).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER)
                    var written = start
                    var lastReport = 0L
                    while (true) {
                        if (!shouldContinue()) throw CancellationException("Update download stopped")
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150) {
                            lastReport = now
                            onProgress(written, total)
                        }
                    }
                    out.flush()
                    out.fd.sync()
                    onProgress(written, total)
                    check(total <= 0 || written == total) {
                        "Download stopped at $written of $total bytes"
                    }
                }
            }
        }

        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    private fun safe(version: String): String =
        version.filter { it.isLetterOrDigit() || it == '.' || it == '-' }.ifEmpty { "update" }
}
