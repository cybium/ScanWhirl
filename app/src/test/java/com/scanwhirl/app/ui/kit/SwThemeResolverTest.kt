package com.scanwhirl.app.ui.kit

import android.app.Application
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Kind: VISUAL-GATE | Screen: kit/theme | Round: Muse-P1-RESOLVER
 *
 * Phase 1 step 1 gate (SLOT-step1-resolver-brief): proves the SwStyle.color
 * resolver migration against the real resource graph.
 *  - tableCoverage: the resId -> attrId table covers 100% of the tok_ ids in
 *    colors_tokens.xml, each mapped to the swTok* attr its name implies.
 *  - aliasCoverage: every legacy alias entry in values/colors*.xml that points
 *    at a tok_ id resolves through that token's attr (alias -> tok first).
 *  - sentinelOverrides: a wrapper theme overriding swTokSurface to #123456
 *    makes SwStyle.color return the sentinel, proving resolution goes through
 *    the theme and not the raw @color resource.
 *  - signatureOverlayResolves: the Signature / Signature.Night overlays resolve
 *    their own palette entries (Night stays night under the notnight qualifier,
 *    because the overlay colours are qualifier-invariant).
 *  - fallbackWithoutOverlay: under plain Base.Theme.ScanWhirl the swTok*
 *    contract resolves to the static token palette, and SwStyle.color still
 *    equals ContextCompat.getColor for a token and an alias, so the default
 *    theme stays pixel-identical.
 *
 * Existing exact-hex pins (W5aFoundationsTest) remain the Signature
 * pixel-identity proof and are not touched by this class.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class SwThemeResolverTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun colorFields(): Map<String, Int> =
        R.color::class.java.fields.associate { it.name to it.getInt(null) }

    private fun attrFields(): Map<String, Int> =
        R.attr::class.java.fields.associate { it.name to it.getInt(null) }

    /** tok_surface_2 -> swTokSurface2, the contract naming rule. */
    private fun expectedAttrName(tok: String): String =
        "swTok" + tok.removePrefix("tok_").split("_")
            .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }

    /**
     * The alias inventory straight from the resource sources: every
     * `<color name="X">@color/tok_Y</color>` in values/colors*.xml.
     */
    private fun sourceAliases(): Map<String, String> {
        val values = File("src/main/res/values")
        val files = values.listFiles { f -> f.isFile && f.name.matches(Regex("colors.*\\.xml")) }
            ?: emptyArray()
        val pattern = Regex("""<color name="([A-Za-z0-9_]+)">@color/(tok_[A-Za-z0-9_]+)</color>""")
        val out = LinkedHashMap<String, String>()
        for (file in files.toList().sortedBy { it.name }) {
            for (match in pattern.findAll(file.readText())) {
                out[match.groupValues[1]] = match.groupValues[2]
            }
        }
        return out
    }

    @Test
    fun tableCoverage() {
        val colors = colorFields()
        val attrs = attrFields()
        val tokIds = colors.filterKeys { it.startsWith("tok_") }
        assertEquals(
            "tok_ ids in res/values/colors_tokens.xml (42 colours = 38 tok_ + 4 scan_*)",
            EXPECTED_TOK_IDS, tokIds.size
        )
        val uncovered = tokIds.filterValues { SwStyle.attrFor(it) == 0 }.keys.toList()
        assertTrue("tok_ ids missing from the SwStyle token table: $uncovered", uncovered.isEmpty())
        for ((name, id) in tokIds) {
            val attrName = expectedAttrName(name)
            val attrId = attrs[attrName]
            assertTrue("R.attr.$attrName is declared for $name", attrId != null)
            assertEquals("$name resolves through ?attr/$attrName", attrId, SwStyle.attrFor(id))
        }
        assertEquals(
            "one distinct attr per tok_ id",
            tokIds.size, tokIds.values.map { SwStyle.attrFor(it) }.toSet().size
        )
    }

    @Test
    fun aliasCoverage() {
        val colors = colorFields()
        val aliases = sourceAliases()
        assertEquals(
            "alias entries pointing at tok_ ids in values/colors*.xml at Muse-P1",
            EXPECTED_ALIAS_ENTRIES, aliases.size
        )
        for ((alias, target) in aliases) {
            val aliasId = colors[alias] ?: error("R.color.$alias is missing")
            val targetId = colors[target] ?: error("R.color.$target is missing")
            assertEquals(
                "$alias must resolve through $target",
                SwStyle.attrFor(targetId), SwStyle.attrFor(aliasId)
            )
            assertTrue("$alias is in the SwStyle token table", SwStyle.attrFor(aliasId) != 0)
        }
    }

    @Test
    fun sentinelOverrides() {
        val themed = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_ResolverSentinel)
        val sentinel = 0xFF123456.toInt()
        assertTrue(
            "the sentinel differs from the raw token",
            ContextCompat.getColor(app, R.color.tok_surface) != sentinel
        )
        assertEquals(
            "tok_surface resolves the overridden swTokSurface",
            sentinel, SwStyle.color(themed, R.color.tok_surface)
        )
        assertEquals(
            "a legacy alias resolves through its token's attr",
            sentinel, SwStyle.color(themed, R.color.glass_surface)
        )
    }

    @Test
    fun signatureOverlayResolves() {
        // Default qualifiers are notnight; the Night overlay must still give
        // the night hexes because every overlay entry lives in values/.
        val light = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Signature)
        val night = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Signature_Night)
        for (tok in listOf(R.color.tok_surface, R.color.tok_accent, R.color.tok_cat_study)) {
            assertEquals(
                "${app.resources.getResourceEntryName(tok)} under Signature",
                ContextCompat.getColor(app, signatureEntry(tok, night = false)),
                SwStyle.color(light, tok)
            )
            assertEquals(
                "${app.resources.getResourceEntryName(tok)} under Signature.Night",
                ContextCompat.getColor(app, signatureEntry(tok, night = true)),
                SwStyle.color(night, tok)
            )
        }
    }

    /** signature_theme_<light|night>_<tok> via the R.color table (no hex here). */
    private fun signatureEntry(tok: Int, night: Boolean): Int {
        val tokName = app.resources.getResourceEntryName(tok)
        val entry = "signature_theme_${if (night) "night" else "light"}_$tokName"
        return colorFields()[entry] ?: error("R.color.$entry is missing")
    }

    @Test
    fun fallbackWithoutOverlay() {
        val plain = ContextThemeWrapper(app, R.style.Base_Theme_ScanWhirl)
        val value = TypedValue()
        // G2 fix: the base theme now carries the static token defaults (Signature's
        // values) so a layout inflated without a def overlay still resolves ?attr/swTok*.
        assertTrue(
            "Base.Theme.ScanWhirl resolves swTok* to the static token palette",
            plain.theme.resolveAttribute(R.attr.swTokSurface, value, true)
        )
        assertEquals(
            ContextCompat.getColor(app, R.color.tok_surface), value.data
        )
        for (res in listOf(R.color.tok_surface, R.color.glass_surface)) {
            assertEquals(
                "${plain.resources.getResourceEntryName(res)} keeps the raw colour",
                ContextCompat.getColor(plain, res), SwStyle.color(plain, res)
            )
        }
    }

    private companion object {
        /** res/values/colors_tokens.xml: 38 tok_ ids (counted at Muse-P1). */
        const val EXPECTED_TOK_IDS = 38

        /** values/colors*.xml: 140 entries of the form @color/tok_* (Muse-P1). */
        const val EXPECTED_ALIAS_ENTRIES = 140
    }
}
