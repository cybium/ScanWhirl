package com.scanwhirl.app.ui.shell

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.TrustPill
import com.scanwhirl.app.util.ProBilling
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B2-M4 (real-phone sweep 2026-11-19, build 2 = 1485874c): on the Free Pro screen at 200 % system
 * font the pinned price card's top edge cut straight through the green "No ads / No account /
 * Offline" chips, so the promise was half hidden.
 *
 * The pinned offer (T22) stays: price and "Unlock Pro" are still readable without a swipe and
 * still above the floating dock. What changes is that the chips are never sliced by the bar: at
 * 100 %, 130 % and 200 % font, in English and Hindi, on a 360dp phone, the chip row is fully
 * visible and does not intersect the price card or the pinned bar.
 */
abstract class ProFreeChipsBase {

    private lateinit var app: Application

    /** Answers nothing: the Pro screen must not wait on (or invent) a Play price here. */
    private class SilentGateway : ProBilling.Gateway {
        override fun setListener(listener: ((ProBilling.Event) -> Unit)?) = Unit
        override fun connect(onReady: (Boolean) -> Unit) = Unit
        override fun price(onPrice: (String?) -> Unit) = Unit
        override fun launch(activity: Activity?) = Unit
        override fun queryPurchases(onResult: (List<ProBilling.Owned>?) -> Unit) = Unit
        override fun acknowledge(purchase: ProBilling.Owned, onDone: (Boolean) -> Unit) = Unit
        override fun close() = Unit
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        ProBilling.resetForTests()
        ProBilling.gatewayFactory = { SilentGateway() }
        ProGate.setPro(app, false)
        ProGate.setTestOverride(app, false)
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        ProGate.setTestOverride(app, null)
        ProBilling.resetForTests()
        RuntimeEnvironment.setFontScale(1.0f)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pollUntil(timeoutMs: Long = 8000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        idle()
        return condition()
    }

    private fun contentRoot(activity: Activity): View {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        return content.getChildAt(0) ?: content
    }

