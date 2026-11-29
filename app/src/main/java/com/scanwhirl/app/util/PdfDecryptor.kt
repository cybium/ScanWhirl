package com.scanwhirl.app.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Removes the standard-security-handler password from a PDF, honestly and in memory.
 *
 * Supported, because real Indian bank statements and government PDFs still ship every one of these:
 *  - **RC4 40/128-bit** (V1/V2, R2/R3/R4) and **V4 with `/CFM /V2`**;
 *  - **AES-128** (V4, R4, `/CFM /AESV2`);
 *  - **AES-256** (V5, R5 with the single SHA-256 derivation and R6 with Algorithm 2.B).
 *
 * Crypt filters are resolved **by name** (`/StmF`, `/StrF`, `/EFF`, explicit `/Crypt`), so a file may
 * encrypt streams with one cipher and strings with another, or leave strings in the clear
 * (`/StrF /Identity`). `/EncryptMetadata false` metadata streams are copied, never "decrypted".
 *
 * **Fail closed.** The rewriter understands the classic and modern object layouts it can reproduce
 * faithfully: a classic table, an xref stream, incremental `/Prev` sections, a `/XRefStm` hybrid,
 * and `/ObjStm` object streams (expanded to ordinary objects in the output). It resolves direct and
 * top-level indirect stream `/Length` values, and requires stream bodies that end exactly where
 * `/Length` says and object headers that match their xref entries. Anything else throws
 * [Unsupported] with a plain message; nothing half-decrypted is ever returned. Work is bounded
 * (object count, xref rows, dictionary depth, output growth) so a malformed file fails instead of
 * exhausting the phone.
 *
 * **Every copied byte is proved first.** The rewriter copies file regions, so before a byte is
 * written each indexed span must be exactly one complete object — header, one value, an optional
 * stream body delimited by `/Length`, and `endobj` — and only whitespace or comments may follow it.
 * The prefix after `%PDF-` is checked the same way, the last `startxref` must name the newest
 * section, only whitespace may follow the final `%%EOF`, a dictionary may not repeat a key, and the
 * obsolete `/Encrypt` object is dropped from the output instead of copied. Files that carry
 * embedded files, an `/EFF` filter or a per-stream `/Crypt` filter are refused outright: their
 * payloads follow different filters than the document and a wrong guess would corrupt them.
 *
 * The original file is never touched: the caller gets a new plaintext PDF in app storage. Passwords
 * are only ever compared, never stored or logged.
 */
object PdfDecryptor {

    /** The password did not derive the file key (user or owner password). */
    class WrongPassword : IOException("Incorrect password")

    /** Not a PDF shape this offline decoder can rewrite faithfully (or too large to try). */
    open class Unsupported(message: String) : IOException(message)

    /** The file's bytes or structure are broken: "damaged", not an unsupported password format. */
    class Damaged(message: String) : Unsupported(message)

    /** A well-formed encryption scheme this offline decoder does not implement. */
    class UnsupportedScheme(message: String) : Unsupported(message)

    /**
     * A valid PDF shape this rewriter deliberately refuses (embedded files, per-stream crypt
     * filters, an unsupported filter or predictor, or a file over the work budget). The file is
     * not damaged: telling the owner to fetch another copy would be false advice.
     */
    class CannotRewrite(message: String) : Unsupported(message)

    /**
     * Largest protected PDF this phone can decrypt in memory, in bytes.
     *
     * [decrypt] needs the whole file at once and holds roughly five copies of it (the raw
     * bytes, an ISO-8859-1 `String` at 2 bytes per character, the output stream, and one
     * stream-sized copy per object), so a file may claim at most an eighth of the app's
     * maximum heap. Without this gate a 40-60 MB bank statement on a 3 GB phone throws an
     * [OutOfMemoryError], which kills the process instead of showing a message.
     */
    fun maxInMemoryBytes(heapBytes: Long = maxHeap()): Long =
        (heapBytes / HEAP_COPIES).coerceIn(MIN_IN_MEMORY_BYTES, PdfImport.MAX_BYTES)

    /** The heap the gate reads; replaceable in tests. */
    @Volatile
    internal var maxHeap: () -> Long = { Runtime.getRuntime().maxMemory() }

    internal fun resetForTests() {
        maxHeap = { Runtime.getRuntime().maxMemory() }
    }

    /**
     * Returns a decrypted copy of [raw]. Throws [WrongPassword] when neither the user nor the
     * owner password opens it, and [Unsupported] when the encryption or PDF shape is not handled.
     *
     * An empty [password] is a real user password, not a bypass: owner-only documents have one, and
     * it is verified exactly like any other, so it cannot open a file that needs a typed password.
     */
    data class Access(
        val plain: ByteArray,
        /** The raw /P bits of the authenticated role (owner always has all bits). */
        val permissions: Int,
        val owner: Boolean
    )

    fun decrypt(raw: ByteArray, password: String): ByteArray = decryptWithAccess(raw, password).plain

    /** Same work as [decrypt], plus the authenticated role and its /P bits. */
    fun decryptWithAccess(raw: ByteArray, password: String): Access = try {
        decryptChecked(raw, password)
    } catch (e: WrongPassword) {
        throw e
    } catch (e: UnsupportedScheme) {
        throw e
    } catch (e: CannotRewrite) {
        throw e
    } catch (e: Unsupported) {
        // Every remaining refusal is about the file's bytes or structure, not about a password
        // format the decoder does not know. The UI can now tell those two cases apart.
        throw Damaged(e.message ?: "This PDF looks damaged")
    } catch (e: IllegalArgumentException) {
        throw Damaged(e.message ?: "This PDF looks damaged")
    } catch (e: Exception) {
        // A malformed xref/dictionary must never surface as an IndexOutOfBounds to the UI.
        throw Damaged("This PDF's password protection could not be read")
    }

    private fun decryptChecked(raw: ByteArray, password: String): Access {
        val xref = readXref(raw)
        if (xref.entries.isEmpty()) throw Unsupported("This PDF has no objects ScanWhirl can read")
        if (xref.entries.size > MAX_OBJECTS) {
            throw CannotRewrite("This PDF has too many objects to decrypt safely")
        }

        val trailer = xref.trailer
        val trailerDict = trailer.dict ?: throw Unsupported("This PDF has no trailer ScanWhirl can read")

        val objects = orderedObjects(raw, xref)

        val encryptionValue = trailerDict["Encrypt"]
            ?: throw UnsupportedScheme("This PDF does not use the standard password format")
        val encryptionDict: Pv
        val encryptObject: Int
        if (encryptionValue.dict != null) {
            encryptionDict = encryptionValue
            encryptObject = -1
        } else {
            val number = encryptionValue.refNumber
            val gen = encryptionValue.refGen
            if (number < 0) throw UnsupportedScheme("This PDF does not use the standard password format")
            val entry = objects.firstOrNull { it.number == number }
                ?: throw Unsupported("The PDF /Encrypt reference points at a missing object")
            if (entry.gen != gen) {
                throw Unsupported("The PDF /Encrypt reference does not match its object generation")
            }
            encryptionDict = objectDictionary(raw, entry)
            encryptObject = entry.number
        }

        val scheme = securityHandler(encryptionDict, trailer, password)
        val output = rewriter(raw, objects, xref, scheme, encryptObject)
        return Access(output, scheme.permissions, scheme.owner)
    }

    // ------------------------------------------------------------------
    // Bounded PDF value parser (dictionaries, arrays, strings, names, refs)
    // ------------------------------------------------------------------

    /** One parsed value with its exact byte span; only the fields that apply are set. */
    private class Pv(val start: Int, var end: Int) {
        var dict: LinkedHashMap<String, Pv>? = null
        var array: List<Pv>? = null
        var name: String? = null
        var number: String? = null
        var bytes: ByteArray? = null
        var refNumber: Int = -1
        var refGen: Int = -1
        var keyword: String? = null
    }

    private class Cursor(val raw: ByteArray, var pos: Int, val limit: Int) {
        fun skip() {
            while (pos < limit) {
                val c = raw[pos].toInt() and 0xFF
                when {
                    c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32 -> pos++
                    c == 0x25 -> {
                        while (pos < limit && raw[pos] != 0x0A.toByte() && raw[pos] != 0x0D.toByte()) pos++
                    }
                    else -> return
                }
            }
        }

        fun atWord(word: String): Boolean {
            if (pos + word.length > limit) return false
            for (i in word.indices) if (raw[pos + i] != word[i].code.toByte()) return false
            val after = pos + word.length
            return after >= limit || isDelimiter(raw[after].toInt() and 0xFF)
        }

        fun word(word: String): Boolean {
            if (!atWord(word)) return false
            pos += word.length
            return true
        }
    }

    private fun isDelimiter(c: Int): Boolean = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32 ||
        c == 0x28 || c == 0x29 || c == 0x3C || c == 0x3E || c == 0x5B || c == 0x5D ||
        c == 0x7B || c == 0x7D || c == 0x2F || c == 0x25

    private fun readUInt(c: Cursor): Int? {
        var value = 0L
        var digits = 0
        while (c.pos < c.limit) {
            val d = c.raw[c.pos].toInt() and 0xFF
            if (d < 0x30 || d > 0x39) break
            value = value * 10 + (d - 0x30)
            if (value > Int.MAX_VALUE) return null
            c.pos++
            digits++
        }
        return if (digits == 0) null else value.toInt()
    }

    private fun parseValue(c: Cursor, depth: Int): Pv {
        if (depth > MAX_DICT_DEPTH) throw Unsupported("This PDF nests dictionaries too deeply to read")
        c.skip()
        if (c.pos >= c.limit) throw Unsupported("This PDF ends in the middle of an object")
        return when (val ch = c.raw[c.pos].toInt() and 0xFF) {
            0x2F -> parseName(c)
            0x28 -> parseLiteral(c)
            0x3C -> if (c.pos + 1 < c.limit && c.raw[c.pos + 1] == 0x3C.toByte()) parseDictionary(c, depth) else parseHex(c)
            0x5B -> parseArray(c, depth)
            0x5D, 0x3E -> throw Unsupported("This PDF has an unbalanced dictionary or array")
            else -> parseNumberOrKeyword(c)
        }
    }

