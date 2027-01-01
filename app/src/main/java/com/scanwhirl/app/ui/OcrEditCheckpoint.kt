package com.scanwhirl.app.ui

import android.os.Bundle
import com.scanwhirl.app.store.vault.VaultCrypto
import com.scanwhirl.app.util.Durable
import java.io.*
import java.util.Enumeration
import java.util.UUID
import kotlin.concurrent.thread

/** Draft state is not an export. The existing Vault library encrypts an ordinary length-
 * prefixed record stream with a fresh session key; the key is never stored with its sidecar.
 * Only edited pages and their conflict baselines are saved. Temporary buffers are chunk-sized. */
internal object OcrEditCheckpoint {
    const val STATE = "ocr-edit-checkpoint-v1"
    private const val INLINE = 12 * 1024
    private const val CAP = 48 * 1024 * 1024L
    private const val RETENTION = 30L * 86400_000L
    private val safeId = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")

    private fun i32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())

    /** Explicit UTF-16 code units, not writeUTF's 64 KB limit. Do not copy the full string. */
    private suspend fun SequenceScope<ByteArray>.field(s: String) {
        yield(i32(s.length))
        for (start in s.indices step 4096) {
            val count = minOf(4096, s.length - start)
            val part = ByteArray(count * 2)
            for (i in 0 until count) {
                val c = s[start + i].code
                part[2 * i] = (c ushr 8).toByte()
                part[2 * i + 1] = c.toByte()
            }
            yield(part)
        }
    }

    // The state bundle can be handed to Android before the worker opens the file.
    fun reserve() = Bundle().apply {
        putString("id", UUID.randomUUID().toString())
        putByteArray("key", VaultCrypto.newKey())
    }

    fun save(root: File, owner: String, initial: Map<String, String>, current: Map<String, String>,
             reserved: Bundle? = null): Bundle? {
        val rows = current.filter { (key, text) -> text != initial[key].orEmpty() }
        if (rows.isEmpty()) return null
        fun length(s: String) = 4L + 2L * s.length
        val size = 8L + length(owner) + rows.entries.sumOf { (k,v) -> length(k) + length(initial[k].orEmpty()) + length(v) }
        require(size <= CAP && rows.size <= 100_000) // before any text-sized allocation
        val segments = sequence {
            yield(i32(1)); field(owner); yield(i32(rows.size))
            for ((k, v) in rows) { field(k); field(initial[k].orEmpty()); field(v) }
        }.iterator()
        val input = SequenceInputStream(object : Enumeration<InputStream> {
            override fun hasMoreElements() = segments.hasNext()
            override fun nextElement(): InputStream = ByteArrayInputStream(segments.next())
        })
        val key = reserved?.getByteArray("key") ?: VaultCrypto.newKey()
        return Bundle().apply {
            putByteArray("key", key)
            if (reserved == null && size <= INLINE) {
                val out = ByteArrayOutputStream()
                VaultCrypto.encryptStream(input, size, out, key)
                putByteArray("blob", out.toByteArray())
            } else {
                check(root.isDirectory || root.mkdirs())
                val cut = System.currentTimeMillis() - RETENTION
                root.listFiles()?.filter { safeId.matches(it.name.removeSuffix(".tmp")) && it.lastModified() < cut }?.forEach { it.delete() }
                val id = reserved?.let { requireNotNull(file(root, it)).name } ?: UUID.randomUUID().toString()
                val file = File(root, id)
                val tmp = File(root, "$id.tmp")
                try {
                    FileOutputStream(tmp).use { out ->
                        VaultCrypto.encryptStream(input, size, out, key)
                        Durable.syncStream(out, tmp)
                    }
                    check(tmp.renameTo(file))
                    Durable.syncDir(root)
                } finally { tmp.delete() }
                putString("id", id)
            }
        }
    }

    private fun decode(input: InputStream, owner: String): Map<String, Pair<String,String>> {
        val data = DataInputStream(BufferedInputStream(input))
        var budget = CAP
        fun field(): String {
            val n = data.readInt()
            val bytes = 4L + n.toLong() * 2
            require(n >= 0 && bytes <= budget)
            budget -= bytes
            val s = CharArray(n) { data.readChar() }
            return s.concatToString()
        }
        require(data.readInt() == 1 && field() == owner)
        val n = data.readInt()
        require(n in 1..100_000)
        return buildMap {
            repeat(n) { put(field(), field() to field()) }
            require(data.read() == -1 && size == n)
        }
    }

    fun restore(root: File, owner: String, token: Bundle): Map<String, Pair<String, String>> {
        val key = requireNotNull(token.getByteArray("key"))
        token.getByteArray("blob")?.let { blob ->
            require(blob.size < INLINE * 2)
            val raw = VaultCrypto.decryptBytes(blob, key)
            return try { decode(raw.inputStream(), owner) } finally { raw.fill(0) }
        }
        val src = requireNotNull(file(root, token))
        require(src.isFile && src.length() in 1..(CAP + 1024 * 1024))
        // The established authenticated reader feeds a bounded pipe. No aggregate cleartext
        // byte-array is allocated and the decoded map is returned only after the reader succeeds.
        val pipe = PipedInputStream(32 * 1024)
        val out = PipedOutputStream(pipe)
        var failure: Throwable? = null
        val reader = thread(name = "ocr-draft-restore", isDaemon = true) {
            try { out.use { dest -> src.inputStream().use { VaultCrypto.decryptStream(it, dest, key) } } }
            catch (e: Throwable) { failure = e }
        }
        val rows = try { decode(pipe, owner) } finally {
            pipe.close()
            reader.join()
        }
        failure?.let { throw IOException("Draft unavailable", it) }
        return rows
    }

    private fun file(root: File, token: Bundle?) = token?.getString("id")
        ?.takeIf { safeId.matches(it) }?.let { File(root, it) }
    fun discard(root: File, token: Bundle?) { file(root, token)?.delete() }
}
