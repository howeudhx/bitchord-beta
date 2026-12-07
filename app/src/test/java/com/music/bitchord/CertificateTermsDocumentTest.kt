package com.music.bitchord

import com.music.bitchord.ui.screens.TermsBlock
import com.music.bitchord.ui.screens.boldPassages
import com.music.bitchord.ui.screens.parseTermsDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The certificate document is an asset, not a resource, so nothing else would
 * notice it drifting: a stray `**`, a heading that lost its marker or a word
 * glued to another by a find-and-replace would ship as-is. This parses the
 * shipped file the way the dialog does and checks what reaches the screen.
 */
class CertificateTermsDocumentTest {

    private companion object {
        val document: String by lazy {
            val root = File(".").canonicalFile
            val file = File(root, "app/src/main/assets/certificate/terms.md")
                .takeIf { it.exists() }
                ?: File(root, "src/main/assets/certificate/terms.md")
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
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Subtitle>().size)
        assertEquals(4, blocks.filterIsInstance<TermsBlock.Heading>().size)
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Facts>().size)
        assertEquals(1, blocks.filterIsInstance<TermsBlock.Caps>().size)

        val status = blocks.filterIsInstance<TermsBlock.Facts>().single()
        assertEquals(4, status.lines.size)
        assertTrue(status.lines[0].startsWith("**สถานะ:**"))
    }

    @Test
    fun document_rendersWithoutMarkup() {
        val rendered = blocks.map { boldPassages(it.plain()).text }
        rendered.forEach { text ->
            assertFalse("markup leaked into the screen: $text", text.contains("**"))
            assertFalse("markup leaked into the screen: $text", text.startsWith("#"))
            assertFalse("markup leaked into the screen: $text", text.startsWith(">"))
            assertFalse("empty block in the document", text.isBlank())
        }
        // Every paragraph survived the parse as a paragraph, not as a heading.
        assertTrue(blocks.filterIsInstance<TermsBlock.Body>().size >= 20)
    }

    @Test
    fun document_isFreeOfReplacementDamage() {
        // A find-and-replace over "Optimization" glued the Thai term to the
        // English words around it in several places; the shipped file must not.
        listOf("สูงสุดINTEGRITY", "สูงสุดStructure", "สูงสุดfrom", "การ การ", "OptimizationStructure")
            .forEach { broken -> assertFalse("damaged text in the document: $broken", document.contains(broken)) }
        assertTrue(document.contains("การปรับให้เกิดประสิทธิภาพสูงสุด"))
    }

    @Test
    fun boldPassages_marksOnlyTheWrappedRun() {
        val styled = boldPassages("สถานะ: **ปกติ** ตามเงื่อนไข")
        assertEquals("สถานะ: ปกติ ตามเงื่อนไข", styled.text)
        assertEquals(1, styled.spanStyles.size)
        assertEquals(7, styled.spanStyles.single().start)
        assertEquals(11, styled.spanStyles.single().end)
    }
}
