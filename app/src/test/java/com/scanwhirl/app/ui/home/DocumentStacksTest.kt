package com.scanwhirl.app.ui.home

import com.scanwhirl.app.model.ScanDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DocumentStacksTest {

    private fun doc(
        id: String,
        name: String = "Doc $id",
        parentId: String? = null,
        variantKind: String? = null,
        variantLabel: String? = null,
        sourceCount: Int = 0,
        isVaulted: Boolean = false,
        createdAt: Long = 100L
    ): ScanDocument = ScanDocument(
        id = id,
        name = name,
        createdAt = createdAt,
        pageCount = 2,
        pdfFile = File("/tmp/$id.pdf"),
        pageFiles = emptyList(),
        isVaulted = isVaulted,
        parentId = parentId,
        variantKind = variantKind,
        variantLabel = variantLabel,
        sourceCount = sourceCount
    )

    @Test
    fun groupsExplicitChildrenUnderParentOrderedByPriority() {
        val parent = doc("aadhaar", name = "Aadhaar Card")
        val compressed = doc("c1", name = "Aadhaar Card - compressed", parentId = "aadhaar", variantKind = "compressed", variantLabel = "98 KB")
        val redacted = doc("r1", name = "Aadhaar Card - hidden", parentId = "aadhaar", variantKind = "redacted", variantLabel = "Redacted · safe")
        val stacks = DocumentStacks.group(listOf(parent, compressed, redacted))
        assertEquals(1, stacks.size)
        assertEquals("aadhaar", stacks[0].primary.id)
        assertEquals(listOf("r1", "c1"), stacks[0].children.map { it.id })
    }

    @Test
    fun promotesOrphanChildWhenParentMissing() {
        val orphan = doc("r1", parentId = "deleted-parent", variantKind = "redacted", variantLabel = "Redacted · safe")
        val stacks = DocumentStacks.group(listOf(orphan))
        assertEquals(1, stacks.size)
        assertEquals("r1", stacks[0].primary.id)
        assertTrue(stacks[0].children.isEmpty())
    }

    @Test
    fun keepsMultiParentMergeStandalone() {
        val a = doc("a", name = "Scan A")
        val merged = doc("m", name = "Scan A - merged", parentId = null, sourceCount = 2)
        val stacks = DocumentStacks.group(listOf(a, merged))
        assertEquals(2, stacks.size)
        assertEquals(2, stacks.first { it.primary.id == "m" }.primary.sourceCount)
    }

    @Test
    fun neverGroupsBySimilarFilename() {
        val a = doc("a", name = "Aadhaar Card")
        val b = doc("b", name = "Aadhaar Card - hidden")
        val stacks = DocumentStacks.group(listOf(a, b))
        assertEquals(2, stacks.size)
    }

    @Test
    fun familyOfIncludesParentAndAllSiblings() {
        val parent = doc("p")
        val r = doc("r", parentId = "p", variantKind = "redacted")
        val c = doc("c", parentId = "p", variantKind = "compressed")
        val other = doc("o")
        val family = DocumentStacks.familyOf(c, listOf(parent, r, c, other))
        assertEquals(listOf("p", "r", "c"), family.map { it.id })
    }
}
