package com.scanwhirl.app.fontcap

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.SettingsActivity
import com.scanwhirl.app.util.FontScaleCap
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.TextSizePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 1.3.1 fontcap fallback: the system font scale is capped at 130 % in the one shared
 * activity base, so every screen (and every sheet/dialog inflated from its context) sees
 * at most 1.3. Values at or below the cap are untouched: 1.0 stays 1.0 and 0.85 stays 0.85.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class FontScaleCapTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun openSettings(): org.robolectric.android.controller.ActivityController<SettingsActivity> {
        SettingsActivity.supportEmailOverride = null
        SettingsActivity.storageThreadProbe = null
        SettingsActivity.reviewLauncher = null
        return Robolectric.buildActivity(SettingsActivity::class.java).setup()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test(timeout = 60_000)
    fun `system 2_0 is capped to 1_3 and scales at or below the cap are unchanged`() {
        TextSizePrefs.setMode(app, TextSizePrefs.MODE_DEFAULT)
        for ((system, effective) in listOf(
            2f to 1.3f,
            1f to 1f,
            0.85f to 0.85f
        )) {
            RuntimeEnvironment.setFontScale(system)
            val controller = openSettings()
            try {
                val activity = controller.get()
                assertEquals(
                    "system $system must render at $effective",
                    effective,
                    activity.resources.configuration.fontScale,
                    0.001f
                )
                assertEquals(
                    "text metrics must follow the capped configuration",
                    activity.resources.displayMetrics.density * effective,
                    activity.resources.displayMetrics.scaledDensity,
                    0.01f
                )
            } finally {
                controller.pause().stop().destroy()
            }
        }
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test(timeout = 60_000)
    fun `the cap changes font scale only and not density or screen size`() {
        RuntimeEnvironment.setFontScale(2f)
        val controller = openSettings()
        try {
            val activity = controller.get()
            val expectedDensityDpi = app.resources.configuration.densityDpi
            val expectedWidth = app.resources.configuration.screenWidthDp
            val expectedHeight = app.resources.configuration.screenHeightDp
            val config = activity.resources.configuration
            assertEquals(1.3f, config.fontScale, 0.001f)
            assertEquals(expectedDensityDpi, config.densityDpi)
            assertEquals(expectedWidth, config.screenWidthDp)
            assertEquals(expectedHeight, config.screenHeightDp)
            assertEquals(
                app.resources.displayMetrics.density,
                activity.resources.displayMetrics.density,
                0.0001f
            )
        } finally {
            controller.pause().stop().destroy()
        }
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test(timeout = 60_000)
    fun `a sheet and a dialog opened from the activity inherit the capped context`() {
        TextSizePrefs.setMode(app, TextSizePrefs.MODE_DEFAULT)
        RuntimeEnvironment.setFontScale(2f)
        val controller = openSettings()
        try {
            val activity = controller.get()
            assertEquals(1.3f, activity.resources.configuration.fontScale, 0.001f)

            // The text-size chooser is a real SwSheet (BottomSheetDialog) built from `this`.
            activity.findViewById<View>(R.id.rowTextSize).performClick()
            idle()
            val sheet = requireNotNull(ShadowDialog.getLatestDialog()) {
                "the text-size sheet did not open"
            }
            assertEquals(
                "the sheet context must be capped",
                1.3f,
                sheet.context.resources.configuration.fontScale,
                0.001f
            )
            val sheetRoot = sheet.findViewById<View>(R.id.swSheetRoot)
            assertNotNull("the sheet root is there", sheetRoot)
            assertEquals(
                "views inside the sheet must inflate at the capped scale",
                1.3f,
                sheetRoot!!.resources.configuration.fontScale,
                0.001f
            )

            // The live preview labels are ordinary TextViews; their sp values must not be
            // multiplied by the uncapped 2.0 phone setting.
            val preview = sheet.findViewById<TextView>(R.id.swSheetTitle)
            if (preview != null) {
                assertEquals(
                    1.3f,
                    preview.resources.configuration.fontScale,
                    0.001f
                )
            }
        } finally {
            controller.pause().stop().destroy()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test(timeout = 60_000)
    fun `Settings identifies the real phone and applied scale and previews capped modes honestly`() {
        TextSizePrefs.setMode(app, TextSizePrefs.MODE_DEFAULT)
        for (phone in listOf(1.5f, 2f)) {
            RuntimeEnvironment.setFontScale(phone)
            val controller = openSettings()
            try {
                val activity = controller.get()
                val applied = activity.resources.configuration.fontScale
                assertEquals(TextSizePrefs.MAX_FONT_SCALE, applied, 0.001f)
                val appliedPct = TextSizePrefs.scalePercent(applied)
                val phonePct = TextSizePrefs.scalePercent(phone)
                val summary = activity.findViewById<TextView>(R.id.textSizePercent)
                assertEquals(activity.getString(R.string.astra_font_scale_max, appliedPct, phonePct),
                    summary.text.toString())
                val target = activity.findViewById<View>(R.id.rowTextSize)
                assertTrue(target.contentDescription.toString().contains(summary.text))
                assertEquals(activity.getString(R.string.astra_font_phone),
                    activity.findViewById<TextView>(R.id.subTextSize).text)
                target.performClick()
                idle()
                val sheet = requireNotNull(ShadowDialog.getLatestDialog())
                val items = requireNotNull(sheet.findViewById<android.view.ViewGroup>(R.id.swSheetItems))
                assertEquals(4, items.childCount)
                val textSizes = (0 until items.childCount).map { index ->
                    val row = items.getChildAt(index) as android.view.ViewGroup
                    val option = row.getChildAt(0) as TextView
                    assertTrue(option.text.toString().contains(appliedPct.toString()))
                    assertEquals(option.text.toString(), row.contentDescription.toString())
                    option.textSize
                }
                for (size in textSizes) assertEquals(textSizes.first(), size, 0.01f)
                sheet.dismiss()
            } finally {
                controller.pause().stop().destroy()
                RuntimeEnvironment.setFontScale(1f)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a low phone scale reports the minimum rather than a false multiplier`() {
        RuntimeEnvironment.setFontScale(0.9f)
        TextSizePrefs.setMode(app, TextSizePrefs.MODE_SMALL)
        val controller = openSettings()
        try {
            val activity = controller.get()
            assertEquals(0.85f, activity.resources.configuration.fontScale, 0.001f)
            assertEquals(activity.getString(R.string.astra_font_scale_min, 85, 90),
                activity.findViewById<TextView>(R.id.textSizePercent).text.toString())
        } finally {
            controller.pause().stop().destroy()
            TextSizePrefs.setMode(app, TextSizePrefs.MODE_DEFAULT)
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun manifestFile(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(8) {
            for (rel in listOf("app/src/main/AndroidManifest.xml", "src/main/AndroidManifest.xml")) {
                val candidate = File(dir, rel)
                if (candidate.isFile) return candidate
            }
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError(
            "AndroidManifest.xml not found from ${System.getProperty("user.dir")}"
        )
    }

    private fun androidAttr(element: Element, name: String): String? =
        element.getAttributeNS("http://schemas.android.com/apk/res/android", name)
            .takeIf { it.isNotEmpty() }

    private fun resolve(raw: String): String =
        // The source manifest is relative to the app namespace; the test build's
        // applicationId has a .test suffix, so app.packageName is the wrong base here.
        if (raw.startsWith(".")) "com.scanwhirl.app" + raw else raw

    @Test(timeout = 60_000)
    fun `every activity declared in the manifest uses the shared capped base`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(manifestFile())
        val activities = doc.getElementsByTagName("activity")
        val checked = mutableSetOf<String>()
        for (index in 0 until activities.length) {
            val raw = androidAttr(activities.item(index) as Element, "name") ?: continue
            val className = resolve(raw)
            val cls = Class.forName(className)
            assertTrue(
                "$className must extend BaseActivity so it receives the 1.3 cap",
                BaseActivity::class.java.isAssignableFrom(cls)
            )
            checked += cls.name
        }
        assertTrue("no activities enumerated", checked.isNotEmpty())
        assertTrue(checked.contains("com.scanwhirl.app.ui.PictureCapActivity"))
        assertEquals(26, checked.size)

        // The launcher aliases must target the same capped implementation.
        val aliases = doc.getElementsByTagName("activity-alias")
        for (index in 0 until aliases.length) {
            val raw = androidAttr(aliases.item(index) as Element, "targetActivity") ?: continue
            val target = resolve(raw)
            assertTrue(
                "activity-alias target $target must extend BaseActivity",
                BaseActivity::class.java.isAssignableFrom(Class.forName(target))
            )
        }
    }

    @Test(timeout = 30_000)
    fun `the cap helper only clamps above the ceiling`() {
        assertEquals(1.3f, FontScaleCap.apply(2f), 0.0001f)
        assertEquals(1.3f, FontScaleCap.apply(1.3f), 0.0001f)
        assertEquals(1.2f, FontScaleCap.apply(1.2f), 0.0001f)
        assertEquals(1f, FontScaleCap.apply(1f), 0.0001f)
        assertEquals(0.85f, FontScaleCap.apply(0.85f), 0.0001f)
        assertEquals(1.3f, FontScaleCap.MAX_FONT_SCALE, 0.0001f)
    }
}
