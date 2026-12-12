package com.music.bitchord

import com.music.bitchord.data.sources.module.ModuleFetchBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * The shim gives a module response to `text()`/`json()` as a decoded string
 * and to `arrayBuffer()` as bytes. These pin the rule that decides when the
 * decoded string is not enough and the original bytes must be carried too.
 */
class ModuleFetchBodyTest {

    @Test
    fun plainUtf8IsReadableAsTextWithoutAnExtraCopy() {
        val json = """{"title":"สวัสดี","emoji":"😀"}"""

        val body = ModuleFetchBody.of(json.toByteArray(Charsets.UTF_8))

        assertEquals(json, body.text)
        assertNull(body.base64)
    }

    @Test
    fun aBinaryPayloadKeepsItsExactBytes() {
        // 0xFF can never appear in valid UTF-8, and 0x41 does: the body mixes
        // text with bytes the decoder would replace.
        val bytes = byteArrayOf(0x41, 0xFF.toByte(), 0x00, 0x80.toByte(), 0x42)

        val body = ModuleFetchBody.of(bytes)

        assertNotNull(body.base64)
        assertArrayEquals(bytes, Base64.getDecoder().decode(body.base64!!))
    }

    @Test
    fun anEmptyBodyStaysEmpty() {
        val body = ModuleFetchBody.of(ByteArray(0))

        assertEquals("", body.text)
        assertNull(body.base64)
    }

    @Test
    fun fourByteCodePointsSurviveTheRoundTrip() {
        val text = "𠜎𝄞"

        val body = ModuleFetchBody.of(text.toByteArray(Charsets.UTF_8))

        assertEquals(text, body.text)
        // Valid UTF-8 re-encodes to the identical bytes, so no base64 is spent.
        assertNull(body.base64)
    }
}
