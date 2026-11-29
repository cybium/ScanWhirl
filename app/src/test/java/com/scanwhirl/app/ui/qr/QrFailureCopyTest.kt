package com.scanwhirl.app.ui.qr

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S3 QR failure copy: the scanner's generic reason is already a complete sentence. The old
 * "Could not start the scanner: %1$s" template repeated it twice. A specific reason, when one
 * exists, still uses the template.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QrFailureCopyTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `the generic scanner failure is shown once`() {
        val outcome = scannerFailure(app)
        assertEquals(app.getString(R.string.s1_reason_scanner_failed), outcome.message)
        assertFalse(
            "the cause is not nested inside an equivalent template",
            outcome.message.contains(app.getString(R.string.qr_scanner_error).substringBefore("%"))
        )
        assertNotEquals(
            app.getString(
                R.string.qr_scanner_error,
                app.getString(R.string.s1_reason_scanner_failed)
            ),
            outcome.message
        )
    }

    @Test
    fun `a specific reason keeps the scanner template`() {
        val outcome = scannerFailure(app, R.string.qr_empty_code)
        assertEquals(
            app.getString(R.string.qr_scanner_error, app.getString(R.string.qr_empty_code)),
            outcome.message
        )
    }
}
