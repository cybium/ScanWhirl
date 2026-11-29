package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Design evidence for the editor shell and the More sheet at 320/360 dp, font 1.0/2.0,
 * light/dark. The gate uploads the PNGs from gate-result/j34-renders/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class J34EditorRenderTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val names = mutableListOf<String>()
    private lateinit var outDir: File

    @Before
    fun setUp() {
        var root = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 5) {
            if (File(root, "settings.gradle.kts").exists() || File(root, ".git").exists()) break
            root = root.parentFile ?: break
        }
        outDir = File(root, "gate-result/j34-renders").apply { mkdirs() }
        names.clear()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("w360dp-h640dp-xxhdpi")
        runCatching { File(outDir, "j34-renders.txt").writeText(names.joinToString("\n") + "\n") }
    }

    private fun save(bitmap: Bitmap, name: String) {
        FileOutputStream(File(outDir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        names += "$name.png"
        bitmap.recycle()
    }

    private fun render(widthDp: Int, font: Float, night: Boolean) {
        RuntimeEnvironment.setQualifiers(
            "w${widthDp}dp-h640dp-xxhdpi" + if (night) "-night" else ""
        )
        RuntimeEnvironment.setFontScale(font)
        shadowOf(Looper.getMainLooper()).idle()
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 3)
        val activity = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_REDACT)
        ).setup().get()
        val canvas = activity.findViewById<StampCanvasView>(R.id.canvas)
        canvas.listener!!.onBox(StampCanvasView.Tool.REDACT, PageStamp.Box(.06f, .15f, .94f, .20f))
        canvas.listener!!.onBox(StampCanvasView.Tool.REDACT, PageStamp.Box(.06f, .21f, .94f, .25f))
        shadowOf(Looper.getMainLooper()).idle()

        val w = app.resources.displayMetrics.widthPixels
        val h = app.resources.displayMetrics.heightPixels
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, w, h)
        val suffix = "${widthDp}dp-font${if (font > 1f) "2" else "1"}-${if (night) "dark" else "light"}"
        val workspace = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(workspace))
        save(workspace, "editor-$suffix")

        J34TestFlow.all(decor).filterIsInstance<TextView>()
            .first { it.text.toString() == app.getString(R.string.j34_more) }
            .performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()!!
        val sheet = dialog.window!!.decorView
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        )
        sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        val withSheet = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(withSheet)
        decor.draw(c)
        c.translate(0f, (h - sheet.measuredHeight).toFloat())
        sheet.draw(c)
        save(withSheet, "more-$suffix")
        activity.finish()
    }

    @Test
    fun `editor and More render at 320 and 360 dp, font 1 and 2, light and dark`() {
        for (width in listOf(320, 360)) {
            for (font in listOf(1f, 2f)) {
                for (night in listOf(false, true)) render(width, font, night)
            }
        }
    }
}
