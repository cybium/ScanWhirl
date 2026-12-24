package com.scanwhirl.app.ui

import com.scanwhirl.app.model.ScanDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SendCheckFirewallTest {

    private fun doc(id: String, name: String, vaulted: Boolean = false) = ScanDocument(
        id = id,
        name = name,
        createdAt = 1000L,
        pageCount = 2,
        pdfFile = File("/tmp/$id.pdf"),
        pageFiles = emptyList(),
        isVaulted = vaulted
    )

    @Test
    fun detectsRedactedCopyNamingConventions() {
        assertTrue(SendCheckSheet.isRedactedName("Aadhaar - hidden"))
        assertTrue(SendCheckSheet.isRedactedName("Rent agreement (redacted)"))
        assertFalse(SendCheckSheet.isRedactedName("Aadhaar"))
        assertFalse(SendCheckSheet.isRedactedName("Notes"))
    }

    @Test
    fun findsRedactedSiblingForOriginalDocument() {
        val original = doc("1", "atlas-qa-fixture")
        val redacted = doc("2", "atlas-qa-fixture - hidden")
        val other = doc("3", "other-doc - hidden")
        val found = SendCheckSheet.findRedactedSibling(original, listOf(original, redacted, other))
        assertNotNull(found)
        assertEquals("2", found!!.id)
    }

    @Test
    fun skipsVaultedAndAlreadyRedactedDocuments() {
        val original = doc("1", "Passport")
        val vaultedRedacted = doc("2", "Passport - hidden", vaulted = true)
        assertNull(SendCheckSheet.findRedactedSibling(original, listOf(original, vaultedRedacted)))

        val alreadyRedacted = doc("3", "Passport - hidden")
        assertNull(SendCheckSheet.findRedactedSibling(alreadyRedacted, listOf(original, alreadyRedacted)))
    }
}
