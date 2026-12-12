package com.music.bitchord.data.sources.module

import java.util.Base64

/**
 * One module fetch's body in both the forms the shim's `text()`/`json()` and
 * `arrayBuffer()` need.
 *
 * `text` is the body decoded as UTF-8, which is what a text or JSON response
 * wants. That decoding is lossy for a binary payload, so when re-encoding
 * `text` would not give the original bytes back, `base64` carries them and the
 * shim decodes those instead. For ordinary UTF-8 bodies it stays null: no
 * extra copy of a response that may be megabytes.
 */
internal data class ModuleFetchBody(val text: String, val base64: String?) {

    companion object {
        fun of(bytes: ByteArray): ModuleFetchBody {
            val text = bytes.toString(Charsets.UTF_8)
            val lossless = bytes.contentEquals(text.toByteArray(Charsets.UTF_8))
            return ModuleFetchBody(
                text = text,
                base64 = if (lossless) null else Base64.getEncoder().encodeToString(bytes),
            )
        }
    }
}
