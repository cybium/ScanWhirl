package com.scanwhirl.app.hardening1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Audit item 14 / BUILD item 4: a release log line never carries a file name, a document's text,
 * a path with user content, or a secret.
 *
 * The harm: the scanner crash breadcrumb used to log the whole Throwable. A provider exception's
 * message frequently contains the picked URI and the file's name, so a crash report could name a
 * document. The same applies to `${file.absolutePath}`, `${e.message}` and password interpolations.
 *
 * The rule the app follows (see ScanWhirlApp): log the exception CLASS only, and fixed text.
 * This scanner is deliberately separate from the product code so it can run over every source
 * file; the negative controls below prove it catches each forbidden shape instead of passing
 * vacuously.
 */
class DiagnosticLogHygieneTest {

    private data class Violation(val where: String, val reason: String, val call: String)

    /** Third argument to Log is a Throwable, which formats its message and stack into logcat. */
    private fun scanText(path: String, text: String): List<Violation> {
        val out = mutableListOf<Violation>()

        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
            for (pattern in listOf("printStackTrace()", "System.out.", "System.err.", "getStackTraceString")) {
                if (line.contains(pattern)) {
                    out += Violation(path, "raw throwable/diagnostic writer: $pattern", trimmed)
                }
            }
        }

        val call = Regex("""\b(?:android\.util\.)?Log\.[dviwe]\s*\(""")
        var index = 0
        while (true) {
            val match = call.find(text, index) ?: break
            val open = match.range.last
            val close = closingParen(text, open)
            if (close < 0) {
                out += Violation(path, "unbalanced Log call", snippet(text, open))
                break
            }
            val args = splitArgs(text.substring(open + 1, close))
            val where = snippet(text, open)
            if (args.size >= 3) {
                out += Violation(
                    path,
                    "a third Log argument is a Throwable (it formats message + stack, which can " +
                        "carry paths, URIs and file names); log the class name instead",
                    where
                )
            }
            if (args.size >= 2) {
                val message = args.drop(1).joinToString(",")
                out += inspectMessage(path, message, where)
            }
            index = close + 1
        }
        return out
    }

    private val alwaysForbidden = listOf(
        ".message", ".localizedMessage", ".absolutePath", ".canonicalPath", "uriString", ".displayName"
    )

    /** Only checked inside `${...}`/`$name`: a fixed word like "password-swap" is not a secret. */
    private val forbiddenInInterpolation = listOf(
        "password", "passphrase", "vaultPin", "pin", "recoveryCode", "secret", "token",
        "fileName", "documentName", ".uri", "uriString", ".path", ".name", "displayName",
        "text", "content", "title"
    )

    private fun inspectMessage(path: String, message: String, where: String): List<Violation> {
        val out = mutableListOf<Violation>()
        for (token in alwaysForbidden) {
            if (message.contains(token)) {
                out += Violation(path, "log message carries $token", where)
            }
        }
        if (!message.contains('"')) {
            out += Violation(path, "log message is not a fixed string literal", where)
        }
        for (expr in interpolations(message)) {
            // A class name is a safe, fixed identifier even though it looks like `.name`.
            val cleaned = expr.replace("javaClass.simpleName", "").replace("javaClass.name", "")
            for (token in forbiddenInInterpolation) {
                if (cleaned.contains(token)) {
                    out += Violation(path, "log interpolation carries $token: $expr", where)
                }
            }
        }
        return out
    }

    private fun interpolations(message: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < message.length) {
            if (message[i] == '$' && i + 1 < message.length) {
                if (message[i + 1] == '{') {
                    val end = matchingBrace(message, i + 1)
                    if (end > 0) {
                        out += message.substring(i + 2, end)
                        i = end + 1
                        continue
                    }
                } else {
                    var end = i + 1
                    while (end < message.length &&
                        (message[end].isLetterOrDigit() || message[end] == '_')
                    ) {
                        end++
                    }
                    out += message.substring(i + 1, end)
                    i = end
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun matchingBrace(text: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun closingParen(text: String, open: Int): Int {
        var depth = 0
        var i = open
        var quote: Char? = null
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\') i++ else if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    private fun splitArgs(args: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var i = 0
        var quote: Char? = null
        while (i < args.length) {
            val c = args[i]
            if (quote != null) {
                current.append(c)
                if (c == '\\' && i + 1 < args.length) {
                    current.append(args[i + 1])
                    i += 2
                    continue
                }
                if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> {
                        quote = c
                        current.append(c)
                    }
                    '(', '[', '{' -> {
                        depth++
                        current.append(c)
                    }
                    ')', ']', '}' -> {
                        depth--
                        current.append(c)
                    }
                    ',' -> if (depth == 0) {
                        out += current.toString().trim()
                        current.setLength(0)
                    } else {
                        current.append(c)
                    }
                    else -> current.append(c)
                }
            }
            i++
        }
        if (current.isNotBlank()) out += current.toString().trim()
        return out
    }

    private fun snippet(text: String, open: Int): String {
        val start = text.lastIndexOf('\n', open).coerceAtLeast(0)
        val end = text.indexOf('\n', open).let { if (it < 0) text.length else it }
        return text.substring(start, end).trim().take(160)
    }

    // ---- negative controls: the scanner must fail a broken input -----------------

    @Test
    fun `the scanner rejects a raw Throwable argument`() {
        val bad = """fun f(e: Exception) { Log.w(TAG, "direct save failed", e) }"""
        val found = scanText("Bad.kt", bad)
        assertTrue("a 3-arg Log must be flagged: $found", found.any { it.reason.contains("Throwable") })
    }

    @Test
    fun `the scanner rejects a path, a message and a credential interpolation`() {
        val bad = """
            Log.i(TAG, "saved ${'$'}{file.absolutePath}")
            Log.i(TAG, "failed: ${'$'}{e.message}")
            Log.i(TAG, "pin ${'$'}{pin} for ${'$'}{doc.name}")
        """.trimIndent()
        val found = scanText("Bad.kt", bad)
        assertTrue(found.any { it.reason.contains(".absolutePath") })
        assertTrue(found.any { it.reason.contains(".message") })
        assertTrue(found.any { it.reason.contains("pin") })
    }

    @Test
    fun `the scanner rejects a non-constant message and a stack printer`() {
        val found = scanText("Bad.kt", "Log.w(TAG, message); e.printStackTrace()")
        assertTrue(found.any { it.reason.contains("fixed string literal") })
        assertTrue(found.any { it.reason.contains("printStackTrace") })
    }

    @Test
    fun `the scanner allows the app's sanitized convention`() {
        val good = """
            Log.w("ScanWhirl", "privacy sweep failed (${'$'}{t.javaClass.simpleName})")
            Log.i(PERF_TAG, "perf direct_save pages=${'$'}{uris.size} copy_ms=${'$'}{tCopied - t0}")
            Log.w(TAG, "startup password-swap: verifier write failed")
        """.trimIndent()
        assertEquals("no false positive on the sanitized convention: ${scanText("Good.kt", good)}",
            0, scanText("Good.kt", good).size)
    }

    @Test
    fun `every release Log call in main source is sanitized`() {
        val root = File("src/main/java")
        assertTrue("the test must run from the app module (looked in ${root.absolutePath})", root.isDirectory)
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("the scan found Kotlin sources", files.size > 100)

        var calls = 0
        val violations = mutableListOf<Violation>()
        for (file in files) {
            val text = file.readText()
            calls += Regex("""\b(?:android\.util\.)?Log\.[dviwe]\s*\(""").findAll(text).count()
            violations += scanText(file.invariantSeparatorsPath, text)
        }
        assertTrue("the scan saw the real Log call sites, not an empty tree", calls >= 10)
        assertEquals("release log lines must be sanitized: $violations", 0, violations.size)
    }
}
