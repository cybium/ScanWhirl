package com.scanwhirl.app.ui.kit

import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.ToolLaunch
import com.scanwhirl.app.util.Prefs
import java.util.Locale

/** v2 UI: 03_tools_hub — the seven catalogue groups, in mockup order. */
enum class ToolGroup { CREATE, ORGANIZE, OPTIMIZE, CONVERT, EDIT, SECURE, TEXT }

/**
 * B4-TOOLS: the seven jobs from UI_PLAN §0b, in the order a person reads them. The Tools tab
 * is organised by what the person wants done, not by this catalogue's internal groups; the
 * tools themselves stay in [ToolGroup] for the rest of the app.
 *
 * [pro] is true for a job whose tools are all Pro work (UI_PLAN writes "Sign and mark up
 * (Pro)"). The badge is only drawn in a Free build, like every other Pro marker.
 */
enum class ToolJob(val title: Int, val pro: Boolean = false) {
    SMALLER(R.string.tools_job_smaller),
    ORGANISE(R.string.tools_job_organise),
    MARKUP(R.string.tools_job_markup, pro = true),
    PRIVATE(R.string.tools_job_private),
    TEXT(R.string.tools_job_text),
    FORMAT(R.string.tools_job_format),
    NEW(R.string.tools_job_new)
}

enum class ToolStatus { READY, BUILD, SOON }

/**
 * B3: the three named student jobs that lead the Tools hub, in the approved order
 * (`frontend-v09/core/shell.js:77-81`, APPROVALS B3). Each is a direct door to a real
 * tool — the same [ToolHost.launchTool] path a tile uses — not a paragraph or a
 * second "All tools" tap. The copy is one short line in both languages.
 */
enum class StudentJob(val toolId: String, val title: Int) {
    FORM_READY("form_ready", R.string.student_job_form_ready),
    SIGN("sign", R.string.student_job_sign),
    HIDE_INFO("redact", R.string.student_job_hide_info)
}

/** What a tool does when it is tapped; implemented by the v2 shell. */
interface ToolHost {
    /** Open the real screen (or the closest real action) for a tool. */
    fun open(tool: SwTool)

    /** The honest non-dead-end: a "Coming soon" sheet with one line. */
    fun comingSoon(tool: SwTool)

    /**
     * v2 UI: 06_pro — a Pro tool tapped in a Free build. Return true when the
     * host handled it (the shell shows the Pro screen); false lets it run.
     */
    fun proGate(tool: SwTool): Boolean = false
}

/**
 * The one place a tool tap is dispatched: Free + Pro tool goes to the Pro
 * screen, everything else runs its launch. Tools hub, its Recent row, Home
 * quick row and the Library create row all funnel here.
 *
 * T1 (owner-approved 2026-11-20): a tool that really launches is recorded as
 * recent here — the single choke point, so every door records the same way. A
 * Pro tool a Free person was gated away from is not recorded (it never ran),
 * and a Coming-soon entry has no row to tap.
 */
fun ToolHost.launchTool(tool: SwTool) {
    if (tool.pro && proGate(tool)) return
    (this as? android.content.Context)?.let { Prefs.recordRecentTool(it, tool.id) }
    tool.launch(this, tool)
}

/**
 * v2 UI: 03_tools_hub — one catalogue entry per tool in 70_APP_DESIGN.md §3.
 *
 * Other lanes change only their own tools' [status] and [launch] lines.
 */
data class SwTool(
    val id: String,
    val group: ToolGroup,
    val title: Int,
    val icon: Int,
    val pro: Boolean,
    val status: ToolStatus,
    val keywords: String,
    val soonNote: Int? = null,
    val launch: (ToolHost, SwTool) -> Unit = { host, tool -> host.open(tool) }
)

object ToolRegistry {

    private fun ready(
        id: String,
        group: ToolGroup,
        title: Int,
        icon: Int,
        keywords: String,
        pro: Boolean = false,
        launch: ((ToolHost, SwTool) -> Unit)? = null
    ) = SwTool(
        id, group, title, icon, pro, ToolStatus.READY, keywords,
        launch = launch ?: { host, tool -> host.open(tool) }
    )

