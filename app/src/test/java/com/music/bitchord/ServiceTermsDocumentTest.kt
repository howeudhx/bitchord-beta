package com.music.bitchord

import com.music.bitchord.ui.screens.ServiceTerms
import com.music.bitchord.ui.screens.TermsBlock
import com.music.bitchord.ui.screens.boldPassages
import com.music.bitchord.ui.screens.buildTermsPage
import com.music.bitchord.ui.screens.parseTermsDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The terms document ships as an asset and is parsed at runtime, so nothing
 * else would notice it drifting: a lost heading marker, a stray `**` or a
 * duplicated word from a paste would reach the one screen every new person has
 * to read. This parses the shipped file the way the gate does.
 */
class ServiceTermsDocumentTest {

    private companion object {
        val document: String by lazy {
            val root = File(".").canonicalFile
            val file = File(root, "app/src/main/assets/legal/service_terms.md")
                .takeIf { it.exists() }
                ?: File(root, "src/main/assets/legal/service_terms.md")
            file.readText()
        }

        val blocks: List<TermsBlock> by lazy { parseTermsDocument(document) }

        fun TermsBlock.plain(): String = when (this) {
            is TermsBlock.Title -> text
            is TermsBlock.Subtitle -> text
            is TermsBlock.Heading -> text
            is TermsBlock.Body -> text
            is TermsBlock.Facts -> lines.joinToString("\n")
            is TermsBlock.Caps -> text
        }
    }

    @Test
    fun document_hasItsShape() {
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Title>().size)
        // The standfirst plus หมวดที่ ๑ to ๕.
        assertEquals(6, blocks.filterIsInstance<TermsBlock.Subtitle>().size)
        assertEquals(5, blocks.filterIsInstance<TermsBlock.Heading>().size)
        assertEquals(17, blocks.filterIsInstance<TermsBlock.Body>().size)
        // The closing status block and the line under it.
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Facts>().size)
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Caps>().size)

        val headings = blocks.filterIsInstance<TermsBlock.Subtitle>().map { it.text }
        listOf("๑", "๒", "๓", "๔", "๕").forEach { numeral ->
            assertTrue(
                "missing หมวดที่ $numeral",
                headings.any { it.startsWith("หมวดที่ $numeral ") },
            )
        }
        val clauses = blocks.filterIsInstance<TermsBlock.Heading>().map { it.text }
        listOf("๑", "๒", "๓", "๔", "๕").forEach { numeral ->
            assertTrue("missing ข้อ $numeral", clauses.any { it.startsWith("ข้อ $numeral ") })
        }
    }

    @Test
    fun document_rendersWithoutMarkup() {
        val rendered = blocks.map { boldPassages(it.plain()).text }
        rendered.forEach { text ->
            assertFalse("markup leaked into the screen: $text", text.contains("**"))
            assertFalse("markup leaked into the screen: $text", text.startsWith("#"))
            assertFalse("empty block in the document", text.isBlank())
        }
    }

    @Test
    fun document_keepsTheSubstantiveClauses() {
        // The parts a consent screen must not quietly lose: the no-commercial-
        // use undertaking, the withdrawal right, and the end of access — not
        // merely the end of the optimization — once the certificate lapses.
        listOf(
            "จะมิได้ถูกนำไปใช้เพื่อการแสวงหาผลประโยชน์ในเชิงพาณิชย์",
            "มีสิทธิโดยสมบูรณ์ในการเพิกถอนความยินยอม",
            "จะถูกระงับและยุติการบังคับใช้ลงโดยอัตโนมัติในทันที",
            "แอปพลิเคชันที่เกี่ยวข้องจะไม่สามารถใช้งานได้",
            "ผู้ใช้งานที่ไม่มีใบรับรองที่ใช้ได้ก็ใช้งานแอปพลิเคชันไม่ได้เช่นกัน",
            "ขอสงวนสิทธิ์ในการปฏิเสธความรับผิดชอบทั้งปวงในทุกกรณี",
        ).forEach { clause -> assertTrue("missing clause: $clause", document.contains(clause)) }
    }

    @Test
    fun document_isFreeOfPasteDamage() {
        listOf("โดยทโดยที่ว่า", "และและ", "ข้ข", "การกการ", "จังหน้า", "อนิมีอนิเมชั้ย", "  ")
            .forEach { broken -> assertFalse("damaged text in the document: $broken", document.contains(broken)) }
    }

    @Test
    fun acceptingRecordsAVersion() {
        // A boolean consent would survive a rewritten document; the stored
        // version is what makes the gate ask again.
        assertTrue(ServiceTerms.VERSION >= 1)
    }

    @Test
    fun document_splitsIntoNumberedSections() {
        // The gate draws one card per หมวด and an index over them, so the split
        // has to keep every block and number each card the way the head does.
        val page = buildTermsPage(blocks)

        assertEquals(listOf("๑", "๒", "๓", "๔", "๕"), page.sections.map { it.numeral })
        page.sections.forEach { section ->
            assertTrue(
                "card ${section.numeral} is headed by something else",
                section.head.text.startsWith("หมวดที่ ${section.numeral} "),
            )
            assertTrue("card ${section.numeral} is empty", section.blocks.isNotEmpty())
        }

        // The standfirst stays outside the cards: no clause sits in the lead.
        assertTrue(page.lead.any { it is TermsBlock.Subtitle })
        assertTrue(page.lead.none { it is TermsBlock.Heading || it is TermsBlock.Body })

        val carried = page.lead.size + page.sections.sumOf { it.blocks.size + 1 }
        assertEquals("blocks lost in the split", blocks.size, carried)
    }
}
