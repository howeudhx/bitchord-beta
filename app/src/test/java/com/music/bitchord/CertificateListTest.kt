package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/**
 * The certificate document is a list now, so what matters is that every entry
 * arrives with its ID and its dates, and that an entry is called expired on its
 * own dates rather than on the list's position.
 */
class CertificateListTest {

    private val list = """
        [
          {
            "Id": "KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": null
          },
          {
            "Id": "KAWNEW:Zb3TuW8oGfN1sKa6HrDx5Q",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": null
          },
          {
            "Id": "KAWNEW:mC9yPe5LvA2jUq7XtBn4gw",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": "2027-12-11T23:40:22+07:00"
          }
        ]
    """.trimIndent()

    /** The issuer's document as it stands: ADMIN and VVIP first, the free one last. */
    private val apiList = """
        [
          {
            "Id": "KAWNEW|ADMIN:q7Lk2VnRt9XhJc4dYpE0mA",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": null
          },
          {
            "Id": "KAWNEW|ADMIN:Zb3TuW8oGfN1sKa6HrDx5Q",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": null
          },
          {
            "Id": "KAWNEW|VVIP:mC9yPe5LvA2jUq7XtBn4gw",
            "Exp": false,
            "IssueDate": "2026-12-07T13:30:00+07:00",
            "ExpireDate": "2030-12-11T23:40:22+07:00"
          },
          {
            "Id": "KAWNEWFREE:A5NbVp6VBZSWyfhMkMaAtrrM9I1dcD",
            "Exp": false,
            "IssueDate": "2026-12-09T21:23:00+07:00",
            "ExpireDate": "2027-01-09T21:23:00+07:00"
          }
        ]
    """.trimIndent()

    @Test
    fun `every entry of the list is read`() {
        val entries = CertificateStore.parseList(list)
        assertEquals(3, entries.size)
        assertEquals("KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA", entries[0].id)
        assertEquals("KAWNEW:Zb3TuW8oGfN1sKa6HrDx5Q", entries[1].id)
        assertEquals("KAWNEW:mC9yPe5LvA2jUq7XtBn4gw", entries[2].id)
    }

    @Test
    fun `an entry carries its issue and expiry dates as instants`() {
        val entry = CertificateStore.parseList(list).last()
        assertEquals(
            OffsetDateTime.parse("2026-12-07T13:30:00+07:00").toInstant().toEpochMilli(),
            entry.issuedAt,
        )
        assertEquals(
            OffsetDateTime.parse("2027-12-11T23:40:22+07:00").toInstant().toEpochMilli(),
            entry.expiresAt,
        )
    }

    @Test
    fun `a passed expiry date expires the entry without the Exp flag`() {
        val entry = CertificateStore.parseList(list).last()
        assertFalse(entry.expired)
        assertTrue(entry.isExpired(entry.expiresAt!! + 1L))
        assertFalse(entry.isExpired(entry.expiresAt - 1L))
    }

    @Test
    fun `a null expiry date is an entry that never expires`() {
        val entry = CertificateStore.parseList(list).first()
        assertNull(entry.expiresAt)
        assertFalse(entry.isExpired(Long.MAX_VALUE))
    }

    @Test
    fun `the Exp flag expires an entry that has no date`() {
        val body = """[{"Id":"KAWNEW:abc","Exp":true,"IssueDate":null,"ExpireDate":null}]"""
        val entry = CertificateStore.parseList(body).single()
        assertTrue(entry.expired)
        assertTrue(entry.isExpired(0L))
    }

    @Test
    fun `a list missing its commas is still read`() {
        val body = """
            [
              {
                "Id": "KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA"
                "Exp": false,
                "IssueDate": "2026-12-07T13:30:00+07:00"
                "ExpireDate": null
              }
            ]
        """.trimIndent()
        val entry = CertificateStore.parseList(body).single()
        assertEquals("KAWNEW:q7Lk2VnRt9XhJc4dYpE0mA", entry.id)
        assertNull(entry.expiresAt)
    }

    @Test
    fun `a single object still reads as a one-entry list`() {
        val body = """{"Id":"KAWNEW:abc","Exp":false}"""
        val entry = CertificateStore.parseList(body).single()
        assertEquals("KAWNEW:abc", entry.id)
        assertFalse(entry.expired)
    }

    @Test
    fun `an entry without an id is dropped rather than kept unnamed`() {
        val body = """[{"Exp":false},{"Id":"KAWNEW:abc","Exp":false}]"""
        val entries = CertificateStore.parseList(body)
        assertEquals(1, entries.size)
        assertEquals("KAWNEW:abc", entries.single().id)
    }

    @Test
    fun `a body that is not a certificate document reads as no entries`() {
        assertTrue(CertificateStore.parseList("<html>not found</html>").isEmpty())
        assertTrue(CertificateStore.parseList("").isEmpty())
    }

    @Test
    fun `with no id of its own the app takes the free entry of the api list`() {
        val entries = CertificateStore.parseList(apiList)
        val resolved = CertificateStore.resolve(entries, savedId = null)
        assertEquals("KAWNEWFREE:A5NbVp6VBZSWyfhMkMaAtrrM9I1dcD", resolved?.id)
    }

    @Test
    fun `the free entry is read with its own dates, not the first entry's`() {
        val entries = CertificateStore.parseList(apiList)
        val resolved = CertificateStore.resolve(entries, null)
        assertEquals(
            OffsetDateTime.parse("2027-01-09T21:23:00+07:00").toInstant().toEpochMilli(),
            resolved?.expiresAt,
        )
    }

    @Test
    fun `a list with no free entry gives an install without an id nothing`() {
        val entries = CertificateStore.parseList(list)
        assertNull(CertificateStore.resolve(entries, savedId = null))
    }

    @Test
    fun `an entered id is used instead of the free entry`() {
        val entries = CertificateStore.parseList(apiList)
        val resolved = CertificateStore.resolve(entries, "KAWNEW|VVIP:mC9yPe5LvA2jUq7XtBn4gw")
        assertEquals("KAWNEW|VVIP:mC9yPe5LvA2jUq7XtBn4gw", resolved?.id)
    }

    @Test
    fun `an entered id that is not in the list resolves to nothing`() {
        val entries = CertificateStore.parseList(list)
        assertNull(CertificateStore.resolve(entries, "KAWNEW:notInTheList"))
    }

    @Test
    fun `an empty list resolves to nothing either way`() {
        assertNull(CertificateStore.resolve(emptyList<CertificateStore.Entry>(), null))
        assertNull(CertificateStore.resolve(emptyList<CertificateStore.Entry>(), "KAWNEW:abc"))
    }
}
