package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The date decides expiry, not only the `Exp` flag the API last sent: a
 * certificate read as valid stays in the saved prefs with that flag, so an
 * `ExpireDate` that has passed has to make it expired on its own.
 */
class CertificateExpiryTest {

    private val now = 1_800_000_000_000L

    private fun certificate(expired: Boolean, expiresAt: Long?) = CertificateStore.Certificate(
        id = "KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA",
        expired = expired,
        checkedAt = now,
        live = false,
        issuedAt = null,
        expiresAt = expiresAt,
    )

    @Test
    fun `an Exp flag of false still expires once the date passes`() {
        assertTrue(certificate(expired = false, expiresAt = now - 1).isExpired(now))
    }

    @Test
    fun `a certificate inside its date is not expired`() {
        assertFalse(certificate(expired = false, expiresAt = now + 1).isExpired(now))
    }

    @Test
    fun `the boundary belongs to the expiry`() {
        assertTrue(certificate(expired = false, expiresAt = now).isExpired(now))
    }

    @Test
    fun `an Exp flag of true does not wait for a date`() {
        assertTrue(certificate(expired = true, expiresAt = null).isExpired(now))
    }

    @Test
    fun `a certificate with no date follows the flag alone`() {
        assertFalse(certificate(expired = false, expiresAt = null).isExpired(now))
    }
}
