package com.scanwhirl.app.ui

import android.os.Bundle
import com.scanwhirl.app.store.vault.VaultCrypto
import com.scanwhirl.app.util.Durable
import org.json.JSONArray
import java.io.File
import java.util.UUID

/** A private lifecycle checkpoint, not a second copy of the document. Small encrypted changes
 * travel inline; large changes are held in a backup-excluded private file. The fresh per-save
 * key travels with Activity state, never with the sidecar. Only changed pages and their conflict
 * baselines are stored. Nothing here is an export, password store or replacement Vault. */
internal object OcrEditCheckpoint {
    const val STATE = "ocr-edit-checkpoint-v1"
    private const val INLINE_BYTES = 16 * 1024
    private const val MAX_BYTES = 48 * 1024 * 1024
    private const val RETENTION_MS = 30L * 86400_000L
    private val safeId = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")

    fun save(root: File, owner: String, initial: Map<String, String>, current: Map<String, String>): Bundle? {
        val rows = JSONArray()
        for ((name, text) in current) {
            val old = initial[name].orEmpty()
            if (old != text) rows.put(JSONArray().put(name).put(old).put(text))
        }
        if (rows.length() == 0) return null
        val key = VaultCrypto.newKey()
        val raw = JSONArray().put(owner).put(rows).toString().toByteArray(Charsets.UTF_8)
        val blob = try {
            require(raw.size < MAX_BYTES - 65_536)
            VaultCrypto.encryptBytes(raw, key)
        } finally { raw.fill(0) }
        require(blob.size <= MAX_BYTES)
        return Bundle().apply {
            putByteArray("key", key)
            if (blob.size <= INLINE_BYTES) putByteArray("blob", blob) else {
                check(root.isDirectory || root.mkdirs())
                val cut = System.currentTimeMillis() - RETENTION_MS
                root.listFiles()?.filter { safeId.matches(it.name) && it.lastModified() < cut }?.forEach { it.delete() }
                val id = UUID.randomUUID().toString()
                Durable.atomicWrite(File(root, id), blob)
                putString("id", id)
            }
        }
    }

    fun restore(root: File, owner: String, token: Bundle): Map<String, Pair<String, String>> {
        val data = token.getByteArray("blob") ?: file(root, token)?.let {
            require(it.isFile && it.length() in 1L..MAX_BYTES.toLong())
            it.readBytes()
        } ?: error("OCR edit checkpoint missing")
        val raw = VaultCrypto.decryptBytes(data, requireNotNull(token.getByteArray("key")))
        try {
            val payload = JSONArray(String(raw, Charsets.UTF_8))
            require(payload.getString(0) == owner)
            val rows = payload.getJSONArray(1)
            return buildMap {
                repeat(rows.length()) { i ->
                    val row = rows.getJSONArray(i)
                    put(row.getString(0), row.getString(1) to row.getString(2))
                }
            }
        } finally { raw.fill(0) }
    }

    private fun file(root: File, token: Bundle?): File? = token?.getString("id")
        ?.takeIf { safeId.matches(it) }?.let { File(root, it) }

    fun discard(root: File, token: Bundle?) { file(root, token)?.delete() }
}
