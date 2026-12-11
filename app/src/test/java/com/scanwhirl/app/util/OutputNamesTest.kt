package com.scanwhirl.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The default identifies the operation. Existing output suffixes are replaced, and
 * only a collision with the complete proposed name adds a number.
 */
class OutputNamesTest {

    @Test
    fun `a plain document keeps its stem and adds the operation`() {
        assertEquals("Document 1 - compressed", OutputNames.forTool("Document 1", "Compressed", emptyList()))
        assertEquals("Document 1 - signed", OutputNames.forTool("Document 1", "Signed", emptyList()))
        assertEquals("Document 1 - pages", OutputNames.forTool("Document 1", "Pages 2-3", emptyList()))
    }

    @Test
    fun `old suffixes are read and stripped, never stacked`() {
        assertEquals(
            "Document 1 - edited",
            OutputNames.forTool(
                "Document 1 (page 1) (compressed) (signed)", "Watermarked", emptyList()
            )
        )
        assertEquals(
            "Document 1 - signed",
            OutputNames.forTool("Document 1 - Compressed", "Signed", emptyList())
        )
        assertEquals(
            "Document 1 - compressed",
            OutputNames.forTool("Document 1 (pages 2-3)", "Compressed", emptyList())
        )
    }

    @Test
    fun `comma page lists are stripped like page ranges`() {
        assertEquals(
            "Document 1 - compressed",
            OutputNames.forTool("Document 1 - Pages 1, 10", "Compressed", emptyList())
        )
        assertEquals(
            "Document 1 - signed",
            OutputNames.forTool("Document 1 (pages 1, 3-5, 9)", "Signed", emptyList())
        )
    }

    @Test
    fun `a taken output name gets the next collision number`() {
        assertEquals(
            "Document 1 - signed",
            OutputNames.forTool("Document 1", "Signed", listOf("Document 1"))
        )
        assertEquals(
            "Document 1 - signed (4)",
            OutputNames.forTool(
                "Document 1", "Signed",
                listOf("Document 1 - signed", "Document 1 - signed (2)", "Document 1 - signed (3)")
            )
        )
        // Case differences are the same name.
        assertEquals(
            "Document 1 - signed (2)",
            OutputNames.forTool("Document 1", "Signed", listOf("document 1 - SIGNED"))
        )
    }

    @Test
    fun `hindi stems survive and old hindi suffixes are stripped`() {
        assertEquals(
            "दस्तावेज़ 1 - हस्ताक्षरित",
            OutputNames.forTool("दस्तावेज़ 1", "हस्ताक्षरित", emptyList())
        )
        assertEquals(
            "दस्तावेज़ 1 - हस्ताक्षरित (2)",
            OutputNames.forTool("दस्तावेज़ 1", "हस्ताक्षरित", listOf("दस्तावेज़ 1 - हस्ताक्षरित"))
        )
        assertEquals(
            "दस्तावेज़ 1 - संपीड़ित",
            OutputNames.forTool("दस्तावेज़ 1 - हस्ताक्षरित", "संपीड़ित", emptyList())
        )
        assertEquals("दस्तावेज़ 1 - पन्ने", OutputNames.forTool("दस्तावेज़ 1 - लिखाई", "पन्ने", emptyList()))
    }

    @Test
    fun `odd input still yields a usable name`() {
        assertEquals("Scan - copy", OutputNames.forTool("  ", "Copy", emptyList()))
        assertEquals("Document 1", OutputNames.forTool("Document 1 - Compressed", "  ", emptyList()))
        val stem = "a".repeat(60)
        val name = "a".repeat(47) + " - compressed"
        assertEquals(name, OutputNames.forTool(stem, "Compressed", emptyList()))
        assertEquals("a".repeat(43) + " - compressed (2)", OutputNames.forTool(stem, "Compressed", listOf(name)))
    }
}
