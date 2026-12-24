"""Journey plugin: ScanWhirl Cybium v2 populated showcase across all 5 profiles.

Captures:
- cyb-library-stacks: Library with populated parent + child variant pills and Locked chip
- cyb-studio-bento: Studio Hub featured bento hero cards + scannable directory with PRO pills
- cyb-form-studio: Rebuilt Form-Ready Studio (tabs, live stage, compliance checklist, pinned CTA)
- cyb-form-paste: Offline Paste portal instructions sheet
- cyb-form-specs: Expanded Edit specs drawer
- cyb-reader-workspace: Reader-first PdfViewerActivity with top version rail + 4-verb bottom bar
- cyb-send-check: Send Check sheet (Safe-Share Firewall, metadata strip, >200 KB notice)
- cyb-pro-screen: Paper & Ink Pro screen with Always Free floor card
- cyb-theme-gallery: Theme Gallery (Paper & Ink default)
"""

LEGS = ()
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"

REQUIRED = [
    {"name": "cyb-studio-bento", "activity": "ShellActivityCyan"},
    {"name": "cyb-form-studio", "activity": "FormReadyActivity"},
    {"name": "cyb-reader-workspace", "activity": "PdfViewerActivity"},
]

OPTIONAL = [
    {"name": "cyb-library-stacks", "activity": "ShellActivityCyan"},
    {"name": "cyb-form-paste", "activity": "FormReadyActivity"},
    {"name": "cyb-form-specs", "activity": "FormReadyActivity"},
    {"name": "cyb-send-check", "activity": "PdfViewerActivity"},
    {"name": "cyb-pro-screen", "activity": "ShellActivityCyan"},
    {"name": "cyb-theme-gallery", "activity": "ThemeGalleryActivity"},
]


def walk(ctx):
    def library_stacks():
        ctx.launch()
        ctx.sleep(1.0)
        ctx.capture("cybium-v2", "library-stacks", ["Library"], state="cyb-library-stacks")
        return "library captured"

    def studio_bento():
        ctx.launch()
        if not ctx.tap(rid="swNavTools", timeout=8):
            return "Studio tab missing"
        ctx.wait_for(rid="cyb_studio_hero_form", timeout=12)
        ctx.sleep(0.5)
        ctx.capture("cybium-v2", "studio-bento", ["Library", "Studio"], state="cyb-studio-bento")
        return "studio bento captured"

    def form_studio():
        ctx.launch()
        if not ctx.tap(rid="swNavTools", timeout=8):
            return "Studio tab missing"
        if not ctx.tap(rid="cyb_studio_hero_form", timeout=8):
            return "Form Studio hero card missing"
        ctx.wait_for(rid="cyb_form_stage_card", timeout=12)
        ctx.sleep(0.6)
        ctx.capture("cybium-v2", "form-studio", ["Studio", "Form Studio"], state="cyb-form-studio")
        if ctx.tap(rid="cyb_form_paste_btn", timeout=6):
            ctx.sleep(0.6)
            ctx.capture("cybium-v2", "form-paste", ["Studio", "Form Studio", "Paste rules"], state="cyb-form-paste")
            ctx.dismiss_sheet()
        if ctx.tap(rid="cyb_form_specs_btn", timeout=6):
            ctx.sleep(0.6)
            ctx.capture("cybium-v2", "form-specs", ["Studio", "Form Studio", "Edit specs"], state="cyb-form-specs")
        return "form studio captured"

    def reader_and_send_check():
        ctx.launch()
        root = ctx.hierarchy()
        node = ctx.find(root, regex=FIXTURE) if root else None
        if node is None and root:
            node = ctx.find(root, text_contains="atlas")
        if node is None:
            return "no fixture document in library"
        ctx.tap_node(root, node)
        ctx.wait_activity("PdfViewerActivity", timeout=15)
        ctx.sleep(1.0)
        ctx.capture("cybium-v2", "reader-workspace", ["Library", FIXTURE, "Reader"], state="cyb-reader-workspace")
        if ctx.tap(rid="readerDockShare", timeout=6):
            ctx.sleep(0.8)
            ctx.capture("cybium-v2", "send-check", ["Library", FIXTURE, "Reader", "Send check"], state="cyb-send-check")
            ctx.dismiss_sheet()
        return "reader and send check captured"

    def pro_and_theme():
        ctx.launch()
        if not ctx.tap(rid="swNavMe", timeout=8):
            return "Me tab missing"
        ctx.wait_for(rid="swMeList", timeout=10)
        if ctx.tap(rid="swMePro", timeout=6):
            ctx.sleep(0.8)
            ctx.capture("cybium-v2", "pro-screen", ["Me", "Pro"], state="cyb-pro-screen")
            ctx.back()
        if ctx.tap(rid="swMeSettings", timeout=6):
            ctx.wait_activity("SettingsActivity", timeout=8)
            if ctx.tap(rid="rowThemeGallery", timeout=6) or ctx.tap(text="Color palette", timeout=4) or ctx.tap(text="रंग पैलेट", timeout=4):
                ctx.wait_activity("ThemeGalleryActivity", timeout=10)
                ctx.sleep(0.8)
                ctx.capture("cybium-v2", "theme-gallery", ["Me", "Settings", "Color palette"], state="cyb-theme-gallery")
        return "pro and theme captured"

    ctx.step("cybium-v2", "library-stacks", ["Library"], library_stacks, required=False)
    ctx.step("cybium-v2", "studio-bento", ["Library", "Studio"], studio_bento)
    ctx.step("cybium-v2", "form-studio", ["Studio", "Form Studio"], form_studio)
    ctx.step("cybium-v2", "reader-workspace", ["Library", FIXTURE], reader_and_send_check)
    ctx.step("cybium-v2", "pro-screen", ["Me"], pro_and_theme, required=False)
