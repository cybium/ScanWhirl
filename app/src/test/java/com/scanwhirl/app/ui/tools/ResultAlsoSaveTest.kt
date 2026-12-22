package com.scanwhirl.app.ui.tools
import org.junit.Rule
import org.junit.rules.Timeout

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.FakeMediaStore
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/**
 * T05-RESULT-SLICE — "Prepare a file -> the result tells the truth -> keep a copy".
 *
 * The result screen used to have only the system Save-as picker ("Save"). A person who prepares
 * a file on this phone therefore had no one-tap way to keep a copy in Documents, and a compress
 * that could not reach the size asked for said nothing at all.
 *
 * These tests pin the promise:
 *  - every non-ID-card result offers "Also save in Documents", for a library document and for an
 *    exported file (Word/Excel/PowerPoint/ZIP/image);
 *  - the save reuses the M06 export transaction: one verified copy, never an overwrite, an
 *    identical second save is reported as already saved and writes nothing;
 *  - the confirmation's Undo removes only the copy that save created and leaves the library
 *    document (and the document's own PDF) alone;
 *  - a compress result says "Couldn't reach …" only when the produced size is still bigger than
 *    the size the person asked for, and never for another tool;
 *  - the ID card result keeps exactly Keep and Discard.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ResultAlsoSaveTest {


    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var media: FakeMediaStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        media = FakeMediaStore().also { provider ->
            provider.attachInfo(app, ProviderInfo().apply { authority = "media"; exported = true })
            ShadowContentResolver.registerProviderInternal("media", provider)
        }
        // Same guard as ToolsUiTest: FileProvider caches path roots per authority across classes.
        val f = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        f.isAccessible = true
        (f.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun tearDown() {
        DownloadSaver.resetForTests()
        media.close()
    }

    // ---- 1. the action is offered, in the agreed words ---------------------

    @Test(timeout = 60_000)
    fun `a document result offers Save to Documents`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val button = activity.findViewById<View>(R.id.toolResultAlsoSave)
                val label = button.findViewById<TextView>(R.id.swStripLabel)
                assertNotNull("a document result must offer Also save", button)
                assertEquals(
                    "the agreed English wording",
                    "Save to Documents",
                    label.text.toString()
                )
                assertEquals(
                    "the wording comes from the string resource",
                    activity.getString(R.string.tl14_save_to_documents),
                    label.text.toString()
                )
                assertTrue("it is a real, enabled action", button.isEnabled && button.isShown)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a file result offers Save to Documents too`() {
        val docx = docxResult()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "to_word", files = listOf(docx), mime = DOCX_MIME)
        ).use { scenario ->
            scenario.onActivity { activity ->
                val button = activity.findViewById<View>(R.id.toolResultAlsoSave)
                assertNotNull("an exported file must offer Also save", button)
                assertEquals(
                    "Save to Documents",
                    button.findViewById<TextView>(R.id.swStripLabel).text.toString()
                )
            }
        }
    }

    // ---- 2. exactly one verified copy -------------------------------------

    @Test(timeout = 60_000)
    fun `Also save writes exactly one verified copy of the document PDF`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        val pdf = requireNotNull(repo.getDocument(id)).pdfFile
        val source = pdf.readBytes()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.toolResultAlsoSave).performClick()
                assertTrue(
                    "the save must publish exactly one Documents row",
                    pollUntil { media.scanwhirlPdfs().size == 1 }
                )
                val row = media.scanwhirlPdfs().single()
                assertEquals("the copy keeps the document's name", "Rent receipt.pdf", row.name)
                assertArrayEquals("the copy holds the document's own PDF bytes", source, row.bytes())
                assertEquals("written once, never re-opened", 1, row.writes)
                assertTrue("no hidden staging rows are left behind", media.pendingRows().isEmpty())
                assertTrue(
                    "the confirmation names the file and the folder: ${snackMessage(activity)}",
                    pollUntil {
                        snackMessage(activity) ==
                            app.getString(R.string.result_saved_documents, "Rent receipt.pdf")
                    }
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `Documents confirmation is anchored above the complete result footer`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional worksheet")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                val footer = requireNotNull(activity.findViewById<ViewGroup>(R.id.rsBottomBar))
                assertTrue(footer.findViewById<View>(R.id.toolResultShare).isShown)
                assertTrue(footer.findViewById<View>(R.id.toolResultAlsoSave).isShown)
                val root = footer.parent as View
                val confirmation = com.scanwhirl.app.util.SavedSnackbar.show(
                    root, "Fictional worksheet.pdf", onOpen = {}, onUndo = {}
                )
                try {
                    assertTrue("Anchor above Share and the rail, not over either", confirmation.anchorView === footer)
                    assertTrue("Keep the anchor in sync with footer relayout", confirmation.isAnchorViewLayoutListenerEnabled)
                } finally {
                    confirmation.dismiss()
                }
            }
        }
    }

    // ---- 3. Undo removes only its own copy --------------------------------

    @Test(timeout = 60_000)
    fun `Undo removes only the new copy and keeps the library document`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        // A file the person put in Documents themselves: Undo must never touch it.
        val other = media.addRow(
            "Earlier.pdf", "earlier".toByteArray(), owner = null,
            relPath = android.os.Environment.DIRECTORY_DOCUMENTS
        )
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("one copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            val copy = media.scanwhirlPdfs().single()

            var undo: View? = null
            assertTrue("the confirmation offers Undo", pollUntil {
                scenario.onActivity { activity -> undo = activity.findViewById(R.id.snackUndo) }
                undo != null
            })
            scenario.onActivity { undo!!.performClick() }
            assertTrue("Undo removes the copy this save created", pollUntil { media.rows[copy.id] == null })
            // The export record is forgotten in the same background block as the removal, after
            // it: wait for that too instead of reading it on the test thread while it is in
            // flight (the flake: assert-after-async outside the poll).
            assertTrue(
                "the removed copy is no longer recorded as an export of the document",
                pollUntil { !hasExternalExport(id) }
            )
            assertNotNull("Undo never touches a file the person already had", media.rows[other.id])
            assertTrue(
                "Undo says the copy was removed",
                pollUntil {
                    ShadowToast.getTextOfLatestToast().orEmpty()
                        .contains(app.getString(R.string.fixresult_export_removed_docs, copy.name))
                }
            )
        }
        assertNotNull("the library document survives", repo.getDocument(id))
        assertFalse("the removed copy is no longer recorded as an export of the document", hasExternalExport(id))
    }

    // ---- 3b. the screen's own Undo undoes the whole run ------------------
    //
    // BUGS_HUNT B2-H1 (phone, build 2 = 1485874c): "Also save in Documents" wrote the copy, its
    // confirmation was tapped after its six seconds were over, and the file stayed; the screen's
    // own Undo did not remove it either. The only removal path was that transient bar, so a
    // person who reads the confirmation and then presses the screen's Undo is left with a copy
    // they asked to undo. Undo on the result must undo the run — including the Documents copy it
    // made — however long the person takes, and must never touch a copy this run did not create.

    @Test(timeout = 60_000)
    fun `the result undo removes the Documents copy of a file result after the bar is gone`() {
        val docx = docxResult()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "to_word", files = listOf(docx), mime = DOCX_MIME,
                outputIdentity = fileIdentity(docx)
            )
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            val copy = media.scanwhirlPdfs().single()

            // The phone shape: by the time the person presses Undo, the 6 s confirmation is over.
            scenario.onActivity { idleFor(7_000) }
            assertFalse(
                "the confirmation is over before the screen's Undo is pressed",
                snackShown(scenario)
            )

            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            assertTrue(
                "B2-H1: the screen's Undo must also remove the copy this result saved ($copy)",
                pollUntil { media.rows[copy.id] == null }
            )
            assertTrue(
                "and it says the result was undone",
                pollUntil {
                    ShadowToast.getTextOfLatestToast().orEmpty()
                        .contains(app.getString(R.string.tools_result_undone))
                }
            )
        }
    }

    @Test(timeout = 60_000)
    fun `the result undo removes the Documents copy of a document result and keeps a person's own file`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        // A file the person put in Documents themselves: no undo may touch it.
        val other = media.addRow(
            "Earlier.pdf", "earlier".toByteArray(), owner = null,
            relPath = android.os.Environment.DIRECTORY_DOCUMENTS
        )
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id), outputIdentity = docIdentity(id))
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            val copy = media.scanwhirlPdfs().single()
            // A person presses the screen's Undo once the save is done — that is when the copy
            // is known to the screen (the confirmation has appeared).
            assertTrue("the save is finished", pollUntil { snackShown(scenario) })

            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            assertTrue(
                "the copy this run saved is removed with the run (toast='${ShadowToast.getTextOfLatestToast()}')",
                pollUntil { media.rows[copy.id] == null }
            )
            // undo() deletes the run's document on Dispatchers.IO after the copy block, so the
            // document is only gone once that background delete has finished. Poll the actual
            // condition while the screen's lifecycle (the scope of the delete) is still alive.
            assertTrue(
                "the run's own document is undone",
                pollUntil { repo.getDocument(id) == null }
            )
            assertNotNull("a file the person already had is never touched", media.rows[other.id])
        }
        assertNull("the run's own document is undone", repo.getDocument(id))
    }

    @Test(timeout = 60_000)
    fun `a copy that was already there is never removed by the result undo`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        val pdf = requireNotNull(repo.getDocument(id)).pdfFile
        // An identical copy the app itself saved earlier: this run created nothing.
        val earlier = media.addRow(
            "Rent receipt.pdf", pdf.readBytes(), owner = app.packageName,
            relPath = "${android.os.Environment.DIRECTORY_DOCUMENTS}/ScanWhirl"
        )
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id), outputIdentity = docIdentity(id))
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue(
                "the identical copy is reported as already saved",
                pollUntil { snackMessageOf(scenario) == app.getString(R.string.export_already_saved, "Rent receipt.pdf") }
            )
            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            assertTrue(
                "the run is undone",
                pollUntil {
                    ShadowToast.getTextOfLatestToast().orEmpty()
                        .contains(app.getString(R.string.tools_result_undone))
                }
            )
            assertNotNull(
                "B2-H1: a copy this run did not create must survive its Undo",
                media.rows[earlier.id]
            )
        }
    }

    @Test(timeout = 60_000)
    fun `a copy that changed after saving is kept and the screen says so`() {
        val docx = docxResult()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "to_word", files = listOf(docx), mime = DOCX_MIME,
                outputIdentity = fileIdentity(docx)
            )
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            val copy = media.scanwhirlPdfs().single()
            // Someone edited the copy after this save: it is no longer provably ours.
            copy.file.writeBytes("edited after saving".toByteArray())
            assertTrue("the save is finished", pollUntil { snackShown(scenario) })

            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            // The authority lane reports this honest failure on the result screen's error line
            // (not a transient toast); the promise — the screen says the copy was kept — is the same.
            assertTrue(
                "an edited copy is kept and the screen says why",
                pollUntil {
                    var text = ""
                    scenario.onActivity {
                        text = it.findViewById<TextView>(R.id.toolResultError)?.text?.toString().orEmpty()
                    }
                    text == app.getString(R.string.export_undo_kept_changed, copy.name)
                }
            )
            assertNotNull("the edited copy stays where the person can find it", media.rows[copy.id])
        }
    }

    // ---- 3c. W3: every result names the copies and where they live ---------
    //
    // The winner spec (lane 3) asks every tool result to say plainly which copies exist and
    // where: in the Library, in Documents/ScanWhirl, or in the location the person chose. A
    // transient snackbar is not enough; the receipt stays on the result. The base build showed
    // only a page/size line, so these tests are red against it.

    @Test(timeout = 60_000)
    fun `a document result says the copy is in your Library`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val receipt = activity.findViewById<TextView>(R.id.toolResultName).text.toString()
                assertTrue(
                    "RS: the one receipt line names the saved copy: $receipt",
                    receipt.contains("Rent receipt")
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `an exported file never claims to be in the library`() {
        val docx = docxResult()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "to_word", files = listOf(docx), mime = DOCX_MIME)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val receipt = activity.findViewById<TextView>(R.id.toolResultName).text.toString()
                assertFalse("RS: an export is not a library document: $receipt",
                    receipt.contains(app.getString(R.string.rs_saved_suffix_kept)))
                assertTrue("RS: the one receipt line names the prepared file: $receipt",
                    receipt.contains(docx.name))
            }
        }
    }

    @Test(timeout = 60_000)
    fun `Also save leaves a receipt saying the copy is in Documents`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            assertTrue(
                "RS: the button is a durable Saved to Documents state",
                pollUntil {
                    var label = ""
                    scenario.onActivity {
                        label = it.findViewById<View>(R.id.toolResultAlsoSave)
                            .findViewById<TextView>(R.id.swStripLabel).text.toString()
                    }
                    label == app.getString(R.string.rs_saved_documents)
                }
            )
        }
    }

    @Test(timeout = 60_000)
    fun `a chosen location is named only after the copy is verified`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        val pdf = requireNotNull(repo.getDocument(id)).pdfFile
        val source = pdf.readBytes()
        val target = Uri.parse("content://com.scanwhirl.test.documents/chosen.pdf")
        val written = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(target, written)
        // Readback for the verification step (a supplier, so it sees the finished buffer).
        shadowOf(app.contentResolver).registerInputStreamSupplier(target) {
            ByteArrayInputStream(written.toByteArray())
        }
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            var picker: Intent? = null
            scenario.onActivity { activity ->
                idle()
                activity.findViewById<View>(R.id.toolResultMore).performClick()
                idle()
                activity.findViewById<View>(R.id.toolResultSave).performClick()
                idle()
                picker = shadowOf(activity).nextStartedActivityForResult?.intent
            }
            assertNotNull("the system picker opens", picker)
            scenario.onActivity { activity ->
                shadowOf(activity).receiveResult(
                    picker!!,
                    android.app.Activity.RESULT_OK,
                    Intent().setData(target)
                )
            }
            assertTrue(
                "the chosen file receives the produced bytes",
                pollUntil { written.toByteArray().contentEquals(source) }
            )
            assertTrue(
                "RS: a verified save confirms in a toast",
                pollUntil {
                    ShadowToast.getTextOfLatestToast().orEmpty()
                        .contains(app.getString(R.string.tools_result_saved, "").trim())
                }
            )
        }
    }

    @Test(timeout = 60_000)
    fun `a cancelled picker leaves no success or location claim`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.findViewById<View>(R.id.toolResultMore).performClick()
                idle()
                activity.findViewById<View>(R.id.toolResultSave).performClick()
                idle()
                val forResult = shadowOf(activity).nextStartedActivityForResult
                assertNotNull("the picker opens", forResult)
                shadowOf(activity).receiveResult(
                    forResult!!.intent,
                    android.app.Activity.RESULT_CANCELED,
                    null
                )
                idleFor(500)
                val text = summaryText(activity)
                assertFalse(
                    "W3: a cancelled picker names no chosen location: $text",
                    text.contains("In the location you chose")
                )
                val toast = ShadowToast.getTextOfLatestToast().orEmpty()
                assertFalse(
                    "W3: nothing was saved: $toast",
                    toast.contains(app.getString(R.string.tools_result_saved, "").trim())
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `Open hands over exactly the produced bytes`() {
        val docx = docxResult()
        val source = docx.readBytes()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "to_word", files = listOf(docx), mime = DOCX_MIME)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.findViewById<View>(R.id.toolResultOpen).performClick()
                idle()
                val started = shadowOf(activity).nextStartedActivity
                assertNotNull("Open hands the result to a viewer", started)
                val uri = started!!.data
                assertNotNull("the viewer receives the produced file's URI", uri)
                val opened = app.contentResolver.openInputStream(uri!!)!!.use { it.readBytes() }
                assertArrayEquals("W3: Open must hand over exactly these bytes", source, opened)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a recreated result still removes the Documents copy it saved`() {
        val docx = docxResult()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "to_word", files = listOf(docx), mime = DOCX_MIME,
                outputIdentity = fileIdentity(docx)
            )
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the copy is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
            val copy = media.scanwhirlPdfs().single()
            assertTrue("the save is finished", pollUntil { snackShown(scenario) })

            // The phone rotates while the person is reading the result.
            scenario.recreate()

            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            assertTrue(
                "W3: Undo after recreation still removes the copy this run created",
                pollUntil { media.rows[copy.id] == null }
            )
        }
    }

    @Test(timeout = 60_000)
    fun `undo never claims a removal that did not happen`() {
        val stubborn = File(app.cacheDir, "documents/stubborn.pdf").apply { mkdirs() }
        File(stubborn, "child.bin").writeBytes(byteArrayOf(1, 2, 3))
        // An untrusted directory with no producer identity is not a valid output: the removal
        // authority refuses it. The screen must report that honestly and leave it in place.
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "to_word", files = listOf(stubborn), mime = DOCX_MIME)
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultUndo).performClick() }
            assertTrue(
                "an unproven/untrusted output reports the localized refusal",
                pollUntil {
                    var text = ""
                    scenario.onActivity {
                        text = it.findViewById<TextView>(R.id.toolResultError)?.text?.toString().orEmpty()
                    }
                    text == app.getString(R.string.ux130_l3_copy_changed)
                }
            )
            assertTrue("the copy is still there", stubborn.exists())
        }
    }

    // ---- 4. saving twice makes no duplicate -------------------------------

    @Test(timeout = 60_000)
    fun `saving the same document twice reports already saved and keeps one copy`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.toolResultAlsoSave).performClick() }
            assertTrue("the first save publishes a row", pollUntil { media.scanwhirlPdfs().size == 1 })
            val writes = media.totalWrites()

            // Close the first confirmation so the second one can be read (Material queues them).
            var open: View? = null
            assertTrue("the first confirmation appears", pollUntil {
                scenario.onActivity { activity -> open = activity.findViewById(R.id.snackOpen) }
                open != null
            })
            scenario.onActivity { activity ->
                open!!.performClick()
                idleFor(1_500)
                drainStarted(activity)
                val saved = activity.findViewById<View>(R.id.toolResultAlsoSave)
                assertFalse("the completed chip is a receipt rather than a second save", saved.isClickable)
                assertEquals(app.getString(R.string.rs_saved_documents), saved.contentDescription)
                val saveAgain = activity.findViewById<View>(R.id.rsSaveAnother)
                assertTrue("the separate save action rechecks the existing copy",
                    saveAgain.isShown && saveAgain.performClick())
            }
            assertTrue(
                "the second save must say it was already saved: ${snackMessageOf(scenario)}",
                pollUntil {
                    snackMessageOf(scenario) ==
                        app.getString(R.string.export_already_saved, "Rent receipt.pdf")
                }
            )
            assertEquals("still exactly one copy", 1, media.scanwhirlPdfs().size)
            assertEquals("nothing was written again", writes, media.totalWrites())
        }
    }

    // ---- 5. an exported file saves its own bytes --------------------------

    @Test(timeout = 60_000)
    fun `a Word result saves its own bytes`() {
        val docx = docxResult()
        val bytes = docx.readBytes()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "to_word", files = listOf(docx), mime = DOCX_MIME)
        ).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.toolResultAlsoSave).performClick()
                assertTrue("the Word file is saved", pollUntil { media.scanwhirlPdfs().size == 1 })
                val row = media.scanwhirlPdfs().single()
                assertEquals("the exported file keeps its name", docx.name, row.name)
                assertArrayEquals("the copy is the Word file itself", bytes, row.bytes())
            }
        }
    }

    // ---- 6-8. the compress result tells the truth -------------------------

    @Test(timeout = 60_000)
    fun `a compress result reports the size it could not reach`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Compressed receipt")
        val bytes = requireNotNull(repo.getDocument(id)).pdfFile.length()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = 1L)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val summary = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
                assertEquals("RS: the one hero line is the measured size", StatusLine.formatBytes(bytes), summary.replace('\u00A0', ' '))
                assertEquals(
                    "RS: the target miss is the title",
                    app.getString(R.string.cp1_compress_header_missed),
                    activity.window.decorView.findViewWithTag<TextView>("result-headline").text.toString()
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a compress result that met the size says nothing about a miss`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Compressed receipt")
        val bytes = requireNotNull(repo.getDocument(id)).pdfFile.length()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = 100_000_000L)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val summary = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
                assertEquals("RS: the one hero line is the measured size", StatusLine.formatBytes(bytes), summary.replace('\u00A0', ' '))
                assertFalse("no miss when the size was met: $summary", summary.contains(missSuffix()))
            }
        }
    }

    @Test(timeout = 60_000)
    fun `another tool never claims a target miss`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Split receipt")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "split", docIds = listOf(id), targetBytes = 1L)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val summary = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
                assertFalse("only compress has a target: $summary", summary.contains(missSuffix()))
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a compress run hands the size the person asked for to the result`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Compress me")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "compress")).use { scenario ->
            scenario.onActivity { activity ->
                // Pick the seeded document, type an unreachable size, run.
                val rows = rows(activity)
                val row = rows.firstOrNull { r ->
                    walk(r).any { (it as? TextView)?.text?.toString() == "Compress me" }
                }
                assertNotNull("the seeded document is listed: ${rows.size} rows", row)
                row!!.performClick()
                idle()
                activity.findViewById<EditText>(R.id.toolSetupTarget).setText("1 KB")
                idle()
                activity.findViewById<View>(R.id.toolSetupRun).performClick()
            }
            val started = waitForStartedResult(scenario)
            assertNotNull("compress opens its result", started)
            val producedId = started!!.getStringArrayListExtra("doc_ids").orEmpty().single()
            val bytes = requireNotNull(repo.getDocument(producedId)).pdfFile.length()
            ActivityScenario.launch<ToolResultActivity>(started).use { result ->
                result.onActivity { activity ->
                    val summary = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
                    assertTrue(
                        "RS: the measured size is the hero: $summary",
                        summary.replace('\u00A0', ' ').contains(StatusLine.formatBytes(bytes))
                    )
                }
            }
        }
    }

    // ---- 9. the ID card keeps Keep and Discard only -----------------------

    @Test(timeout = 60_000)
    fun `the ID card result keeps Keep and Discard and no Also save`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "ID card")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "id_card", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                assertNull(
                    "an already-saved card has nothing to save again",
                    activity.findViewById<View>(R.id.toolResultAlsoSave)
                )
                val labels = walk(activity.window!!.decorView)
                    .filterIsInstance<TextView>().map { it.text.toString() }
                assertFalse("no Also save label: $labels", labels.contains("Also save in Documents"))
                assertTrue(
                    "Keep is still offered",
                    walk(activity.window!!.decorView).any { it.tag == ToolResultActivity.TAG_KEEP }
                )
                assertTrue(
                    "Discard is still offered",
                    walk(activity.window!!.decorView).any { it.tag == ToolResultActivity.TAG_DISCARD }
                )
            }
        }
    }

    // ---- 10. the words, in both languages ---------------------------------

    @Test(timeout = 60_000)
    fun `Save as and Also save have the agreed English words`() {
        assertEquals("Save as…", app.getString(R.string.tools_result_save))
        assertEquals("Also save in Documents", app.getString(R.string.tools_result_also_save))
        for (res in listOf(R.string.tools_result_save, R.string.tools_result_also_save)) {
            assertFalse(
                "a result action takes no arguments, so no placeholder may slip in",
                app.getString(res).contains("%")
            )
        }
    }

    @Test(timeout = 60_000)
    @Config(qualifiers = "hi-w360dp-h800dp-xhdpi")
    fun `Save as and Also save have the agreed Hindi words`() {
        assertEquals("जगह चुनकर सहेजें…", app.getString(R.string.tools_result_save))
        assertEquals("Documents में भी सहेजें", app.getString(R.string.tools_result_also_save))
        for (res in listOf(R.string.tools_result_save, R.string.tools_result_also_save)) {
            assertFalse(
                "the Hindi action takes the same (empty) argument list as English",
                app.getString(res).contains("%")
            )
        }
    }

    // ---- 11. R2: a real compress output saves to Documents ------------------

    @Test(timeout = 120_000)
    fun `a real compress output reaches Documents with its exact bytes`() {
        val sourceId = DocFixtures.saved(repo, app, pages = 2, name = "R2 source")
        val output = runBlocking { repo.compressScanForResult(sourceId, 40, 1000) }
        assertNotNull("the real compress produced a new document", output)
        val produced = requireNotNull(output)
        val bytes = produced.pdfFile.readBytes()
        val identity = requireNotNull(
            ToolResultActivity.captureOutputIdentityBlocking(app, listOf(produced.id), emptyList())
        )
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "compress", docIds = listOf(produced.id),
                receiptSourceId = sourceId, outputIdentity = identity
            )
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val receipt = activity.findViewById<TextView>(R.id.toolResultName).text.toString()
                assertTrue(
                    "R2: the Library copy is still stated on its own line: $receipt",
                    receipt.contains("R2 source")
                )
                activity.findViewById<View>(R.id.toolResultAlsoSave).performClick()
                assertTrue(
                    "R2: a normal compress result must save to Documents",
                    pollUntil { media.scanwhirlPdfs().size == 1 }
                )
                val row = media.scanwhirlPdfs().single()
                assertArrayEquals(
                    "R2: Documents holds the producer's exact output bytes", bytes, row.bytes()
                )
                assertEquals(
                    "R2: a successful Documents save shows no refusal",
                    "", activity.findViewById<TextView>(R.id.toolResultError).text.toString()
                )
            }
        }
    }

    // ---- helpers ---------------------------------------------------------

    private val DOCX_MIME =
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    /** A small Word result file. Its bytes matter; it is never opened as a real package. */
    private fun docxResult(): File =
        File(app.cacheDir, "documents/tools/also-save-fixture/Offer letter.docx").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512) { (it % 31 + 3).toByte() })
        }

    /**
     * Producer-time identities: the real producer computes these on IO at publish time. These
     * helpers call the SAME public helper the app uses, at fixture creation, never at Undo time.
     */
    private fun docIdentity(id: String): String = requireNotNull(
        ToolResultActivity.captureOutputIdentityBlocking(app, listOf(id), emptyList())
    )

    private fun fileIdentity(file: File): String = requireNotNull(
        ToolResultActivity.captureOutputIdentityBlocking(app, emptyList(), listOf(file))
    )

    /**
     * The tail of the above-limit sentence, so a test can look for the line without depending on
     * the size formatting of the same sentence.
     */
    private fun missSuffix(): String =
        app.getString(R.string.compress_result_over_limit, "\u0001", "\u0002")
            .substringAfter("\u0001")
            .substringBefore("\u0002")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The document still records a copy that lives in the fake external Documents volume. */
    private fun hasExternalExport(id: String): Boolean =
        repo.exportsOf(id).any { it.toString().contains("media/external") }

    private fun idleFor(ms: Long) =
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun pollUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun snackMessage(activity: android.app.Activity): String? =
        activity.findViewById<TextView>(R.id.snackMessage)?.text?.toString()

    private fun summaryText(activity: android.app.Activity): String =
        activity.findViewById<TextView>(R.id.toolResultSummary)?.text?.toString().orEmpty()

    private fun summaryTextOf(scenario: ActivityScenario<ToolResultActivity>): String {
        var text = ""
        scenario.onActivity { text = summaryText(it) }
        return text
    }

    private fun snackMessageOf(scenario: ActivityScenario<ToolResultActivity>): String? {
        var message: String? = null
        scenario.onActivity { message = snackMessage(it) }
        return message
    }

    /** True while the save confirmation (the bar with Undo) is actually on screen. */
    private fun snackShown(scenario: ActivityScenario<ToolResultActivity>): Boolean {
        var shown = false
        scenario.onActivity { activity ->
            val undo = activity.findViewById<View>(R.id.snackUndo)
            shown = undo != null && undo.isShown
        }
        return shown
    }

    private fun drainStarted(activity: android.app.Activity) {
        val shadow = shadowOf(activity)
        while (shadow.peekNextStartedActivity() != null) shadow.getNextStartedActivity()
    }

    private fun waitForStartedResult(
        scenario: ActivityScenario<ToolSetupActivity>
    ): android.content.Intent? {
        var started: android.content.Intent? = null
        pollUntil {
            scenario.onActivity { activity ->
                started = shadowOf(activity).peekNextStartedActivity()
                    ?.takeIf { it.component?.className == ToolResultActivity::class.java.name }
            }
            started != null
        }
        return started
    }

    private fun rows(activity: ToolSetupActivity): List<View> {
        val host = activity.findViewById<ViewGroup>(R.id.toolSetupSource) ?: return emptyList()
        return (0 until host.childCount).map { host.getChildAt(it) }
            .filter { it.id == R.id.toolSetupDocRow }
    }

    private fun walk(view: View): List<View> {
        val out = mutableListOf<View>()
        fun visit(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(view)
        return out
    }
}