    private fun soon(
        id: String,
        group: ToolGroup,
        title: Int,
        icon: Int,
        keywords: String,
        pro: Boolean = false,
        note: Int = R.string.soon_generic
    ) = SwTool(
        id, group, title, icon, pro, ToolStatus.SOON, keywords, note,
        launch = { host, tool -> host.comingSoon(tool) }
    )

    val all: List<SwTool> = listOf(
        // Create (5)
        ready("scan", ToolGroup.CREATE, R.string.tool_scan, R.drawable.ic_sym_document_scanner, "scan camera capture photo"),
        ready("id_card", ToolGroup.CREATE, R.string.tool_id_card, R.drawable.ic_sym_badge, "id card front back aadhaar licence", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        // V086/POLISH1: a down arrow into a tray reads as import; the old up arrow read
        // as export and was the only place the Create sheet's import glyph differed.
        ready("import_pdf", ToolGroup.CREATE, R.string.tool_import_pdf, R.drawable.ic_sym_download, "import pdf file open"),
        SwTool(
            "qr_code", ToolGroup.CREATE, R.string.tool_qr_code, R.drawable.ic_sym_qr_code_scanner,
            false, ToolStatus.READY, "qr code reader scan link wifi contact phone email text",
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity != null) {
                    com.scanwhirl.app.ui.qr.QrToolLauncher.open(activity)
                } else {
                    host.open(tool)
                }
            }
        ),

