package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The test ID stands for an expired certificate that no issuer knows about, so
 * a build can be walked down the ladder on demand. What matters is that it
 * resolves to an expired entry of its own, in any case, and that it does not
 * quietly turn into one of the list's live IDs.
 */
class CertificateTestIdTest {

    private val entries = CertificateStore.parseList(
        """
        [
          { "Id": "KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA", "Exp": false, "ExpireDate": null }
        ]
        """.trimIndent(),
    )

    @Test
    fun `the test id resolves to an expired entry`() {
        val entry = CertificateStore.resolve(entries, CertificateStore.TEST_EXPIRED_ID)
        assertNotNull(entry)
        assertEquals(CertificateStore.TEST_EXPIRED_ID, entry!!.id)
        assertTrue(entry.expired)
    }

    @Test
    fun `the test id is read whatever case it is typed in`() {
        val entry = CertificateStore.resolve(entries, "kawnew:exp")
        assertEquals(CertificateStore.TEST_EXPIRED_ID, entry?.id)
        assertTrue(entry!!.expired)
    }

    @Test
    fun `the test id does not resolve to the list's own entry`() {
        val entry = CertificateStore.resolve(entries, CertificateStore.TEST_EXPIRED_ID)
        assertEquals(CertificateStore.TEST_EXPIRED_ID, entry?.id)
        assertEquals(null, entry?.expiresAt)
    }

    @Test
    fun `a saved id still finds its own entry`() {
        val entry = CertificateStore.resolve(entries, "KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA")
        assertEquals("KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA", entry?.id)
        assertEquals(false, entry?.expired)
    }

    @Test
    fun `an id the list does not carry resolves to nothing`() {
        assertNull(CertificateStore.resolve(entries, "KAWNEW:notInTheList"))
    }

    @Test
    fun `the ui test id resolves to a working entry`() {
        val entry = CertificateStore.resolve(entries, CertificateStore.TEST_UI_ID)
        assertEquals(CertificateStore.TEST_UI_ID, entry?.id)
        assertEquals(false, entry?.expired)
    }

    @Test
    fun `the ui test id is read as typed, spaces and case or not`() {
        for (typed in listOf("Kawnew ui test", "kawnew:ui-test", " KAWNEW:UItest ")) {
            val entry = CertificateStore.resolve(entries, typed)
            assertEquals(typed, CertificateStore.TEST_UI_ID, entry?.id)
            assertEquals(typed, false, entry?.expired)
        }
    }

    @Test
    fun `the ladder's first step comes before the rest`() {
        assertTrue(CertificateStore.FIRST_STEP_MS < CertificateStore.AUTO_STEP_MS)
        assertTrue(CertificateStore.FIRST_STEP_MS > 0L)
    }
}
