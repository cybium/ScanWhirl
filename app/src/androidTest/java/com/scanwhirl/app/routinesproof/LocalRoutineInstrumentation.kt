package com.scanwhirl.app.routinesproof

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import com.scanwhirl.app.BuildConfig
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.OcrStore
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.OcrEngine
import com.scanwhirl.app.util.OcrLanguage
import com.scanwhirl.app.util.OcrLanguageSettings
import com.scanwhirl.app.util.PdfProtection
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Synthetic witness, not an app entry point, ordinary-document authorization API or UI test. */
class LocalRoutineInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        super.onStart()
        val status = Bundle()
        var stage = "environment"
        var failed: String? = null
        var sandbox: File? = null
        try {
            val target = targetContext
            check(BuildConfig.TEST_BUILD && target.packageName == "com.scanwhirl.app.test")
            check(target.checkSelfPermission(android.Manifest.permission.INTERNET) ==
                PackageManager.PERMISSION_DENIED)
            check(Settings.Global.getInt(target.contentResolver, Settings.Global.AIRPLANE_MODE_ON) == 1)
            val noBackup = target.noBackupFilesDir.canonicalFile
            val dir = File(noBackup, "routine-fictional-" + UUID.randomUUID())
            check(dir.parentFile == noBackup && dir.mkdir())
            sandbox = dir

            // Separate repository root prevents app cold-start indexing from racing fixture sidecars.
            val fixtureRepo = ScanRepository(object : ContextWrapper(target) {
                override fun getFilesDir(): File = dir
            })
            val store = OcrStore(File(dir, "documents"), enforceLiveDocument = true)
            val globalScript = OcrLanguageSettings.get(target)
            check(globalScript == OcrLanguage.ENGLISH)

            runBlocking {
                withTimeout(120_000L) {
                    stage = "seed-ordinary-sources"
                    val first = seed(fixtureRepo, dir, "Fictional garden", "BAMBOO GARDEN", "कमल नगर")
                    val second = seed(fixtureRepo, dir, "Fictional harbour", "MAPLE RIVER", "सूरज पर्वत")
                    check(first.id != second.id)
                    check(store.putTexts(first.id, mapOf(first.pageFiles.single().name to "FICTIONAL CORRECTION ONE")))
                    check(store.putTexts(second.id, mapOf(second.pageFiles.single().name to "FICTIONAL CORRECTION TWO")))
                    val correctionA = store.readText(first.id)
                    val correctionB = store.readText(second.id)
                    check(correctionA.values.single() == "FICTIONAL CORRECTION ONE")
                    check(correctionB.values.single() == "FICTIONAL CORRECTION TWO")
                    stage = "snapshot-ordinary-source-tree"
                    for (doc in listOf(first, second)) {
                        val pending = File(doc.pdfFile.parentFile, "ocr_pending")
                        check(pending.isFile && pending.length() == 0L)
                    }
                    val originalTree = fingerprintTree(dir)
                    check(first.pageFiles.single().length() > 0)
                    check(digest(first.pageFiles.single().readBytes()) != digest(second.pageFiles.single().readBytes()))

                    // Deliberate script selection and recipe reuse; only the settings enum is carried forward.
                    val allowedIds = setOf(first.id, second.id)
                    val proof = ReadOnlyWitness(fixtureRepo, File(dir, "documents"), allowedIds)
                    stage = "recognize-hindi-first"
                    val beforeSave = proof.read(first, OcrLanguage.HINDI)
                    check("कमल" in beforeSave && "सूरज" !in beforeSave)
                    val recipe = Recipe(OcrLanguage.HINDI)
                    stage = "recognize-hindi-repeat"
                    val repeated = proof.read(second, recipe.script)
                    check("सूरज" in repeated && "कमल" !in repeated)
                    stage = "recognize-bundled-latin"
                    check(hasPhrase(proof.read(first, OcrLanguage.ENGLISH), "BAMBOO GARDEN"))
                    check(hasPhrase(proof.read(second, OcrLanguage.ENGLISH), "MAPLE RIVER"))
                    stage = "checked-stale-source"
                    val stale = try {
                        proof.read(first.copy(revision = first.revision + 1), recipe.script)
                        false
                    } catch (_: SourceChanged) {
                        true
                    }
                    check(stale)
                    stage = "retention-and-settings"
                    check(fingerprintTree(dir) == originalTree)
                    check(store.readText(first.id) == correctionA && store.readText(second.id) == correctionB)
                    check(fixtureRepo.listDocuments().map { it.id }.toSet() == allowedIds)
                    check(OcrLanguageSettings.get(target) == globalScript)
                    check(Settings.Global.getInt(target.contentResolver, Settings.Global.AIRPLANE_MODE_ON) == 1)
                }
            }
        } catch (failure: Throwable) {
            failed = failure.javaClass.simpleName.take(80)
        } finally {
            val dir = sandbox
            if (dir != null && (!dir.deleteRecursively() || dir.exists())) {
                if (failed == null) stage = "cleanup"
                failed = "FixtureCleanupFailed"
            }
        }
        if (failed == null) {
            status.putString("result", "offline_read_only_ocr")
            status.putInt("fictional_documents", 2)
            status.putInt("hindi_reads", 2)
            status.putInt("latin_reads", 2)
            status.putBoolean("originals_corrections_and_global_script_unchanged", true)
            status.putBoolean("stale_refused", true)
            finish(Activity.RESULT_OK, status)
        } else {
            status.putString("stage", stage)
            status.putString("failure_class", failed)
            finish(Activity.RESULT_CANCELED, status)
        }
    }

    private data class Recipe(val script: OcrLanguage)
    private class SourceChanged : IllegalStateException()

    /**
     * Only exact generated IDs in the sandbox are accepted. This is NOT Library-wide permission.
     * It intentionally contains no write/export/display path and retains no recognized text.
     */
    private class ReadOnlyWitness(
        private val repo: ScanRepository, private val root: File, private val allowedIds: Set<String>
    ) {
        suspend fun read(chosen: ScanDocument, script: OcrLanguage): String {
            val first = checkedPage(chosen)
            val encoded = boundedRead(first)
            try {
                val before = digest(encoded)
                val text = OcrEngine.withRecognizerSession { OcrEngine.recognizeBytes(encoded, script) }
                val samePage = checkedPage(chosen)
                if (samePage != first) throw SourceChanged()
                val recheck = boundedRead(samePage)
                try {
                    if (digest(recheck) != before) throw SourceChanged()
                } finally {
                    recheck.fill(0)
                }
                return text
            } finally {
                encoded.fill(0)
            }
        }

        private fun checkedPage(chosen: ScanDocument): File {
            if (chosen.id !in allowedIds || chosen.revision <= 0L || root.canonicalFile != root) throw SourceChanged()
            val expectedDir = File(root, chosen.id)
            val current = repo.getDocument(chosen.id) ?: throw SourceChanged()
            if (current.id != chosen.id || current.revision != chosen.revision ||
                current.contentKind != ContentKind.RASTER || current.isLocked || current.isVaulted ||
                current.pdfFile.parentFile != expectedDir || current.pdfFile.canonicalFile != current.pdfFile ||
                expectedDir.canonicalFile != expectedDir || current.pageCount != 1 ||
                current.pageFiles.map { it.name } != chosen.pageFiles.map { it.name } ||
                repo.protectionState(chosen.id) != PdfProtection.State.NONE) throw SourceChanged()
            val page = current.pageFiles.single()
            if (page.parentFile != expectedDir || page.canonicalFile != page || !page.isFile) throw SourceChanged()
            return page
        }
    }

    private companion object {
        val WS = Regex("\\s+")
        fun hasPhrase(text: String, phrase: String): Boolean =
            phrase in text.uppercase(java.util.Locale.ROOT).replace(WS, " ")

        suspend fun seed(repo: ScanRepository, dir: File, title: String, latin: String, hindi: String): ScanDocument {
            val source = File(dir, "source-" + UUID.randomUUID() + ".png")
            val bitmap = Bitmap.createBitmap(1440, 760, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    textSize = 102f
                }
                canvas.drawText(hindi, 102f, 212f, ink)
                canvas.drawText(latin, 102f, 454f, ink)
                source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val saved = repo.saveScan(listOf(Uri.fromFile(source)), null, title)
            check(saved.name == title && saved.pageCount == 1 && source.delete())
            check(saved.pdfFile.isFile && saved.pdfFile.length() > 0L)
            return repo.getDocument(saved.id) ?: error("Fixture document was not published")
        }

        fun boundedRead(file: File, allowEmpty: Boolean = false): ByteArray {
            val size = file.length()
            if (!file.isFile || size > 8_388_608L || (!allowEmpty && size == 0L)) throw SourceChanged()
            val read = ByteArray(size.toInt())
            try {
                DataInputStream(file.inputStream()).use {
                    it.readFully(read)
                    if (it.read() != -1) throw SourceChanged()
                }
                return read
            } catch (failure: Throwable) {
                read.fill(0)
                throw failure
            }
        }

        fun digest(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun fingerprintTree(root: File): Map<String, String> = root.walkTopDown()
            .filter { it.isFile }.associate { it.relativeTo(root).invariantSeparatorsPath to digest(boundedRead(it, allowEmpty = true)) }
    }
}
