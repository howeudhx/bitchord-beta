package com.music.bitchord.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File

/**
 * The in-app update, from "1.7 is out" to "installed".
 *
 * The document decides *what* is offered; this holds *where the user is* in
 * getting it. The transfer runs in [UpdateDownloadService], so closing the
 * screen or leaving the app does not stop it, and the state survives both —
 * a finished APK sits in the app's files and comes back as
 * [State.Ready] on the next launch, which is how a download that finished
 * without an install asks for the install again.
 */
object UpdateCenter {

    sealed interface State {
        val release: UpdateRelease

        data class Available(override val release: UpdateRelease) : State

        data class Downloading(
            override val release: UpdateRelease,
            val bytes: Long,
            val total: Long,
            val running: Boolean,
        ) : State

        data class Verifying(override val release: UpdateRelease) : State

        data class Ready(
            override val release: UpdateRelease,
            val file: File,
            val prompt: ReadyPrompt = ReadyPrompt.NONE,
        ) : State

        data class Installing(
            override val release: UpdateRelease,
            val file: File,
        ) : State

        data class Failed(
            override val release: UpdateRelease,
            val reason: String,
        ) : State
    }

    /** Why the install button is being pointed at again. */
    enum class ReadyPrompt {
        NONE,

        /** The installer was opened and the app came back still on the old build. */
        MISSED,

        /** Installs from this app are not allowed yet, so the switch was opened instead. */
        PERMISSION,
    }

    private const val PREFS = "app_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_LATER = "later_version"
    private const val KEY_INSTALL_REQUESTED = "install_requested_version"
    private const val KEY_TOTAL = "total_bytes"
    private const val CHECK_INTERVAL_MS = 10 * 60_000L

