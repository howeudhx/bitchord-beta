package com.music.bitchord.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.update.UpdateCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * The certificates the Kawnew API vouches for. The document is a list now:
 *
 *     [ { "Id": "KAWNEW:...", "Exp": false,
 *         "IssueDate": "2026-12-07T13:30:00+07:00",
 *         "ExpireDate": null }, ... ]
 *
 * A list has no "the" certificate in it, so the app keeps the ID the user
 * entered and resolves that one entry on every read. An install with nothing
 * entered runs on the list's free entry ([FREE_ID_PREFIX]): the ID itself is
 * never written into the app, only the shape of it, so renewing or replacing
 * the free certificate is a change to the document alone. The ADMIN and VVIP
 * entries are never a default — the person holding one enters it on the
 * certificate page — and an install with no entry it can resolve is reported
 * as having no certificate, which is what the notice says.
 *
 * [Certificate.expired] is this app's ruling, not just the `Exp` flag: `Exp`
 * true, or an `ExpireDate` that has passed, both end the certificate.
 */
object CertificateStore {

    private const val TAG = "CertificateStore"
    private const val URL = "https://raw.githubusercontent.com/howeudhx/Api/refs/heads/main/Music.json"
    private const val PREFS = "certificate"
    private const val KEY_ID = "id"
    private const val KEY_ISSUED = "issued_at"
    private const val KEY_EXPIRES = "expires_at"
    private const val KEY_EXPIRED = "expired"
    private const val KEY_CHECKED_AT = "checked_at"
    private const val KEY_PENALTY = "penalty"
    private const val KEY_EXPIRED_SINCE = "expired_since"

    /**
     * The last refusal, kept so a restart stays locked instead of showing the
     * app for the seconds before the first read: a phone the list does not name
     * does not become allowed by closing the app. Cleared on the first entry
     * that fits this phone and this build.
     */
    private const val KEY_DENIAL = "denial"

    /** A day, for counting how long the certificate has been expired. */
    const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * Past this many days of an expired certificate, listening ends: no track
     * starts until a valid one is entered. The reason is on screen, not in a
     * toast, so the way out is the certificate page.
     */
    const val LISTENING_LOCK_DAYS = 5L

    /**
     * How far an expired certificate can take the app. The climb is automatic
     * and it grows with the lapse: on the day the certificate ends the ladder
     * may reach 3, a day later 4, and from the second day on 5 — by then a frame
     * carries [FRAME_TAX_PER_STEP_NANOS] x 5 of work before it is drawn, and a
     * freeze of [HITCH_PER_STEP_NANOS] x 5 lands every few dozen frames: a phone
     * that visibly struggles rather than one that merely feels slow.
     *
     * The ladder stops here rather than climbing without end: past this the
     * certificate page itself becomes hard to reach, and the way out of the
     * lapse is the one thing that has to stay usable.
     */
    const val MAX_PENALTY = 5

    /**
     * Per penalty step, spent on the drawing thread before every frame. Two
     * steps are more than a 60 fps budget and the top step is more than two, so
     * frames are dropped in a run rather than here and there.
     */
    const val FRAME_TAX_PER_STEP_NANOS = 7_000_000L

    /**
     * Per penalty step, spent in one go now and then on top of the per-frame
     * tax. Steady work alone reads as a slow app; it is the periodic freeze
     * that reads as jank, because a scroll skips instead of moving late.
     */
    const val HITCH_PER_STEP_NANOS = 45_000_000L

    /** Never stall on more than one frame in this many, however far the ladder climbs. */
    const val HITCH_MIN_FRAMES = 18

    /** Per penalty step, handed to a core of its own while the app is in front. */
    const val CORE_DRAIN_PER_STEP_NANOS = 20_000_000L

    /** The rest that core takes between two slices. */
    const val DRAIN_REST_MS = 70L

    /**
     * How long one automatic step takes while the certificate is expired. Short
     * enough that a session on the app is felt to get worse while it is open.
     */
    const val AUTO_STEP_MS = 60 * 1000L

    /**
     * The first step lands sooner than the rest: an expired certificate has to
     * be felt on the screen it is entered from, not two minutes later.
     */
    const val FIRST_STEP_MS = 20 * 1000L

    /**
     * An ID that reads as an expired certificate with no issuer behind it, so a
     * build can be run the way an expired one runs — the optimized paths off and
     * the ladder climbing — without waiting for a date. Nothing after that is
     * special: it resolves like any other entry, and any valid ID replaces it.
     */
    const val TEST_EXPIRED_ID = "KAWNEW:EXP"

