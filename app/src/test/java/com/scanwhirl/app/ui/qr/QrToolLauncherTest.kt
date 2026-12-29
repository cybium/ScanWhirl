package com.scanwhirl.app.ui.qr
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Activity
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider

import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The QR tile must lead somewhere real: the Pro screen for Free, the scanner for Pro. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QrToolLauncherTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)

    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, false)

    }

    private fun host(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun `QR tile opens the scanner with legacy free preferences`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val activity = host()

        QrToolLauncher.open(activity)
        shadowOf(Looper.getMainLooper()).idle()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(QrActivity::class.java.name, started!!.component?.className)
    }
}
