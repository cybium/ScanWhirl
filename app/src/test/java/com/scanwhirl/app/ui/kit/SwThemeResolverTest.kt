package com.scanwhirl.app.ui.kit

import android.app.Application
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 *  - layoutsResolveTokensThroughThemeAttrs / chromeDrawablesUseThemeAttrs /
 *    brandMarksFollowTheThemeAccent (1.4 G3): the XML chrome keeps resolving
 *    through swTok* attrs - no @color/tok_ in res/layout, no cyan_primary /
 *    rv_* in the migrated chrome drawables, no colorControlNormal vector
 *    tints, and the brand marks tint rings with the accent and the page with
 *    on-accent instead of pinning sw_scan / sw_paper / the paper keyline.
 *  - proHeroLeafIsSelfDrawnGold (U1): the Pro hero is a leaf drawn for us,
 *    gold through the tok_pro token pair, not the frozen ScanWhirl mark.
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

    // ---- 1.4 G3 chrome gates ----------------------------------------------

    /**
     * The layouts resolve every token through ?attr/swTok*. A static
     * @color/tok_ reference would ignore the active def overlay.
     */
    @Test
    fun layoutsResolveTokensThroughThemeAttrs() {
        val layoutDir = File("src/main/res/layout")
        val files = layoutDir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
        assertTrue("no layouts found under ${layoutDir.absolutePath}", files.isNotEmpty())
        val forbidden = Regex("""@color/tok_[A-Za-z0-9_]+""")
        val offenders = files.flatMap { file ->
            forbidden.findAll(file.readText()).map { "${file.name}: ${it.value}" }.toList()
        }
        assertTrue(
            "res/layout must reference ?attr/swTok*, never static tok_ colours: $offenders",
            offenders.isEmpty()
        )
    }

    /**
     * The chrome drawables migrated by G3 (brand marks, scan sweep, Pro tile
     * and banner) resolve through swTok* attrs, not the legacy cyan_primary /
     * rv_* aliases, and the Scan pill no longer pins the brand cyan face.
     */
    @Test
    fun chromeDrawablesUseThemeAttrs() {
        val chrome = listOf(
            "ic_brand_mark.xml", "ic_brand_mark_gold.xml", "ic_sw_brand_mark.xml",
            "bg_scan_line.xml", "bg_pro_tile.xml", "bg_pro_banner.xml"
        )
        val dir = File("src/main/res/drawable")
        val missing = chrome.filterNot { File(dir, it).isFile }
        assertTrue("migrated chrome drawables are missing: $missing", missing.isEmpty())
        val forbidden = Regex("""@color/(cyan_primary|rv_[A-Za-z0-9_]+)""")
        val offenders = chrome.flatMap { name ->
            forbidden.findAll(File(dir, name).readText()).map { "$name: ${it.value}" }.toList()
        }
        assertTrue(
            "chrome drawables must use swTok* theme attrs, not cyan_primary / rv_*: $offenders",
            offenders.isEmpty()
        )
        val shell = File(
            "src/main/java/com/scanwhirl/app/ui/shell/ShellActivity.kt"
        ).readText()
        assertFalse(
            "the Scan pill must not pin the brand cyan face",
            shell.contains("R.color.scan_face")
        )
        assertTrue(
            "the Scan pill derives its gradient from SwStyle.scanGradient",
            shell.contains("SwStyle.scanGradient(")
        )
    }

    /**
     * Owner 1.4: the brand mark is tinted per active theme (only the drawing is
     * frozen). Rings and keyline follow the accent, the page follows on-accent;
     * Gold Leaf keeps the gold identity because its accent IS the palette gold.
     */
    @Test
    fun brandMarksFollowTheThemeAccent() {
        val drawables = File("src/main/res/drawable")
        val pinned = listOf(
            "@color/sw_scan", "@color/sw_paper", "@color/brand_paper_keyline",
            "@color/gold_pro_primary"
        )
        for (name in listOf("ic_brand_mark.xml", "ic_brand_mark_gold.xml", "ic_sw_brand_mark.xml")) {
            val text = File(drawables, name).readText()
            for (literal in pinned) {
                assertFalse("$name must not pin $literal", text.contains(literal))
            }
            assertTrue(
                "$name tints the rings with the theme accent",
                text.contains("?attr/swTokAccent")
            )
            assertTrue(
                "$name tints the page with on-accent",
                text.contains("?attr/swTokOnAccent")
            )
        }
        val materialTints = drawables.listFiles { f -> f.isFile && f.name.endsWith(".xml") }
            .orEmpty()
            .filter { it.readText().contains("?attr/colorControlNormal") }
            .map { it.name }
        assertTrue(
            "vectors must tint with swTok*, not the Material colorControlNormal: $materialTints",
            materialTints.isEmpty()
        )
    }

    /**
     * U1: the Pro hero leaf is ours - drawn for ScanWhirl, gold through the
     * tok_pro token pair, and never the frozen ScanWhirl mark geometry.
     */
    @Test
    fun proHeroLeafIsSelfDrawnGold() {
        val leaf = File("src/main/res/drawable/ic_pro_leaf.xml")
        assertTrue("ic_pro_leaf.xml exists", leaf.isFile)
        val text = leaf.readText()
        assertTrue("the leaf body is the Pro gold token", text.contains("?attr/swTokPro"))
        assertTrue("the vein is the soft Pro gold token", text.contains("?attr/swTokProSoft"))
        assertFalse(
            "the leaf must not pin a gold literal",
            text.contains("@color/gold_pro_primary")
        )
        assertFalse(
            "the leaf is not the ScanWhirl mark (no accent/on-accent page geometry)",
            text.contains("?attr/swTokAccent") || text.contains("?attr/swTokOnAccent")
        )
        val pro = File("src/main/java/com/scanwhirl/app/ui/shell/ProScreen.kt").readText()
        assertTrue("the Pro hero uses the leaf", pro.contains("R.drawable.ic_pro_leaf"))
        assertFalse(
            "the Pro hero no longer draws the brand mark",
            pro.contains("R.drawable.ic_brand_mark_gold")
        )
    }

    private companion object {
        /** res/values/colors_tokens.xml: 38 tok_ ids (counted at Muse-P1). */
        const val EXPECTED_TOK_IDS = 38

        /** values/colors*.xml: 140 entries of the form @color/tok_* (Muse-P1). */
        const val EXPECTED_ALIAS_ENTRIES = 140
    }
}
