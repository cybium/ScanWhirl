package com.scanwhirl.app.ui.kit

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.LegacyAccessPrefs
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FreeEditionTest {
    @Test fun registryKeepsFormerlyPaidToolsAvailable() {
        val ready = ToolRegistry.all.filter { it.status == ToolStatus.READY }.map { it.id }.toSet()
        val required = setOf("batch_tools", "to_word", "to_excel", "to_powerpoint", "sign",
            "add_text", "draw", "highlight", "watermark", "page_numbers", "stamp", "redact",
            "link_index", "pdfa", "qr_code")
        assertTrue("Missing ready tools: " + (required - ready), ready.containsAll(required))
        assertTrue(ToolRegistry.all.none { it.pro })
        assertTrue(ToolJob.entries.none { it.pro })
        assertEquals(0, ToolRegistry.proCount())
    }

    @Test fun everyPaletteWorksWithEveryHistoricalPurchaseState() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val original = Prefs.themeId(app)
        val prefs = app.getSharedPreferences("scanwhirl_prefs", 0)
        try {
            for (paid in listOf(false, true)) for (override in listOf(null, false, true)) {
                LegacyAccessPrefs.setPro(app, paid)
                LegacyAccessPrefs.setTestOverride(app, override)
                for (theme in SwThemeDef.entries) {
                    Prefs.setThemeId(app, theme.id)
                    assertEquals(theme, SwThemeDef.current(app))
                }
            }
            prefs.edit().putString("pro_unlocked", "legacy").putString("pro_test_override", "damaged").commit()
            Prefs.setThemeId(app, SwThemeDef.AMBER.id)
            assertEquals(SwThemeDef.AMBER, SwThemeDef.current(app))
        } finally {
            Prefs.setThemeId(app, original ?: SwThemeDef.SIGNATURE.id)
            prefs.edit().remove("pro_unlocked").remove("pro_test_override").commit()
        }
    }
}
