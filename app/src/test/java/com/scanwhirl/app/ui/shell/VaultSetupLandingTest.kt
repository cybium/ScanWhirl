package com.scanwhirl.app.ui.shell

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h800dp-xhdpi")
class VaultSetupLandingTest {

    @Test(timeout = 30_000)
    fun notSetUpLandingExplainsChoiceAndKeepsOneNearbySetupAction() {
        val profiles = listOf(Triple("en", 411, 800), Triple("hi", 411, 800), Triple("en", 320, 496))
        try {
            for ((language, width, height) in profiles) {
                RuntimeEnvironment.setQualifiers("$language-w" + width + "dp-h" + height + "dp-xhdpi")
                RuntimeEnvironment.setFontScale(1f)
                val controller = Robolectric.buildActivity(Activity::class.java).setup()
                try {
                    val a = controller.get()
                    val opens = mutableListOf<Intent>()
                    val host = object : ContextWrapper(a) {
                        // Observe the real callback. Never start or instantiate the protected activity.
                        override fun startActivity(intent: Intent) { opens += Intent(intent) }
                    }
                    assertEquals(language, host.resources.configuration.locales[0].language)
                    val screen = VaultScreen(host)
                    val viewport = ScrollView(a).apply {
                        isFillViewport = true
                        addView(screen)
                    }
                    a.setContentView(viewport)
                    screen.refreshStatus() // Empty test application: never set up or open a Vault.
                    val widthPx = SwStyle.dp(host, width.toFloat())
                    val heightPx = SwStyle.dp(host, height.toFloat())
                    repeat(2) {
                        shadowOf(Looper.getMainLooper()).idle()
                        viewport.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
                        viewport.layout(0, 0, widthPx, heightPx)
                    }

                    val note = screen.findViewById<TextView>(R.id.swVaultNote)
                    val status = screen.findViewById<TextView>(R.id.swVaultStatus)
                    val setup = screen.findViewById<TextView>(R.id.swVaultAction)
                    val expected = if (language == "hi")
                        "तिजोरी में सिर्फ़ आपकी चुनी हुई फ़ाइलें जाएँगी।"
                    else "Only files you choose are moved to Vault."
                    assertEquals(expected, note.text.toString())
                    assertEquals(host.getString(R.string.vault_tab_not_setup), status.text.toString())
                    assertEquals(host.getString(R.string.vault_tab_setup), setup.text.toString())
                    val visible = visibleViews(screen)
                    val words = visible.filterIsInstance<TextView>().map { it.text.toString() }
                    assertEquals("one explanation only", 1, words.count { it == expected })
                    assertFalse("no second fact card implying a configured Vault",
                        words.any { it == "Nothing hidden here yet" || it == "अभी कुछ छिपाया नहीं गया" })
                    assertFalse(words.contains(host.getString(R.string.vault_tab_fact_on_phone)))
                    assertFalse(words.contains(host.getString(R.string.vault_tab_relock)))
                    assertEquals("one visible action", listOf(setup), visible.filter { it.isClickable })
                    assertTrue(setup.isFocusable && setup.isEnabled)
                    assertEquals(SwStyle.dp(host, 56f), setup.height)
                    assertTrue(setup.width >= SwStyle.dp(host, 48f))

                    val statusRect = rectIn(screen, status)
                    val setupRect = rectIn(screen, setup)
                    val gap = setupRect.top - statusRect.bottom
                    assertTrue("setup must stay within 48dp of the explanation's status: $gap px",
                        gap in 0..SwStyle.dp(host, 48f))
                    assertTrue("setup fits the unscrolled viewport", setupRect.bottom <= viewport.height)
                    for (label in listOf(note, status, setup)) {
                        val layout = requireNotNull(label.layout)
                        val last = layout.lineCount - 1
                        assertTrue(last >= 0)
                        assertTrue("complete rendered text: " + label.text,
                            (0..last).all { layout.getEllipsisCount(it) == 0 } &&
                                layout.getLineEnd(last) == label.text.length)
                    }

                    assertTrue("displaying the setup tab cannot enter the Vault", opens.isEmpty())
                    assertTrue(setup.performClick())
                    assertEquals(1, opens.size)
                    val actual = requireNotNull(opens.single().component)
                    assertEquals(a.packageName, actual.packageName)
                    assertEquals("com.scanwhirl.app.ui.vault.VaultActivity", actual.className)
                } finally {
                    controller.pause().stop().destroy()
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("en-w411dp-h800dp-xhdpi")
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun visibleViews(view: View): List<View> {
        if (view.visibility != View.VISIBLE) return emptyList()
        val children = if (view is ViewGroup)
            (0 until view.childCount).flatMap { visibleViews(view.getChildAt(it)) }
        else emptyList()
        return listOf(view) + children
    }

    private fun rectIn(parent: ViewGroup, target: View): Rect =
        Rect(0, 0, target.width, target.height).also { parent.offsetDescendantRectToMyCoords(target, it) }
}
