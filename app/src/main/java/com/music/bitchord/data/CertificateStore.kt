package com.music.bitchord.data

import android.content.Context
import android.util.Log
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/**
 * The certificate this build runs under, served by the Kawnew API as a tiny
 * document:
 *
 *     { "Id": "KAWNEW:...", "Exp": false }
 *
 * Settings shows it as a status card, so the network is read while that card
 * is on screen — never at launch — and the last answer is kept on disk, which
 * is what the card falls back to with no connection. An expired certificate
 * is not an error in the read: it is an answer, and the card turns it into
 * "update the app to receive a new certificate".
 */
object CertificateStore {

    private const val TAG = "CertificateStore"
    private const val URL = "https://raw.githubusercontent.com/howeudhx/Api/refs/heads/main/Music.json"
    private const val PREFS = "certificate"
    private const val KEY_ID = "id"
    private const val KEY_EXPIRED = "expired"
    private const val KEY_CHECKED_AT = "checked_at"

    /** Re-read once the answer is this old; a manual refresh ignores it. */
    const val STALE_AFTER_MS = 10 * 60 * 1000L

    /**
     * [live] is false for the copy restored from disk, so the card can say
     * "offline, showing the last saved status" instead of claiming a check
     * that did not happen this session.
     */
    data class Certificate(
        val id: String,
        val expired: Boolean,
        val checkedAt: Long,
        val live: Boolean,
    )

    /** The two fields the API actually defines. */
    internal data class Snapshot(val id: String, val expired: Boolean)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _certificate = MutableStateFlow<Certificate?>(null)
    val certificate: StateFlow<Certificate?> = _certificate.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    @Volatile
    private var loaded = false

    /** False until this run has asked the API once, on its first entry. */
    @Volatile
    private var entryChecked = false

    /**
     * The expiry notice is acknowledged once per app run rather than per visit
     * to Settings, so closing and reopening the page does not re-nag.
     */
    @Volatile
    var expiryNoticeAcknowledged = false

    /** Restores the last saved answer; safe to call on every composition. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_ID, null)?.takeIf { it.isNotBlank() } ?: return
        val saved = Certificate(
            id = id,
            expired = prefs.getBoolean(KEY_EXPIRED, false),
            checkedAt = prefs.getLong(KEY_CHECKED_AT, 0L),
            live = false,
        )
        _certificate.value = saved
        // Applied before the first network read, so a certificate that expired
        // while the app was closed has the optimized paths off on entry — the
        // same answer whether the API is reachable or not.
        applyOptimizationState(saved)
    }

    /**
     * The check made when the app is entered. The first one of each run always
     * reads the API, so a certificate that expired while the app was closed is
     * seen on the very next launch; coming back from the background re-reads
     * only once the saved answer has aged out, so switching apps does not put a
     * request on every resume.
     */
    suspend fun checkOnEntry(context: Context): Boolean {
        val first = !entryChecked
        entryChecked = true
        return if (first) refresh(context) else refreshIfStale(context)
    }

    /** Reads the API only when the saved answer is missing or expired of age. */
    suspend fun refreshIfStale(context: Context): Boolean {
        val saved = _certificate.value
        val stale = saved == null || saved.checkedAt == 0L ||
            System.currentTimeMillis() - saved.checkedAt > STALE_AFTER_MS
        return !stale || refresh(context)
    }

    /**
     * Reads the API and replaces the saved answer on success. Returns false
     * when the API could not be read, in which case the previous answer — if
     * there is one — stays on the card.
     */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        _checking.value = true
        try {
            val request = Request.Builder()
                .url(URL)
                // raw.githubusercontent.com sits behind a CDN; without this a
                // renewed certificate can lag by minutes.
                .header("Cache-Control", "no-cache")
                .build()
            val body = Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            } ?: return@withContext false
            val snapshot = parse(body) ?: return@withContext false
            val fresh = Certificate(
                id = snapshot.id,
                expired = snapshot.expired,
                checkedAt = System.currentTimeMillis(),
                live = true,
            )
            save(context, fresh)
            _certificate.value = fresh
            // The certificate alone decides: an expired one ends the optimized
            // paths with no consent step, and a fresh valid one puts them back
            // without asking. Both directions go through the same call.
            applyOptimizationState(fresh)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Certificate check failed", error)
            false
        } finally {
            _checking.value = false
        }
    }

    /** Reads `{ "Id": ..., "Exp": ... }`; anything unreadable is "no answer". */
    internal fun parse(body: String): Snapshot? {
        val obj = objectOf(body) ?: return null
        val id = field(obj, "Id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return null
        val exp = field(obj, "Exp")?.jsonPrimitive
        // A missing or non-boolean Exp reads as still valid, as the web widget
        // it replaces treated it.
        val expired = exp?.booleanOrNull ?: exp?.contentOrNull.equals("true", ignoreCase = true)
        return Snapshot(id, expired)
    }

    private fun objectOf(body: String): JsonObject? {
        runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()?.let { return it }
        // The API has been served with a comma missing between two members
        // (`"Exp": false` then `"IssueDate":` on the next line). The edit below
        // restores those commas; a body that is not an object at all still
        // comes back null.
        return runCatching { json.parseToJsonElement(commasRestored(body)).jsonObject }.getOrNull()
    }

    /**
     * Puts back a comma wherever a member starts directly after a finished
     * value, leaving string contents untouched. Anything already valid is
     * returned unchanged, so this only ever rescues a document that would not
     * have parsed otherwise.
     */
    private fun commasRestored(body: String): String {
        val out = StringBuilder(body.length + 16)
        var inString = false
        var escaped = false
        var afterValue = false
        for (ch in body) {
            if (inString) {
                out.append(ch)
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> {
                        inString = false
                        afterValue = true
                    }
                }
                continue
            }
            when {
                ch == '"' -> {
                    if (afterValue) out.append(',')
                    out.append(ch)
                    inString = true
                    afterValue = false
                }
                ch == ',' || ch == ':' || ch == '{' || ch == '[' -> {
                    out.append(ch)
                    afterValue = false
                }
                ch == '}' || ch == ']' -> {
                    out.append(ch)
                    afterValue = false
                }
                ch.isWhitespace() -> out.append(ch)
                else -> {
                    out.append(ch)
                    afterValue = true
                }
            }
        }
        return out.toString()
    }

    private fun field(obj: JsonObject, name: String): JsonElement? =
        obj[name] ?: obj.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /**
     * The one place the certificate decides the optimized paths: expired turns
     * them off, valid leaves them running. Called for the answer read from disk
     * and for the one read from the API, so both entry paths agree.
     */
    private fun applyOptimizationState(certificate: Certificate) {
        AppSettings.setOptimizationSuspended(certificate.expired)
    }

    private fun save(context: Context, certificate: Certificate) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ID, certificate.id)
            .putBoolean(KEY_EXPIRED, certificate.expired)
            .putLong(KEY_CHECKED_AT, certificate.checkedAt)
            .apply()
    }
}
