package com.scanwhirl.app.store

import org.junit.Assert.assertEquals
import org.junit.Test

/** R22: a name that already ends in " (n)" gets that number bumped, never double-numbered. */
class DocumentNamesTest {

    @Test
    fun `an already numbered title is incremented`() {
        assertEquals("test-doc (3)", DocumentNames.unique("test-doc (2)", listOf("test-doc (2)")))
    }

    @Test
    fun `an unnumbered title still starts at two`() {
        assertEquals("test-doc (2)", DocumentNames.unique("test-doc", listOf("test-doc")))
    }
}
