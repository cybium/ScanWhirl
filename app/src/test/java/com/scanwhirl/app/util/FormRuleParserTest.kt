package com.scanwhirl.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FormRuleParserTest {

    @Test
    fun parsesStandardExamPortalRule() {
        val parsed = FormRuleParser.parse("JPG, 200x230 px, 20-50 KB")
        assertNotNull(parsed)
        assertEquals(200, parsed!!.width)
        assertEquals(230, parsed.height)
        assertEquals(FormRuleParser.Unit.PX, parsed.unit)
        assertEquals(20, parsed.minKb)
        assertEquals(50, parsed.maxKb)
        assertNull(parsed.dpi)
        assertEquals("200 × 230 px · 20–50 KB", parsed.summary())
    }

    @Test
    fun parsesMmDimensionsDpiAndMaxKb() {
        val parsed = FormRuleParser.parse("35 x 45 mm, 300 DPI, under 100 KB")
        assertNotNull(parsed)
        assertEquals(35, parsed!!.width)
        assertEquals(45, parsed.height)
        assertEquals(FormRuleParser.Unit.MM, parsed.unit)
        assertNull(parsed.minKb)
        assertEquals(100, parsed.maxKb)
        assertEquals(300, parsed.dpi)
        assertEquals("35 × 45 mm · ≤ 100 KB · 300 DPI", parsed.summary())
    }

    @Test
    fun parsesMinKbAndToRange() {
        val range = FormRuleParser.parse("Photo size 20 KB to 60 KB")
        assertNotNull(range)
        assertEquals(20, range!!.minKb)
        assertEquals(60, range.maxKb)

        val minOnly = FormRuleParser.parse("at least 15 kb")
        assertNotNull(minOnly)
        assertEquals(15, minOnly!!.minKb)
        assertNull(minOnly.maxKb)
    }

    @Test
    fun returnsNullForUnrecognizedOrEmptyText() {
        assertNull(FormRuleParser.parse(""))
        assertNull(FormRuleParser.parse("   "))
        assertNull(FormRuleParser.parse("Please upload a clear front-facing photo."))
    }
}
