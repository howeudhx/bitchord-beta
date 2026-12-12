package com.music.bitchord.data.update

import com.music.bitchord.data.AppUpdateChecker
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
data class UpdateDocument(
    val enabled: Boolean,
    val release: UpdateRelease?,
    /**
     * `_channelOptions`: the channels the document says it may be on. Read so a
     * document that lists its channels but forgets to name one still lands on a
     * channel instead of on nothing.
     */
    val channelOptions: List<String> = emptyList(),
    /**
     * The release the document announces, whether or not it carries a link yet.
     * [release] is the installable one; this is what the file says is published.
     */
    val published: UpdateRelease? = null,
)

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

    /** Where this app's own release files are published; see [offered]. */
    const val RELEASES = "https://github.com/howeudhx/bitchord-beta/releases"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun document(raw: String): UpdateDocument? = runCatching {
        val root = json.parseToJsonElement(raw) as? JsonObject ?: return null
        val options = root.strings("_channelOptions")
        val parsed = UpdateRelease(
            version = root.text("version").orEmpty(),
            // A document that lists its channels but forgets to name the one it
            // is on is on the first channel it declared.
            channel = root.text("channel") ?: options.firstOrNull().orEmpty(),
            isNightly = root.flag("isNightly", default = false),
            forceUpdate = root.flag("forceUpdate", default = false),
            downloadUrl = root.text("downloadUrl").orEmpty(),
            title = root.text("title").orEmpty(),
            // Read as a paragraph or as a list of lines, which is how it gets
            // written by hand as often as not.
            notes = root.blockText("notes").orEmpty(),
        ).takeIf { it.version.isNotEmpty() }
        UpdateDocument(
            enabled = root.flag("enabled", default = false),
            // A release without its own link is not installable here, but it is
            // not lost either: [offered] still shows it, from the app's own
            // release files, instead of reading as "no update".
            release = parsed?.takeIf { it.downloadUrl.isNotEmpty() },
            channelOptions = options,
            published = parsed,
        )
    }.getOrNull()

    /**
     * What to put on screen, using the file's own link when it has one and the
     * app's release convention when the document leaves `downloadUrl` out.
     *
     * The app is the thing being updated, so it knows where its own files live:
     * `v<version>/Loerka-Music-<version>-arm64-v8a.apk` under [RELEASES]. A
     * document that names a version but not its file would otherwise read as
     * "no update", which is exactly how a published release ends up showing
     * nothing at all.
     */
    fun offered(document: UpdateDocument?, installedVersion: String): UpdateRelease? {
        decide(document, installedVersion)?.let { return it }
        val doc = document ?: return null
        if (!doc.enabled) return null
        val published = doc.published ?: return null
        if (published.downloadUrl.isNotEmpty()) return null
        if (!AppUpdateChecker.isNewer(published.version, installedVersion)) return null
        return published.copy(downloadUrl = "$RELEASES/download/v${published.version}/Loerka-Music-${published.version}-arm64-v8a.apk")
    }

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

    /** A list of names, written as an array or as the one string on its own. */
    private fun JsonObject.strings(key: String): List<String> = when (val element = this[key]) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        is JsonPrimitive -> listOfNotNull(element.contentOrNull?.trim()?.takeIf(String::isNotEmpty))
        else -> emptyList()
    }

    /** Free text, written as a paragraph or as one string per line. */
    private fun JsonObject.blockText(key: String): String? = when (val element = this[key]) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
        is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }

    private fun JsonObject.flag(key: String, default: Boolean): Boolean {
        val raw = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return default
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
    }
}