    private fun parseName(c: Cursor): Pv {
        val start = c.pos
        c.pos++ // the solidus
        val text = StringBuilder()
        while (c.pos < c.limit) {
            val ch = c.raw[c.pos].toInt() and 0xFF
            if (isDelimiter(ch)) break
            if (ch == 0x23 && c.pos + 2 < c.limit) {
                val hex = String(c.raw, c.pos + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
                if (hex != null) {
                    text.append(hex.toChar())
                    c.pos += 3
                    continue
                }
            }
            text.append(ch.toChar())
            c.pos++
        }
        return Pv(start, c.pos).also { it.name = text.toString() }
    }

    private fun parseLiteral(c: Cursor): Pv {
        val start = c.pos
        c.pos++ // '('
        val out = ByteArrayOutputStream()
        var depth = 1
        while (c.pos < c.limit) {
            val ch = c.raw[c.pos].toInt() and 0xFF
            c.pos++
            when {
                ch == 0x5C -> { // backslash
                    if (c.pos >= c.limit) throw Unsupported("This PDF has an unterminated string")
                    val e = c.raw[c.pos].toInt() and 0xFF
                    c.pos++
                    when {
                        e == 0x6E -> out.write(0x0A)
                        e == 0x72 -> out.write(0x0D)
                        e == 0x74 -> out.write(0x09)
                        e == 0x62 -> out.write(0x08)
                        e == 0x66 -> out.write(0x0C)
                        e == 0x28 -> out.write(0x28)
                        e == 0x29 -> out.write(0x29)
                        e == 0x5C -> out.write(0x5C)
                        e in 0x30..0x37 -> {
                            var value = e - 0x30
                            var count = 1
                            while (count < 3 && c.pos < c.limit) {
                                val d = c.raw[c.pos].toInt() and 0xFF
                                if (d < 0x30 || d > 0x37) break
                                value = value * 8 + (d - 0x30)
                                c.pos++
                                count++
                            }
                            out.write(value and 0xFF)
                        }
                        e == 0x0A -> Unit
                        e == 0x0D -> if (c.pos < c.limit && c.raw[c.pos] == 0x0A.toByte()) c.pos++
                        else -> out.write(e)
                    }
                }
                ch == 0x28 -> {
                    depth++
                    out.write(ch)
                }
                ch == 0x29 -> {
                    depth--
                    if (depth == 0) return Pv(start, c.pos).also { it.bytes = out.toByteArray() }
                    out.write(ch)
                }
                ch == 0x0D -> {
                    if (c.pos < c.limit && c.raw[c.pos] == 0x0A.toByte()) c.pos++
                    out.write(0x0A)
                }
                else -> out.write(ch)
            }
            if (out.size() > MAX_STRING_BYTES) throw Unsupported("This PDF has an impossibly large string")
        }
        throw Unsupported("This PDF has an unterminated string")
    }

    private fun parseHex(c: Cursor): Pv {
        val start = c.pos
        c.pos++ // '<'
        val out = ByteArrayOutputStream()
        var high = -1
        while (c.pos < c.limit) {
            val ch = c.raw[c.pos].toInt() and 0xFF
            c.pos++
            if (ch == 0x3E) {
                if (high >= 0) out.write(high shl 4)
                return Pv(start, c.pos).also { it.bytes = out.toByteArray() }
            }
            if (ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32) continue
            val value = Character.digit(ch.toChar(), 16)
            if (value < 0) throw Unsupported("This PDF has a malformed hexadecimal string")
            if (high < 0) high = value else {
                out.write((high shl 4) or value)
                high = -1
            }
            if (out.size() > MAX_STRING_BYTES) throw Unsupported("This PDF has an impossibly large string")
        }
        throw Unsupported("This PDF has an unterminated hexadecimal string")
    }

    private fun parseArray(c: Cursor, depth: Int): Pv {
        val start = c.pos
        c.pos++ // '['
        val items = ArrayList<Pv>()
        while (true) {
            c.skip()
            if (c.pos >= c.limit) throw Unsupported("This PDF has an unterminated array")
            if (c.raw[c.pos] == 0x5D.toByte()) {
                c.pos++
                return Pv(start, c.pos).also { it.array = items }
            }
            items += parseValue(c, depth + 1)
            if (items.size > MAX_ARRAY_ITEMS) throw Unsupported("This PDF has an impossibly long array")
        }
    }

    private fun parseDictionary(c: Cursor, depth: Int): Pv {
        val start = c.pos
        c.pos += 2 // '<<'
        val map = LinkedHashMap<String, Pv>()
        while (true) {
            c.skip()
            if (c.pos >= c.limit) throw Unsupported("This PDF has an unterminated dictionary")
            // `>>stream` is legal: the dictionary close is a token by itself, and its follower
            // need not be whitespace.
            if (c.raw[c.pos] == 0x3E.toByte() && c.pos + 1 < c.limit &&
                c.raw[c.pos + 1] == 0x3E.toByte()
            ) {
                c.pos += 2
                return Pv(start, c.pos).also { it.dict = map }
            }
            if (c.raw[c.pos] != 0x2F.toByte()) throw Unsupported("This PDF has a dictionary key that is not a name")
            val key = parseName(c).name ?: throw Unsupported("This PDF has a malformed dictionary")
            val entry = parseValue(c, depth + 1)
            // A repeated key makes "which value applies" a guess: PDFBox, Acrobat and our parser
            // disagree, and decrypting the wrong one corrupts the object. Refuse the file.
            if (map.put(key, entry) != null) {
                throw Unsupported("This PDF repeats a dictionary key, which ScanWhirl cannot resolve")
            }
            if (map.size > MAX_DICT_ENTRIES) throw Unsupported("This PDF has an impossibly large dictionary")
        }
    }

    private fun parseNumberOrKeyword(c: Cursor): Pv {
        val start = c.pos
        while (c.pos < c.limit && !isDelimiter(c.raw[c.pos].toInt() and 0xFF)) c.pos++
        val token = String(c.raw, start, c.pos - start, Charsets.ISO_8859_1)
        if (token.isEmpty()) throw Unsupported("This PDF has an unreadable value")
        if (token.length <= 10 && token.all { it in '0'..'9' }) {
            // "number number R" is a reference; otherwise a plain number.
            val afterToken = c.pos
            c.skip()
            val gen = readUInt(c)
            if (gen != null) {
                c.skip()
                if (c.atWord("R")) {
                    c.pos += 1
                    val value = Pv(start, c.pos)
                    value.refNumber = token.toInt()
                    value.refGen = gen
                    return value
                }
            }
            c.pos = afterToken
        }
        val value = Pv(start, c.pos)
        if (token == "true" || token == "false" || token == "null") value.keyword = token else value.number = token
        return value
    }

    // ------------------------------------------------------------------
    // Cross-reference table and trailer
    // ------------------------------------------------------------------

    private class Entry(val number: Int, val gen: Int, val offset: Int) {
        var end: Int = 0
        /** Where the section that indexed this object starts; used to bound its copied span. */
        var sectionOffset: Int = 0
        /** The next live object in the same section, or -1; keeps a span inside its revision. */
        var sectionNext: Int = -1
        /** The object-stream container for a type-2 entry, or -1 for a top-level object. */
        var inStream: Int = -1
        var indexInStream: Int = -1
    }

    private class Xref(
        val entries: List<Entry>,
        val compressed: Map<Int, Entry>,
        val trailer: Pv
    )

    private class XrefSection(
        val entries: List<Entry>,
        val compressed: List<Entry>,
        val free: Set<Int>,
        val trailer: Pv,
        val offset: Int,
        val xrefObjects: Set<Int>,
        val prev: Int?
    )

    /**
     * Reads the cross-reference chain: classic tables, xref streams, incremental `/Prev` sections
     * and `/XRefStm` hybrids. Newer sections win; a free entry in a newer section deletes an older
     * object, while a live entry in a newer section is never deleted by an older free list.
     *
     * Everything a later stage relies on is proved here, before a byte is written: the `%PDF-`
     * header, whitespace/comments only between the header and the first object, a final `%%EOF`
     * with nothing but whitespace after it, subsection ranges inside the work budget that never
     * repeat an object, and generations inside 0..65534.
     */
    private fun readXref(raw: ByteArray): Xref {
        val marker = lastIndexOf(raw, "startxref")
        if (marker < 0) throw Unsupported("This PDF has no xref pointer ScanWhirl can read")
        val pointer = Cursor(raw, marker + "startxref".length, raw.size)
        pointer.skip()
        val offset = readUInt(pointer) ?: throw Unsupported("This PDF's xref pointer is unreadable")
        if (offset <= 0 || offset >= raw.size) throw Unsupported("This PDF's xref offset is outside the file")
        val eof = lastIndexOf(raw, "%%EOF")
        if (eof < marker) throw Unsupported("This PDF does not end with %%EOF")
        for (i in eof + "%%EOF".length until raw.size) {
            val ch = raw[i].toInt() and 0xFF
            if (ch != 0 && ch != 9 && ch != 10 && ch != 12 && ch != 13 && ch != 32) {
                throw Unsupported("This PDF has data after its end marker")
            }
        }

        val entries = LinkedHashMap<Int, Entry>()
        val compressed = LinkedHashMap<Int, Entry>()
        val free = HashSet<Int>()
        val live = HashSet<Int>()
        val xrefObjects = HashSet<Int>()
        val trailerFields = LinkedHashMap<String, Pv>()
        val seen = HashSet<Int>()
        var rows = 0
        var section = readXrefSection(raw, offset)
        var revisions = 0
        while (true) {
            if (!seen.add(section.offset)) throw Unsupported("This PDF's xref chain loops")
            if (++revisions > MAX_REVISIONS) {
                throw CannotRewrite("This PDF has too many incremental updates")
            }
            rows += section.entries.size + section.compressed.size + section.free.size
            if (rows > MAX_XREF_ROWS) {
                throw CannotRewrite("This PDF's xref chain is too large to rewrite safely")
            }
            // Newest section first: live entries claim their number, free entries only apply when
            // no newer section already defined it.
            for (entry in section.entries) {
                if (!free.contains(entry.number) && live.add(entry.number)) {
                    entries[entry.number] = entry
                }
            }
            for (entry in section.compressed) {
                if (!free.contains(entry.number) && live.add(entry.number)) {
                    compressed[entry.number] = entry
                }
            }
            for (number in section.free) {
                if (!live.contains(number)) {
                    entries.remove(number)
                    compressed.remove(number)
                    free.add(number)
                }
            }
            for ((name, value) in section.trailer.dict.orEmpty()) {
                if (name == "Prev" || name == "XRefStm" || name == "Size" || name == "Type" ||
                    name == "W" || name == "Index" || name == "Length" || name == "Filter" ||
                    name == "DecodeParms"
                ) {
                    continue
                }
                if (!trailerFields.containsKey(name)) trailerFields[name] = value
            }
            xrefObjects += section.xrefObjects
            val prev = section.prev ?: break
            if (prev == 0) break
            if (prev < 0 || prev >= raw.size) {
                throw Unsupported("This PDF's /Prev points outside the file")
            }
            section = readXrefSection(raw, prev)
        }
        for (number in xrefObjects) {
            entries.remove(number)
            compressed.remove(number)
        }
        if (entries.isEmpty()) throw Unsupported("This PDF has no objects ScanWhirl can read")
        val trailer = Pv(0, 0).also { it.dict = trailerFields }
        checkHeader(raw, entries.values.minOf { it.offset })
        return Xref(entries.values.sortedBy { it.offset }, compressed, trailer)
    }

    private fun readXrefSection(raw: ByteArray, offset: Int): XrefSection {
        val c = Cursor(raw, offset, raw.size)
        c.skip()
        return if (c.atWord("xref")) {
            readClassicXrefSection(raw, offset)
        } else {
            readXrefStreamSection(raw, offset)
        }
    }

    private fun readClassicXrefSection(raw: ByteArray, offset: Int): XrefSection {
        val c = Cursor(raw, offset, raw.size)
        c.skip()
        if (!c.word("xref")) throw Unsupported("This PDF's xref table is malformed")
        val entries = ArrayList<Entry>()
        val free = HashSet<Int>()
        val numbers = HashSet<Int>()
        var rows = 0
        while (true) {
            c.skip()
            if (c.pos >= c.limit) throw Unsupported("This PDF's xref table is truncated")
            if (c.atWord("trailer")) {
                c.pos += "trailer".length
                break
            }
            val first = readUInt(c) ?: throw Unsupported("This PDF's xref table is malformed")
            c.skip()
            val count = readUInt(c) ?: throw Unsupported("This PDF's xref table is malformed")
            c.skip()
            if (count <= 0) throw Unsupported("This PDF's xref table has an empty subsection")
            // Ranges are checked as 64-bit sums: "first + count" must never wrap or escape the budget.
            if (first.toLong() + count > MAX_OBJECTS) {
                throw CannotRewrite("This PDF's xref table is too large to rewrite safely")
            }
            rows += count
            if (rows > MAX_XREF_ROWS) {
                throw CannotRewrite("This PDF's xref table is too large to rewrite safely")
            }
            repeat(count) { i ->
                val number = first + i
                if (!numbers.add(number)) {
                    throw Unsupported("This PDF's xref table repeats an object number")
                }
                val objectOffset = readUInt(c) ?: throw Unsupported("This PDF's xref table is malformed")
                c.skip()
                val generation = readUInt(c) ?: throw Unsupported("This PDF's xref table is malformed")
                c.skip()
                if (c.pos >= c.limit) throw Unsupported("This PDF's xref table is truncated")
                val type = c.raw[c.pos].toInt().toChar()
                c.pos++
                if (generation > MAX_GENERATION) {
                    throw Unsupported("This PDF's xref table has an invalid generation")
                }
                when (type) {
                    'n' -> {
                        if (number == 0) throw Unsupported("This PDF's xref table marks object 0 as used")
                        if (generation == MAX_GENERATION) {
                            throw Unsupported("This PDF's xref table has an invalid generation")
                        }
                        if (objectOffset <= 0 || objectOffset >= raw.size) {
                            throw Unsupported("This PDF's xref points outside the file")
                        }
                        entries += Entry(number, generation, objectOffset).also {
                            it.sectionOffset = offset
                        }
                    }
                    'f' -> {
                        if (number == 0 && generation != MAX_GENERATION) {
                            throw Unsupported("This PDF's free list is malformed")
                        }
                        free += number
                    }
                    else -> throw Unsupported("This PDF's xref table has an entry type ScanWhirl cannot read")
                }
                while (c.pos < c.limit) {
                    val ch = c.raw[c.pos].toInt() and 0xFF
                    if (ch == 0x0D || ch == 0x0A || ch == 32 || ch == 9) c.pos++ else break
                }
            }
        }

        c.skip()
        val trailer = parseValue(c, 0)
        val trailerMap = trailer.dict ?: throw Unsupported("This PDF's trailer is not a dictionary")
        val xrefStm = intValue(trailerMap["XRefStm"])
        var mergedCompressed = emptyList<Entry>()
        var mergedFree = free
        var xrefObjects = emptySet<Int>()
        if (xrefStm != null) {
            if (xrefStm <= 0 || xrefStm >= raw.size) {
                throw Unsupported("This PDF's /XRefStm points outside the file")
            }
            val stream = readXrefStreamSection(raw, xrefStm)
            val tableNumbers = entries.mapTo(HashSet()) { it.number }
            mergedCompressed = stream.compressed.filter { it.number !in tableNumbers }
            mergedFree = HashSet(free).also { it.addAll(stream.free) }
            xrefObjects = stream.xrefObjects
        }
        assignSectionNeighbours(entries)
        return XrefSection(
            entries, mergedCompressed, mergedFree, trailer, offset, xrefObjects,
            intValue(trailerMap["Prev"])
        )
    }

    private fun assignSectionNeighbours(entries: List<Entry>) {
        val sorted = entries.sortedBy { it.offset }
        for (i in 0 until sorted.size - 1) {
            sorted[i].sectionNext = sorted[i + 1].offset
        }
    }

    private fun readXrefStreamSection(raw: ByteArray, offset: Int): XrefSection {
        val c = Cursor(raw, offset, raw.size)
        val number = readUInt(c) ?: throw Unsupported("This PDF's xref stream has no object number")
        c.skip()
        readUInt(c) ?: throw Unsupported("This PDF's xref stream has no generation")
        c.skip()
        if (!c.word("obj")) throw Unsupported("This PDF's xref stream is not an object")
        c.skip()
        val value = parseValue(c, 0)
        val dict = value.dict ?: throw Unsupported("This PDF's xref stream is not a dictionary")
        if (dict["Type"]?.name != "XRef") throw Unsupported("This PDF's xref stream is not /Type /XRef")
        c.skip()
        val span = readStreamSpan(raw, dict, c, raw.size, null)
        c.pos = span.afterEndstream
        c.skip()
        if (!c.word("endobj")) throw Unsupported("This PDF's xref stream has no endobj")

        val sizes = dict["W"]?.array ?: throw Unsupported("This PDF's xref stream has no /W")
        if (sizes.size != 3) throw Unsupported("This PDF's xref stream has an invalid /W")
        val widths = sizes.map {
            intValue(it) ?: throw Unsupported("This PDF's xref stream has an invalid /W")
        }
        if (widths.any { it < 0 || it > 8 }) throw Unsupported("This PDF's xref stream has an invalid /W")
        val rowBytes = widths.sum()
        if (rowBytes <= 0) throw Unsupported("This PDF's xref stream has an empty row")

        val size = intValue(dict["Size"]) ?: throw Unsupported("This PDF's xref stream has no /Size")
        if (size <= 0) throw Unsupported("This PDF's xref stream has an invalid /Size")
        val index = dict["Index"]?.array
        val ranges = ArrayList<Pair<Int, Int>>()
        if (index == null) {
            ranges += 0 to size
        } else {
            if (index.size % 2 != 0) throw Unsupported("This PDF's xref stream has an invalid /Index")
            var i = 0
            while (i < index.size) {
                val first = intValue(index[i])
                    ?: throw Unsupported("This PDF's xref stream has an invalid /Index")
                val count = intValue(index[i + 1])
                    ?: throw Unsupported("This PDF's xref stream has an invalid /Index")
                if (first < 0 || count <= 0 || first.toLong() + count > MAX_OBJECTS) {
                    throw CannotRewrite("This PDF's xref stream range is too large")
                }
                ranges += first to count
                i += 2
            }
        }
        var rows = 0
        for ((_, count) in ranges) {
            rows += count
            if (rows > MAX_XREF_ROWS) {
                throw CannotRewrite("This PDF's xref stream is too large to rewrite safely")
            }
        }
        val data = decodeStructureStream(dict, raw.copyOfRange(span.bodyStart, span.bodyEnd), MAX_XREF_STREAM_BYTES)
        val expected = rows.toLong() * rowBytes
        if (data.size.toLong() != expected) {
            throw Unsupported("This PDF's xref stream has an unexpected row count")
        }

        val entries = ArrayList<Entry>()
        val compressed = ArrayList<Entry>()
        val free = HashSet<Int>()
        val numbers = HashSet<Int>()
        var pos = 0
        for ((first, count) in ranges) {
            repeat(count) { i ->
                val objectNumber = first + i
                if (!numbers.add(objectNumber)) {
                    throw Unsupported("This PDF's xref stream repeats an object number")
                }
                val type = if (widths[0] == 0) 1L else readBigEndian(data, pos, widths[0])
                pos += widths[0]
                val field1 = readBigEndian(data, pos, widths[1])
                pos += widths[1]
                val field2 = readBigEndian(data, pos, widths[2])
                pos += widths[2]
                when (type) {
                    0L -> free += objectNumber
                    1L -> {
                        if (objectNumber == 0) {
                            throw Unsupported("This PDF's xref stream marks object 0 as used")
                        }
                        if (field1 <= 0 || field1 >= raw.size) {
                            throw Unsupported("This PDF's xref stream points outside the file")
                        }
                        if (field2 < 0 || field2 > MAX_GENERATION) {
                            throw Unsupported("This PDF's xref stream has an invalid generation")
                        }
                        entries += Entry(objectNumber, field2.toInt(), field1.toInt()).also {
                            it.sectionOffset = offset
                        }
                    }
                    2L -> {
                        if (objectNumber == 0 || field1 <= 0 || field1 > MAX_OBJECTS ||
                            field2 < 0 || field2 > MAX_OBJECTS || field1.toInt() == objectNumber
                        ) {
                            throw Unsupported("This PDF's xref stream has an invalid object stream entry")
                        }
                        compressed += Entry(objectNumber, 0, -1).also {
                            it.sectionOffset = offset
                            it.inStream = field1.toInt()
                            it.indexInStream = field2.toInt()
                        }
                    }
                    else -> throw Unsupported("This PDF's xref stream has an entry type ScanWhirl cannot read")
                }
            }
        }
        assignSectionNeighbours(entries)
        return XrefSection(
            entries, compressed, free, value, offset, setOf(number), intValue(dict["Prev"])
        )
    }

    private fun readBigEndian(data: ByteArray, offset: Int, width: Int): Long {
        var value = 0L
        for (i in 0 until width) {
            value = (value shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        return value
    }

    /** Flate plus an optional PNG predictor, bounded before the output is allocated. */
    private fun decodeStructureStream(
        dict: LinkedHashMap<String, Pv>,
        stored: ByteArray,
        maxBytes: Int
    ): ByteArray {
        var data = stored
        val filters = filterNames(dict)
        for ((index, name) in filters.withIndex()) {
            when (name) {
                "FlateDecode", "Fl" -> {
                    data = inflateBounded(data, maxBytes)
                    data = applyPredictor(data, decodeParms(dict["DecodeParms"], index), maxBytes)
                }
                else -> throw CannotRewrite(
                    "This PDF uses a $name filter on a structural stream, which ScanWhirl cannot rewrite"
                )
            }
        }
        return data
    }

    private fun decodeParms(value: Pv?, index: Int): Pv? {
        if (value == null) return null
        value.dict?.let { return if (index == 0) value else null }
        return value.array?.getOrNull(index)
    }

    private fun inflateBounded(data: ByteArray, maxBytes: Int): ByteArray {
        val inflater = java.util.zip.Inflater()
        val out = ByteArrayOutputStream(minOf(data.size * 4, 1 shl 20))
        try {
            inflater.setInput(data)
            val buffer = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val read = try {
                    inflater.inflate(buffer)
                } catch (e: java.util.zip.DataFormatException) {
                    throw Unsupported("This PDF's compressed table is malformed")
                }
                if (read == 0) {
                    if (inflater.needsDictionary()) {
                        throw Unsupported("This PDF's compressed table needs a dictionary")
                    }
                    if (inflater.needsInput()) break
                    throw Unsupported("This PDF's compressed table is truncated")
                }
                out.write(buffer, 0, read)
                if (out.size() > maxBytes) {
                    throw CannotRewrite("This PDF's compressed table is too large to rewrite safely")
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    private fun applyPredictor(data: ByteArray, parms: Pv?, maxBytes: Int): ByteArray {
        val map = parms?.dict ?: return data
        val predictor = intValue(map["Predictor"]) ?: 1
        if (predictor <= 1) return data
        val columns = intValue(map["Columns"]) ?: 1
        if (columns <= 0 || columns > 4096) throw Unsupported("This PDF's predictor has invalid columns")
        if (predictor == 2) {
            throw CannotRewrite("This PDF uses a TIFF predictor, which ScanWhirl cannot rewrite")
        }
        if (predictor !in 10..15) throw Unsupported("This PDF's predictor is invalid")
        val rowBytes = columns + 1
        if (data.size % rowBytes != 0) throw Unsupported("This PDF's predicted rows are truncated")
        val rows = data.size / rowBytes
        if (rows.toLong() * columns > maxBytes) {
            throw CannotRewrite("This PDF's predicted table is too large to rewrite safely")
        }
        val out = ByteArray(rows * columns)
        for (row in 0 until rows) {
            val source = row * rowBytes
            val target = row * columns
            val filter = data[source].toInt() and 0xFF
            for (i in 0 until columns) {
                val raw = data[source + 1 + i].toInt() and 0xFF
                val left = if (i > 0) out[target + i - 1].toInt() and 0xFF else 0
                val above = if (row > 0) out[target - columns + i].toInt() and 0xFF else 0
                val upperLeft = if (row > 0 && i > 0) out[target - columns + i - 1].toInt() and 0xFF else 0
                val value = when (filter) {
                    0 -> raw
                    1 -> raw + left
                    2 -> raw + above
                    3 -> raw + ((left + above) ushr 1)
                    4 -> raw + paeth(left, above, upperLeft)
                    else -> throw Unsupported("This PDF's PNG predictor is invalid")
                }
                out[target + i] = value.toByte()
            }
        }
        return out
    }

    private fun paeth(left: Int, above: Int, upperLeft: Int): Int {
        val p = left + above - upperLeft
        val pa = kotlin.math.abs(p - left)
        val pb = kotlin.math.abs(p - above)
        val pc = kotlin.math.abs(p - upperLeft)
        return when {
            pa <= pb && pa <= pc -> left
            pb <= pc -> above
            else -> upperLeft
        }
    }

    /** `%PDF-` at byte 0, then one header line and only whitespace/comments up to the first object. */
    private fun checkHeader(raw: ByteArray, firstObject: Int) {
        val prefix = "%PDF-".toByteArray(Charsets.ISO_8859_1)
        if (raw.size <= prefix.size || firstObject <= prefix.size) {
            throw Unsupported("This file is not a PDF ScanWhirl can read")
        }
        for (i in prefix.indices) {
            if (raw[i] != prefix[i]) throw Unsupported("This file is not a PDF ScanWhirl can read")
        }
        var i = prefix.size
        while (i < firstObject && raw[i] != 0x0A.toByte() && raw[i] != 0x0D.toByte()) i++
        val c = Cursor(raw, i, firstObject)
        c.skip()
        if (c.pos != firstObject) throw Unsupported("This PDF has data before its first object")
    }

    /** Whitespace only — no comments: used where the next token is `%%EOF`, itself a comment. */
    private fun skipSpace(c: Cursor) {
        while (c.pos < c.limit) {
            val ch = c.raw[c.pos].toInt() and 0xFF
            if (ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32) c.pos++ else break
        }
    }

    private fun lastIndexOf(raw: ByteArray, text: String): Int {
        val needle = text.toByteArray(Charsets.ISO_8859_1)
        outer@ for (i in raw.size - needle.size downTo 0) {
            for (j in needle.indices) if (raw[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    // ------------------------------------------------------------------
    // Objects in file order, with their exact end
    // ------------------------------------------------------------------

    private fun orderedObjects(raw: ByteArray, xref: Xref): List<Entry> {
        val sorted = xref.entries.sortedBy { it.offset }
        val seen = HashSet<Int>()
        var previous = -1
        for (entry in sorted) {
            if (entry.offset == previous) throw Unsupported("Two PDF objects claim the same position")
            if (!seen.add(entry.number)) throw Unsupported("Two PDF xref entries claim the same object")
            previous = entry.offset
        }
        val byNumber = sorted.associateBy { it.number }
        for ((i, entry) in sorted.withIndex()) {
            val globalNext = sorted.getOrNull(i + 1)?.offset ?: raw.size
            // Prefer the next object in the same revision: an older object may have been
            // deleted or updated, so the global next object can sit past unindexed revision
            // bytes. An incremental section lies after its objects, so it bounds the last one;
            // a linearized first-page section lies before its objects and uses the next object.
            val next = if (entry.sectionNext > entry.offset) entry.sectionNext else globalNext
            entry.end = if (entry.sectionOffset > entry.offset) {
                minOf(next, entry.sectionOffset)
            } else {
                next
            }
            if (entry.end <= entry.offset) throw Unsupported("A PDF object has an empty region")
            // The rewriter copies these spans byte for byte, so each one must be exactly one object.
            validateObject(raw, entry, byNumber)
        }
        return sorted
    }

    /** Where a stream body sits inside an object, plus the `/Length` token the rewriter replaces. */
    private class StreamSpan(
        val lengthStart: Int,
        val lengthEnd: Int,
        val bodyStart: Int,
        val bodyEnd: Int,
        val afterEndstream: Int
    )

    /**
     * Proves that `[entry.offset, entry.end)` is exactly `<number> <gen> obj <value>` (optionally
     * `stream … endstream`) `endobj`, followed by whitespace and comments only. Nothing between two
     * indexed objects may escape this check: unindexed bytes are never copied.
     */
    private fun validateObject(raw: ByteArray, entry: Entry, byNumber: Map<Int, Entry>) {
        val c = Cursor(raw, entry.offset, entry.end)
        val number = readUInt(c) ?: throw Unsupported("The PDF xref points at an object that is not there")
        c.skip()
        val generation = readUInt(c) ?: throw Unsupported("The PDF xref points at an object that is not there")
        c.skip()
        if (!c.word("obj") || number != entry.number || generation != entry.gen) {
            throw Unsupported("The PDF xref and its object headers disagree")
        }
        c.skip()
        val value = parseValue(c, 0)
        val dict = value.dict
        if (dict != null) refuseEmbeddedFiles(dict)
        c.skip()
        if (dict != null && c.atWord("stream")) {
            refuseCryptFilter(dict)
            c.pos = readStreamSpan(raw, dict, c, entry.end, byNumber).afterEndstream
        }
        c.skip()
        if (!c.word("endobj")) throw Unsupported("A PDF object does not end with endobj")
        c.skip()
        if (c.pos != entry.end) {
            throw Unsupported("This PDF has data between its objects that is not an object")
        }
    }

    /**
     * Embedded files are refused, not copied: with `/EFF` absent they follow `/StmF`, with it
     * present they follow another filter, and a per-stream `/Crypt` picks its filter from the
     * `/DecodeParms` slot of its own index. Decrypting them by a guess corrupts or leaks them.
     */
    private fun refuseEmbeddedFiles(dict: LinkedHashMap<String, Pv>) {
        if (dict.containsKey("EmbeddedFiles") || dict.containsKey("EF") || dict["Type"]?.name == "EmbeddedFile") {
            throw CannotRewrite("This PDF carries embedded files, which ScanWhirl cannot unlock faithfully")
        }
    }

    private fun refuseCryptFilter(dict: LinkedHashMap<String, Pv>) {
        if (filterNames(dict).contains("Crypt")) {
            throw CannotRewrite(
                "This PDF encrypts individual streams with their own crypt filter, which ScanWhirl cannot rewrite"
            )
        }
    }

    /** `/Filter` as a list of names; anything unreadable is refused rather than guessed. */
    private fun filterNames(dict: LinkedHashMap<String, Pv>): List<String> {
        val filterValue = dict["Filter"] ?: return emptyList()
        filterValue.name?.let { return listOf(it) }
        val array = filterValue.array ?: throw Unsupported("A stream in this PDF has an unreadable /Filter")
        return array.map { it.name ?: throw Unsupported("A stream in this PDF has an unreadable /Filter") }
    }

    /**
     * Resolves a direct `/Length` or a top-level indirect one, then requires a body that starts
     * exactly where the dictionary ends, a body of exactly that many bytes and the literal
     * `endstream` right after it.
     */
    private fun readStreamSpan(
        raw: ByteArray,
        dict: LinkedHashMap<String, Pv>,
        c: Cursor,
        limit: Int,
        byNumber: Map<Int, Entry>?
    ): StreamSpan {
        val length = dict["Length"] ?: throw Unsupported("A stream in this PDF has no /Length")
        val bodyLength = if (length.refNumber >= 0) {
            val entry = byNumber?.get(length.refNumber)
                ?: throw CannotRewrite(
                    "A stream in this PDF has an indirect /Length ScanWhirl cannot resolve"
                )
            if (entry.gen != length.refGen) {
                throw Unsupported("A stream's /Length points at the wrong object generation")
            }
            indirectLength(raw, entry)
        } else {
            val lengthText = length.number
            if (lengthText == null || lengthText.isEmpty() ||
                lengthText.length > 10 || !lengthText.all { it in '0'..'9' }
            ) {
                throw Unsupported("A stream in this PDF has an invalid /Length")
            }
            lengthText.toIntOrNull()
                ?: throw Unsupported("A stream in this PDF has an invalid /Length")
        }
        if (!c.word("stream")) {
            throw Unsupported("A stream in this PDF does not start where its dictionary ends")
        }
        if (c.pos < limit && raw[c.pos] == 0x0D.toByte()) {
            c.pos++
            if (c.pos < limit && raw[c.pos] == 0x0A.toByte()) c.pos++
        } else if (c.pos < limit && raw[c.pos] == 0x0A.toByte()) {
            c.pos++
        } else {
            throw Unsupported("A stream in this PDF does not start where its dictionary ends")
        }
        val bodyStart = c.pos
        val bodyEndLong = bodyStart.toLong() + bodyLength
        if (bodyEndLong > limit) throw Unsupported("A stream in this PDF runs past its object")
        val bodyEnd = bodyEndLong.toInt()
        val after = Cursor(raw, bodyEnd, limit)
        after.skip()
        if (!after.atWord("endstream")) {
            throw Unsupported("A stream in this PDF does not end where /Length says")
        }
        return StreamSpan(length.start, length.end, bodyStart, bodyEnd, after.pos + "endstream".length)
    }

    /** Reads one top-level `<n> <g> obj <integer> endobj` length object. */
    private fun indirectLength(raw: ByteArray, entry: Entry): Int {
        val limit = if (entry.end > entry.offset) entry.end else raw.size
        val c = Cursor(raw, entry.offset, limit)
        readUInt(c) ?: throw Unsupported("A stream's /Length object has no number")
        c.skip()
        readUInt(c) ?: throw Unsupported("A stream's /Length object has no generation")
        c.skip()
        if (!c.word("obj")) throw Unsupported("A stream's /Length object is malformed")
        c.skip()
        val value = parseValue(c, 0)
        val text = value.number ?: throw Unsupported("A stream's /Length object is not an integer")
        if (text.isEmpty() || text.length > 10 || !text.all { it in '0'..'9' }) {
            throw Unsupported("A stream's /Length object is not a valid integer")
        }
        c.skip()
        if (!c.word("endobj")) throw Unsupported("A stream's /Length object has no endobj")
        return text.toIntOrNull()
            ?: throw Unsupported("A stream's /Length object is not a valid integer")
    }

    // ------------------------------------------------------------------
    // Standard security handler
    // ------------------------------------------------------------------

    private fun securityHandler(dict: Pv, trailer: Pv, password: String): Scheme {
        val map = dict.dict ?: throw Unsupported("The PDF /Encrypt value is not a dictionary")
        val handler = map["Filter"]?.name
        if (handler == "Adobe.PubSec") {
            throw UnsupportedScheme("This PDF uses certificate protection")
        }
        if (handler != "Standard") {
            throw UnsupportedScheme(
                "This PDF uses an unsupported security handler (${handler ?: "missing /Filter"})"
            )
        }
        // /EFF names the filter for embedded-file streams. /Identity leaves those streams
        // plain; the rewriter already refuses every document that actually carries an
        // embedded file, so no plain embedded stream can reach the /StmF path. A named
        // non-Identity EFF is still a separate crypt filter and is refused.
        val eff = map["EFF"]?.name
        if (eff != null && eff != "Identity") {
            throw UnsupportedScheme("This PDF names a separate embedded-file filter, which ScanWhirl cannot rewrite")
        }
        val version = intValue(map["V"]) ?: 1
        val revision = intValue(map["R"])
            ?: throw Unsupported("The PDF encryption dictionary is incomplete")
        val compatible = when (version) {
            // Real writers (including PDFBox) emit V1 with R3 and a 40-bit key; the key-length
            // check below still fixes R2 at 40 bits.
            1 -> revision in 2..3
            2 -> revision in 2..4
            4 -> revision == 4
            5 -> revision in 5..6
            else -> false
        }
        if (!compatible) {
            throw UnsupportedScheme("This PDF uses a password format ScanWhirl cannot open")
        }
        val encryptMetadata = when (val flag = map["EncryptMetadata"]) {
            null -> true
            else -> when (flag.keyword) {
                "true" -> true
                "false" -> false
                else -> throw Unsupported("The PDF encryption dictionary has an invalid metadata flag")
            }
        }

        val keyBytes: Int
        if (version >= 5) {
            val declared = map["Length"]
            if (declared != null && intValue(declared) != 256) {
                throw Unsupported("The PDF encryption dictionary declares an inconsistent key length")
            }
            keyBytes = 32
        } else {
            // A present-but-unreadable /Length is not "omitted": defaulting it to 40 bits would
            // derive a key from a number the file never declared.
            val declared = map["Length"]
            val bits = if (declared == null) {
                40
            } else {
                intValue(declared)
                    ?: throw Unsupported("The PDF encryption dictionary declares an invalid key length")
            }
            if (bits < 40 || bits > 128 || bits % 8 != 0) {
                throw Unsupported("The PDF encryption dictionary declares an invalid key length")
            }
            if (revision == 2 && bits != 40) {
                throw Unsupported("The PDF encryption dictionary declares an inconsistent key length")
            }
            keyBytes = bits / 8
        }

        val filters = map["CF"]?.dict
        fun resolve(name: String?): Filter {
            if (name == null || name == "Identity") return IDENTITY
            val entry = filters?.get(name)?.dict
                ?: throw Unsupported("The PDF names a crypt filter it does not define")
            return when (val cfm = entry["CFM"]?.name ?: "None") {
                "None" -> IDENTITY
                "V2" -> {
                    if (version >= 5) throw UnsupportedScheme("The PDF mixes an AES-256 handler with RC4 filters")
                    val declared = intValue(entry["Length"])
                    if (declared != null && declared != keyBytes * 8) {
                        throw Unsupported("The PDF crypt filter key length is inconsistent")
                    }
                    Filter(CIPHER_RC4, keyBytes)
                }
                "AESV2" -> {
                    if (version != 4) throw UnsupportedScheme("The PDF mixes crypt filters this decoder cannot recombine")
                    val declared = intValue(entry["Length"])
                    if (declared != null && declared != 16 && declared != 128) {
                        throw Unsupported("The PDF crypt filter key length is inconsistent")
                    }
                    if (keyBytes != 16) {
                        throw Unsupported("The PDF declares AES-128 with a different key length")
                    }
                    Filter(CIPHER_AES, 16)
                }
                "AESV3" -> {
                    if (version != 5) throw UnsupportedScheme("The PDF mixes crypt filters this decoder cannot recombine")
                    val declared = intValue(entry["Length"])
                    if (declared != null && declared != 32 && declared != 256) {
                        throw Unsupported("The PDF crypt filter key length is inconsistent")
                    }
                    Filter(CIPHER_AES, 32)
                }
                else -> throw UnsupportedScheme("This PDF uses an unknown crypt filter ($cfm)")
            }
        }

        val stream = if (version >= 4) resolve(map["StmF"]?.name) else Filter(CIPHER_RC4, keyBytes)
        val string = if (version >= 4) resolve(map["StrF"]?.name) else Filter(CIPHER_RC4, keyBytes)

        if (version >= 5) {
            val u = map["U"]?.bytes ?: throw Unsupported("The PDF encryption dictionary is incomplete")
            val ue = map["UE"]?.bytes ?: throw Unsupported("The PDF encryption dictionary is incomplete")
            val o = map["O"]?.bytes
            val oe = map["OE"]?.bytes
            // ISO 32000-2 specifies 48-byte /U and /O, but Acrobat and older PDFBox builds pad
            // them with NULs to 127 bytes. Only the first 48 bytes carry the key material.
            if (u.size < 48 || ue.size != 32) {
                throw Unsupported("The PDF encryption dictionary has invalid AES-256 entries")
            }
            if ((o != null && o.size < 48) || (oe != null && oe.size != 32)) {
                throw Unsupported("The PDF encryption dictionary has invalid AES-256 entries")
            }
            val u48 = u.copyOf(48)
            val o48 = o?.copyOf(48)
            val userKey = PdfAes.userKey(password, u48, ue, revision)
            val key = userKey
                ?: o48?.let { owner -> oe?.let { ownerEnc -> PdfAes.ownerKey(password, owner, ownerEnc, u48, revision) } }
                ?: throw WrongPassword()
            val permissions = intValue(map["P"])
                ?: throw Unsupported("The PDF encryption dictionary is incomplete")
            val perms = map["Perms"]?.bytes
                ?: throw Unsupported("The PDF encryption dictionary has no permission block")
            if (!PdfAes.permsValid(key, perms, permissions, encryptMetadata)) {
                throw Unsupported("The PDF permission block does not match its /P value")
            }
            return Scheme(key, 32, stream, string, encryptMetadata, revision, permissions, userKey == null)
        }

        val o = map["O"]?.bytes ?: throw Unsupported("The PDF encryption dictionary is incomplete")
        val u = map["U"]?.bytes ?: throw Unsupported("The PDF encryption dictionary is incomplete")
        val permissions = intValue(map["P"])
            ?: throw Unsupported("The PDF encryption dictionary is incomplete")
        if (o.size < 32 || u.size < 32) {
            throw Unsupported("The PDF encryption dictionary has invalid entry lengths")
        }
        val keyed = legacyKey(
            password, o.copyOf(32), u, permissions, firstFileId(trailer),
            revision, keyBytes, encryptMetadata
        ) ?: throw WrongPassword()
        return Scheme(
            keyed.key, keyBytes, stream, string, encryptMetadata, revision,
            permissions, keyed.owner
        )
    }

    private class Filter(val cipher: Int, val keyBytes: Int)

    private class Scheme(
        val key: ByteArray,
        val keyBytes: Int,
        val stream: Filter,
        val string: Filter,
        val encryptMetadata: Boolean,
        val revision: Int,
        val permissions: Int,
        val owner: Boolean
    )

    private fun intValue(value: Pv?): Int? {
        val text = value?.number ?: return null
        if (text.isEmpty() || text.length > 11) return null
        return text.toIntOrNull()
    }

    /** The first `/ID` element: a key-derivation input for R2-R4, absent in some files. */
    private fun firstFileId(trailer: Pv): ByteArray {
        val items = trailer.dict?.get("ID")?.array ?: return ByteArray(0)
        return items.firstOrNull()?.bytes ?: ByteArray(0)
    }

    // ------------------------------------------------------------------
    // Revisions 2-4 (RC4 / AES-128 keys)
    // ------------------------------------------------------------------

    /** The 32-byte padding string of Algorithm 2 (ISO 32000-1 7.6.3.3). */
    private val PADDING = byteArrayOf(
        0x28, 0xBF.toByte(), 0x4E, 0x5E, 0x4E, 0x75, 0x8A.toByte(), 0x41,
        0x64, 0x00, 0x4E, 0x56, 0xFF.toByte(), 0xFA.toByte(), 0x01, 0x08,
        0x2E, 0x2E, 0x00, 0xB6.toByte(), 0xD0.toByte(), 0x68, 0x3E, 0x80.toByte(),
        0x2F, 0x0C, 0xA9.toByte(), 0xFE.toByte(), 0x64, 0x53, 0x69, 0x7A
    )

    private val IV_BYTES = 16

    private data class LegacyKey(val key: ByteArray, val owner: Boolean)

    private fun legacyKey(
        password: String,
        o: ByteArray,
        u: ByteArray,
        permissions: Int,
        fileId: ByteArray,
        revision: Int,
        keyBytes: Int,
        encryptMetadata: Boolean
    ): LegacyKey? {
        val typed = pdfDocEncoding(password) ?: return null
        val paddedPassword = padded(typed)
        var key = legacyFileKey(paddedPassword, o, permissions, fileId, revision, keyBytes, encryptMetadata)
        if (legacyUserMatches(key, u, revision, fileId)) return LegacyKey(key, owner = false)
        // Algorithm 5: /O holds the padded user password, encrypted with the owner key.
        var ownerKey = md5(paddedPassword)
        // Algorithm 3 step (c): for R3/R4 the 50 rounds hash the first keyLen bytes, not the
        // full 16-byte digest. With a 40-bit key that distinction changes the owner key, and
        // real Acrobat/PDFBox 40-bit files only open with this form.
        if (revision >= 3) repeat(50) { ownerKey = md5(ownerKey.copyOf(keyBytes)) }
        ownerKey = ownerKey.copyOf(keyBytes)
        var recovered = o.copyOf(32)
        recovered = if (revision == 2) {
            rc4(ownerKey, recovered)
        } else {
            for (i in 19 downTo 0) recovered = rc4(xorWith(ownerKey, i), recovered)
            recovered
        }
        key = legacyFileKey(recovered, o, permissions, fileId, revision, keyBytes, encryptMetadata)
        return if (legacyUserMatches(key, u, revision, fileId)) LegacyKey(key, owner = true) else null
    }

    private fun legacyFileKey(
        paddedPassword: ByteArray,
        o: ByteArray,
        permissions: Int,
        fileId: ByteArray,
        revision: Int,
        keyBytes: Int,
        encryptMetadata: Boolean
    ): ByteArray {
        val md = MessageDigest.getInstance("MD5")
        md.update(paddedPassword)
        md.update(o.copyOf(32))
        md.update(
            byteArrayOf(
                (permissions and 0xFF).toByte(),
                ((permissions ushr 8) and 0xFF).toByte(),
                ((permissions ushr 16) and 0xFF).toByte(),
                ((permissions ushr 24) and 0xFF).toByte()
            )
        )
        md.update(fileId)
        if (revision >= 4 && !encryptMetadata) md.update(byteArrayOf(-1, -1, -1, -1))
        var hash = md.digest()
        // Algorithm 2 step (h): 50 rounds, each over the first keyBytes bytes only.
        if (revision >= 3) repeat(50) { hash = md5(hash.copyOf(keyBytes)) }
        return hash.copyOf(keyBytes)
    }

    /** Algorithm 4 (R2) / 6 (R3-R4): does [key] reproduce /U from the padding string? */
    private fun legacyUserMatches(key: ByteArray, u: ByteArray, revision: Int, fileId: ByteArray): Boolean {
        if (revision <= 2) {
            return u.size >= 32 && MessageDigest.isEqual(rc4(key, PADDING), u.copyOf(32))
        }
        if (u.size < 16) return false
        val md = MessageDigest.getInstance("MD5")
        md.update(PADDING)
        md.update(fileId)
        var value = rc4(key, md.digest())
        for (i in 1..19) value = rc4(xorWith(key, i), value)
        return MessageDigest.isEqual(value.copyOf(16), u.copyOf(16))
    }

    /**
     * Algorithm 1: MD5 of the file key with the object and generation numbers — plus the literal
     * `sAlT` for AES streams — shortened to `key + 5` bytes (never more than 16).
     * AES-256 (V5) uses the file key directly and never reaches this function.
     */
    private fun objectKey(fileKey: ByteArray, number: Int, generation: Int, keyBytes: Int, aes: Boolean): ByteArray {
        val md = MessageDigest.getInstance("MD5")
        md.update(fileKey)
        md.update(
            byteArrayOf(
                number.toByte(),
                (number ushr 8).toByte(),
                (number ushr 16).toByte(),
                generation.toByte(),
                (generation ushr 8).toByte()
            )
        )
        // "For AES streams the key is extended with the 4 bytes 0x73 0x41 0x6C 0x54 (sAlT)."
        if (aes) md.update(byteArrayOf(0x73, 0x41, 0x6C, 0x54))
        return md.digest().copyOf(minOf(keyBytes + 5, 16))
    }

    /**
     * PDFDocEncoding for an R2-R4 password (ISO 32000-1 Annex D), or null when a character has no
     * PDFDocEncoding byte: substitution would silently test the wrong password.
     */
    private fun pdfDocEncoding(password: String): ByteArray? {
        val out = ByteArray(password.length)
        for (i in password.indices) {
            out[i] = (PDF_DOC_BYTES[password[i]] ?: return null).toByte()
        }
        return out
    }

    /** One PDFDocEncoding byte, or null where Annex D leaves the slot undefined (0x7F, 0x9F). */
    private fun pdfDocChar(byte: Int): Char? = when (byte) {
        in 0x00..0x17 -> byte.toChar()
        in 0x20..0x7E -> byte.toChar()
        in 0xA1..0xFF -> byte.toChar()
        0x7F, 0x9F -> null
        else -> PDF_DOC_SPECIAL[byte]
    }

    /** The 26 remapped slots of Annex D: 0x18-0x1F, 0x80-0x9E and 0xA0 (the euro sign). */
    private val PDF_DOC_SPECIAL: Map<Int, Char> = mapOf(
        0x18 to '\u02D8', 0x19 to '\u02C7', 0x1A to '\u02C6', 0x1B to '\u02D9',
        0x1C to '\u02DD', 0x1D to '\u02DB', 0x1E to '\u02DA', 0x1F to '\u02DC',
        0x80 to '\u2022', 0x81 to '\u2020', 0x82 to '\u2021', 0x83 to '\u2026',
        0x84 to '\u2014', 0x85 to '\u2013', 0x86 to '\u0192', 0x87 to '\u2044',
        0x88 to '\u2039', 0x89 to '\u203A', 0x8A to '\u2212', 0x8B to '\u2030',
        0x8C to '\u201E', 0x8D to '\u201C', 0x8E to '\u201D', 0x8F to '\u2018',
        0x90 to '\u2019', 0x91 to '\u201A', 0x92 to '\u2122', 0x93 to '\uFB01',
        0x94 to '\uFB02', 0x95 to '\u0141', 0x96 to '\u0152', 0x97 to '\u0160',
        0x98 to '\u0178', 0x99 to '\u017D', 0x9A to '\u0131', 0x9B to '\u0142',
        0x9C to '\u0153', 0x9D to '\u0161', 0x9E to '\u017E', 0xA0 to '\u20AC'
    )

    /**
     * The exact inverse of [pdfDocChar]: character to byte. Built once from the byte table, so a
     * remapped slot can never also be reached by a passthrough range and an undefined slot has no
     * entry at all.
     */
    private val PDF_DOC_BYTES: Map<Char, Int> = buildMap(254) {
        for (byte in 0..0xFF) {
            val ch = pdfDocChar(byte) ?: continue
            check(put(ch, byte) == null) { "PDFDocEncoding byte $byte is not one-to-one" }
        }
    }

    // ------------------------------------------------------------------
    // Rewriting
    // ------------------------------------------------------------------

    private fun objectDictionary(raw: ByteArray, entry: Entry): Pv {
        val c = Cursor(raw, entry.offset, entry.end)
        if (readUInt(c) == null) throw Unsupported("The PDF /Encrypt object is unreadable")
        c.skip()
        if (readUInt(c) == null) throw Unsupported("The PDF /Encrypt object is unreadable")
        c.skip()
        if (!c.word("obj")) throw Unsupported("The PDF /Encrypt object is unreadable")
        c.skip()
        val value = parseValue(c, 0)
        return if (value.dict != null) value else throw Unsupported("The PDF /Encrypt value is not a dictionary")
    }

    private fun rewriter(
        raw: ByteArray,
        objects: List<Entry>,
        xref: Xref,
        scheme: Scheme,
        encryptObject: Int
    ): ByteArray {
        val first = objects.first().offset
        if (first <= 0) throw Unsupported("This PDF has no header before its first object")
        val cap = minOf(raw.size.toLong() * 4 + (1L shl 20), MAX_OUTPUT_BYTES)
        val out = ByteArrayOutputStream(minOf(raw.size + raw.size / 4 + 4096, 64 * 1024 * 1024))
        out.write(raw, 0, first)
        val offsets = HashMap<Int, WrittenObject>()
        var highest = 0
        val compressed = xref.compressed
        val containers = compressed.values.mapTo(HashSet()) { it.inStream }
        val expanded = HashSet<Int>()
        val byNumber = xref.entries.associateBy { it.number }

        for (entry in objects) {
            // The old /Encrypt object (and its private key material) is never copied: the output is
            // plaintext, so the security handler and its dictionary have no meaning any more.
            if (entry.number == encryptObject) continue
            if (out.size().toLong() + (entry.end - entry.offset).toLong() * 2 + 64 > cap) {
                throw CannotRewrite("This PDF would grow too large to decrypt safely")
            }
            if (objectType(raw, entry) == "ObjStm") {
                highest = maxOf(
                    highest,
                    writeObjectStream(
                        raw, entry, scheme, encryptObject, out, offsets,
                        compressed, expanded, containers, byNumber, cap
                    )
                )
                continue
            }
            val offset = out.size()
            writeObject(raw, entry, scheme, encryptObject, out, containers, byNumber)
            offsets[entry.number] = WrittenObject(offset, entry.gen)
            highest = maxOf(highest, entry.number)
        }
        if (expanded.size != compressed.size) {
            throw CannotRewrite("This PDF's object streams do not list every compressed object")
        }

        val root = trailerReference(xref, "Root", offsets)
        val info = if (xref.trailer.dict?.containsKey("Info") == true) {
            trailerReference(xref, "Info", offsets)
        } else null

        val size = highest + 1
        if (size > MAX_XREF_ROWS) throw CannotRewrite("This PDF has too many object numbers to rewrite")

        val xrefOffset = out.size()
        val table = StringBuilder()
        table.append("xref\n0 ").append(size).append('\n')
        table.append("0000000000 65535 f \n")
        for (number in 1 until size) {
            val entry = offsets[number]
            if (entry == null) {
                table.append("0000000000 00000 f \n")
            } else {
                table.append(String.format(Locale.ROOT, "%010d %05d n \n", entry.offset, entry.gen))
            }
        }
        out.write(table.toString().toByteArray(Charsets.ISO_8859_1))

        val tail = StringBuilder("trailer\n<< /Size ").append(size)
        tail.append(" /Root ").append(root.number).append(' ').append(root.gen).append(" R")
        if (info != null) {
            tail.append(" /Info ").append(info.number).append(' ').append(info.gen).append(" R")
        }
        val id = xref.trailer.dict?.get("ID")?.array
        if (id != null && id.isNotEmpty()) {
            tail.append(" /ID [")
            for (element in id) {
                val bytes = element.bytes ?: throw Unsupported("The PDF trailer has an invalid /ID")
                tail.append('<').append(hexOf(bytes)).append('>')
            }
            tail.append(']')
        }
        tail.append(" >>\nstartxref\n").append(xrefOffset).append("\n%%EOF\n")
        out.write(tail.toString().toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    private class WrittenObject(val offset: Int, val gen: Int)
    private class TrailerRef(val number: Int, val gen: Int)

    private fun trailerReference(xref: Xref, name: String, offsets: Map<Int, WrittenObject>): TrailerRef {
        val value = xref.trailer.dict?.get(name)
            ?: throw Unsupported("The PDF trailer has no /$name")
        if (value.refNumber < 0) throw Unsupported("The PDF trailer's /$name is not a reference")
        val entry = offsets[value.refNumber]
            ?: throw Unsupported("The PDF trailer's /$name points at an object not written to the output")
        if (entry.gen != value.refGen) {
            throw Unsupported("The PDF trailer's /$name does not match its object generation")
        }
        return TrailerRef(value.refNumber, entry.gen)
    }

    /** Only parsed object values are traversed; string and stream contents are not PDF references. */
    private fun referencesObject(value: Pv, number: Int): Boolean =
        value.refNumber == number ||
            value.dict?.values?.any { referencesObject(it, number) } == true ||
            value.array?.any { referencesObject(it, number) } == true

    /** The `/Type` of one top-level object, parsed only far enough to choose the writer. */
    private fun objectType(raw: ByteArray, entry: Entry): String? {
        val c = Cursor(raw, entry.offset, entry.end)
        readUInt(c) ?: throw Unsupported("A PDF object has no number")
        c.skip()
        readUInt(c) ?: throw Unsupported("A PDF object has no generation")
        c.skip()
        if (!c.word("obj")) throw Unsupported("A PDF object has no obj keyword")
        c.skip()
        return parseValue(c, 0).dict?.get("Type")?.name
    }

    /**
     * Expands one `/ObjStm` container into ordinary top-level objects. The stream body is
     * decrypted and inflated with the same rules as any other stream, then each member is proved to
     * be exactly one value and checked for embedded files before it is written. The container
     * itself is not copied: its objects are indexed directly in the rebuilt classic table.
     */
    private fun writeObjectStream(
        raw: ByteArray,
        entry: Entry,
        scheme: Scheme,
        encryptObject: Int,
        out: ByteArrayOutputStream,
        offsets: HashMap<Int, WrittenObject>,
        compressed: Map<Int, Entry>,
        expanded: MutableSet<Int>,
        containers: Set<Int>,
        byNumber: Map<Int, Entry>,
        cap: Long
    ): Int {
        val c = Cursor(raw, entry.offset, entry.end)
        readUInt(c) ?: throw Unsupported("A PDF object has no number")
        c.skip()
        readUInt(c) ?: throw Unsupported("A PDF object has no generation")
        c.skip()
        if (!c.word("obj")) throw Unsupported("A PDF object has no obj keyword")
        c.skip()
        val value = parseValue(c, 0)
        val map = value.dict ?: throw Unsupported("A PDF object stream is not a dictionary")
        if (map["Type"]?.name != "ObjStm") {
            throw Unsupported("A PDF object stream has the wrong /Type")
        }
        if (map.containsKey("Extends")) {
            throw CannotRewrite("This PDF chains its object streams, which ScanWhirl cannot rewrite")
        }
        val count = intValue(map["N"])
            ?: throw Unsupported("This PDF's object stream has no /N")
        val first = intValue(map["First"])
            ?: throw Unsupported("This PDF's object stream has no /First")
        if (count <= 0 || count > MAX_OBJECTS || first < 0) {
            throw Unsupported("This PDF's object stream has an invalid header")
        }
        c.skip()
        val span = readStreamSpan(raw, map, c, entry.end, byNumber)
        val body = raw.copyOfRange(span.bodyStart, span.bodyEnd)
        val plain = decryptData(
            scheme, streamFilter(map, scheme), entry.number, entry.gen, body
        )
        val decoded = decodeStructureStream(map, plain, MAX_OBJECT_STREAM_BYTES)

        val header = Cursor(decoded, 0, decoded.size)
        val pairs = ArrayList<Pair<Int, Int>>(count)
        repeat(count) {
            header.skip()
            val number = readUInt(header)
                ?: throw Unsupported("This PDF's object stream header is malformed")
            header.skip()
            val relative = readUInt(header)
                ?: throw Unsupported("This PDF's object stream header is malformed")
            pairs += number to relative
        }
        header.skip()
        if (header.pos > first) {
            throw Unsupported("This PDF's object stream /First is inside its header")
        }
        val gap = Cursor(decoded, header.pos, first)
        gap.skip()
        if (gap.pos != first) {
            throw Unsupported("This PDF's object stream /First is inconsistent")
        }
        if (first > decoded.size) throw Unsupported("This PDF's object stream /First is outside it")

        var highest = 0
        for (i in pairs.indices) {
            val (number, relative) = pairs[i]
            if (relative < 0 || number <= 0) {
                throw Unsupported("This PDF's object stream header is malformed")
            }
            val start = first.toLong() + relative
            val end = if (i + 1 < pairs.size) {
                first.toLong() + pairs[i + 1].second
            } else {
                decoded.size.toLong()
            }
            if (start < first || end < start || end > decoded.size) {
                throw Unsupported("This PDF's object stream member is outside the stream")
            }
            val expected = compressed[number]
                ?: throw CannotRewrite("This PDF's object stream contains an unlisted object")
            if (expected.inStream != entry.number || expected.indexInStream != i) {
                throw Unsupported("This PDF's object stream index does not match its xref")
            }
            if (!expanded.add(number)) {
                throw Unsupported("This PDF's object stream repeats an object")
            }
            val bodyStart = start.toInt()
            val bodyEnd = end.toInt()
            val member = Cursor(decoded, bodyStart, bodyEnd)
            val memberValue = parseValue(member, 0)
            member.skip()
            if (member.pos != bodyEnd) {
                throw Unsupported("A PDF object stream member is not exactly one object")
            }
            memberValue.dict?.let { refuseEmbeddedFiles(it) }
            if (encryptObject >= 0 && referencesObject(memberValue, encryptObject)) {
                throw Unsupported("A PDF object references the removed /Encrypt object")
            }
            for (container in containers) {
                if (referencesObject(memberValue, container)) {
                    throw CannotRewrite("A PDF object references its object-stream container")
                }
            }
            if (out.size().toLong() + (bodyEnd - bodyStart).toLong() + 64 > cap) {
                throw CannotRewrite("This PDF would grow too large to decrypt safely")
            }
            val offset = out.size()
            out.write("$number 0 obj\n".toByteArray(Charsets.ISO_8859_1))
            out.write(decoded, bodyStart, bodyEnd - bodyStart)
            out.write("\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            offsets[number] = WrittenObject(offset, 0)
            highest = maxOf(highest, number)
        }
        return highest
    }

    private fun writeObject(
        raw: ByteArray,
        entry: Entry,
        scheme: Scheme,
        encryptObject: Int,
        out: ByteArrayOutputStream,
        containers: Set<Int>,
        byNumber: Map<Int, Entry>
    ) {
        val c = Cursor(raw, entry.offset, entry.end)
        if (readUInt(c) == null) throw Unsupported("A PDF object has no number")
        c.skip()
        if (readUInt(c) == null) throw Unsupported("A PDF object has no generation")
        c.skip()
        if (!c.word("obj")) throw Unsupported("A PDF object has no obj keyword")
        c.skip()
        val valueStart = c.pos
        val value = parseValue(c, 0)
        if (encryptObject >= 0 && referencesObject(value, encryptObject)) {
            throw Unsupported("A PDF object references the removed /Encrypt object")
        }
        for (container in containers) {
            if (referencesObject(value, container)) {
                throw CannotRewrite("A PDF object references its object-stream container")
            }
        }
        val map = value.dict

        if (map != null) {
            val type = map["Type"]?.name
            if (type == "ObjStm") {
                throw CannotRewrite("This PDF packs its objects into an object stream, which ScanWhirl cannot rewrite")
            }
            if (type == "XRef") {
                throw CannotRewrite("This PDF stores its objects in an xref stream, which ScanWhirl cannot rewrite")
            }
        }

        val saved = c.pos
        c.skip()
        val isStream = map != null && c.atWord("stream")
        if (!isStream) {
            c.pos = saved
            out.write(raw, entry.offset, valueStart - entry.offset)
            rewriteStrings(raw, valueStart, entry.end, scheme, entry.number, entry.gen, out)
            return
        }

        val dict = map ?: throw Unsupported("A PDF stream object is not a dictionary")
        val span = readStreamSpan(raw, dict, c, entry.end, byNumber)
        val filter = streamFilter(dict, scheme)
        val body = raw.copyOfRange(span.bodyStart, span.bodyEnd)
        val plain = decryptData(scheme, filter, entry.number, entry.gen, body)

        out.write(raw, entry.offset, valueStart - entry.offset)
        rewriteStrings(raw, valueStart, span.lengthStart, scheme, entry.number, entry.gen, out)
        // The text before the token already ends with "/Length ".
        out.write(plain.size.toString().toByteArray(Charsets.ISO_8859_1))
        rewriteStrings(raw, span.lengthEnd, value.end, scheme, entry.number, entry.gen, out)
        out.write(raw, value.end, span.bodyStart - value.end)
        out.write(plain)
        out.write(raw, span.bodyEnd, entry.end - span.bodyEnd)
    }

    /** The effective filter for one stream, resolved by name (never guessed from the ciphertext). */
    private fun streamFilter(map: LinkedHashMap<String, Pv>, scheme: Scheme): Filter {
        // An explicit /Crypt filter takes its name from the /DecodeParms slot of its own position in
        // /Filter; resolving it by name is refused (see refuseCryptFilter) rather than guessed.
        if (filterNames(map).contains("Crypt")) {
            throw CannotRewrite(
                "This PDF encrypts individual streams with their own crypt filter, which ScanWhirl cannot rewrite"
            )
        }
        if (!scheme.encryptMetadata && map["Type"]?.name == "Metadata") {
            // /EncryptMetadata false: the document's metadata stream is stored in the clear.
            return IDENTITY
        }
        return scheme.stream
    }

    private fun decryptData(
        scheme: Scheme,
        filter: Filter,
        number: Int,
        generation: Int,
        data: ByteArray
    ): ByteArray {
        if (data.isEmpty()) return data
        return when (filter.cipher) {
            CIPHER_NONE -> data
            CIPHER_RC4 -> rc4(objectKey(scheme.key, number, generation, scheme.keyBytes, aes = false), data)
            else -> {
                val key = if (filter.keyBytes == 32) {
                    scheme.key
                } else {
                    objectKey(scheme.key, number, generation, scheme.keyBytes, aes = true)
                }
                aesCbc(key, data)
            }
        }
    }

    /**
     * Decrypts every string in `[from, to)` and writes it back as a hex string, copying everything
     * else byte for byte. Stream bodies are never passed here: they are decrypted as a whole.
     */
    private fun rewriteStrings(
        raw: ByteArray,
        from: Int,
        to: Int,
        scheme: Scheme,
        number: Int,
        generation: Int,
        out: ByteArrayOutputStream
    ) {
        val filter = scheme.string
        if (filter.cipher == CIPHER_NONE) {
            out.write(raw, from, to - from)
            return
        }
        var i = from
        while (i < to) {
            val ch = raw[i].toInt() and 0xFF
            when {
                ch == 0x25 -> { // comment: copy verbatim
                    val start = i
                    while (i < to && raw[i] != 0x0A.toByte() && raw[i] != 0x0D.toByte()) i++
                    out.write(raw, start, i - start)
                }
                ch == 0x28 -> {
                    val string = literalString(raw, i, to)
                    i = string.end
                    emitHex(out, decryptData(scheme, filter, number, generation, string.bytes))
                }
                ch == 0x3C && i + 1 < to && raw[i + 1] == 0x3C.toByte() -> {
                    out.write(raw, i, 2)
                    i += 2
                }
                ch == 0x3E && i + 1 < to && raw[i + 1] == 0x3E.toByte() -> {
                    out.write(raw, i, 2)
                    i += 2
                }
                ch == 0x3C -> {
                    val string = hexString(raw, i, to)
                    i = string.end
                    emitHex(out, decryptData(scheme, filter, number, generation, string.bytes))
                }
                else -> {
                    out.write(raw, i, 1)
                    i++
                }
            }
        }
    }

    private class ParsedString(val bytes: ByteArray, val end: Int)

    private fun literalString(raw: ByteArray, start: Int, limit: Int): ParsedString {
        var i = start + 1
        var depth = 1
        val out = ByteArrayOutputStream()
        while (i < limit) {
            val ch = raw[i].toInt() and 0xFF
            i++
            when {
                ch == 0x5C -> {
                    if (i >= limit) throw Unsupported("This PDF has an unterminated string")
                    val e = raw[i].toInt() and 0xFF
                    i++
                    when {
                        e == 0x6E -> out.write(0x0A)
                        e == 0x72 -> out.write(0x0D)
                        e == 0x74 -> out.write(0x09)
                        e == 0x62 -> out.write(0x08)
                        e == 0x66 -> out.write(0x0C)
                        e == 0x28 -> out.write(0x28)
                        e == 0x29 -> out.write(0x29)
                        e == 0x5C -> out.write(0x5C)
                        e in 0x30..0x37 -> {
                            var value = e - 0x30
                            var count = 1
                            while (count < 3 && i < limit) {
                                val d = raw[i].toInt() and 0xFF
                                if (d < 0x30 || d > 0x37) break
                                value = value * 8 + (d - 0x30)
                                i++
                                count++
                            }
                            out.write(value and 0xFF)
                        }
                        e == 0x0A -> Unit
                        e == 0x0D -> if (i < limit && raw[i] == 0x0A.toByte()) i++
                        else -> out.write(e)
                    }
                }
                ch == 0x28 -> {
                    depth++
                    out.write(ch)
                }
                ch == 0x29 -> {
                    depth--
                    if (depth == 0) return ParsedString(out.toByteArray(), i)
                    out.write(ch)
                }
                else -> out.write(ch)
            }
            if (out.size() > MAX_STRING_BYTES) throw Unsupported("This PDF has an impossibly large string")
        }
        throw Unsupported("This PDF has an unterminated string")
    }

    private fun hexString(raw: ByteArray, start: Int, limit: Int): ParsedString {
        var i = start + 1
        val out = ByteArrayOutputStream()
        var high = -1
        while (i < limit) {
            val ch = raw[i].toInt() and 0xFF
            i++
            if (ch == 0x3E) {
                if (high >= 0) out.write(high shl 4)
                return ParsedString(out.toByteArray(), i)
            }
            if (ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32) continue
            val value = Character.digit(ch.toChar(), 16)
            if (value < 0) throw Unsupported("This PDF has a malformed hexadecimal string")
            if (high < 0) high = value else {
                out.write((high shl 4) or value)
                high = -1
            }
        }
        throw Unsupported("This PDF has an unterminated hexadecimal string")
    }

    private fun emitHex(out: ByteArrayOutputStream, bytes: ByteArray) {
        out.write(0x3C)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.write(HEX[v ushr 4].code)
            out.write(HEX[v and 0x0F].code)
        }
        out.write(0x3E)
    }

    private fun hexOf(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX[v ushr 4])
            append(HEX[v and 0x0F])
        }
    }

    // ------------------------------------------------------------------
    // Ciphers
    // ------------------------------------------------------------------

    /** IV (16 bytes) + AES-CBC/PKCS#7 body, as every AES revision writes streams. */
    private fun aesCbc(key: ByteArray, data: ByteArray): ByteArray {
        if (data.size <= IV_BYTES || (data.size - IV_BYTES) % 16 != 0) {
            throw Unsupported("An AES stream is not IV plus whole blocks")
        }
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                IvParameterSpec(data.copyOfRange(0, IV_BYTES))
            )
            cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
        } catch (e: Exception) {
            // Wrong padding means a truncated or damaged stream, not a wrong password.
            throw Unsupported("An AES stream could not be decrypted")
        }
    }

    /** RC4 (Algorithm 1's cipher) — the whole stream body, no IV, no padding. */
    private fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        if (key.isEmpty()) throw Unsupported("The PDF encryption key is empty")
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]
            s[i] = s[j]
            s[j] = t
        }
        val out = ByteArray(data.size)
        var a = 0
        var b = 0
        for (k in data.indices) {
            a = (a + 1) and 0xFF
            b = (b + s[a]) and 0xFF
            val t = s[a]
            s[a] = s[b]
            s[b] = t
            out[k] = (data[k].toInt() xor s[(s[a] + s[b]) and 0xFF]).toByte()
        }
        return out
    }

    private fun xorWith(data: ByteArray, value: Int): ByteArray =
        ByteArray(data.size) { (data[it].toInt() xor value).toByte() }

    private fun padded(password: ByteArray): ByteArray {
        val out = ByteArray(32)
        val copy = minOf(password.size, 32)
        password.copyInto(out, 0, 0, copy)
        if (copy < 32) PADDING.copyInto(out, copy, 0, 32 - copy)
        return out
    }

    private fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

    // ------------------------------------------------------------------
    // Limits
    // ------------------------------------------------------------------

    /** Copies of the file [decrypt] holds at its peak (see [maxInMemoryBytes]). */
    private const val HEAP_COPIES = 8L

    /** Never refuse a file this small, whatever the heap reports. */
    private const val MIN_IN_MEMORY_BYTES = 1L shl 20

    private const val MAX_OBJECTS = 100_000

    /** Total xref rows (free and live) accepted: everything [PdfEncryptor] can emit stays readable. */
    private const val MAX_XREF_ROWS = 100_000
    private const val MAX_REVISIONS = 64
    private const val MAX_XREF_STREAM_BYTES = 32 * 1024 * 1024
    private const val MAX_OBJECT_STREAM_BYTES = 64 * 1024 * 1024

    private const val MAX_DICT_DEPTH = 64
    private const val MAX_DICT_ENTRIES = 4096
    private const val MAX_ARRAY_ITEMS = 65_536
    private const val MAX_STRING_BYTES = 32 * 1024 * 1024
    private const val MAX_OUTPUT_BYTES = 512L * 1024 * 1024

    /** Largest object generation in a table; 65535 is the "free" marker and never a live object. */
    private const val MAX_GENERATION = 65535

    private const val CIPHER_NONE = 0
    private const val CIPHER_RC4 = 1
    private const val CIPHER_AES = 2

    private val IDENTITY = Filter(CIPHER_NONE, 0)

    private const val HEX = "0123456789ABCDEF"
}