    /**
     * An ID that stands for a working certificate with no issuer behind it, so
     * the screens and the player can be exercised on a build without waiting
     * for anyone to add an entry to the list. It is answered by the app itself,
     * before the list is asked for, and it is read whatever case and spacing it
     * is typed in — "Kawnew ui test" and "KAWNEW:UI-TEST" are the same ID.
     */
    const val TEST_UI_ID = "KAWNEW:UI-TEST"

    /**
     * How the free entry is recognised in the issuer's list. The ID itself is
     * not in the app: a free install runs on the `KAWNEWFREE:` entry of the
     * document read from [URL], so the issuer renews or replaces the free
     * certificate by editing that file alone. The list also carries ADMIN and
     * VVIP entries; those are never a default — the person holding one enters
     * it on the certificate page, and from then on it is that install's own
     * saved ID.
     */
    const val FREE_ID_PREFIX = "KAWNEWFREE:"

    /** Re-read once the answer is this old; a manual refresh ignores it. */
    const val STALE_AFTER_MS = 10 * 60 * 1000L

    /**
     * [live] is false for the copy restored from disk, so the card can say
     * "showing the last saved status" instead of claiming a check that did not
     * happen this session.
     */
    data class Certificate(
        val id: String,
        val expired: Boolean,
        val checkedAt: Long,
        val live: Boolean,
        val issuedAt: Long? = null,
        /** Null means the issuer set no expiry date. */
        val expiresAt: Long? = null,
    ) {
        val hasExpiryDate: Boolean get() = expiresAt != null

        /** What the countdown draws; null when the certificate never expires. */
        fun remaining(now: Long): Long? = expiresAt?.let { it - now }

        /**
         * The `Exp` ruling plus an `ExpireDate` that has gone by. Time decides
         * this, not the last network answer: a certificate read as valid an
         * hour ago is over the moment its date passes, whether or not the API
         * can be reached again.
         */
        fun isExpired(now: Long): Boolean = expired || (expiresAt != null && expiresAt <= now)
    }

    /** The two fields the original single-certificate document defined. */
    internal data class Snapshot(val id: String, val expired: Boolean)

    /** One entry of the list, with the dates parsed as epoch millis. */
    internal data class Entry(
        val id: String,
        val expired: Boolean,
        val issuedAt: Long? = null,
        val expiresAt: Long? = null,
        /**
         * The app versions the entry runs on: null or `ALL` for any version,
         * else one version such as `1.5` — that version only, not `1.4` or
         * `1.6`. Absent reads as `ALL`, so a document written before the field
         * existed keeps working.
         */
        val version: String? = null,
        /**
         * The phones the entry runs on: empty or a single `ALL` for any model,
         * else the model identifiers it is issued for (`X6873`, or the name
         * the model is sold under). Matched against the device, see
         * [deviceAllows].
         */
        val devices: List<String> = emptyList(),
    ) {
        /** `Exp` alone, plus an `ExpireDate` that has already gone by. */
        fun isExpired(now: Long): Boolean = expired || (expiresAt != null && expiresAt <= now)
    }

    /** Why a certificate the list knows is not usable on this install. */
    enum class Denial { DEVICE, VERSION }

    /** What entering an ID produced, so the page can say why it refused. */
    enum class RedeemResult {
        ACCEPTED,
        MALFORMED,
        NOT_FOUND,
        EXPIRED,
        UNREACHABLE,
        EXPIRED_ACCEPTED,

        /** The entry exists but names another phone or another app version. */
        NOT_ALLOWED,
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _certificate = MutableStateFlow<Certificate?>(null)
    val certificate: StateFlow<Certificate?> = _certificate.asStateFlow()

    /** True once an ID is saved — false is "no certificate entered yet". */
    private val _hasCertificateId = MutableStateFlow(false)
    val hasCertificateId: StateFlow<Boolean> = _hasCertificateId.asStateFlow()

    /** The API answered and the saved ID was not in it. */
    private val _rejected = MutableStateFlow(false)
    val rejected: StateFlow<Boolean> = _rejected.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _penaltyLevel = MutableStateFlow(0)
    val penaltyLevel: StateFlow<Int> = _penaltyLevel.asStateFlow()

