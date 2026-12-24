package com.scanwhirl.app.ui.home

import com.scanwhirl.app.model.ScanDocument

/**
 * One visible Library stack: a primary document plus any derived copies that
 * explicitly declare `parentId == primary.id` and are present in the same visible list.
 *
 * Never groups by filename similarity, timestamps, or thumbnails.
 * Multi-parent merges (`parentId == null`, `sourceCount >= 2`) always stay standalone.
 * If a child's parent is missing (deleted or vaulted), the child promotes cleanly to
 * its own top-level stack so no document ever disappears.
 */
data class DocumentStack(
    val primary: ScanDocument,
    val children: List<ScanDocument> = emptyList()
)

object DocumentStacks {

    fun group(docs: List<ScanDocument>): List<DocumentStack> {
        if (docs.isEmpty()) return emptyList()
        val byId = docs.associateBy { it.id }
        val childrenByParent = linkedMapOf<String, MutableList<ScanDocument>>()
        val groupedChildIds = hashSetOf<String>()

        for (doc in docs) {
            val parentId = doc.parentId?.takeIf { it.isNotBlank() && it != doc.id } ?: continue
            val parent = byId[parentId] ?: continue
            // Never attach a vaulted child under a non-vaulted parent or vice versa.
            if (parent.isVaulted != doc.isVaulted) continue
            // Avoid collapsing a cycle into zero visible stacks.
            if (parent.parentId == doc.id) continue
            childrenByParent.getOrPut(parentId) { mutableListOf() }.add(doc)
            groupedChildIds += doc.id
        }

        val stacks = mutableListOf<DocumentStack>()
        for (doc in docs) {
            if (doc.id in groupedChildIds) continue
            val kids = childrenByParent[doc.id].orEmpty()
                .sortedWith(
                    compareBy<ScanDocument> { variantPriority(it.variantKind) }
                        .thenByDescending { it.createdAt }
                )
            stacks += DocumentStack(primary = doc, children = kids)
        }
        return stacks
    }

    /** Returns every document in the same stack (parent first, then derived copies). */
    fun familyOf(doc: ScanDocument, allDocs: List<ScanDocument>): List<ScanDocument> {
        val rootId = doc.parentId?.takeIf { pid -> allDocs.any { it.id == pid && it.isVaulted == doc.isVaulted } }
            ?: doc.id
        val root = allDocs.firstOrNull { it.id == rootId && it.isVaulted == doc.isVaulted } ?: doc
        val children = allDocs.filter {
            it.parentId == root.id && it.id != root.id && it.isVaulted == root.isVaulted
        }.sortedWith(
            compareBy<ScanDocument> { variantPriority(it.variantKind) }
                .thenByDescending { it.createdAt }
        )
        return listOf(root) + children
    }

    private fun variantPriority(kind: String?): Int = when (kind) {
        "redacted" -> 0
        "compressed" -> 1
        "signed" -> 2
        "organized" -> 3
        "edited" -> 4
        else -> 5
    }
}