        // Organize (8)
        ready("merge", ToolGroup.ORGANIZE, R.string.tool_merge, R.drawable.ic_sym_call_merge, "merge join combine together combine जोड़ें मिलाएँ", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        // LAUNCH DECISION 29 Nov (V104/merge): Split and Extract are one visible tool,
        // "Pages by range". Its setup screen offers "Separate files" and "One new PDF".
        // The old ids stay resolvable below so old intents open the same screen in the
        // matching mode.
        ready(
            "pages_by_range", ToolGroup.ORGANIZE, R.string.tool_pages_by_range,
            R.drawable.ic_sw_split_extract,
            "split extract pages range separate one pdf selected pages बाँटें पन्ने निकालें सीमा",
            launch = { host, tool -> ToolLaunch.start(host, tool.id) }
        ),
        // V2L: the selectable document grid is real — page selection, reorder, duplicate and
        // move already work there. Route the tile to that existing viewer; no new engine, and
        // its document chooser keeps the honest empty-library state.
        ready(
            "organize_pages", ToolGroup.ORGANIZE, R.string.tool_organize_pages,
            R.drawable.ic_sym_view_module, "organize organize pages reorder rearrange move add pages insert pages insert क्रम बदलें फिर से सजाएँ",
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity != null) {
                    com.scanwhirl.app.ui.DocumentViewerActivity.openOrganizePicker(activity)
                } else {
                    host.open(tool)
                }
            }
        ),
        // LAUNCH DECISION 29 Nov: Add pages is not a tile. The Organize screen already has
        // an "Add pages from" action (DocumentViewerActivity.openInsertPicker); the old id
        // stays resolvable and routes there.
        // PRO_PLAN line 10-11 (accepted 2026-11-18): folder creation and move-to-folder are
        // FREE and stay free. Tags/batch rename remain Pro; this entry only opens folders.
        ready("folders", ToolGroup.ORGANIZE, R.string.tool_folders, R.drawable.ic_sym_folder_open, "folder folders tag tags group", pro = false),
        // LAUNCH DECISION 29 Nov: Batch rename is NOT in this launch. It is not rendered,
        // not searchable and has no Soon badge; the code is kept flagged off in [aliases].
        // Council §2: Batch owns `apps`; `view_module` belongs to Pages/Reorder.
        // W5a-2 (V099): one Batch glyph replaces the alternating nine-dot / page-grid
        // / check-circle pictures used for the same feature.
        ready("batch_tools", ToolGroup.ORGANIZE, R.string.tools_tool_batch, R.drawable.ic_sw_batch, "batch batch tools many documents bulk apply", pro = true, launch = { host, tool -> ToolLaunch.start(host, tool.id) }),

        // Optimize (3) — FORM1 is Free (PRO_PLAN.md does not list it, so it never moves behind Pro).
        // Plain-language aliases, EN + HI (B4): "make smaller" / "reduce size" and
        // "छोटा करें" / "आकार घटाएँ" all land here, not only the jargon word "compress".
        ready("compress", ToolGroup.OPTIMIZE, R.string.tool_compress, R.drawable.ic_library_quick_compress,
            "compress smaller size reduce mb make smaller reduce size छोटा छोटा करें आकार घटाएँ", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        ready("resize", ToolGroup.OPTIMIZE, R.string.tool_resize, R.drawable.ic_sym_aspect_ratio, "resize dimensions pixels"),
        // The tile value lives in lane N's strings; strings_form1.xml (lane F) keeps the
        // longer setup-screen header. Both are "Form photo" / "फ़ॉर्म फ़ोटो".
        ready("form_ready", ToolGroup.OPTIMIZE, R.string.tool_form_ready_tile, R.drawable.ic_sym_photo_camera,
            "form form ready form-ready photo signature thumb declaration exam government passport पासपोर्ट फ़ॉर्म हस्ताक्षर",
            launch = { host, tool -> ToolLaunch.start(host, tool.id) }),

        // Convert (8)
        // Lead decision: "PDF to JPG" replaces "Images". Old words stay as aliases.
        ready("pdf_to_images", ToolGroup.CONVERT, R.string.tool_pdf_to_images, R.drawable.ic_sym_image, "pdf pdf to images to jpg png images pictures photos zip", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        ready("long_image", ToolGroup.CONVERT, R.string.tool_long_image, R.drawable.ic_sym_view_day, "long image stitch pages", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        ready("to_word", ToolGroup.CONVERT, R.string.tool_to_word, R.drawable.ic_sym_description, "to word word docx document text", pro = true, launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        ready("to_powerpoint", ToolGroup.CONVERT, R.string.tools_tool_to_powerpoint, R.drawable.ic_sym_slideshow, "to powerpoint powerpoint pptx slides presentation deck", pro = true, launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        ready("to_excel", ToolGroup.CONVERT, R.string.tool_to_excel, R.drawable.ic_sym_table_chart, "to excel excel xlsx table sheet", pro = true, launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        // Council §1: `to_text` is not a tile. .txt export is the Save .txt button inside OCR.
        ready("zip", ToolGroup.CONVERT, R.string.tool_zip, R.drawable.ic_sym_archive, "zip zip export archive batch", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),
        // Lead decision: "OCR PDF" replaces "Search PDF"; "searchable" stays as an alias.
        ready("searchable_pdf", ToolGroup.CONVERT, R.string.tool_searchable_pdf, R.drawable.ic_sym_picture_as_pdf, "ocr ocr pdf searchable searchable pdf search search pdf text layer pdf"),
        SwTool(
            // Council §2: PDF/A owns `archive`; Stamp keeps `approval`.
            // W5a-2 (V101): PDF/A no longer shares the ZIP/Backup archive glyph.
            "pdfa", ToolGroup.CONVERT, R.string.tool_pdfa, R.drawable.ic_sw_pdfa,
            true, ToolStatus.READY, "pdf a archive long term pdfa 2b",
            launch = { host, tool ->
                val activity = host as? androidx.appcompat.app.AppCompatActivity
                if (activity != null) {
                    com.scanwhirl.app.tools.PdfAFlow.start(
                        activity,
                        com.scanwhirl.app.ScanWhirlApp.from(activity).repository
                    )
                } else {
                    host.open(tool)
                }
            }
        ),

        // Edit & sign (8) — L5: built in ui/stamp; a document is picked, then the editor opens armed.
        ready("sign", ToolGroup.EDIT, R.string.tool_sign, R.drawable.ic_library_quick_sign,
            "sign signature ink signature हस्ताक्षर हस्ताक्षर करें", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "sign") } ?: host.comingSoon(tool) }
        ),
        ready("add_text", ToolGroup.EDIT, R.string.tool_add_text, R.drawable.ic_sym_text_fields, "add text type write", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "add_text") } ?: host.comingSoon(tool) }
        ),
        ready("draw", ToolGroup.EDIT, R.string.tool_draw, R.drawable.ic_sym_draw, "draw freehand pen", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "draw") } ?: host.comingSoon(tool) }
        ),
        ready("highlight", ToolGroup.EDIT, R.string.tool_highlight, R.drawable.ic_sym_ink_highlighter, "highlight marker yellow", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "highlight") } ?: host.comingSoon(tool) }
        ),
        ready("watermark", ToolGroup.EDIT, R.string.tool_watermark, R.drawable.ic_sym_watermark, "watermark diagonal draft", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "watermark") } ?: host.comingSoon(tool) }
        ),
        ready("page_numbers", ToolGroup.EDIT, R.string.tool_page_numbers, R.drawable.ic_sym_format_list_numbered, "page numbers footer header", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "page_numbers") } ?: host.comingSoon(tool) }
        ),
        ready("stamp", ToolGroup.EDIT, R.string.tool_stamp, R.drawable.ic_sym_approval, "stamp paid approved date badge", pro = true).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "stamp") } ?: host.comingSoon(tool) }
        ),
        // B4: the tile says "Hide info"; the OLD word "redact" and the plain words
        // "blackout" / "hide" stay as aliases, in both languages, so a search still lands here.
        // Student-friendly Free Floor: manual redaction & verification are free for everyone.
        ready("redact", ToolGroup.EDIT, R.string.tool_redact, R.drawable.ic_sym_ink_eraser,
            "hide private info confidential masking redact blackout hide info निजी जानकारी छिपाएँ छिपाना काला करें aadhaar pan card phone email iban ssn account driving licence passport", pro = false).copy(
            launch = { host, tool -> (host as? android.app.Activity)?.let { com.scanwhirl.app.ui.stamp.StampToolLauncher.open(it, "redact") } ?: host.comingSoon(tool) }
        ),

        // Secure (4)
        // L3: both open a real document chooser, then the Protect/Unlock sheet. Free tools.
        ready(
            "protect", ToolGroup.SECURE, R.string.tool_protect, R.drawable.ic_sym_lock,
            "protect protect pdf password encrypt aes",
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity == null) {
                    host.comingSoon(tool)
                } else {
                    activity.startActivity(
                        com.scanwhirl.app.ui.protect.LockToolsActivity.intent(
                            activity,
                            com.scanwhirl.app.ui.protect.LockToolsActivity.MODE_PROTECT
                        )
                    )
                }
            }
        ),
        ready(
            "unlock", ToolGroup.SECURE, R.string.tool_unlock, R.drawable.ic_sym_lock_open,
            "unlock unlock pdf password remove protection",
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity == null) {
                    host.comingSoon(tool)
                } else {
                    activity.startActivity(
                        com.scanwhirl.app.ui.protect.LockToolsActivity.intent(
                            activity,
                            com.scanwhirl.app.ui.protect.LockToolsActivity.MODE_UNLOCK
                        )
                    )
                }
            }
        ),
        SwTool(
            "vault", ToolGroup.SECURE, R.string.tool_vault, R.drawable.ic_sym_shield_lock,
            false, ToolStatus.READY, "vault private encrypted hidden",
            launch = { host, tool ->
                // A real host is the shell (a Context): open L2's Vault screen. Any other
                // host (tests) still gets a real action through the normal open path.
                val context = host as? android.content.Context
                if (context != null) {
                    context.startActivity(com.scanwhirl.app.ui.vault.VaultActivity.intent(context))
                } else {
                    host.open(tool)
                }
            }
        ),
        // W5a-2 (V011): a struck-through metadata page, not the password eye.
        ready("remove_metadata", ToolGroup.SECURE, R.string.tool_remove_metadata, R.drawable.ic_sw_clear_metadata, "clear clear metadata remove metadata metadata remove exif author", launch = { host, tool -> ToolLaunch.start(host, tool.id) }),

        // Council §1: OCR is the single text tile; `to_text` and `hindi_text` are not tools.
        // Hindi is a language chip inside OCR, and .txt export is the Save .txt button there.
        // Council §2 / lane I: the OCR glyph is `ic_sym_ocr` (the re-exported ic_ocr),
        // never `notes_lines`.
        ready(
            "read_text", ToolGroup.TEXT, R.string.tool_read_text, R.drawable.ic_sym_ocr,
            "ocr extract text recognize recognise read text to text txt हिंदी लिखा हुआ copy"
        ),
        // LX: Pro with one free successful use. The Activity owns the disclosure,
        // the counter and the ProOffer gate after that first use.
        ready(
            // W5a-2 (V100): the numbered list belongs to Page numbers; Link index
            // gets its own linked-list glyph.
            "link_index", ToolGroup.TEXT, R.string.lx_tool_title,
            R.drawable.ic_sw_link_index,
            "link index contents table of contents bookmarks outline titles pages सूची लिंक",
            pro = true,
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity != null) {
                    activity.startActivity(
                        com.scanwhirl.app.ui.tools.linkindex.LinkIndexActivity.intent(activity)
                    )
                } else {
                    host.open(tool)
                }
            }
        )
    )

    /**
     * LAUNCH DECISION 29 Nov: entries that stay in the code but are never rendered, never
     * searchable and never advertised (no tile, no Soon badge, no disabled row):
     *  - `batch_rename` is held off for a later release; its pattern/preview/Undo sheet and
     *    route stay intact behind this switch.
     *  - `split` / `extract` are the two old doors to the merged "Pages by range" tool; they
     *    still open the one screen with the matching mode preselected.
     *  - `passport` is now a preset inside Form photo; the old door opens Form photo.
     *  - `insert_pages` is now the Organize screen's own "Add pages from" action.
     * [byId] resolves these for old intents; [all], search, the hub and the counts never see
     * them. Flip a hidden entry back into [all] to re-launch it.
     */
    @androidx.annotation.VisibleForTesting
    internal val dormant: List<SwTool> = listOf(
        SwTool(
            "batch_rename", ToolGroup.ORGANIZE, R.string.tool_batch_rename,
            R.drawable.ic_sym_drive_file_rename, true, ToolStatus.SOON,
            "batch rename many files", R.string.soon_batch_rename,
            launch = { host, tool -> host.comingSoon(tool) }
        ),
        SwTool(
            "split", ToolGroup.ORGANIZE, R.string.tool_pages_by_range,
            R.drawable.ic_sym_call_split, false, ToolStatus.READY,
            "split range separate बाँटें",
            launch = { host, tool -> ToolLaunch.start(host, tool.id) }
        ),
        SwTool(
            "extract", ToolGroup.ORGANIZE, R.string.tool_pages_by_range,
            R.drawable.ic_sym_content_cut, false, ToolStatus.READY,
            "extract pages pick remove पन्ने निकालें",
            launch = { host, tool -> ToolLaunch.start(host, tool.id) }
        ),
        SwTool(
            "passport", ToolGroup.CREATE, R.string.tool_passport,
            R.drawable.ic_sym_travel_explore, false, ToolStatus.READY,
            "passport photo crop preset size",
            launch = { host, tool ->
                val context = host as? android.content.Context
                if (context != null) {
                    val intent = com.scanwhirl.app.ui.tools.form.FormReadyActivity.intent(context)
                    // Contract for J1: Form photo reads this preset ("passport") and preselects
                    // the passport size. The key is literal so this lane owns no J1 file.
                    intent.putExtra("EXTRA_PRESET", "passport")
                    if (context !is android.app.Activity) {
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } else {
                    host.open(tool)
                }
            }
        ),
        SwTool(
            "insert_pages", ToolGroup.ORGANIZE, R.string.tool_insert_pages,
            R.drawable.ic_sym_add, false, ToolStatus.READY,
            "insert insert pages add into pdf",
            launch = { host, tool ->
                val activity = host as? android.app.Activity
                if (activity == null) {
                    host.comingSoon(tool)
                } else {
                    com.scanwhirl.app.ui.DocumentViewerActivity.openInsertPicker(activity)
                }
            }
        )
    )

    private val byId: Map<String, SwTool> = (all + dormant).associateBy { it.id }

    fun byId(id: String): SwTool? = byId[id]

    /**
     * The visible tool a stored id means today. Old ids for merged or folded tools map to
     * the one surviving entry (and a held-off id maps to null), so Recent never shows a
     * second tile for a duplicate entry and never resurrects a hidden tool.
     */
    fun canonicalId(id: String): String? = when (id) {
        "split", "extract" -> "pages_by_range"
        "passport" -> "form_ready"
        "insert_pages" -> "organize_pages"
        "batch_rename" -> null
        else -> id.takeIf { candidate -> all.any { it.id == candidate } }
    }

    /**
     * The Pro tools that are actually on sale: Pro and shipped. A Pro tool that is still
     * [ToolStatus.SOON] is not counted (and must never be sold): "See all N Pro tools" and the
     * hub's PRO tags then agree.
     */
    fun proCount(): Int = proCountOf(all)

    /** The same rule, exposed so a unit test can prove a SOON Pro entry is excluded. */
    @androidx.annotation.VisibleForTesting
    internal fun proCountOf(tools: List<SwTool>): Int =
        tools.count { it.pro && it.status != ToolStatus.SOON }

    /**
     * The tools a person can actually use: every visible catalogue entry is READY (34 at
     * launch). Held-off and merged entries live in [dormant] and are never counted, so no
     * count in the UI can advertise what the hub does not show.
     */
    fun shippingCount(): Int = all.count { it.status == ToolStatus.READY }

    /** B3: the three named student jobs, in founder-approved order. */
    fun studentJobs(): List<StudentJob> = StudentJob.entries

    /** The real tool behind a student job; a renamed tool id can never leave a dead row. */
    fun toolFor(job: StudentJob): SwTool = byId(job.toolId)
        ?: error("student job ${job.name} points at a tool that is not in the catalogue")

    fun byGroup(group: ToolGroup): List<SwTool> = all.filter { it.group == group }

    /** Grouped catalogue in mockup order, including empty groups only if they ever appear. */
    fun grouped(): List<Pair<ToolGroup, List<SwTool>>> =
        ToolGroup.entries.map { group -> group to byGroup(group) }.filter { it.second.isNotEmpty() }

    // ---- B4-TOOLS: the seven jobs ------------------------------------------

    /**
     * One line per tool id: the only place a tool is attached to a job. A list of pairs, not
     * a map, so a repeated id is a test failure instead of a silently overwritten key. A tool
     * added later still gets a job from [groupJob], so the hub can never silently drop it.
     */
    private val jobAssignments: List<Pair<String, ToolJob>> = listOf(
        // Compress & resize — "Form photo" lives here because its job is sizing
        // a photo/signature to an exact form spec (the Size-it job), same as Compress/Resize.
        "compress" to ToolJob.SMALLER,
        "resize" to ToolJob.SMALLER,
        "form_ready" to ToolJob.SMALLER,
        // Combine & organize
        "merge" to ToolJob.ORGANISE,
        "pages_by_range" to ToolJob.ORGANISE,
        "organize_pages" to ToolJob.ORGANISE,
        "folders" to ToolJob.ORGANISE,
        "batch_tools" to ToolJob.ORGANISE,
        // Sign & mark up
        "sign" to ToolJob.MARKUP,
        "add_text" to ToolJob.MARKUP,
        "draw" to ToolJob.MARKUP,
        "highlight" to ToolJob.MARKUP,
        "watermark" to ToolJob.MARKUP,
        "page_numbers" to ToolJob.MARKUP,
        "stamp" to ToolJob.MARKUP,
        // Privacy (Redact is the "hide private info" job, not a markup)
        "redact" to ToolJob.PRIVATE,
        "protect" to ToolJob.PRIVATE,
        "unlock" to ToolJob.PRIVATE,
        "vault" to ToolJob.PRIVATE,
        "remove_metadata" to ToolJob.PRIVATE,
        // OCR & search
        "read_text" to ToolJob.TEXT,
        "searchable_pdf" to ToolJob.TEXT,
        "link_index" to ToolJob.TEXT,
        // Convert
        "pdf_to_images" to ToolJob.FORMAT,
        "long_image" to ToolJob.FORMAT,
        "to_word" to ToolJob.FORMAT,
        "to_powerpoint" to ToolJob.FORMAT,
        "to_excel" to ToolJob.FORMAT,
        "zip" to ToolJob.FORMAT,
        "pdfa" to ToolJob.FORMAT,
        // Scan & import
        "scan" to ToolJob.NEW,
        "id_card" to ToolJob.NEW,
        "import_pdf" to ToolJob.NEW,
        "qr_code" to ToolJob.NEW
    )

    private val jobOfId: Map<String, ToolJob> = jobAssignments.toMap()

    /** The explicit assignments, so a test can prove none is stale or duplicated. */
    internal fun jobTable(): List<Pair<String, ToolJob>> = jobAssignments

    /**
     * The job a tool belongs to. Every catalogue tool has exactly one: the explicit table
     * first, then its catalogue group, so a new tool is never unreachable.
     */
    fun jobOf(tool: SwTool): ToolJob = jobOfId[tool.id] ?: groupJob(tool.group)

    private fun groupJob(group: ToolGroup): ToolJob = when (group) {
        ToolGroup.CREATE -> ToolJob.NEW
        ToolGroup.ORGANIZE -> ToolJob.ORGANISE
        ToolGroup.OPTIMIZE -> ToolJob.SMALLER
        ToolGroup.CONVERT -> ToolJob.FORMAT
        ToolGroup.EDIT -> ToolJob.MARKUP
        ToolGroup.SECURE -> ToolJob.PRIVATE
        ToolGroup.TEXT -> ToolJob.TEXT
    }

    /**
     * The shipping tools under each job, in catalogue order. Derived from [all]: there is no
     * hand-written membership list and no count anywhere. A Coming-soon tool has no row (the
     * hub never shows a Soon tile), so a job's list can never advertise what does not ship.
     */
    fun jobs(): List<Pair<ToolJob, List<SwTool>>> = ToolJob.entries.map { job ->
        job to all.filter { it.status != ToolStatus.SOON && jobOf(it) == job }
    }

    /** Title + keyword search; a blank query returns nothing (the hub shows all). */
    fun search(query: String): List<SwTool> = rankedSearch(query) { null }

    /**
     * v2 UI: 03_tools_hub — the hub's search with the real (localised) titles.
     * Ranking: title starts-with, then a title word starts-with, then a keyword
     * word starts-with, then any substring; ties keep catalogue order.
     */
    fun search(context: android.content.Context, query: String): List<SwTool> =
        rankedSearch(query) { context.getString(it.title) }

    private fun rankedSearch(query: String, titleOf: (SwTool) -> String?): List<SwTool> {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) return emptyList()
        val hits = all.withIndex().mapNotNull { (index, tool) ->
            // A Coming-soon entry has no working tool to open: it is not a search result.
            if (tool.status == ToolStatus.SOON) return@mapNotNull null
            val title = (titleOf(tool) ?: tool.id.replace('_', ' ')).lowercase(Locale.getDefault())
            val idWords = tool.id.replace('_', ' ')
            val keywords = tool.keywords.lowercase(Locale.getDefault())
            val keywordWords = (keywords + " " + idWords).split(' ')
            val rank = when {
                title.startsWith(q) -> 0
                title.split(' ').any { it.startsWith(q) } -> 1
                // An exact alias ("read" for OCR) outranks a merely longer word that
                // starts with it ("reader" in the QR tool). Renamed tools keep their
                // old names as aliases, so old habits still land on the right tile.
                keywordWords.any { it == q } -> 2
                keywordWords.any { it.startsWith(q) } -> 3
                title.contains(q) || keywords.contains(q) || idWords.contains(q) -> 4
                else -> null
            }
            rank?.let { index to it }
        }
        // The old acronym "ocr" lands on Read text first, then Text PDF: the text-reading
        // tool is what the habit means; the PDF builder is its output.
        val preferred = if (q == "ocr") "read_text" else null
        return hits.sortedWith(
            compareBy(
                { if (preferred != null && all[it.first].id == preferred) 0 else 1 },
                { it.second },
                { it.first }
            )
        ).map { all[it.first] }
    }
}