    /** The ID saved on this install, whether or not a read resolved it. */
    private val _ownId = MutableStateFlow<String?>(null)
    val ownId: StateFlow<String?> = _ownId.asStateFlow()

    /** When the lapse was first seen; null while the certificate is valid. */
    private val _expiredSince = MutableStateFlow<Long?>(null)
    val expiredSince: StateFlow<Long?> = _expiredSince.asStateFlow()

    /**
     * The app as a whole, not just the player. An expired certificate ends
     * access to the app: this is the gate over every screen, and the only way
     * back is the certificate page — nothing starts a track while it is set.
     */
    private val _accessLocked = MutableStateFlow(false)
    val accessLocked: StateFlow<Boolean> = _accessLocked.asStateFlow()

    /**
     * Set when the list knows the certificate but not for this phone or this
     * build of the app: the gate says so instead of claiming the certificate
     * is expired, and [clearLapse] takes it away again on the first entry that
     * does fit.
     */
    private val _denial = MutableStateFlow<Denial?>(null)
    val denial: StateFlow<Denial?> = _denial.asStateFlow()

    /**
     * This phone as the `Device` field is judged against, for the gate to show
     * back to whoever reads it: a phone the list does not name is answered
     * "contact the developer", and this line is what the developer needs.
     */
    val deviceLabel: String get() = identity().label

    /** Lives as long as the process; the ticker is the only thing that uses it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var slowJob: Job? = null
    private var expiryJob: Job? = null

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

    /**
     * Milliseconds of held start-up per penalty step. Kept for the record:
     * the held start is gone — the lapse now costs frames from the first frame
     * it applies to, with no screen in between that says it is preparing.
     */
    val loadDelayMs: Long get() = _penaltyLevel.value * 900L

    /**
     * Nanoseconds of main-thread work added to every frame, per penalty step.
     * Five milliseconds a step is half a 60 fps budget at two steps and one and
     * a half budgets at five, so the cost lands as dropped frames.
     */
    fun frameTaxNanos(level: Int = _penaltyLevel.value): Long = level * FRAME_TAX_PER_STEP_NANOS

    /**
     * One long stall, paid on top of the per-frame tax every
     * [hitchEveryFrames] frames: the part that is felt as a freeze rather than
     * as a slow phone.
     */
    fun hitchNanos(level: Int = _penaltyLevel.value): Long = level * HITCH_PER_STEP_NANOS

    /** Frames between two [hitchNanos] stalls: closer together as the ladder climbs. */
    fun hitchEveryFrames(level: Int = _penaltyLevel.value): Int =
        (220 - level * 38).coerceAtLeast(HITCH_MIN_FRAMES)

    /**
     * Work given to a core of its own while the app is in front, out of every
     * slice of it plus [DRAIN_REST_MS]. The frame tax makes the app stutter;
     * this is the part that keeps the phone warm and the battery falling.
     */
    fun coreDrainNanos(level: Int = _penaltyLevel.value): Long = level * CORE_DRAIN_PER_STEP_NANOS

    /** Whole days since the certificate lapsed; 0 while it is valid. */
    fun daysLapsed(now: Long = System.currentTimeMillis()): Long =
        daysBetween(_expiredSince.value, now)

    /**
     * True while an expired certificate is past its listening grace.
     *
     * The grace is the older second gate and no longer decides anything: access
     * closes on the day the certificate lapses ([accessLocked]). Kept because
     * the ladder's own arithmetic is what the lapse tests pin down.
     */
    fun isListeningLocked(now: Long = System.currentTimeMillis()): Boolean =
        lockReached(_expiredSince.value, now)

    /** Whole days from [since] to [now]; 0 when there is no lapse to count. */
    internal fun daysBetween(since: Long?, now: Long): Long =
        since?.let { (now - it).coerceAtLeast(0L) / DAY_MS } ?: 0L

    /** The level the ladder may climb to on this day of the lapse. */
    internal fun ceilingForDaysExpired(days: Long): Int =
        (3L + days).coerceAtMost(MAX_PENALTY.toLong()).toInt()

    /** True once the lapse is [LISTENING_LOCK_DAYS] days old. */
    internal fun lockReached(since: Long?, now: Long): Boolean =
        since != null && now - since >= LISTENING_LOCK_DAYS * DAY_MS

