package com.music.bitchord.ui.perf

import java.util.concurrent.ConcurrentHashMap

/**
 * Everyone who needs to hear that a canvas decoding ceiling moved — the decoders
 * alive right now, so the clip on screen follows the phone instead of only the next
 * clip. Entries are keyed by the thing they belong to, so one that is released is
 * dropped rather than kept for the life of the app.
 *
 * A watcher that throws is skipped: one decoder in trouble must not stop the others
 * from hearing about a hot phone.
 */
internal class CeilingWatchers<K : Any> {
    private val live = ConcurrentHashMap<K, () -> Unit>()

    fun watch(key: K, onChanged: () -> Unit) {
        live[key] = onChanged
    }

    fun unwatch(key: K) {
        live.remove(key)
    }

    fun publish() {
        live.values.forEach { watcher -> runCatching { watcher() } }
    }

    val size: Int
        get() = live.size
}
