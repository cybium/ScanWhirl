package com.scanwhirl.app.util.pdfengine

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfDecryptor
import com.scanwhirl.app.util.PdfEncryptor
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import org.apache.pdfbox.Loader
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Harm prevented: the digital engine adapter must keep selectable text, never let a
 * hostile file escape as an untyped crash or an allocation, never publish after cancel,
 * never leave plaintext staging behind, never overwrite a read-only source, and never
 * use a second crypto implementation or a network permission. Every PDF is fictional.
 * The independent reader is Apache PDFBox 3.0.8 (test-only, never in the APK).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [24, 34])
class DigitalPdfAdapterTest {

    private lateinit var root: File
    private var engine: PdfBoxDigitalEngine? = null

    private val latin: Charset = Charset.forName("ISO-8859-1")

    @Before
    fun setUp() {
        Durable.resetForTests()
        root = File(
            File(System.getProperty("java.io.tmpdir")),
            "w7b1-adapter-${RuntimeEnvironment.getApiLevel()}-${System.nanoTime()}"
        )
        root.mkdirs()
        engine = newEngine()
    }

    @After
    fun tearDown() {
        Durable.resetForTests()
        engine?.close()
        engine = null
        root.deleteRecursively()
    }

    private fun newEngine(caps: DigitalPdfCaps = DigitalPdfCaps()): PdfBoxDigitalEngine =
        PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            DigitalPdfGate(caps),
            File(root, "work-${System.nanoTime()}"),
            enforceWorkerThread = false
        )

    private fun requireEngine(): PdfBoxDigitalEngine = requireNotNull(engine)

    private fun appFiles(prefix: String): List<File> =
        ApplicationProvider.getApplicationContext<Context>().filesDir
            .listFiles { file -> file.name.startsWith(prefix) }
            .orEmpty()
            .toList()

    // ---------------------------------------------------------------- fixtures

    /** A classic-xref digital PDF with one unique line of selectable text per page. */
    private fun digitalPdf(name: String, pages: Int, marker: String): File {
        val file = File(root, name)
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("$marker page ${index + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    /** Text only on one page (1-based), other pages blank; proves hasText does not sniff 8 pages. */
    private fun digitalPdfTextOn(name: String, pages: Int, textPage: Int, marker: String): File {
        val file = File(root, name)
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                if (index == textPage - 1) {
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                        cs.newLineAtOffset(50f, 700f)
                        cs.showText(marker)
                        cs.endText()
                    }
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun oracleText(file: File): String = Loader.loadPDF(file).use { doc ->
        org.apache.pdfbox.text.PDFTextStripper().getText(doc)
    }

    private fun raw(file: File): String = file.readBytes().toString(latin)

    private fun expectTyped(what: String, block: () -> Unit): PdfEngineError {
        try {
            block()
        } catch (e: PdfEngineError) {
            return e
        } catch (t: Throwable) {
            throw AssertionError("$what escaped as an untyped ${t.javaClass.name}: ${t.message}", t)
        }
        throw AssertionError("$what was accepted but should have been refused")
    }

    private fun expectWrongPassword(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: PdfDecryptor.WrongPassword) {
            return
        } catch (t: Throwable) {
            throw AssertionError("$what threw ${t.javaClass.name} instead of WrongPassword", t)
        }
        throw AssertionError("$what accepted the wrong password")
    }

    private fun moduleRoot(): File {
        val candidates = listOf(File(""), File("app"), File(".."), File("../app"))
        for (candidate in candidates) {
            if (File(candidate, "src/main/AndroidManifest.xml").isFile) return candidate.absoluteFile
        }
        throw AssertionError("could not locate the app module from ${File("").absolutePath}")
    }

    // ---------------------------------------------------------------- §5 named proofs

    @Test
    fun KeepsTextAfterPageCopy() {
        val source = digitalPdf("copy-source.pdf", 3, "W7B1-TEXT")
        val inspection = requireEngine().inspect(source)
        assertEquals("inspection counts verified pages", 3, inspection.pageCount)
        assertTrue("inspection finds the selectable text", inspection.hasText)
        assertFalse("the fixture has no form", inspection.hasAcroForm)
        assertFalse("the fixture has no JavaScript", inspection.hasJavaScript)
        assertFalse("the fixture is not signed", inspection.hasSignature)
        assertTrue(
            "the classic header is reported: ${inspection.version}",
            Regex("1\\.[0-9]").matches(inspection.version)
        )
        val handle = requireEngine().open(source)
        val output = File(root, "copy-output.pdf")
        try {
            val copied = requireEngine().copyPages(handle, intArrayOf(2, 0), output)
            assertEquals("the page graph has exactly the selected pages", 2, copied.pageCount)
            requireEngine().extractText(copied).use { cursor ->
                assertEquals(2, cursor.pageCount)
                assertTrue("page 3 stays first", checkNotNull(cursor.next()).text.contains("W7B1-TEXT page 3"))
                assertTrue("page 1 stays second", checkNotNull(cursor.next()).text.contains("W7B1-TEXT page 1"))
                assertEquals(null, cursor.next())
            }

            val oracle = oracleText(output)
            assertTrue("an independent reader still sees page 3 text", oracle.contains("W7B1-TEXT page 3"))
            assertTrue("an independent reader still sees page 1 text", oracle.contains("W7B1-TEXT page 1"))
            assertFalse("the excluded page is gone", oracle.contains("W7B1-TEXT page 2"))
        } finally {
            handle.close()
        }
    }

    @Test
    fun RefusesMalformedWithoutCrash() {
        val good = digitalPdf("malformed-good.pdf", 1, "W7B1-GOOD")
        val empty = File(root, "empty.pdf").apply { writeBytes(ByteArray(0)) }
        val junk = File(root, "junk.pdf").apply {
            writeBytes(ByteArray(4096) { ((it * 37 + 11) % 251).toByte() })
        }
        val headerOnly = File(root, "header-only.pdf").apply {
            writeText(
                "%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
                latin
            )
        }
        val goodBytes = good.readBytes()
        val truncated = File(root, "truncated.pdf").apply {
            writeBytes(goodBytes.copyOf(minOf(120, goodBytes.size / 4)))
        }
        val noHeader = File(root, "no-header.pdf").apply {
            writeText("This is a note, not a PDF. W7B1\n", latin)
        }

        for (fixture in listOf(empty, junk, headerOnly, truncated, noHeader)) {
            for (entry in listOf<(File) -> Unit>(
                { requireEngine().inspect(it) },
                { requireEngine().open(it).close() }
            )) {
                val failure = expectTyped(fixture.name, { entry(fixture) })
                assertTrue(
                    "${fixture.name} must be a typed document refusal, was $failure",
                    failure is PdfEngineError.MalformedDocument ||
                        failure is PdfEngineError.LimitExceeded ||
                        failure is PdfEngineError.UnsupportedFeature
                )
            }
            assertEquals(
                "a refused ${fixture.name} must not leave adapter staging",
                0,
                requireEngine().stagedPaths().size
            )
        }

        // The same adapter still works after all refusals: no parser state leaked.
        requireEngine().open(good).use { handle ->
            requireEngine().extractText(handle).use { cursor ->
                assertEquals(1, cursor.pageCount)
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-GOOD"))
            }
        }
    }

    @Test
    fun RepairableTruncatedContentStreamIsOpenedNotCrashed() {
        val truncatedContent = File(root, "truncated-content.pdf").apply {
            writeText(
                "%PDF-1.7\n" +
                    "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
                    "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n" +
                    "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                    "/Contents 4 0 R >>\nendobj\n" +
                    "4 0 obj\n<< /Length 100 >>\nstream\nBT (cut",
                latin
            )
        }

        // PDFBox repairs the missing endstream/xref inside the contained adapter; the
        // post-load gate still owns the caps and the page graph. This is the public-corpus
        // compatibility direction: repairable plain PDFs open, hostile loops do not.
        val inspection = requireEngine().inspect(truncatedContent)
        assertEquals(1, inspection.pageCount)
        requireEngine().open(truncatedContent).use { handle ->
            requireEngine().extractText(handle).use { assertEquals(1, it.pageCount) }
        }
    }

    @Test
    fun RefusesOverBudgetBeforeAllocating() {
        val good = digitalPdf("budget-good.pdf", 2, "W7B1-BUDGET")
        val caps = DigitalPdfCaps(
            maxInputBytes = 1_000_000,
            maxRenderPixels = 1_000,
            maxRenderSide = 100
        )
        engine?.close()
        engine = newEngine(caps)

        val oversized = File(root, "oversized.pdf").apply {
            writeBytes(good.readBytes() + ByteArray(1_200_000) { ' '.code.toByte() })
        }
        var parserEntries = 0
        requireEngine().beforeDelegateOpen = { parserEntries++ }
        val inputFailure = expectTyped("an over-budget input") {
            requireEngine().inspect(oversized)
        }
        assertTrue(inputFailure is PdfEngineError.LimitExceeded)
        assertEquals("no parser may run for an over-budget file", 0, parserEntries)

        val handle = requireEngine().open(good)
        try {
            var allocations = 0
            requireEngine().beforeBitmapAllocation = { _, _ -> allocations++ }
            val renderFailure = expectTyped("an over-budget render") {
                requireEngine().renderPage(handle, 0, 4000, 4000)
            }
            assertTrue(renderFailure is PdfEngineError.LimitExceeded)
            assertEquals("no bitmap may be allocated over the pixel cap", 0, allocations)
        } finally {
            handle.close()
        }
    }

    @Test
    fun CancelledParserCannotPublish() {
        val source = digitalPdf("cancel-source.pdf", 3, "W7B1-CANCEL")
        val destination = File(root, "cancel-output.pdf")
        val previous = "PREVIOUS GOOD BYTES"
        destination.writeText(previous, latin)
        val handle = requireEngine().open(source)
        try {
            requireEngine().beforeDelegateOperation = { requireEngine().cancel() }
            val failure = expectTyped("a cancelled page copy") {
                requireEngine().copyPages(handle, intArrayOf(0, 1), destination)
            }
            assertTrue("cancel is the typed refusal", failure is PdfEngineError.Cancelled)
            assertEquals("the destination is untouched", previous, destination.readText(latin))
            assertEquals("cancelled staging is deleted", 0, requireEngine().stagedPaths().size)
            assertTrue(requireEngine().isCancelled)
        } finally {
            handle.close()
        }
    }

    @Test
    fun CancelDuringPublishFsyncCannotPublish() {
        val source = digitalPdf("cancel-fsync.pdf", 3, "W7B1-CANCEL-FSYNC")
        val destination = File(root, "cancel-fsync-output.pdf")
        val previous = "PREVIOUS GOOD BYTES"
        destination.writeText(previous, latin)
        val handle = requireEngine().open(source)
        try {
            Durable.resetForTests()
            // Cancel during the publish fsync, not only at the earlier seam.
            Durable.beforeFileSync = { file ->
                if (file.name.startsWith("stage-")) requireEngine().cancel()
            }
            val failure = expectTyped("a cancelled page copy during fsync") {
                requireEngine().copyPages(handle, intArrayOf(0, 1), destination)
            }
            assertTrue("cancel is the typed refusal", failure is PdfEngineError.Cancelled)
            assertEquals(
                "a cancelled save must leave the previous file byte-identical",
                previous,
                destination.readText(latin)
            )
            assertEquals("cancelled staging is deleted", 0, requireEngine().stagedPaths().size)
        } finally {
            Durable.resetForTests()
            handle.close()
        }
    }

    @Test
    fun NoBouncyCastleOrNetworkInRelease() {
        val module = moduleRoot()
        val engineRoots = listOf(
            File(module, "src/main/java/com/scanwhirl/app/pdf/engine"),
            File(module, "src/main/java/com/scanwhirl/app/util/pdfengine")
        )
        val forbiddenImports = listOf(
            "import org.bouncycastle",
            "import com.tom_roush.pdfbox.pdmodel.encryption",
            "import java.net",
            "import android.net",
            "import okhttp",
            "import android.webkit"
        )
        val forbiddenCode = listOf(
            "BouncyCastleProvider",
            "Security.addProvider",
            "HttpURLConnection"
        )
        for (directory in engineRoots) {
            assertTrue("missing engine source directory $directory", directory.isDirectory)
            directory.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { source ->
                source.readLines().forEachIndexed { lineNumber, line ->
                    forbiddenImports.forEach { token ->
                        assertFalse(
                            "${source.name}:${lineNumber + 1} imports $token",
                            line.trimStart().startsWith(token)
                        )
                    }
                    forbiddenCode.forEach { token ->
                        assertFalse(
                            "${source.name}:${lineNumber + 1} uses $token",
                            line.contains(token)
                        )
                    }
                }
            }
        }

        val build = File(module, "build.gradle.kts").readText()
        for (artifact in listOf("bcprov-jdk15to18", "bcpkix-jdk15to18", "bcutil-jdk15to18")) {
            assertTrue(
                "build.gradle.kts must exclude $artifact from PDFBox",
                build.contains("""exclude(group = "org.bouncycastle", module = "$artifact")""")
            )
        }
        assertFalse(
            "the app must not depend on Bouncy Castle directly",
            Regex("""implementation\(\s*["']org\.bouncycastle""").containsMatchIn(build)
        )

        val proguard = File(module, "proguard-rules.pro").readText()
        assertTrue(
            "the BC warning must stay scoped",
            proguard.contains("-dontwarn org.bouncycastle.**")
        )
        assertFalse("no blanket -dontwarn **", proguard.contains("-dontwarn **"))

        val manifest = File(module, "src/main/AndroidManifest.xml").readText()
        assertTrue(
            "the engine service is declared in its own process",
            manifest.contains("android:name=\".util.pdfengine.PdfEngineService\"") &&
                manifest.contains("android:process=\":pdfengine\"")
        )
        assertTrue(
            "the engine service is not exported",
            Regex(
                "android:name=\"\\.util\\.pdfengine\\.PdfEngineService\"[\\s\\S]{0,200}?android:exported=\"false\""
            ).containsMatchIn(manifest)
        )
        for (permission in listOf("INTERNET", "ACCESS_NETWORK_STATE")) {
            assertTrue(
                "$permission must be stripped from the merged manifest",
                manifest.contains(
                    "android:name=\"android.permission.$permission\" tools:node=\"remove\""
                )
            )
        }
        val releaseGate = File(module.parentFile, "tools/release/check_release_manifest.py").readText()
        for (permission in listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE")) {
            assertTrue(
                "the release manifest gate must reject $permission",
                releaseGate.contains(permission)
            )
        }

        assertTrue(
            "the adapter must not expose a password-writing operation",
            DigitalPdfEngine::class.java.methods.none { it.name.contains("Encrypt", ignoreCase = true) }
        )
        val adapter = File(
            module,
            "src/main/java/com/scanwhirl/app/util/pdfengine/PdfBoxDigitalEngine.kt"
        ).readText()
        assertFalse("the adapter must not call PdfEncryptor", adapter.contains("PdfEncryptor"))
        assertFalse("the adapter must not implement saveEncrypted", adapter.contains("saveEncrypted"))
    }

    @Test
    fun JcaRoundTripDigitalClassicXref() {
        val password = "W7b1-Digital-Pass"
        val source = digitalPdf("jca-source.pdf", 2, "W7B1-JCA")
        val sourceRaw = raw(source)
        assertTrue("the fixture uses a classic xref table", sourceRaw.contains("\nxref"))
        assertTrue("the fixture has a classic trailer", sourceRaw.contains("trailer"))
        assertFalse("the fixture is not an object-stream PDF", sourceRaw.contains("/ObjStm"))

        val encrypted = File(root, "jca-encrypted.pdf")
        PdfEncryptor.encrypt(source, encrypted, password)
        assertFalse(
            "the protected bytes do not contain the page text",
            raw(encrypted).contains("W7B1-JCA")
        )

        val decrypted = PdfDecryptor.decrypt(encrypted.readBytes(), password)
        val decryptedFile = File(root, "jca-decrypted.pdf").apply { writeBytes(decrypted) }
        assertTrue(
            "the JCA decryptor returns the original text",
            oracleText(decryptedFile).contains("W7B1-JCA")
        )

        expectWrongPassword("the JCA decryptor") {
            PdfDecryptor.decrypt(encrypted.readBytes(), "wrong-password")
        }
        requireEngine().open(encrypted, password).use { handle ->
            assertEquals(2, handle.pageCount)
            assertTrue(handle.sourceWasEncrypted)
            assertFalse("the app-generated user credential cannot copy text", handle.permissions.canExtract)
            val forbidden = expectTyped("extracting from the restricted encrypted handle") {
                requireEngine().extractText(handle).close()
            }
            assertTrue(forbidden is PdfEngineError.UnsupportedFeature)
        }
        // Preserve the adapter's original page-text parity assertions, but run them on
        // the explicit app-JCA decrypted fixture rather than bypassing its /P bits.
        requireEngine().open(decryptedFile).use { handle ->
            requireEngine().extractText(handle).use { cursor ->
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-JCA page 1"))
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-JCA page 2"))
                assertEquals(null, cursor.next())
            }
        }
        val wrong = expectTyped("the adapter with a wrong password") {
            requireEngine().open(encrypted, "wrong-password").close()
        }
        assertTrue("the adapter maps a wrong password to InvalidPassword", wrong is PdfEngineError.InvalidPassword)
        val missing = expectTyped("the adapter without a password") {
            requireEngine().open(encrypted).close()
        }
        assertTrue("a protected PDF without its password is InvalidPassword", missing is PdfEngineError.InvalidPassword)

        val openBytes = password.toByteArray(Charsets.UTF_8)
        requireEngine().openBytes(encrypted, openBytes).close()
        assertTrue("the service boundary wipes the open password bytes", openBytes.all { it == 0.toByte() })
        val inspectBytes = password.toByteArray(Charsets.UTF_8)
        requireEngine().inspectBytes(encrypted, inspectBytes)
        assertTrue("the service boundary wipes the inspect password bytes", inspectBytes.all { it == 0.toByte() })
    }

    @Test
    fun RepairableStartxrefOpensThroughTheLenientFastPath() {
        val good = digitalPdf("repair-source.pdf", 1, "W7B1-REPAIR")
        val text = raw(good)
        val marker = Regex("startxref\\s+(\\d+)").findAll(text).last()
        val shifted = text.replaceRange(
            marker.range,
            "startxref\n${marker.groupValues[1].toInt() + 5}"
        )
        val broken = File(root, "repair-broken.pdf").apply { writeText(shifted, latin) }

        val strict = runCatching { PdfDecryptor.decrypt(broken.readBytes(), "") }
        assertTrue("the strict fast path must miss, not accept, this layout", strict.isFailure)

        val inspection = requireEngine().inspect(broken)
        assertEquals(1, inspection.pageCount)
        assertFalse("a repaired plain PDF is not reported as encrypted", inspection.sourceWasEncrypted)
        requireEngine().open(broken).use { handle ->
            assertEquals(
                "a plain repaired PDF keeps its source as the handle",
                broken.canonicalPath,
                handle.file?.canonicalPath
            )
            requireEngine().extractText(handle).use { cursor ->
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-REPAIR"))
                assertEquals(null, cursor.next())
            }
        }
    }

    @Test
    fun PlainEncryptTokensInCommentsAreNotProtectionEvidence() {
        val source = digitalPdf("plain-encrypt-decoy.pdf", 1, "W7B1-PLAIN-DECOY")
        val original = raw(source)
        val eof = original.lastIndexOf("%%EOF")
        assertTrue("the plain fixture has an EOF marker", eof > 0)
        val decoy = original.substring(0, eof) +
            "% /Encrypt 9 0 R << /Filter /Standard /O <00> /U <00> /P 0 >>\n" +
            original.substring(eof)
        val file = File(root, "plain-encrypt-decoy-comment.pdf").apply { writeText(decoy, latin) }

        val probe = PdfBoxEngine(
            ApplicationProvider.getApplicationContext(),
            File(root, "probe-decoy"),
            enforceWorkerThread = false
        )
        try {
            assertFalse(
                "a commented /Encrypt and dictionary shape are not structural protection evidence",
                probe.protectionEvidenceForTests(file.readBytes())
            )
        } finally {
            probe.close()
        }
        val inspection = requireEngine().inspect(file)
        assertFalse("a plain decoy is not reported as encrypted", inspection.sourceWasEncrypted)
        requireEngine().open(file).use { handle ->
            assertFalse("the decoy opens as plain", handle.sourceWasEncrypted)
            requireEngine().extractText(handle).use { cursor ->
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-PLAIN-DECOY"))
            }
        }
    }

    @Test
    fun StandardHandlerCoversCompressedEncryptedLayoutsAndPermissions() {
        val source = digitalPdf("compressed-protected-source.pdf", 1, "W7B1-COMPRESSED-PROTECTED")
        val compressed = File(root, "compressed-protected.pdf")
        Loader.loadPDF(source).use { doc ->
            val access = org.apache.pdfbox.pdmodel.encryption.AccessPermission().apply {
                setCanExtractContent(false)
                setCanModify(false)
                setCanPrint(false)
            }
            val policy = org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                "owner-password",
                "user-password",
                access
            )
            policy.encryptionKeyLength = 256
            doc.protect(policy)
            doc.save(
                compressed,
                org.apache.pdfbox.pdfwriter.compress.CompressParameters.DEFAULT_COMPRESSION
            )
        }
        assertTrue("the fixture uses an xref stream", raw(compressed).contains("/XRef"))

        requireEngine().open(compressed, "user-password").use { handle ->
            assertTrue("the source was encrypted", handle.sourceWasEncrypted)
            assertFalse("user extraction is restricted", handle.permissions.canExtract)
            assertFalse("user printing is restricted", handle.permissions.canPrint)
            assertFalse("user editing is restricted", handle.permissions.canModify)
            val extract = expectTyped("restricted extraction") {
                requireEngine().extractText(handle)
            }
            assertTrue("extraction is a typed permission refusal", extract is PdfEngineError.UnsupportedFeature)
            val save = expectTyped("restricted save") {
                requireEngine().saveFull(handle, File(root, "should-not-exist.pdf"))
            }
            assertTrue("save is a typed permission refusal", save is PdfEngineError.UnsupportedFeature)
        }
        requireEngine().open(compressed, "owner-password").use { handle ->
            assertTrue("owner has all permissions", handle.permissions.owner)
            requireEngine().extractText(handle).use { cursor ->
                assertEquals(1, cursor.pageCount)
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-COMPRESSED-PROTECTED"))
            }
        }
    }

    @Test
    fun TrailerRepairCannotForgetOriginalEncryption() {
        val source = digitalPdf("lost-trailer-source.pdf", 1, "W7B1-PROTECTED")
        val encrypted = File(root, "lost-trailer-encrypted.pdf")
        val password = "fictional-trailer-password"
        PdfEncryptor.encrypt(source, encrypted, password)
        val original = raw(encrypted)
        val xref = original.lastIndexOf("\nxref\n")
        assertTrue("the encrypted fixture has a classic xref", xref > 0)
        assertTrue("the intact trailer carries protection", original.substring(xref).contains("/Encrypt"))
        requireEngine().open(encrypted, password).use { assertTrue(it.sourceWasEncrypted) }

        val damaged = listOf(
            // Repair must rediscover the catalog: neither a usable xref nor trailer survives,
            // but the objects (including the detached Standard handler) are unchanged.
            original.substring(0, xref),
            // Keep the original protection entry, including PDF name escaping, in an unusable trailer.
            original.substring(0, xref) + original.substringAfter("\ntrailer\n")
                .substringBefore("startxref").replace("/Encrypt ", "/#45ncrypt ").let { "\ntrailxr\n$it" }
        )
        val before = appFiles("swpdf-private-").map { it.name }.toSet()
        for ((index, bytes) in damaged.withIndex()) {
            val broken = File(root, "lost-trailer-$index.pdf").apply { writeText(bytes, latin) }
            val probe = PdfBoxEngine(
                ApplicationProvider.getApplicationContext(),
                File(root, "probe-$index"),
                enforceWorkerThread = false
            )
            try {
                val evidenceBytes = broken.readBytes()
                assertTrue(
                    "the detached Standard dictionary is structural evidence (probe=" +
                        probe.encryptionProbeName(evidenceBytes) + ")",
                    probe.protectionEvidenceForTests(evidenceBytes)
                )
            } finally {
                probe.close()
            }
            for (credential in listOf(null, password)) {
                val open = expectTyped("the damaged encrypted source") {
                    requireEngine().open(broken, credential).close()
                }
                assertTrue("unverifiable protection is typed: $open", open is PdfEngineError.UnsupportedFeature)
                val inspect = expectTyped("the damaged encrypted inspection") {
                    requireEngine().inspect(broken, credential)
                }
                assertTrue("inspection cannot report this as plain", inspect is PdfEngineError.UnsupportedFeature)
            }
        }
        assertEquals("no plaintext residue after refusal", before, appFiles("swpdf-private-").map { it.name }.toSet())
        requireEngine().open(source).use { assertFalse(it.sourceWasEncrypted) }
    }

    @Test
    fun CompressedXrefStreamOpensThroughTheLenientFastPath() {
        val classic = digitalPdf("xref-source.pdf", 1, "W7B1-XREFSTREAM")
        val compressed = File(root, "xref-stream.pdf")
        Loader.loadPDF(classic).use { doc ->
            doc.save(
                compressed,
                org.apache.pdfbox.pdfwriter.compress.CompressParameters.DEFAULT_COMPRESSION
            )
        }
        assertTrue("the fixture uses an xref stream", raw(compressed).contains("/XRef"))

        val strict = runCatching { PdfDecryptor.decrypt(compressed.readBytes(), "") }
        assertTrue("the strict fast path cannot rewrite an xref stream", strict.isFailure)

        val inspection = requireEngine().inspect(compressed)
        assertEquals(1, inspection.pageCount)
        assertFalse("a plain xref-stream PDF is not reported as encrypted", inspection.sourceWasEncrypted)
        requireEngine().open(compressed).use { handle ->
            assertEquals(
                "a plain xref-stream PDF keeps its source as the handle",
                compressed.canonicalPath,
                handle.file?.canonicalPath
            )
            requireEngine().extractText(handle).use { cursor ->
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-XREFSTREAM"))
                assertEquals(null, cursor.next())
            }
        }
    }

    @Test
    fun PublicKeyFilterIsUnsupportedNotMalformed() {
        val good = digitalPdf("pubsec-source.pdf", 1, "W7B1-PUBSEC")
        val text = raw(good)
        val marker = Regex("startxref\\s+(\\d+)").findAll(text).last()
        val shifted = text.replaceRange(
            marker.range,
            "startxref\n${marker.groupValues[1].toInt() + 5}"
        ) + "\n% /Adobe.PubSec\n"
        val file = File(root, "pubsec.pdf").apply { writeText(shifted, latin) }

        val failure = expectTyped("a certificate-protected PDF") {
            requireEngine().open(file).close()
        }
        assertTrue(
            "public-key security is UnsupportedFeature, was $failure",
            failure is PdfEngineError.UnsupportedFeature
        )
    }

    // ------------------------------------------------------- round-2 regression proofs

    @Test
    fun EncryptedInspectAndOpenLeaveNoPlaintextTemp() {
        val source = digitalPdf("private.pdf", 1, "W7B1-PRIVATE")
        val encrypted = File(root, "private-enc.pdf")
        PdfEncryptor.encrypt(source, encrypted, "w7b1-private")
        val before = appFiles("swpdf-private-").map { it.name }.toSet()

        val inspection = requireEngine().inspect(encrypted, "w7b1-private")
        assertTrue("inspection reports the source was protected", inspection.sourceWasEncrypted)
        assertEquals(
            "inspect must delete its decrypted temp immediately",
            before,
            appFiles("swpdf-private-").map { it.name }.toSet()
        )

        val handle = requireEngine().open(encrypted, "w7b1-private")
        val working = handle.workingFile
        assertEquals("opening exposes only the original encrypted file", encrypted.canonicalPath, handle.file?.canonicalPath)
        assertNotEquals("a protected source is decrypted to a private temp", encrypted.canonicalPath, working.canonicalPath)
        assertTrue("the decrypted temp exists while its handle is open", working.exists())
        handle.close()
        assertFalse("closing the handle deletes the decrypted temp", working.exists())
        assertEquals(
            "no decrypted temp survives the handle",
            before,
            appFiles("swpdf-private-").map { it.name }.toSet()
        )
    }

    @Test
    fun BeginEditFailureLeavesNoWorkingCopy() {
        val corrupt = File(root, "corrupt.pdf").apply {
            writeText("%PDF-1.7\n1 0 obj\n<< not a page tree\n", latin)
        }
        val handle = DigitalPdfHandle(corrupt, 1, writable = false, owned = false)
        val before = requireEngine().stagedPaths().size
        val failure = expectTyped("a failed beginEdit") { requireEngine().beginEdit(handle) }
        assertTrue(
            "a failed working copy is a typed document refusal: $failure",
            failure is PdfEngineError.MalformedDocument || failure is PdfEngineError.LimitExceeded
        )
        assertEquals("the failed working copy is deleted", before, requireEngine().stagedPaths().size)
    }

    @Test
    fun ReadOnlyHandleCannotOverwriteItsSource() {
        val source = digitalPdf("read-only.pdf", 1, "W7B1-READONLY")
        val bytes = source.readBytes()
        val handle = requireEngine().open(source)
        try {
            val saveFailure = expectTyped("saveFull over the source") {
                requireEngine().saveFull(handle, source)
            }
            assertTrue("same-path save is refused", saveFailure is PdfEngineError.UnsupportedFeature)
            val copyFailure = expectTyped("copyPages over the source") {
                requireEngine().copyPages(handle, intArrayOf(0), source)
            }
            assertTrue("same-path copy is refused", copyFailure is PdfEngineError.UnsupportedFeature)
            assertArrayEquals("the source bytes are untouched", bytes, source.readBytes())
        } finally {
            handle.close()
        }
    }

    @Test
    fun FreeSpaceRefusalHappensBeforeStaging() {
        val source = digitalPdf("free-space.pdf", 1, "W7B1-SPACE")
        val destination = File(root, "no-space.pdf")
        val handle = requireEngine().open(source)
        try {
            requireEngine().freeSpaceProbe = { 0L }
            val failure = expectTyped("a no-space save") {
                requireEngine().copyPages(handle, intArrayOf(0), destination)
            }
            assertTrue("no-space is a typed budget refusal", failure is PdfEngineError.LimitExceeded)
            assertFalse(destination.exists())
            assertEquals("no staging exists before the refusal", 0, requireEngine().stagedPaths().size)
        } finally {
            handle.close()
        }
    }

    @Test
    fun InspectPagesReportsMediaCropAndRotation() {
        val file = File(root, "geometry.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(612f, 792f))
            doc.addPage(page)
            page.cropBox = PDRectangle(10f, 20f, 300f, 400f)
            page.rotation = 90
            doc.save(file)
        }
        requireEngine().open(file).use { handle ->
            val info = requireEngine().inspectPages(handle).single()
            assertEquals(0, info.index)
            assertEquals(10f, info.cropBox.x, 0.01f)
            assertEquals(20f, info.cropBox.y, 0.01f)
            assertEquals(300f, info.cropBox.width, 0.01f)
            assertEquals(400f, info.cropBox.height, 0.01f)
            assertEquals(612f, info.mediaBox.width, 0.01f)
            assertEquals(792f, info.mediaBox.height, 0.01f)
            assertEquals(90, info.rotation)
            assertEquals("a rotated page reports display width", 400f, info.widthPoints, 0.01f)
            assertEquals("a rotated page reports display height", 300f, info.heightPoints, 0.01f)
        }
    }

    @Test
    fun FeatureReadFailureMapsToMalformedDocument() {
        val failure = expectTyped("a broken feature read") {
            requireEngine().featureForTests("test feature") {
                throw IOException("fictional broken name tree")
            }
        }
        assertTrue("a broken feature read is not reported absent", failure is PdfEngineError.MalformedDocument)
    }

    @Test
    fun TextOnPageNineIsFound() {
        val file = digitalPdfTextOn("text-nine.pdf", 10, 9, "W7B1-PAGE-NINE")
        val inspection = requireEngine().inspect(file)
        assertTrue("hasText scans all pages, not only the first eight", inspection.hasText)
    }

    @Test
    fun JavaScriptFeatureIsReported() {
        val file = File(root, "scripted.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.documentCatalog.openAction = PDActionJavaScript("app.alert('fictional')")
            doc.save(file)
        }
        assertTrue("a JavaScript open action is reported", requireEngine().inspect(file).hasJavaScript)
    }

    @Test
    fun AnnotationJavaScriptIsReported() {
        val file = File(root, "annotated-script.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val annotation = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink().apply {
                rectangle = PDRectangle(40f, 40f, 200f, 20f)
                action = PDActionJavaScript("app.alert('fictional annotation')")
            }
            page.annotations = listOf(annotation)
            doc.save(file)
        }
        assertTrue(
            "a JavaScript action on an annotation is reported",
            requireEngine().inspect(file).hasJavaScript
        )
    }

    @Test
    fun DanglingFormAndJavaScriptKeysAreNotReportedAbsent() {
        val source = digitalPdf("dangling-keys.pdf", 1, "W7B1-DANGLING")
        val mutated = raw(source).replace(
            "/Type /Catalog",
            "/Type /Catalog /AcroForm 98 0 R /Names << /JavaScript 99 0 R >>"
        )
        source.writeText(mutated, latin)
        val outcome: Any = try {
            requireEngine().inspect(source)
        } catch (e: PdfEngineError) {
            e
        }
        when (outcome) {
            is PdfInspection -> {
                assertTrue("a present-but-dangling /AcroForm key is not absent", outcome.hasAcroForm)
                assertTrue("a present-but-dangling /JavaScript key is not absent", outcome.hasJavaScript)
            }
            is PdfEngineError -> assertTrue(
                "a malformed catalog is a typed refusal: $outcome",
                outcome is PdfEngineError.MalformedDocument ||
                    outcome is PdfEngineError.UnsupportedFeature ||
                    outcome is PdfEngineError.LimitExceeded
            )
            else -> throw AssertionError("unexpected inspection outcome $outcome")
        }
    }

    @Test
    fun MainThreadGuardRefusesProductionCalls() {
        val source = digitalPdf("guard.pdf", 1, "W7B1-GUARD")
        val strict = PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            DigitalPdfGate(),
            File(root, "strict-work"),
            enforceWorkerThread = true
        )
        try {
            val failure = try {
                strict.open(source)
                null
            } catch (e: IllegalStateException) {
                e
            }
            assertTrue("the production main-thread guard fires", failure != null)
        } finally {
            strict.close()
        }
    }

    @Test
    fun DelegateOutputSyncFailureIsTypedIo() {
        val source = digitalPdf("delegate-io.pdf", 1, "W7B1-DELEGATE-IO")
        val handle = requireEngine().open(source)
        val destination = File(root, "delegate-io-out.pdf")
        try {
            Durable.resetForTests()
            Durable.beforeFileSync = { throw IOException("fictional disk full") }
            val failure = expectTyped("a delegate output sync failure") {
                requireEngine().copyPages(handle, intArrayOf(0), destination)
            }
            assertTrue("a delegate write failure is Io: $failure", failure is PdfEngineError.Io)
            assertFalse(destination.exists())
        } finally {
            Durable.resetForTests()
            handle.close()
        }
    }

    @Test
    fun OutputIoFailureIsTypedIo() {
        val source = digitalPdf("io.pdf", 1, "W7B1-IO")
        val handle = requireEngine().open(source)
        try {
            Durable.resetForTests()
            Durable.renameSeam = { _, _ -> false }
            val failure = expectTyped("a failed publish") {
                requireEngine().saveFull(handle, File(root, "io-output.pdf"))
            }
            assertTrue("an output I/O failure is Io, not Malformed: $failure", failure is PdfEngineError.Io)
            assertFalse(File(root, "io-output.pdf").exists())
        } finally {
            Durable.resetForTests()
            handle.close()
        }
    }

    @Test
    fun SplitIsRefusedUntilW7b4() {
        val source = digitalPdf("split-source.pdf", 2, "W7B1-SPLIT")
        val directory = File(root, "split-out").apply { mkdirs() }
        val handle = requireEngine().open(source)
        try {
            val failure = expectTyped("a split request") {
                requireEngine().split(handle, listOf(0..0, 1..1), directory)
            }
            assertTrue("split is an explicit capability refusal: $failure", failure is PdfEngineError.UnsupportedFeature)
            assertEquals("no split part is staged", 0, directory.listFiles()?.size ?: 0)
            assertEquals("no adapter staging", 0, requireEngine().stagedPaths().size)
        } finally {
            handle.close()
        }
    }

    @Test
    fun ImageXObjectOverBitmapBudgetIsRefused() {
        val png = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val file = File(root, "huge-image.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val image = PDImageXObject.createFromByteArray(doc, png, "pixel.png")
            image.cosObject.setInt(COSName.WIDTH, 100_000)
            image.cosObject.setInt(COSName.HEIGHT, 100_000)
            page.resources = PDResources().apply {
                put(COSName.getPDFName("Im"), image)
            }
            PDPageContentStream(doc, page).use { stream ->
                stream.drawImage(image, 0f, 0f, 100f, 100f)
            }
            doc.save(file)
        }
        val failure = expectTyped("a huge declared image") { requireEngine().open(file) }
        assertTrue("the image pixel cap refuses before render: $failure", failure is PdfEngineError.LimitExceeded)
    }

    @Test
    fun LyingPageCountUsesTheActualTree() {
        val source = digitalPdf("count-lie-source.pdf", 2, "W7B1-COUNT")
        val text = raw(source)
        assertTrue("the fixture has a two-page /Count", text.contains("/Count 2"))
        val lying = File(root, "count-lie.pdf").apply {
            writeText(text.replace("/Count 2", "/Count 1"), latin)
        }

        // Real-world repair cases carry a stale /Count. The actual, bounded tree walk is
        // the authority; a declared count can neither hide nor inflate the page budget.
        requireEngine().open(lying).use { handle ->
            assertEquals(2, handle.pageCount)
        }
    }

    @Test
    fun HugeTextResultIsRefused() {
        val caps = DigitalPdfCaps(maxTextBytes = 300_000, maxTextPageBytes = 250_000)
        engine?.close()
        engine = newEngine(caps)
        val long = "W".repeat(200_000)
        val file = File(root, "huge-text.pdf")
        PDDocument().use { doc ->
            repeat(2) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 10f)
                    cs.newLineAtOffset(20f, 700f)
                    cs.showText(long)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        val handle = requireEngine().open(file)
        try {
            val failure = expectTyped("a huge text result") { requireEngine().extractText(handle) }
            assertTrue("the text budget is a typed refusal: $failure", failure is PdfEngineError.LimitExceeded)
        } finally {
            handle.close()
        }
    }

    @Test
    fun DecodedContentOverTextBudgetIsRefusedBeforeStripping() {
        val caps = DigitalPdfCaps(maxTextContentBytes = 512)
        engine?.close()
        engine = newEngine(caps)
        val file = File(root, "content-budget.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 10f)
                cs.newLineAtOffset(20f, 700f)
                repeat(20) {
                    cs.showText("W7B1-CONTENT-" + "x".repeat(100))
                    cs.newLineAtOffset(0f, -12f)
                }
                cs.endText()
            }
            doc.save(file)
        }

        val inspectFailure = expectTyped("inspect over the decoded-content budget") {
            requireEngine().inspect(file)
        }
        assertTrue(
            "the decoded-content cap is a typed refusal: $inspectFailure",
            inspectFailure is PdfEngineError.LimitExceeded
        )
        requireEngine().open(file).use { handle ->
            val failure = expectTyped("text over the decoded-content budget") {
                requireEngine().extractText(handle)
            }
            assertTrue(
                "the decoded-content cap is a typed refusal: $failure",
                failure is PdfEngineError.LimitExceeded
            )
            assertTrue(
                "the refusal names the content budget: ${failure.message}",
                failure.message.orEmpty().contains("text content")
            )
        }
    }

    @Test
    fun TextFileWriteAndReadEnforceTheSameBudget() {
        val caps = DigitalPdfCaps(maxTextBytes = 1_000, maxTextPageBytes = 600)
        val file = File(root, "text-budget.bin")
        val writeFailure = expectTyped("an over-page text write") {
            PdfTextFile.write(file, listOf(PdfTextPage(0, "A".repeat(700))), caps)
        }
        assertTrue(writeFailure is PdfEngineError.LimitExceeded)

        DataOutputStream(file.outputStream()).use { out ->
            out.writeInt(1)
            out.writeInt(0)
            out.writeInt(700)
            out.writeInt(700)
        }
        val readFailure = expectTyped("an over-page text read") {
            PdfTextCursor(file, caps).close()
        }
        assertTrue(readFailure is PdfEngineError.LimitExceeded)

        val huge = File(root, "text-huge.bin")
        RandomAccessFile(huge, "rw").use {
            it.setLength(caps.maxTextBytes + 16L * 1024 * 1024 + 1L)
        }
        val hugeFailure = expectTyped("an oversized text file") {
            PdfTextCursor(huge, caps).close()
        }
        assertTrue(hugeFailure is PdfEngineError.LimitExceeded)
    }

    @Test
    fun ResetCancellationAllowsTheNextOperation() {
        val source = digitalPdf("reset-cancel.pdf", 1, "W7B1-RESET")
        val failure = expectTyped("a cancelled engine") {
            requireEngine().cancel()
            requireEngine().open(source)
        }
        assertTrue(failure is PdfEngineError.Cancelled)
        requireEngine().resetCancellation()
        requireEngine().open(source).use { handle ->
            assertEquals(1, handle.pageCount)
        }
    }

    @Test
    fun ConcurrentAdaptersDoNotDeleteEachOther() {
        val source = digitalPdf("concurrent.pdf", 1, "W7B1-CONCURRENT")
        val start = java.util.concurrent.CountDownLatch(1)
        val firstRef = java.util.concurrent.atomic.AtomicReference<PdfBoxDigitalEngine>()
        val secondRef = java.util.concurrent.atomic.AtomicReference<PdfBoxDigitalEngine>()
        val firstThread = Thread {
            start.await()
            firstRef.set(newEngine())
        }
        val secondThread = Thread {
            start.await()
            secondRef.set(newEngine())
        }
        firstThread.start()
        secondThread.start()
        start.countDown()
        firstThread.join()
        secondThread.join()
        val first = firstRef.get() ?: throw AssertionError("first adapter did not construct")
        val second = secondRef.get() ?: throw AssertionError("second adapter did not construct")
        try {
            first.open(source).use { handle ->
                first.extractText(handle).use { assertEquals(1, it.pageCount) }
            }
            second.open(source).use { handle ->
                second.extractText(handle).use { assertEquals(1, it.pageCount) }
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun DeadAdapterStagingIsSwept() {
        val filesDir = ApplicationProvider.getApplicationContext<Context>().filesDir
        val dead = File(filesDir, "pdf-engine-adapter-main-999999-1").apply { mkdirs() }
        File(dead, "stage-1-dead.pdf").writeBytes(byteArrayOf(1, 2, 3))
        val legacy = File(filesDir, "swpdf-adapter-999999-1-dead.pdf").apply {
            writeBytes(byteArrayOf(4, 5))
        }
        val fresh = PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            DigitalPdfGate(),
            File(root, "sweep-work"),
            enforceWorkerThread = false
        )
        try {
            assertFalse("a dead process's adapter directory is swept", dead.exists())
            assertFalse("old root staging is swept", legacy.exists())
        } finally {
            fresh.close()
        }
    }
}
