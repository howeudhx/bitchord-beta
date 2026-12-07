package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CertificateParseTest {

    @Test
    fun `reads the document the api serves`() {
        val cert = CertificateStore.parse("""{"Id":"KAWNEW:S04BBcfoGfWPUgEfWmtHAA","Exp":false}""")
        assertEquals("KAWNEW:S04BBcfoGfWPUgEfWmtHAA", cert?.id)
        assertFalse(cert!!.expired)
    }

    @Test
    fun `a document missing a comma between members is still read`() {
        // Exactly what https://raw.githubusercontent.com/howeudhx/Api/refs/heads/main/Music.json
        // served on 2026-12-07: no comma after `false`, plus an IssueDate field.
        val cert = CertificateStore.parse(
            """
            {
              "Id": "KAWNEW:S04BBcfoGfWPUgEfWmtHAA",
              "Exp": false
              "IssueDate": "2026-12-07T13:20:00+07:00"
            }
            """.trimIndent(),
        )
        assertEquals("KAWNEW:S04BBcfoGfWPUgEfWmtHAA", cert?.id)
        assertFalse(cert!!.expired)
    }

    @Test
    fun `an expired certificate is an answer, not a failure`() {
        val cert = CertificateStore.parse("""{"Id":"KAWNEW:abc","Exp":true}""")
        assertTrue(cert!!.expired)
    }

    @Test
    fun `keys are matched whatever their case`() {
        val cert = CertificateStore.parse("""{"id":"KAWNEW:abc","exp":true}""")
        assertEquals("KAWNEW:abc", cert?.id)
        assertTrue(cert!!.expired)
    }

    @Test
    fun `a missing expiry reads as still valid, as the widget did`() {
        val cert = CertificateStore.parse("""{"Id":"KAWNEW:abc"}""")
        assertFalse(cert!!.expired)
    }

    @Test
    fun `no id or no json means no answer`() {
        assertNull(CertificateStore.parse("""{"Exp":false}"""))
        assertNull(CertificateStore.parse("""{"Id":"  "}"""))
        assertNull(CertificateStore.parse("<html>404</html>"))
        assertNull(CertificateStore.parse(""))
    }
}
