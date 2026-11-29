package com.scanwhirl.app.ui.kit

import android.app.Application
import android.view.Gravity
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.ui.kit.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F5 (1.3.0 look): a Home quick tile centres its 48dp glyph plate and its name in the tile's
 * own column. W5c 63c5074f had pinned both to the left edge, which made the row look slid off
 * the screen and put the first plate at ~4dp instead of the released 20dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ToolTileQuickEdgeTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `a quick tile centres its glyph plate and label`() {
        val tile = ToolTile(app).apply {
            asQuick()
            bind(ToolRegistry.byId("read_text")!!)
        }
        val density = app.resources.displayMetrics.density
        val dp = { value: Float -> (value * density).toInt() }
        tile.measure(
            View.MeasureSpec.makeMeasureSpec(dp(88f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        tile.layout(0, 0, tile.measuredWidth, tile.measuredHeight)

        val expectedLeft = dp(20f)
        // iconBox is a child of iconSlot, so its own left is always 0; the plate's position
        // in the tile is the slot's left.
        assertEquals(
            "the 48dp icon plate is centred in the 88dp column",
            expectedLeft,
            tile.iconSlot.left
        )
        assertEquals(
            "the label is centred on the same column",
            Gravity.CENTER_HORIZONTAL,
            tile.labelView.gravity and Gravity.HORIZONTAL_GRAVITY_MASK
        )
        org.junit.Assert.assertTrue("the label is still whole", tile.labelView.text.isNotBlank())
    }
}
