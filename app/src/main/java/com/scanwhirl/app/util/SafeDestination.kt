package com.scanwhirl.app.util

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * Publishes a finished private file to a SAF destination without ever truncating or deleting
 * content that was already there.
 *
 * SAF has no atomic replace/rename, so this is the strongest protocol available:
 *  1. refuse unless the destination is provably empty (opening it for read returns EOF);
 *  2. open with append mode (`wa`), never `w`/`rwt`, so an existing file is not truncated even
 *     if a provider/race ignores the emptiness check;
 *  3. copy, flush and fsync the provider stream when it exposes a file descriptor;
 *  4. read the destination back and require the exact SHA-256 and byte count of the source.
 *
 * A failure leaves the destination exactly as it was found (or with the bytes this call
 * appended). Nothing here ever calls `deleteDocument` or truncates a file.
 */
object SafeDestination {

    /** True only when the provider proves the document is empty. */
    fun isProvablyEmpty(resolver: ContentResolver, uri: Uri): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { it.read() == -1 } ?: false
    }.getOrDefault(false)

    /**
     * Writes [source] to [uri] and verifies the stored bytes.
     *
     * @throws DestinationNotEmptyException before any write when the destination has content.
     * @throws IOException when the provider cannot be opened, accepts only part of the file, or
     * serves different bytes back.
     */
    fun publish(resolver: ContentResolver, uri: Uri, source: File) {
        if (!source.isFile || source.length() <= 0L) throw IOException("The source file is empty")
        if (!isProvablyEmpty(resolver, uri)) throw DestinationNotEmptyException()

        val expectedBytes = source.length()
        val expectedHash = Sha256.of(source)
        val out = resolver.openOutputStream(uri, "wa")
            ?: throw IOException("The chosen file cannot be opened")
        var copied = 0L
        out.use { stream ->
            source.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    stream.write(buffer, 0, read)
                    copied += read
                }
            }
            stream.flush()
            (stream as? java.io.FileOutputStream)?.fd?.sync()
        }
        if (copied != expectedBytes) throw IOException("The chosen file accepted only part of the data")

        var storedBytes = 0L
        val storedHash = resolver.openInputStream(uri)?.use { input ->
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                storedBytes += read
                md.update(buffer, 0, read)
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } ?: throw IOException("The chosen file cannot be read back")

        if (storedBytes != expectedBytes || storedHash != expectedHash) {
            throw IOException("The chosen file does not hold the bytes that were written")
        }
    }

    class DestinationNotEmptyException : IOException("The chosen file is not empty")
}
