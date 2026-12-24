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

    private fun doc(
        id: String,
        parentId: String? = null,
        variantKind: String? = null,
        isLocked: Boolean = false
    ): ScanDocument = ScanDocument(
        id = id,
        name = "Doc $id",
        createdAt = 100L,
        pageCount = 2,
        pdfFile = File("/tmp/$id.pdf"),
        pageFiles = emptyList(),
        isLocked = isLocked,
        parentId = parentId,
        variantKind = variantKind
    )

    @Test
    fun warnsWhenUnredactedParentHasRedactedSibling() {
        val orig = doc("orig")
        val safe = doc("safe", parentId = "orig", variantKind = "redacted")
        val v = SendCheckEvaluator.evaluate(orig, listOf(orig, safe), fileSizeBytes = 250L * 1024L)
        assertNotNull(v.redactedSibling)
        assertEquals("safe", v.redactedSibling?.id)
        assertTrue(v.isOverPortalCap)
        assertTrue(v.canStripMetadata)
    }

    @Test
    fun noFirewallWarningWhenAlreadyViewingRedactedCopy() {
        val orig = doc("orig")
        val safe = doc("safe", parentId = "orig", variantKind = "redacted")
        val v = SendCheckEvaluator.evaluate(safe, listOf(orig, safe), fileSizeBytes = 98L * 1024L)
        assertNull(v.redactedSibling)
        assertFalse(v.isOverPortalCap)
    }

    @Test
    fun lockedDocumentDisablesMetadataStrip() {
        val locked = doc("locked", isLocked = true)
        val v = SendCheckEvaluator.evaluate(locked, listOf(locked), fileSizeBytes = 100L * 1024L)
        assertFalse(v.canStripMetadata)
    }
}