    /**
     * The floor between two checks when the app comes into the foreground.
     *
     * Entering the app is a reason to ask the document every time — a rollout
     * published between two uses should not wait out the ten-minute throttle.
     * This floor is only long enough to fold the gate's two "app just opened"
     * calls of one launch (they arrive in the same frame) into one request; a
     * real leave and return takes longer than that, so every entry asks.
     */
    private const val ENTRY_FLOOR_MS = 1_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var checkJob: Job? = null

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    /** The release a running transfer belongs to; the service reads it back. */
    @Volatile
    var current: UpdateRelease? = null
        private set

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Reads the document and puts up whatever it offers.
     *
     * [onOpen] is the entry point for "the user just came into the app": it
     * skips the ten-minute throttle, so every launch and every return to the
     * foreground asks the document again. Only [ENTRY_FLOOR_MS] separates two
     * entries, which is what keeps one launch from becoming two requests.
     */
    fun refresh(context: Context, force: Boolean = false, onOpen: Boolean = false) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val interval = if (onOpen) ENTRY_FLOOR_MS else CHECK_INTERVAL_MS
        if (!force && now - prefs(app).getLong(KEY_LAST_CHECK, 0L) < interval) {
            restore(app)
            return
        }
        prefs(app).edit().putLong(KEY_LAST_CHECK, now).apply()
        checkJob?.cancel()
        checkJob = scope.launch {
            // A document that could not be read is not an answer: the network
            // being away must never drop an update that is already downloaded.
            val document = runCatching { loadDocument() }.getOrNull() ?: return@launch
            val release = UpdateFeed.offered(document, BuildConfig.VERSION_NAME)
            if (release == null) {
                if (_state.value !is State.Downloading) clear(app)
                return@launch
            }
            rememberRelease(app, release)
            offer(app, release)
        }
    }

    /** What is already on disk, without asking the network: the gate's first frame. */
    private fun restore(context: Context) {
        if (_state.value != null) return
        val version = prefs(context).getString(KEY_OFFER, null) ?: return
        val release = releaseFromPrefs(context, version) ?: return
        offer(context, release)
    }

    private fun offer(context: Context, release: UpdateRelease) {
        val s = _state.value
        if (s is State.Downloading || s is State.Installing || s is State.Verifying) return
        val ready = UpdateDownload.apkFile(context, release.version)
        val part = UpdateDownload.partialFile(context, release.version)
        val downloaded = ready.isFile && ready.length() > 0
        // "Later" silences the announcement of a release, never a file that is
        // already downloaded: that one keeps asking for its install.
        if (!downloaded && s == null && prefs(context).getString(KEY_LATER, null) == release.version) return
        prefs(context).edit().putString(KEY_OFFER, release.version).apply()
        current = release
        _state.value = when {
            downloaded -> State.Ready(release, ready, prompt = promptFor(context, release))
            part.isFile && part.length() > 0 ->
                State.Downloading(release, part.length(), prefs(context).getLong(KEY_TOTAL, 0L), running = false)
            else -> State.Available(release)
        }
    }

    private fun promptFor(context: Context, release: UpdateRelease): ReadyPrompt =
        if (installRequested(context, release)) ReadyPrompt.MISSED else ReadyPrompt.NONE

    fun download(context: Context) {
        val state = _state.value ?: return
        val release = state.release
        current = release
        val bytes = (state as? State.Downloading)?.bytes ?: 0L
        val total = (state as? State.Downloading)?.total ?: 0L
        _state.value = State.Downloading(release, bytes, total, running = true)
        UpdateDownloadService.start(context, release)
    }

    /** The download button's other road: the page the release is published on. */
    fun openPage(context: Context, url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun cancel(context: Context) {
        val state = _state.value as? State.Downloading ?: return
        UpdateDownloadService.cancel(context)
        _state.value = state.copy(running = false)
    }

    /** "Later": this version stays quiet until the document offers a newer one. */
    fun later(context: Context) {
        val state = _state.value ?: return
        if (state.release.forceUpdate) return
        prefs(context).edit().putString(KEY_LATER, state.release.version).apply()
        _state.value = null
    }

    fun retry(context: Context) {
        val state = _state.value as? State.Failed ?: return
        _state.value = State.Available(state.release)
        download(context)
    }

    fun install(context: Context) {
        val state = _state.value as? State.Ready ?: return
        val app = context.applicationContext
        // Reading the archive's manifest and signer costs a little IO; not on
        // the thread that is drawing the screen.
        scope.launch { startInstall(app, state) }
    }

    private fun startInstall(context: Context, state: State.Ready) {
        when (val check = UpdateVerifier.verify(context, state.file, state.release)) {
            is UpdateVerifier.Result.Bad -> {
                runCatching { state.file.delete() }
                _state.value = State.Failed(state.release, check.reason)
            }
            UpdateVerifier.Result.Ok -> {
                if (!canInstall(context)) {
                    _state.value = state.copy(prompt = ReadyPrompt.PERMISSION)
                    openUnknownSources(context)
                    return
                }
                prefs(context).edit().putString(KEY_INSTALL_REQUESTED, state.release.version).apply()
                _state.value = State.Installing(state.release, state.file)
                launchInstaller(context, state.file)
            }
        }
    }

    /**
     * Called whenever the app comes forward.
     *
     * The installer is another app, so "did the update actually land" can only
     * be answered here: a ready APK plus an install that was asked for and a
     * build that is still the old one means the user never pressed Install (or
     * cancelled it), and the gate comes back asking for that press.
     */
    fun onForeground(context: Context) {
        val app = context.applicationContext
        val target = _state.value?.release ?: rememberedRelease(app) ?: return
        val ready = UpdateDownload.apkFile(app, target.version)
        if (!ready.isFile) return
        if (installRequested(app, target)) {
            _state.value = State.Ready(target, ready, prompt = ReadyPrompt.MISSED)
        } else if (_state.value == null) {
            _state.value = State.Ready(target, ready)
        }
    }

    private fun rememberedRelease(context: Context): UpdateRelease? =
        prefs(context).getString(KEY_OFFER, null)?.let { releaseFromPrefs(context, it) }

    private fun releaseFromPrefs(context: Context, version: String): UpdateRelease? {
        val p = prefs(context)
        val release = current?.takeIf { it.version == version }
        if (release != null) return release
        val json = p.getString(KEY_RELEASE, null) ?: return null
        return UpdateFeed.document(json)?.release?.takeIf { it.version == version }
    }

    private fun installRequested(context: Context, release: UpdateRelease): Boolean =
        prefs(context).getString(KEY_INSTALL_REQUESTED, null) == release.version

    private fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Sideloaded apps need the per-app switch; without it the installer does nothing. */
    private fun openUnknownSources(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun launchInstaller(context: Context, file: File) {
        @Suppress("DEPRECATION")
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(
                Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            _state.value = (_state.value?.release)?.let { release ->
                State.Failed(release, "installer")
            }
        }
    }

    /**
     * The offer is over: the document no longer names a newer version than the
     * one running, so whatever was downloaded for it goes. Never while a
     * transfer or an install is under way — those own their file.
     */
    private fun clear(context: Context) {
        val state = _state.value
        if (state is State.Downloading || state is State.Installing) return
        _state.value = null
        current = null
        prefs(context).edit()
            .remove(KEY_OFFER)
            .remove(KEY_RELEASE)
            .remove(KEY_INSTALL_REQUESTED)
            .remove(KEY_TOTAL)
            .apply()
        UpdateDownload.clear(context)
    }

    private fun loadDocument(): UpdateDocument? {
        val request = Request.Builder()
            // Live, not remembered: a fresh query key every time and every
            // cache header that says so, so neither this app's HTTP cache nor
            // the CDN in front of the file can answer with yesterday's rollout.
            .url("${UpdateFeed.URL}?t=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Pragma", "no-cache")
            .build()
        Http.transportClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return UpdateFeed.document(response.body.string())
        }
    }

    // ---- Called by the download service ------------------------------------

    internal fun onProgress(bytes: Long, total: Long) {
        val state = _state.value as? State.Downloading ?: return
        _state.value = state.copy(bytes = bytes, total = if (total > 0) total else state.total, running = true)
    }

    internal fun onVerifying() {
        val state = _state.value ?: return
        _state.value = State.Verifying(state.release)
    }

    internal fun onVerified(context: Context, file: File) {
        val release = current ?: return
        _state.value = State.Ready(release, file)
    }

    internal fun onStopped() {
        val state = _state.value as? State.Downloading ?: return
        _state.value = state.copy(running = false)
    }

    internal fun onFailed(reason: String) {
        val state = _state.value ?: return
        _state.value = State.Failed(state.release, reason)
    }

    internal fun rememberTotal(context: Context, total: Long) {
        prefs(context).edit().putLong(KEY_TOTAL, total).apply()
    }

    internal fun rememberRelease(context: Context, release: UpdateRelease) {
        prefs(context).edit().putString(KEY_RELEASE, releaseJson(release)).apply()
    }

    private fun releaseJson(release: UpdateRelease): String = buildString {
        append('{')
        append("\"version\":\"").append(escape(release.version)).append("\",")
        append("\"channel\":\"").append(escape(release.channel)).append("\",")
        append("\"isNightly\":").append(release.isNightly).append(',')
        append("\"forceUpdate\":").append(release.forceUpdate).append(',')
        append("\"downloadUrl\":\"").append(escape(release.downloadUrl)).append("\",")
        append("\"title\":\"").append(escape(release.title)).append("\",")
        append("\"notes\":\"").append(escape(release.notes)).append('"')
        append('}')
    }

    private fun escape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")

    private const val KEY_OFFER = "offer_version"
    private const val KEY_RELEASE = "offer_release"
}
