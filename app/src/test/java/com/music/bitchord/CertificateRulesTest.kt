package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import com.music.bitchord.data.CertificateStore.Denial
import com.music.bitchord.data.CertificateStore.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `Version` and `Device` rules of the issuer's list: an entry runs on the
 * app version it names and on the phones it names, and a phone that carries the
 * right marketing name but a different model is not one of them.
 */
class CertificateRulesTest {

    private val infinix = DeviceIdentity(
        model = "X6873",
        device = "Infinix-X6873",
        board = "X6873",
        manufacturer = "Infinix",
    )

    private fun entry(version: String? = null, devices: List<String> = emptyList()) =
        CertificateStore.Entry(
            id = "KAWNEW|VVIP:mC9yPe5LvA2jUq7XtBn4gw",
            expired = false,
            version = version,
            devices = devices,
        )

    @Test
    fun `a document without the new fields still reads`() {
        val listed = CertificateStore.parseList(
            """
            [
              {"Id":"KAWNEW|ADMIN:q7Lk2VnRt9XhJc4dYpE0mA","Exp":false,"ExpireDate":null}
            ]
            """.trimIndent(),
        )
        assertEquals(1, listed.size)
        assertNull(listed[0].version)
        assertTrue(listed[0].devices.isEmpty())
        assertNull(CertificateStore.refusalOf(listed[0], "1.5", infinix))
    }

    @Test
    fun `Version is read as one value and Device both as a name and as a list`() {
        val listed = CertificateStore.parseList(
            """
            [
              {
                "Id": "KAWNEW|VVIP:mC9yPe5LvA2jUq7XtBn4gw",
                "Version": "1.5",
                "Device": ["Infinix GT 30 Pro", "X6873"],
                "Exp": false,
                "ExpireDate": "2030-12-11T23:40:22+07:00"
              },
              {
                "Id": "KAWNEWFREE:A5NbVp6VBZSWyfhMkMaAtrrM9I1dcD",
                "Version": "ALL",
                "Device": "ALL",
                "Exp": false,
                "ExpireDate": "2027-01-09T21:23:00+07:00"
              }
            ]
            """.trimIndent(),
        )
        assertEquals(2, listed.size)
        assertEquals("1.5", listed[0].version)
        assertEquals(listOf("Infinix GT 30 Pro", "X6873"), listed[0].devices)
        assertEquals("ALL", listed[1].version)
        assertEquals(listOf("ALL"), listed[1].devices)
    }

    @Test
    fun `ALL and a missing Version allow every build`() {
        assertTrue(CertificateStore.versionAllows("ALL", "1.5"))
        assertTrue(CertificateStore.versionAllows("all", "1.5"))
        assertTrue(CertificateStore.versionAllows(null, "1.5"))
        assertTrue(CertificateStore.versionAllows("", "1.5"))
        assertTrue(CertificateStore.versionAllows("not a version", "1.5"))
    }

    @Test
    fun `a numbered Version allows that version only`() {
        assertTrue(CertificateStore.versionAllows("1.5", "1.5"))
        assertTrue(CertificateStore.versionAllows("1.5.0", "1.5"))
        assertTrue(CertificateStore.versionAllows("1.5", "1.5.0"))
        assertTrue(CertificateStore.versionAllows("1.5", "1.5-beta3"))
        assertFalse(CertificateStore.versionAllows("1.0.0", "1.5"))
        assertFalse(CertificateStore.versionAllows("1.5", "1.6"))
        assertFalse(CertificateStore.versionAllows("1.5", "1.4.2"))
        assertFalse(CertificateStore.versionAllows("2", "1.5"))
    }

    @Test
    fun `ALL and an empty Device list allow every model`() {
        assertTrue(CertificateStore.deviceAllows(listOf("ALL"), infinix))
        assertTrue(CertificateStore.deviceAllows(emptyList(), infinix))
        assertTrue(CertificateStore.deviceAllows(listOf("ALL"), DeviceIdentity("", "", "", "")))
    }

    @Test
    fun `a model that matches passes even when the marketing name does not`() {
        // The list carries the sold name and the model; the phone reports the
        // model, so the model alone has to be enough.
        assertTrue(
            CertificateStore.deviceAllows(
                listOf("Infinix GT 30 Pro", "X6873"),
                infinix,
            ),
        )
        assertTrue(CertificateStore.deviceAllows(listOf("x6873"), infinix))
        assertTrue(CertificateStore.deviceAllows(listOf("Infinix-X6873"), infinix))
        assertTrue(CertificateStore.deviceAllows(listOf("X6873"), infinix.copy(model = "Infinix GT 30 Pro")))
    }

    @Test
    fun `a marketing name alone does not pass`() {
        // Right name, different model: refused.
        assertFalse(CertificateStore.deviceAllows(listOf("Infinix GT 30 Pro"), infinix))
        assertFalse(CertificateStore.deviceAllows(listOf("Infinix GT 30 Pro", "X6874"), infinix))
        assertFalse(CertificateStore.deviceAllows(listOf("Pixel 8"), infinix))
    }

    @Test
    fun `refusal names the field that did not match`() {
        assertEquals(
            Denial.VERSION,
            CertificateStore.refusalOf(entry(version = "1.0.0", devices = listOf("ALL")), "1.5", infinix),
        )
        assertEquals(
            Denial.DEVICE,
            CertificateStore.refusalOf(entry(version = "ALL", devices = listOf("Pixel 8")), "1.5", infinix),
        )
        assertNull(
            CertificateStore.refusalOf(
                entry("1.5", listOf("Infinix GT 30 Pro", "X6873")),
                "1.5",
                infinix,
            ),
        )
    }

    @Test
    fun `the device label names what the gate shows back`() {
        assertEquals("Infinix X6873", infinix.label)
        assertEquals("X6873", DeviceIdentity("X6873", "", "", "unknown").label)
        assertEquals("unknown", DeviceIdentity("", "", "", "unknown").label)
    }
}