    /** Restores the last saved answer; safe to call on every composition. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _penaltyLevel.value = prefs.getInt(KEY_PENALTY, 0).coerceIn(0, MAX_PENALTY)
        val id = prefs.getString(KEY_ID, null)?.takeIf { it.isNotBlank() }
        _hasCertificateId.value = id != null
        _ownId.value = id
        // A restart on a refused phone comes back refused, before any network
        // read: the gate is the first thing shown, not the player.
        val refused = prefs.getString(KEY_DENIAL, null)
            ?.let { name -> Denial.entries.firstOrNull { it.name == name } }
        if (refused != null) {
            _certificate.value = null
            _denial.value = refused
            AppSettings.setOptimizationSuspended(true)
            lockAccess()
            return
        }
        if (id == null) {
            // No ID of the user's own: the free entry of the list vouches, and
            // that entry is only known after the read. Nothing is suspended on
            // entry — the API's answer decides.
            return
        }
        val saved = Certificate(
            id = id,
            expired = prefs.getBoolean(KEY_EXPIRED, false),
            checkedAt = prefs.getLong(KEY_CHECKED_AT, 0L),
            live = false,
            issuedAt = prefs.getLong(KEY_ISSUED, 0L).takeIf { it > 0L },
            expiresAt = prefs.getLong(KEY_EXPIRES, 0L).takeIf { it > 0L },
        )
        _certificate.value = saved
        // Applied before the first network read, so a certificate that expired
        // while the app was closed has the optimized paths off on entry — the
        // same answer whether the API is reachable or not. The date is checked
        // here too: a run that ended while the certificate was still valid has
        // to come back expired, not sit on a ruling the clock has overtaken.
        val current = if (saved.isExpired(System.currentTimeMillis())) saved.copy(expired = true) else saved
        if (current !== saved) {
            _certificate.value = current
            save(context, current)
        }
        applyOptimizationState(context, current)
        scheduleExpiry(context, current)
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
        // The update document is read in the same pass as the certificate: one
        // entry, one check, and both read from their live files rather than
        // from a timer of their own.
        UpdateCenter.refresh(context, onOpen = true)
        return if (first) refresh(context) else refreshIfStale(context)
    }

    /** Reads the API only when the saved answer is missing or past its age. */
    suspend fun refreshIfStale(context: Context): Boolean {
        // Coming back from the background after the date passed is the common
        // case the user sees: the card has to flip before any request is made.
        if (expireIfDue(context)) return true
        val saved = _certificate.value
        val stale = saved == null || saved.checkedAt == 0L ||
            System.currentTimeMillis() - saved.checkedAt > STALE_AFTER_MS
        return !stale || refresh(context)
    }

