package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RenderMatrix evidence for every kit component and its meaningful states. Each PNG is written
 * to `build/test-results/testDebugUnitTest/kit-renders/<screen>/` and checked by
 * [KitUiInvariants]. The negative controls live in [KitUiInvariantsControlTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class KitRenderTest {

    private fun bg(context: Context): Int =
        androidx.core.content.ContextCompat.getColor(context, R.color.tok_bg)

    private fun surface(context: Context): Int =
        androidx.core.content.ContextCompat.getColor(context, R.color.tok_surface)

    private fun hi(context: Context): Boolean =
        context.resources.configuration.locales[0].language == "hi"

    private fun text(context: Context, value: CharSequence, size: Float, colour: Int): TextView =
        SwStyle.text(context, size, colour).apply {
            text = value
            maxLines = 6
            ellipsize = null
        }

    private fun column(context: Context, paddingDp: Int = 0): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (paddingDp > 0) {
                val p = SwStyle.dp(context, paddingDp.toFloat())
                setPadding(p, p, p, p)
            }
        }

    private fun hostContent(activity: Activity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg(activity))
    }

    private fun bodyText(activity: Activity, copy: String): TextView =
        text(activity, copy, SwType.BODY_SP, SwStyle.color(activity, R.color.tok_text_2)).apply {
            tag = "content"
            setPadding(
                SwStyle.dp(activity, 16f), SwStyle.dp(activity, 16f),
                SwStyle.dp(activity, 16f), SwStyle.dp(activity, 16f)
            )
        }

    // ---- C1 ------------------------------------------------------------------------------

    private fun primaryScreen(activity: Activity, state: String): View {
        val root = hostContent(activity)
        val content = bodyText(
            activity,
            "Photo ready. Check the size, then save it to your phone. " +
                "Nothing leaves your phone."
        )
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val bar = SwPrimaryBar(activity).apply {
            setPrimary(if (hi(activity)) "फ़ोन में सहेजें" else "Save to phone", R.drawable.ic_sym_download)
            tag = "bar"
        }
        when (state) {
            "disabled" -> bar.setActionEnabled(false)
            "working" -> bar.setWorking(if (hi(activity)) "सहेजा जा रहा है…" else "Saving…")
        }
        root.addView(bar)
        return root
    }

    @Test
    fun c1PrimaryBarDefaultDisabledWorking() {
        for (state in listOf("default", "disabled", "working")) {
            KitRenderMatrix.render(
                screen = "c1-primary-$state",
                content = { primaryScreen(it, state) },
                options = { _, root ->
                    KitUiInvariants.Options(
                        primary = listOf(root.findViewById(R.id.swPrimaryAction)),
                        actions = listOf(root.findViewById(R.id.swPrimaryAction)),
                        noOverlap = listOf(root.findViewWithTag<View>("content") to
                            root.findViewWithTag<View>("bar")),
                        maxFilledPrimaries = 1,
                        checkTouchTargets = state != "working"
                    )
                }
            )
        }
    }

    // ---- C2 ------------------------------------------------------------------------------

    private fun railScreen(activity: Activity, j4: Boolean): View {
        val root = hostContent(activity)
        val content = bodyText(
            activity,
            if (j4) "Drag over what you want to hide." else "Tap the page to place your signature."
        )
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val pager = SwPagePager(activity).apply { bind(1, 6) }
        val pagerHost = FrameLayout(activity).apply {
            setPadding(0, SwStyle.dp(activity, 4f), 0, SwStyle.dp(activity, 4f))
            addView(pager, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ))
        }
        root.addView(pagerHost)
        val rail = SwEditorToolRail(activity).apply {
            tag = "rail"
            if (j4) {
                setTools(
                    listOf(
                        SwEditorToolRail.EditorTool(
                            "hide",
                            if (hi(activity)) "छिपाएँ" else "Hide box",
                            R.drawable.ic_sw_private, checkable = true, checked = true
                        ),
                        SwEditorToolRail.EditorTool(
                            "select",
                            if (hi(activity)) "चुनें" else "Select",
                            R.drawable.ic_sw_checkbox_on
                        ),
                        SwEditorToolRail.EditorTool(
                            "find",
                            if (hi(activity)) "खोजें" else "Find",
                            R.drawable.ic_sw_search_pages
                        )
                    )
                )
            } else {
                setTools(
                    listOf(
                        SwEditorToolRail.EditorTool(
                            "sign",
                            if (hi(activity)) "हस्ताक्षर" else "Sign",
                            R.drawable.ic_sym_check
                        ),
                        SwEditorToolRail.EditorTool(
                            "text",
                            if (hi(activity)) "टेक्स्ट" else "Text",
                            R.drawable.ic_sw_text_size
                        ),
                        SwEditorToolRail.EditorTool(
                            "date",
                            if (hi(activity)) "तारीख़" else "Date",
                            R.drawable.ic_sw_saved
                        )
                    )
                )
            }
        }
        root.addView(rail)
        root.addView(SwPrimaryBar(activity).apply {
            setPrimary(
                if (j4) {
                    if (hi(activity)) "समीक्षा" else "Review"
                } else {
                    if (hi(activity)) "कॉपी सहेजें" else "Save copy"
                }
            )
        })
        return root
    }

    @Test
    fun c2EditorToolRails() {
        for (j4 in listOf(true, false)) {
            KitRenderMatrix.render(
                screen = if (j4) "c2-tool-rail-hide" else "c2-tool-rail-sign",
                content = { railScreen(it, j4) },
                options = { _, root ->
                    val rail = root.findViewWithTag<SwEditorToolRail>("rail")
                    val more = (rail.moreButton as View)
                    KitUiInvariants.Options(
                        primary = listOf(more),
                        actions = (0 until rail.childCount).map { rail.getChildAt(it) },
                        maxFilledPrimaries = 0,
                        noOverlap = listOf(root.findViewWithTag<View>("content") to rail)
                    )
                }
            )
        }
    }

    // ---- C3 ------------------------------------------------------------------------------

    private fun pagerScreen(activity: Activity, review: Boolean): View {
        val root = hostContent(activity)
        root.addView(bodyText(activity, "The page stays the largest object."), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val pager = SwPagePager(activity).apply {
            tag = "pager"
            if (review) {
                bind(3, 6)
                setCounter(
                    activity.getString(R.string.kit_page_of_to_check, 1, 2),
                    activity.getString(R.string.kit_page_of_to_check, 1, 2)
                )
                setNavigationEnabled(true, false)
            } else {
                bind(1, 6)
            }
        }
        val host = FrameLayout(activity).apply {
            setPadding(0, SwStyle.dp(activity, 8f), 0, SwStyle.dp(activity, 8f))
            addView(pager, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ))
        }
        root.addView(host)
        root.addView(SwPrimaryBar(activity).apply { setPrimary("Save copy") })
        return root
    }

    @Test
    fun c3PagePager() {
        for (review in listOf(false, true)) {
            KitRenderMatrix.render(
                screen = if (review) "c3-pager-review" else "c3-pager-page",
                content = { pagerScreen(it, review) },
                options = { _, root ->
                    val pager = root.findViewWithTag<SwPagePager>("pager")
                    KitUiInvariants.Options(
                        primary = listOf(pager.nextButton),
                        actions = listOf(pager, pager.previousButton, pager.nextButton),
                        maxWidths = listOf(pager to 244f)
                    )
                }
            )
        }
    }

    // ---- C4 ------------------------------------------------------------------------------

    private fun commandSheet(activity: Activity): SwSheet {
        val hindi = hi(activity)
        fun t(en: String, hi: String) = if (hindi) hi else en
        val sheet = SwSheet.builder(activity)
            .setTitle(t("More", "और"))
            .setCommands(
                listOf(
                    SwSheetCommandGroup(
                        t("Edit", "संपादन"),
                        listOf(
                            SwSheetCommand("rename", t("Rename copy", "कॉपी का नाम बदलें"), R.drawable.ic_sym_drive_file_rename),
                            SwSheetCommand("rotate", t("Rotate page", "पृष्ठ घुमाएँ"), R.drawable.ic_sw_rotate),
                            SwSheetCommand("find", t("Find text", "टेक्स्ट खोजें"), R.drawable.ic_sw_search_pages)
                        )
                    ),
                    SwSheetCommandGroup(
                        t("Page & zoom", "पृष्ठ और ज़ूम"),
                        listOf(
                            SwSheetCommand("page", t("Go to page", "पृष्ठ पर जाएँ"), R.drawable.ic_sw_focus_page),
                            SwSheetCommand("fit", t("Fit to width", "चौड़ाई में फ़िट करें"), R.drawable.ic_sym_aspect_ratio)
                        )
                    ),
                    SwSheetCommandGroup(
                        t("Help", "सहायता"),
                        listOf(SwSheetCommand("help", t("How hiding works", "छिपाना कैसे काम करता है"), R.drawable.ic_sym_info))
                    ),
                    SwSheetCommandGroup(
                        null,
                        listOf(
                            SwSheetCommand(
                                "trash", t("Move original to Trash", "मूल फ़ाइल ट्रैश में डालें"),
                                R.drawable.ic_sw_delete, destructive = true
                            )
                        )
                    )
                )
            ) {}
            .build()
        return sheet
    }

    @Test
    fun c4ActionSheetCommands() {
        KitRenderMatrix.render(
            screen = "c4-sheet-commands",
            heightDp = 1100,
            content = { activity ->
                val sheet = commandSheet(activity)
                val root = sheet.view
                (root.parent as? ViewGroup)?.removeView(root)
                (root as ViewGroup).apply { tag = "sheet" }
            },
            options = { _, root ->
                val sheet = root
                KitUiInvariants.Options(
                    primary = listOf(sheet.findViewById(R.id.swSheetClose)),
                    actions = listOf(sheet.findViewById(R.id.swSheetClose)),
                    texts = sheet.findViewById<ViewGroup>(R.id.swSheetCommands)
                        ?.let { list ->
                            (0 until list.childCount).map { list.getChildAt(it) }
                        } ?: emptyList(),
                    maxFilledPrimaries = 0
                )
            }
        )
    }

    // ---- C5 ------------------------------------------------------------------------------

    private fun chipsScreen(activity: Activity): View {
        val root = hostContent(activity)
        val content = column(activity, paddingDp = 16)
        content.addView(text(activity, if (hi(activity)) "कौन सी कॉपियाँ?" else "Which copies?", SwType.BODY_SP,
            SwStyle.color(activity, R.color.tok_text)))
        val flow = SwFlowLayout(activity)
        val labels = if (hi(activity)) {
            listOf(
                Triple("all", "सभी दस्तावेज़", true),
                Triple("week", "पिछले 7 दिन", false),
                Triple("pdf", "केवल PDF", false),
                Triple("img", "तस्वीरें", true)
            )
        } else {
            listOf(
                Triple("all", "All documents", true),
                Triple("week", "Last 7 days", false),
                Triple("pdf", "PDF only", false),
                Triple("img", "Images", true)
            )
        }
        labels.forEach { (id, label, on) ->
            flow.addView(SwChip(activity).apply {
                this.id = id.hashCode()
                bindChoice(null, label, on)
            })
        }
        content.addView(flow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 8f) })

        content.addView(text(activity, if (hi(activity)) "तरीक़ा" else "Mode", SwType.BODY_SP,
            SwStyle.color(activity, R.color.tok_text)).apply {
            setPadding(0, SwStyle.dp(activity, 24f), 0, SwStyle.dp(activity, 8f))
        })
        content.addView(SwSegmentedControl(activity).apply {
            tag = "segmented"
            setSegments(
                listOf(
                    SwSegmentedControl.Segment("range", if (hi(activity)) "सीमा" else "Range"),
                    SwSegmentedControl.Segment("exact", if (hi(activity)) "सटीक" else "Exact")
                ),
                "exact"
            )
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        content.addView(text(activity, "पूरी तस्वीर या सटीक आकार", SwType.BODY_SP,
            SwStyle.color(activity, R.color.tok_text)).apply {
            setPadding(0, SwStyle.dp(activity, 24f), 0, SwStyle.dp(activity, 8f))
        })
        content.addView(SwSegmentedControl(activity).apply {
            tag = "segmentedHi"
            setSegments(
                listOf(
                    SwSegmentedControl.Segment("whole", "पूरी तस्वीर"),
                    SwSegmentedControl.Segment("exact2", "सटीक आकार")
                ),
                "whole"
            )
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        return root
    }

    @Test
    fun c5ChoiceChipsAndSegments() {
        KitRenderMatrix.render(
            screen = "c5-choice-chips",
            content = { chipsScreen(it) },
            options = { _, root ->
                KitUiInvariants.Options(
                    primary = listOf(root.findViewWithTag<View>("segmented")),
                    maxFilledPrimaries = 0
                )
            }
        )
    }

    // ---- C6 ------------------------------------------------------------------------------

    private fun fakePage(activity: Activity): Drawable {
        val w = 480
        val h = 640
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint().apply { color = Color.rgb(19, 37, 42); strokeWidth = 4f }
        val faint = Paint().apply { color = Color.rgb(180, 195, 199); strokeWidth = 2f }
        canvas.drawRect(28f, 28f, w - 28f, 84f, Paint().apply { color = Color.rgb(224, 241, 243) })
        canvas.drawRect(40f, 46f, 240f, 66f, ink)
        for (i in 0 until 12) {
            val y = 120f + i * 38f
            canvas.drawLine(40f, y, w - 40f, y, faint)
        }
        canvas.drawRect(40f, 590f, 220f, 612f, ink)
        return BitmapDrawable(activity.resources, bitmap)
    }

    private fun resultSummary(activity: Activity): View {
        val root = hostContent(activity)
        val scroll = ScrollView(activity).apply {
            tag = "content"
            isFillViewport = false
            background = null
        }
        val body = column(activity, paddingDp = 16)
        val outcome = SwOutcomeBlock(activity).apply {
            bind(
                if (hi(activity)) "फ़ोटो तैयार है" else "Photo ready",
                if (hi(activity)) "आकार आपकी 20–50 KB सीमा में है।" else "Size is inside your 20–50 KB range.",
                R.drawable.ic_sym_check_circle,
                SwTone.OK
            )
        }
        body.addView(outcome)
        val facts = SwFactsBlock(activity).apply {
            setFacts(
                listOf(
                    SwFactsBlock.Fact.comparison(if (hi(activity)) "आकार" else "Size", "18.6 KB", "42 KB"),
                    SwFactsBlock.Fact(if (hi(activity)) "माप" else "Dimensions", "1654 × 2339 px"),
                    SwFactsBlock.Fact(if (hi(activity)) "फ़ॉर्मैट" else "Format", "JPEG")
                )
            )
        }
        body.addView(facts, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 24f) })
        val receipt = SwReceiptBlock(activity).apply {
            bind(
                if (hi(activity)) "लाइब्रेरी में सहेजा गया" else "Saved to Library",
                if (hi(activity)) "फ़ॉर्म फ़ोटो · 29 नव॰ 2026" else "Form photo · 29 Nov 2026"
            )
            setAction(if (hi(activity)) "खोलें" else "Open") {}
        }
        body.addView(receipt, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 12f) })
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val bar = SwResultActionArea(activity).apply {
            tag = "bar"
            setPrimary(
                if (hi(activity)) "फ़ोन में सहेजें" else "Save to phone",
                R.drawable.ic_sym_download
            )
        }
        root.addView(bar)
        return root
    }

    @Test
    fun c6ResultSummary() {
        KitRenderMatrix.render(
            screen = "c6-result-summary",
            content = { resultSummary(it) },
            options = { _, root ->
                KitUiInvariants.Options(
                    primary = listOf(root.findViewById(R.id.swPrimaryAction)),
                    actions = listOf(root.findViewById(R.id.swPrimaryAction)),
                    noOverlap = listOf(
                        root.findViewWithTag<View>("content") to
                            root.findViewWithTag<View>("bar")
                    ),
                    minFilledPrimaries = 1
                )
            }
        )
    }

    private fun resultProof(activity: Activity): View {
        val root = hostContent(activity)
        val scroll = ScrollView(activity).apply { tag = "content" }
        val body = column(activity, paddingDp = 16)
        val page = fakePage(activity)
        body.addView(text(activity, "Preview", SwType.BODY_SP,
            SwStyle.color(activity, R.color.tok_text)))
        val single = SwPreviewCard(activity).apply {
            setSingle(page, "Saved copy, page 1")
            setExpandable(true, inPlace = true)
        }
        body.addView(single, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 8f) })
        val pair = SwPreviewCard(activity).apply {
            setComparison(page, page, "Original", "Hidden copy")
            setExpandable(true, inPlace = true)
        }
        body.addView(pair, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 24f) })
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(SwResultActionArea(activity).apply {
            tag = "bar"
            setPrimary(
                if (hi(activity)) "साझा करें" else "Share",
                R.drawable.ic_sym_download
            )
        })
        return root
    }

    @Test
    fun c6ResultProof() {
        KitRenderMatrix.render(
            screen = "c6-result-proof",
            content = { resultProof(it) },
            options = { _, root ->
                KitUiInvariants.Options(
                    primary = listOf(root.findViewById(R.id.swPrimaryAction)),
                    actions = listOf(root.findViewById(R.id.swPrimaryAction)),
                    noOverlap = listOf(
                        root.findViewWithTag<View>("content") to
                            root.findViewWithTag<View>("bar")
                    ),
                    minFilledPrimaries = 1
                )
            }
        )
    }

    // ---- C7 ------------------------------------------------------------------------------

    private fun rowsScreen(activity: Activity): View {
        val root = hostContent(activity)
        val body = column(activity, paddingDp = 16)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = SwStyle.groupCard(activity)
        }
        card.addView(SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_settings,
                if (hi(activity)) "रूप" else "Appearance",
                if (hi(activity)) "थीम, टेक्स्ट आकार और भाषा" else "Theme, text size and language"
            )
        })
        card.addView(SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_saved,
                if (hi(activity)) "कॉपियाँ अपने आप सहेजें" else "Save copies automatically",
                trailing = SwSettingRow.Trailing.SWITCH, checked = true
            )
        })
        card.addView(SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_font,
                if (hi(activity)) "टेक्स्ट आकार" else "Text size",
                trailing = SwSettingRow.Trailing.VALUE,
                value = if (hi(activity)) "बड़ा" else "Large"
            )
        })
        card.addView(SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_private,
                if (hi(activity)) "छिपे पृष्ठ" else "Hidden pages",
                trailing = SwSettingRow.Trailing.RADIO, checked = true
            )
        })
        card.addView(SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sym_error,
                if (hi(activity)) "ट्रैश से हटाएँ" else "Delete from Trash",
                trailing = SwSettingRow.Trailing.NONE, destructive = true
            )
        })
        body.addView(card)
        root.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        return root
    }

    @Test
    fun c7SettingsRows() {
        KitRenderMatrix.render(
            screen = "c7-settings-rows",
            content = { rowsScreen(it) },
            options = { _, root ->
                val rows = titleRows(root)
                KitUiInvariants.Options(
                    primary = listOf(rows.first()),
                    maxFilledPrimaries = 0
                )
            }
        )
    }

    private fun titleRows(root: View): List<View> {
        val out = mutableListOf<View>()
        KitUiInvariants.walk(root) { if (it is SwSettingRow) out += it }
        return out
    }

    // ---- C8 ------------------------------------------------------------------------------

    private fun bannersScreen(activity: Activity): View {
        val root = hostContent(activity)
        val body = column(activity, paddingDp = 16)
        body.addView(text(activity, "Before you hide", SwType.BODY_SP,
            SwStyle.color(activity, R.color.tok_text)))
        body.addView(SwHelperBanner(activity).apply {
            bind("Drag over what you want to hide.", SwHelperBanner.Kind.NEUTRAL)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 8f) })
        body.addView(SwHelperBanner(activity).apply {
            bind("The hidden area is black in the copy.", SwHelperBanner.Kind.WARN)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 12f) })
        body.addView(SwHelperBanner(activity).apply {
            bind("Couldn't read text on these pages.", SwHelperBanner.Kind.ERROR)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 12f) })
        body.addView(SwHelperBanner(activity).apply {
            bind("Hidden copy saved to Library.", SwHelperBanner.Kind.OK)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 12f) })
        body.addView(SwHelperBanner(activity).apply {
            bind(
                "हाइड करने के लिए जिस हिस्से को छिपाना है उस पर उँगली घुमाएँ।",
                SwHelperBanner.Kind.NEUTRAL
            )
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 12f) })
        root.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        return root
    }

    @Test
    fun c8HelperBanners() {
        KitRenderMatrix.render(
            screen = "c8-helper-banners",
            content = { bannersScreen(it) },
            options = { _, root ->
                val banner = root.findViewById<View>(R.id.swHelperBanner)
                KitUiInvariants.Options(
                    primary = listOf(banner),
                    maxFilledPrimaries = 0
                )
            }
        )
    }
}
