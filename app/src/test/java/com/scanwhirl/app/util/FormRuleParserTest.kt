package com.scanwhirl.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormRuleParserTest {

    @Test
    fun parsesFullPortalNoticeLine() {
        val parsed = FormRuleParser.parse("JPG, 200x230 px, 20-50 KB, 300 DPI")
        assertTrue(parsed.hasAny)
        assertEquals(200f, parsed.width)
        assertEquals(230f, parsed.height)
        assertEquals(FormUnit.PX, parsed.unit)
        assertEquals(20, parsed.minKb)
        assertEquals(50, parsed.maxKb)
        assertEquals(FormPresets.DPI_300, parsed.dpi)
    }

    @Test
    fun parsesCentimetersAndMaxKb() {
        val parsed = FormRuleParser.parse("Passport photo 3.5 x 4.5 cm, max 100 KB")
        assertTrue(parsed.hasAny)
        assertEquals(3.5f, parsed.width)
        assertEquals(4.5f, parsed.height)
        assertEquals(FormUnit.CM, parsed.unit)
        assertEquals(100, parsed.maxKb)
    }

    @Test
    fun parsesSignatureRangeWithToWord() {
        val parsed = FormRuleParser.parse("Signature: 140 x 60 px, 10 to 20 KB")
        assertEquals(140f, parsed.width)
        assertEquals(60f, parsed.height)
        assertEquals(10, parsed.minKb)
        assertEquals(20, parsed.maxKb)
    }

    @Test
    fun returnsEmptyForUnrelatedText() {
        val parsed = FormRuleParser.parse("Upload recent colour photograph with white background.")
        assertFalse(parsed.hasAny)
    }
}