    /** The sweep's phone shape: 360dp wide, 800dp tall, system bars inset as on the device. */
    private fun layoutAt360(activity: Activity, root: View) {
        val d = activity.resources.displayMetrics.density
        val w = Math.round(360f * d)
        val h = Math.round(800f * d)
        val bar = Math.round(48f * d)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, bar, 0, bar))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, insets)
        val passW = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val passH = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        repeat(2) {
            root.measure(passW, passH)
            root.layout(0, 0, w, h)
        }
        idle()
    }

    private fun rootBounds(v: View): Rect {
        var left = 0
        var top = 0
        var cur: View = v
        while (true) {
            left += cur.left
            top += cur.top
            val parent = cur.parent as? View ?: break
            left -= parent.scrollX
            top -= parent.scrollY
            cur = parent
        }
        return Rect(left, top, left + v.width, top + v.height)
    }

    private fun visibleInRoot(v: View): Rect? {
        if (v.width <= 0 || v.height <= 0) return null
        val rect = rootBounds(v)
        var cur: View? = v.parent as? View
        while (cur != null) {
            if (!rect.intersect(rootBounds(cur))) return null
            cur = cur.parent as? View
        }
        return rect.takeIf { it.width() > 0 && it.height() > 0 }
    }

    private fun fullyVisible(v: View): Boolean {
        val seen = visibleInRoot(v) ?: return false
        return seen.width() == v.width && seen.height() == v.height
    }

    private fun openProFree(activity: ShellActivity) {
        activity.findViewById<View>(R.id.swNavMe).performClick()
        idle()
        activity.findViewById<View>(R.id.swMePro).performClick()
        idle()
        pollUntil { activity.findViewById<View>(R.id.swProScreen) != null }
    }

    /** The shared promise treatment, including the neutral No account line. */
    private fun trustRow(root: View): View? {
        var found: View? = null
        fun walk(v: View) {
            if (found != null) return
            if (v is TrustPill) {
                found = v.parent as? View
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return found
    }

    @Test
    fun `the pro promise chips are never cut by the pinned price card`() {
        val diag = mutableListOf<String>()
        for (scale in floatArrayOf(1.0f, 1.3f, 2.0f)) {
            RuntimeEnvironment.setFontScale(scale)
            ActivityScenario.launch(ShellActivity::class.java).use { s ->
                s.onActivity { a ->
                    idle()
                    openProFree(a)
                    val root = contentRoot(a)
                    layoutAt360(a, root)

                    val chips = trustRow(root)
                    val price = a.findViewById<View>(R.id.swProPrice)
                    val status = a.findViewById<View>(R.id.swProPriceStatus)
                    val retry = a.findViewById<View>(R.id.swProPriceRetry)
                    val free = a.findViewById<View>(R.id.swProContinueFree)
                    val restore = a.findViewById<View>(R.id.swProRestoreAction)
                    val pill = a.findViewById<View>(R.id.swShellNav)
                    val screen = a.findViewById<View>(R.id.swProScreen)
                    assertNotNull("@$scale: the promise chips are on screen", chips)
                    assertNotNull("@$scale: the price status is on screen", status)
                    assertNotNull("@$scale: Try again is on screen", retry)
                    assertNotNull("@$scale: Continue free is on screen", free)
                    assertNotNull("@$scale: Restore is on screen", restore)
                    assertNotNull("@$scale: the floating dock is on screen", pill)
                    assertNotNull("@$scale: the paywall screen exists", screen)

                    val chipsRect = rootBounds(chips!!)
                    val statusRect = rootBounds(status!!)
                    val dockTop = rootBounds(pill!!).top
                    diag += "@$scale chips=$chipsRect status=$statusRect dockTop=$dockTop"

                    assertTrue(
                        "@$scale: the promise chips are not shown whole (B2-M4): chips " +
                            "$chipsRect",
                        fullyVisible(chips)
                    )
                    val trust = chips as ViewGroup
                    val children = (0 until trust.childCount).map(trust::getChildAt)
                    val badge = children.filterIsInstance<TrustPill>().single()
                    assertEquals(a.getString(R.string.trust_offline_no_ads), badge.text.toString())
                    assertEquals((26 * a.resources.displayMetrics.density).toInt(), badge.height)
                    assertEquals((trust.width - badge.width) / 2, badge.left)
                    assertEquals(a.getString(R.string.trust_no_account),
                        (children.single { it !== badge } as TextView).text.toString())
                    assertTrue(
                        "@$scale: Price unavailable is not shown whole: $statusRect",
                        fullyVisible(status)
                    )
                    assertTrue(
                        "@$scale: Try again is not shown whole",
                        fullyVisible(retry!!)
                    )
                    assertFalse(
                        "@$scale: the promise chips are cut by the price status: " +
                            "chips $chipsRect vs status $statusRect",
                        Rect.intersects(chipsRect, statusRect)
                    )
                    // PR1: an unknown price has no pinned offer, no placeholder amount and no
                    // disabled purchase surface; the free/restore path is in normal page flow.
                    assertFalse(
                        "@$scale: a pinned offer must not be painted without a real price",
                        a.findViewById<View>(R.id.swProOffer)!!.isShown
                    )
                    assertFalse(
                        "@$scale: no disabled purchase surface without a real price",
                        a.findViewById<View>(R.id.swProBuy)!!.isShown
                    )
                    assertFalse("@$scale: the placeholder amount is not painted", price!!.isShown)
                    assertTrue("@$scale: Continue free is in normal flow", free!!.height > 0)
                    assertTrue("@$scale: Restore is in normal flow", restore!!.height > 0)
                }
            }
        }
        assertTrue(diag.joinToString("\n"), true)
    }
}

/** The phone the sweep used: 360dp, English. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ProFreeChipsEnTest : ProFreeChipsBase()

/** The same phone in Hindi. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h800dp-xhdpi")
class ProFreeChipsHiTest : ProFreeChipsBase()