    /**
     * Reads the list and resolves the saved ID in it. Returns false when the
     * API could not be read, in which case the previous answer — if there is
     * one — stays on the card.
     */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        _checking.value = true
        try {
            val body = fetch() ?: return@withContext false
            val entries = parseList(body)
            if (entries.isEmpty()) return@withContext false
            val id = storedId(context)
            _hasCertificateId.value = id != null
            val entry = resolve(entries, id)
            if (entry == null) {
                // The API answered and does not know the saved ID any more:
                // that is "no certificate", not "still valid".
                _rejected.value = true
                _denial.value = null
                clearRefusal(context)
                _certificate.value = null
                expiryJob?.cancel()
                AppSettings.setOptimizationSuspended(true)
                // No certificate is no access: the same gate as an expired one.
                lockAccess()
                return@withContext true
            }
            val refusal = refusalOf(entry)
            if (refusal != null) {
                // The list knows the certificate but not for this phone or this
                // build: no access at all, and the gate says which. The saved ID
                // is kept, so a corrected list or an allowed device picks it up
                // again on the next read.
                _rejected.value = false
                _certificate.value = null
                expiryJob?.cancel()
                AppSettings.setOptimizationSuspended(true)
                _denial.value = refusal
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_DENIAL, refusal.name)
                    .apply()
                Log.w(TAG, "Certificate refused ($refusal) on this install")
                lockAccess()
                return@withContext true
            }
            _denial.value = null
            clearRefusal(context)
            val now = System.currentTimeMillis()
            val fresh = Certificate(
                id = entry.id,
                expired = entry.isExpired(now),
                checkedAt = now,
                live = true,
                issuedAt = entry.issuedAt,
                expiresAt = entry.expiresAt,
            )
            _rejected.value = false
            // Only an ID the user entered is persisted; the free default is
            // resolved again on every read, so a reordered list is followed.
            if (id != null) save(context, fresh)
            _certificate.value = fresh
            // The certificate alone decides: an expired one ends the optimized
            // paths with no consent step, and a valid one puts them back
            // without asking. Both directions go through the same call.
            applyOptimizationState(context, fresh)
            scheduleExpiry(context, fresh)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Certificate check failed", error)
            false
        } finally {
            _checking.value = false
        }
    }

    /**
     * Verifies an ID the user typed against the API list and, if it is good,
     * makes it the certificate this app runs under. Nothing restarts: the
     * flows the card and the gate read are updated here, the optimization is
     * restored on the spot and the penalty unwinds to zero.
     */
    suspend fun redeem(context: Context, raw: String): RedeemResult = withContext(Dispatchers.IO) {
        val id = normalize(raw)
        if (id.isEmpty()) return@withContext RedeemResult.MALFORMED
        // The test ID is answered here, before the list is asked for: it stands
        // for an expired certificate, and an expired one is installed rather
        // than refused here so the ladder can be walked on a device.
        if (id.equals(TEST_EXPIRED_ID, ignoreCase = true)) {
            val now = System.currentTimeMillis()
            val fresh = Certificate(
                id = TEST_EXPIRED_ID,
                expired = true,
                checkedAt = now,
                live = true,
            )
            save(context, fresh)
            _certificate.value = fresh
            _hasCertificateId.value = true
            _ownId.value = id
            _rejected.value = false
            applyOptimizationState(context, fresh)
            scheduleExpiry(context, fresh)
            return@withContext RedeemResult.EXPIRED_ACCEPTED
        }
        // The UI test ID is answered here too, and it does not need the list at
        // all: it is a certificate the app issues to itself for the length of a
        // test, so a phone with no network and no entry can still be walked
        // through every screen that a valid certificate opens.
        if (idKey(id) == idKey(TEST_UI_ID)) {
            val now = System.currentTimeMillis()
            val fresh = Certificate(
                id = TEST_UI_ID,
                expired = false,
                checkedAt = now,
                live = true,
            )
            save(context, fresh)
            _certificate.value = fresh
            _hasCertificateId.value = true
            _ownId.value = TEST_UI_ID
            _rejected.value = false
            _denial.value = null
            applyOptimizationState(context, fresh)
            scheduleExpiry(context, fresh)
            return@withContext RedeemResult.ACCEPTED
        }
        _checking.value = true
        try {
            val body = fetch() ?: return@withContext RedeemResult.UNREACHABLE
            val entries = parseList(body)
            if (entries.isEmpty()) return@withContext RedeemResult.UNREACHABLE
            val entry = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
                ?: return@withContext RedeemResult.NOT_FOUND
            val now = System.currentTimeMillis()
            if (entry.isExpired(now)) return@withContext RedeemResult.EXPIRED
            // An entry that names another phone or another build is not this
            // install's to take: refused here, before anything is written.
            if (refusalOf(entry) != null) {
                Log.w(TAG, "Certificate not allowed on this install")
                return@withContext RedeemResult.NOT_ALLOWED
            }
            val fresh = Certificate(
                id = entry.id,
                expired = false,
                checkedAt = now,
                live = true,
                issuedAt = entry.issuedAt,
                expiresAt = entry.expiresAt,
            )
            save(context, fresh)
            _certificate.value = fresh
            _hasCertificateId.value = true
            _rejected.value = false
            _denial.value = null
            clearRefusal(context)
            clearPenalty(context)
            applyOptimizationState(context, fresh)
            scheduleExpiry(context, fresh)
            RedeemResult.ACCEPTED
        } catch (error: Exception) {
            Log.w(TAG, "Certificate redeem failed", error)
            RedeemResult.UNREACHABLE
        } finally {
            _checking.value = false
        }
    }

    /**
     * Records one "confirm and continue" on an expired or missing certificate.
     * Each press is a step up the ladder the gate draws.
     */
    /**
     * Records that the notice was read. Nothing is charged here: an expired
     * certificate climbs the ladder by itself (see [startAutoSlow]), so reading
     * or closing the dialog neither adds nor costs a step.
     */
    fun acknowledgeContinue(context: Context) {
        expiryNoticeAcknowledged = true
        AppSettings.setOptimizationSuspended(true)
    }

    /**
     * The automatic climb an expired certificate pays for: one step every
     * [AUTO_STEP_MS] until [MAX_PENALTY], whether or not anything was pressed.
     * Each step is a longer held start and more main-thread work per frame, so
     * the phone runs warmer and the app reads as slower the longer the
     * certificate stays expired. Idempotent: a second call does not double it.
     */
    private fun startAutoSlow(context: Context) {
        if (slowJob?.isActive == true) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        slowJob = scope.launch {
            // The day the certificate ends, its cost starts on that frame: the
            // whole ceiling the calendar allows is applied at once rather than
            // after a first delay, so an expired certificate is felt as soon as
            // it is expired instead of the next time the app is opened.
            val opening = ceilingForDaysExpired(
                daysBetween(_expiredSince.value, System.currentTimeMillis()),
            )
            if (opening > _penaltyLevel.value) {
                _penaltyLevel.value = opening
                prefs.edit().putInt(KEY_PENALTY, opening).apply()
            }
            while (isActive) {
                delay(AUTO_STEP_MS)
                // The ceiling moves with the calendar, so a session left open
                // past midnight keeps climbing instead of stalling at yesterday's
                // level; and a device that was switched off does not skip ahead
                // of what the lapse has paid for.
                val ceiling = ceilingForDaysExpired(
                    daysBetween(_expiredSince.value, System.currentTimeMillis()),
                )
                val next = (_penaltyLevel.value + 1).coerceAtMost(ceiling)
                if (next == _penaltyLevel.value) continue
                _penaltyLevel.value = next
                prefs.edit().putInt(KEY_PENALTY, next).apply()
            }
        }
    }

    private fun stopAutoSlow() {
        slowJob?.cancel()
        slowJob = null
    }

    private fun clearPenalty(context: Context) {
        if (_penaltyLevel.value == 0) return
        _penaltyLevel.value = 0
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PENALTY, 0)
            .apply()
    }

    private fun storedId(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ID, null)
            ?.takeIf { it.isNotBlank() }

    /** Trimmed, without quotes or inner whitespace — what a paste usually carries. */
    private fun normalize(raw: String): String =
        raw.trim().trim('"', '\'').replace(Regex("\\s+"), "")

    /**
     * An ID reduced to what carries meaning in it: letters and digits, upper
     * case. "Kawnew ui test", "KAWNEW-UI-TEST" and "KAWNEW:UI-TEST" are one ID,
     * and a colon a phone inserted on its own does not turn a good one away.
     */
    private fun idKey(id: String): String =
        id.filter { it.isLetterOrDigit() }.uppercase()

    private fun fetch(): String? {
        val request = Request.Builder()
            .url(URL)
            // raw.githubusercontent.com sits behind a CDN; without this a
            // renewed certificate can lag by minutes.
            .header("Cache-Control", "no-cache")
            .build()
        return Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }

    /** Reads the whole list; a single object still parses as a one-entry list. */
    internal fun parseList(body: String): List<Entry> {
        entriesOf(body)?.let { return it }
        return entriesOf(commasRestored(body)).orEmpty()
    }

    private fun entriesOf(body: String): List<Entry>? = runCatching {
        when (val element = json.parseToJsonElement(body)) {
            is JsonArray -> element.mapNotNull { item ->
                runCatching { entryOf(item.jsonObject) }.getOrNull()
            }
            is JsonObject -> listOfNotNull(entryOf(element))
            else -> emptyList()
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun entryOf(obj: JsonObject): Entry? {
        val id = field(obj, "Id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return null
        val exp = field(obj, "Exp")?.jsonPrimitive
        // A missing or non-boolean Exp reads as still valid, as the web widget
        // it replaces treated it.
        val expired = exp?.booleanOrNull ?: exp?.contentOrNull.equals("true", ignoreCase = true)
        return Entry(
            id = id,
            expired = expired,
            issuedAt = parseDate(field(obj, "IssueDate")?.jsonPrimitive?.contentOrNull),
            expiresAt = parseDate(field(obj, "ExpireDate")?.jsonPrimitive?.contentOrNull),
            version = field(obj, "Version")?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() },
            devices = devicesOf(field(obj, "Device")),
        )
    }

    /**
     * `"ALL"` and one name read the same as a list of names: the field is
     * written both ways in the issuer's document.
     */
    private fun devicesOf(element: JsonElement?): List<String> = when (element) {
        is JsonArray -> element.mapNotNull { it.jsonPrimitive.contentOrNull }
        is JsonPrimitive -> element.contentOrNull?.let { listOf(it) }.orEmpty()
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    /** Where this phone and this build sit against the entry, if they don't. */
    internal fun refusalOf(
        entry: Entry,
        appVersion: String = BuildConfig.VERSION_NAME,
        device: DeviceIdentity = identity(),
    ): Denial? = when {
        !versionAllows(entry.version, appVersion) -> Denial.VERSION
        !deviceAllows(entry.devices, device) -> Denial.DEVICE
        else -> null
    }

    /**
     * `ALL`, a missing field or a version that does not read as a number allows
     * every build; a numbered version allows exactly that one, so `1.5` is not
     * `1.4.2` and not `1.1.5`, and `1.5.0` is still `1.5`.
     */
    internal fun versionAllows(version: String?, appVersion: String): Boolean {
        val wanted = version?.trim().orEmpty()
        if (wanted.isEmpty() || wanted.equals(ALL, ignoreCase = true)) return true
        val expected = versionParts(wanted) ?: return true
        return expected == versionParts(appVersion)
    }

    private fun versionParts(version: String): List<Int>? {
        val head = version.trim().substringBefore('-').substringBefore('+')
        if (head.isEmpty()) return null
        val parts = head.split('.').map { it.trim().toIntOrNull() ?: return null }
        return parts.dropLastWhile { it == 0 }.ifEmpty { listOf(0) }
    }

    /**
     * `ALL`, or no names at all, allows every model. Otherwise the entry has to
     * name this phone: a match on the build's own model identifiers (`X6873`,
     * the same value the bootloader and the settings page report) is enough on
     * its own, while the name the phone is sold under never is — a phone that
     * carries the right marketing name but a different model does not match.
     */
    internal fun deviceAllows(devices: List<String>, device: DeviceIdentity): Boolean {
        if (devices.isEmpty() || devices.any { it.equals(ALL, ignoreCase = true) }) return true
        val identifiers = listOf(device.model, device.device, device.board)
            .flatMap { identityValues(it) }
        return devices.any { wanted ->
            val key = keyOf(wanted)
            key.isNotEmpty() && identifiers.any { it == key }
        }
    }

    /** The normalised form plus its tokens: `Infinix-X6873` also answers `X6873`. */
    private fun identityValues(value: String): List<String> {
        val key = keyOf(value)
        if (key.isEmpty()) return emptyList()
        return listOf(key) + value.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .map { keyOf(it) }
            .filter { it.isNotEmpty() }
    }

    private fun keyOf(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }

    /** This build's own identity — the values a `Device` name is compared with. */
    internal data class DeviceIdentity(
        val model: String,
        val device: String,
        val board: String,
        val manufacturer: String,
    ) {
        /** What the gate shows, so a refused phone can be added to the list. */
        val label: String
            get() = listOf(manufacturer, model)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
                .distinct()
                .joinToString(" ")
                .ifBlank { model.ifBlank { "unknown" } }
    }

    @Volatile
    private var deviceRead: DeviceIdentity? = null

    /** `Build.*` is cheap but it is read once per process: it never changes. */
    private fun identity(): DeviceIdentity = deviceRead ?: DeviceIdentity(
        model = Build.MODEL.orEmpty(),
        device = Build.DEVICE.orEmpty(),
        board = Build.BOARD.orEmpty(),
        manufacturer = Build.MANUFACTURER.orEmpty(),
    ).also { deviceRead = it }

    private const val ALL = "ALL"

    /** `2026-12-07T13:30:00+07:00`, or a bare instant; anything else is no date. */
    private fun parseDate(text: String?): Long? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            ?: return null
        return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(value).toEpochMilli() }
            .recoverCatching {
                LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
            .getOrNull()
    }

    /**
     * Which entry this app runs under. With no ID of the user's own it is the
     * free entry of the list the API just returned, so the same document
     * decides it on every device; with one it is that entry or nothing at all,
     * so a mistyped ID is never quietly replaced by a free one.
     */
    internal fun resolve(entries: List<Entry>, savedId: String?): Entry? = when {
        // The free entry, not the first entry: the list leads with ADMIN, and
        // an install that entered nothing must never be handed someone else's
        // certificate. No free entry in the list means no certificate at all.
        savedId == null ->
            entries.firstOrNull { it.id.startsWith(FREE_ID_PREFIX, ignoreCase = true) }
        // The test ID is expired by definition, whether or not the list knows
        // it: a read must not talk the app back out of the state it is in.
        savedId.equals(TEST_EXPIRED_ID, ignoreCase = true) -> Entry(TEST_EXPIRED_ID, expired = true)
        // The UI test ID is the app's own working certificate: it resolves the
        // same with a list, without a list, and with the list out of reach, so a
        // read never talks the app out of it. Case and spacing do not count.
        idKey(savedId) == idKey(TEST_UI_ID) -> Entry(TEST_UI_ID, expired = false)
        else -> entries.firstOrNull { it.id.equals(savedId, ignoreCase = true) }
    }

    /** Reads the first entry — the single-object reader the tests pin. */
    internal fun parse(body: String): Snapshot? =
        parseList(body).firstOrNull()?.let { Snapshot(it.id, it.expired) }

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
                ch == '{' || ch == '[' -> {
                    // Two objects written one after the other: the closing brace
                    // of the first is a finished value, so the second needs the
                    // comma the document left out.
                    if (afterValue) out.append(',')
                    out.append(ch)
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
     * Turns the saved certificate over to expired the moment its `ExpireDate`
     * passes, without waiting for an API answer. Returns true when it flipped.
     */
    private fun expireIfDue(context: Context): Boolean {
        val saved = _certificate.value ?: return false
        val now = System.currentTimeMillis()
        if (saved.expired || !saved.isExpired(now)) return false
        val expired = saved.copy(expired = true)
        _certificate.value = expired
        // The free default is not written to disk; only an ID the user entered is.
        if (_hasCertificateId.value) save(context, expired)
        applyOptimizationState(context, expired)
        return true
    }

    /**
     * Flips a certificate the moment its date passes while the app is open, so
     * the card, the gate and the optimized paths follow the clock with no
     * request and no relaunch.
     */
    private fun scheduleExpiry(context: Context, certificate: Certificate) {
        expiryJob?.cancel()
        expiryJob = null
        val expiresAt = certificate.expiresAt ?: return
        if (certificate.isExpired(System.currentTimeMillis())) return
        expiryJob = scope.launch {
            delay(expiresAt - System.currentTimeMillis())
            expireIfDue(context)
        }
    }

    /**
     * The one place the certificate decides the optimized paths: expired turns
     * them off, valid leaves them running. Called for the answer read from disk
     * and for the one read from the API, so both entry paths agree.
     */
    private fun applyOptimizationState(context: Context, certificate: Certificate) {
        AppSettings.setOptimizationSuspended(certificate.expired)
        if (certificate.expired) {
            val since = lapseStart(context, certificate)
            _expiredSince.value = since
            lockAccess()
            startAutoSlow(context)
        } else {
            stopAutoSlow()
            clearPenalty(context)
            clearLapse(context)
        }
    }

    /**
     * The moment the lapse began: the date the issuer set when that date has
     * already passed, so a late renewal is locked the moment it is read, else
     * the first time this install saw the certificate expired. Written once and
     * kept, so the age does not restart with every launch.
     */
    private fun lapseStart(context: Context, certificate: Certificate): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getLong(KEY_EXPIRED_SINCE, 0L)
        if (stored > 0L) return stored
        val now = System.currentTimeMillis()
        val since = certificate.expiresAt?.takeIf { it <= now } ?: now
        prefs.edit().putLong(KEY_EXPIRED_SINCE, since).apply()
        return since
    }

    private fun clearLapse(context: Context) {
        _expiredSince.value = null
        _denial.value = null
        _accessLocked.value = false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_EXPIRED_SINCE, 0L)
            .remove(KEY_DENIAL)
            .apply()
    }

    private fun clearRefusal(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_DENIAL)
            .apply()
    }

    /**
     * Closes the app while the certificate stays expired, and [clearLapse] is
     * the other half: the first valid certificate read reopens it.
     *
     * No grace period first. The lapse used to cost performance and end
     * listening on day [LISTENING_LOCK_DAYS]; it now ends access to the app on
     * the day it happens, and the certificate page under this gate is the only
     * way back.
     */
    private fun lockAccess() {
        _accessLocked.value = true
    }

    private fun save(context: Context, certificate: Certificate) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ID, certificate.id)
            .putBoolean(KEY_EXPIRED, certificate.expired)
            .putLong(KEY_CHECKED_AT, certificate.checkedAt)
            .putLong(KEY_ISSUED, certificate.issuedAt ?: 0L)
            .putLong(KEY_EXPIRES, certificate.expiresAt ?: 0L)
            .apply()
    }
}
