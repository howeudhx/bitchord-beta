package com.music.bitchord.data.update

import com.music.bitchord.data.AppUpdateChecker
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One release as the update document describes it. */
data class UpdateRelease(
    val version: String,
    val channel: String,
    val isNightly: Boolean,
    val forceUpdate: Boolean,
    val downloadUrl: String,
    val title: String,
    val notes: String,
) {
    val releaseChannel: ReleaseChannel get() = ReleaseChannel.of(channel, isNightly)

    /**
     * Whether the document points at an APK the app can fetch itself.
     *
     * The live document ships `"downloadUrl": ""` while a build is still being
     * uploaded, and that release is still one the user should be told about —
     * the download button then opens the releases page instead.
     */
    val hasDownload: Boolean get() = downloadUrl.startsWith("https://", ignoreCase = true)

    /** What the download button opens: the APK, or the page it is published on. */
    val pageUrl: String get() = if (hasDownload) downloadUrl else AppUpdateChecker.RELEASES_URL

    /** The lines of [notes], one per change. */
    val noteLines: List<String> get() = UpdateFeed.noteLines(notes)
}

enum class ReleaseChannel {
    STABLE,
    BETA,
    NIGHTLY;

    companion object {
        /** `isNightly` is the document saying it outright; the channel string is the fallback. */
        fun of(channel: String, isNightly: Boolean): ReleaseChannel {
            if (isNightly) return NIGHTLY
            return when (channel.trim().lowercase()) {
                "nightly", "dev" -> NIGHTLY
                "beta", "rc", "preview", "test" -> BETA
                else -> STABLE
            }
        }
    }
}

/** The whole document: the switch that turns update checks off, and the release it offers. */
data class UpdateDocument(val enabled: Boolean, val release: UpdateRelease?)

/**
 * Reads `UpdateAPI.json` and decides whether this install should be offered it.
 *
 * The document is read as it is served — nothing here asks the API to change
 * shape — and every field is read leniently: a string where a boolean was
 * described, a number where a version string was described, unknown keys, all
 * accepted. A document that cannot be read at all decides to nothing, never to
 * an update: a bad file must not put a screen in front of the user.
 */
object UpdateFeed {

    /** The live document. Not a copy in the repository: the API is the source. */
    const val URL = "https://raw.githubusercontent.com/howeudhx/Api/refs/heads/main/UpdateAPI.json"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun document(raw: String): UpdateDocument? = runCatching {
        val root = json.parseToJsonElement(raw) as? JsonObject ?: return null
        val release = UpdateRelease(
            version = root.text("version").orEmpty(),
            channel = root.text("channel").orEmpty(),
            isNightly = root.flag("isNightly", default = false),
            forceUpdate = root.flag("forceUpdate", default = false),
            downloadUrl = root.text("downloadUrl").orEmpty(),
            title = root.text("title").orEmpty(),
            notes = root.text("notes").orEmpty(),
        ).takeIf { it.version.isNotEmpty() }
        UpdateDocument(enabled = root.flag("enabled", default = false), release = release)
    }.getOrNull()

    /**
     * The release to put on screen, or null.
     *
     * `enabled: false` means the whole update notice is off, whatever the rest
     * of the document says. A version is offered only when it is newer than the
     * one running — the document's number is compared with the installed
     * `VERSION_NAME`, so a build ahead of the API is never told to go back.
     */
    fun decide(document: UpdateDocument?, installedVersion: String): UpdateRelease? {
        val doc = document ?: return null
        if (!doc.enabled) return null
        val release = doc.release ?: return null
        if (!AppUpdateChecker.isNewer(release.version, installedVersion)) return null
        return release
    }

    /** `notes` split into one line per change, bullet markers and blank lines dropped. */
    fun noteLines(notes: String): List<String> = notes
        .split('\n', '\r')
        .map { it.trim().trimStart('-', '•', '*', '·').trim() }
        .filter { it.isNotEmpty() }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.flag(key: String, default: Boolean): Boolean {
        val raw = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return default
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
    }
}
