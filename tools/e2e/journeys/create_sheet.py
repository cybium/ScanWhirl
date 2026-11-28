"""Journey plugin: the centre Create sheet and its two system pickers.

Migrated verbatim from atlas.py's walk_create() when journeys became plugins.
Lanes add or change their own file here instead of editing the core atlas.py.
"""

# Empty tuple = every leg. A lane can restrict its walker, e.g. ("light", "dark").
LEGS = ()

# Required states: the leg FAILS when any of these is not reached and captured.
REQUIRED = [
    {"name": "create-sheet", "activity": "ShellActivityCyan", "root": "swCreateScan"},
    {"name": "create-photo-picker", "system_picker": True},
]

# Optional evidence: a failed optional state is reported but never fails the leg.
OPTIONAL = [
    {"name": "create-import-first", "activity": "ShellActivityCyan",
     "root": "swSheetPrimary"},
]

# These states are declared to look different: identical image hashes are a FAIL.
MUST_DIFFER = [
    ("create-sheet", "create-photo-picker"),
]


def walk(ctx):
    def sheet():
        ctx.launch()
        if not ctx.open_create_sheet():
            return "Create disc missing"
        ctx.capture("create", "sheet", ["Library", "Create"], state="create-sheet")
        ctx.dismiss_sheet()
        return "create sheet"

    ctx.step("create", "sheet", ["Library"], sheet)

    def photo_picker():
        ctx.launch()
        if not ctx.open_create_sheet():
            return "Create sheet missing"
        if not ctx.tap(rid="swCreatePhotos", timeout=6):
            return "swCreatePhotos missing"
        ctx.wait_for_picker()
        ctx.capture("create", "photo-picker", ["Library", "Create", "Photos"],
                    "System photo picker; fictional fixtures were seeded",
                    state="create-photo-picker")
        ctx.back()
        return "photo picker"

    ctx.step("create", "photo-picker", ["Library", "Create"], photo_picker)

    def import_picker():
        ctx.launch()
        if not ctx.open_create_sheet():
            return "Create sheet missing"
        if not ctx.tap(rid="swCreateImport", timeout=6):
            return "swCreateImport missing"
        ctx.sleep(1.4)
        ctx.capture("create", "import-picker", ["Library", "Create", "Import PDF"],
                    "The app's first-import notice (or the system picker)",
                    state="create-import-first")
        ctx.back()
        return "import entry"

    ctx.step("create", "import-picker", ["Library", "Create"], import_picker,
             required=False)
