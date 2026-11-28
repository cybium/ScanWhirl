"""Journey plugin: the centre Create sheet and its two system pickers.

Migrated verbatim from atlas.py's walk_create() when journeys became plugins.
Lanes add or change their own file here instead of editing the core atlas.py.
"""


def walk(ctx):
    def sheet():
        ctx.launch()
        if not ctx.open_create_sheet():
            return "Create disc missing"
        ctx.capture("create", "sheet", ["Library", "Create"])
        ctx.dismiss_sheet()
        return "create sheet"

    ctx.step("create", "sheet", ["Library"], sheet)

    for rid, slug in (("swCreatePhotos", "photo-picker"),
                      ("swCreateImport", "import-picker")):
        def picker(rid=rid, slug=slug):
            ctx.launch()
            if not ctx.open_create_sheet():
                return "Create sheet missing"
            if not ctx.tap(rid=rid, timeout=6):
                return "%s missing" % rid
            ctx.sleep(1.4)
            ctx.capture("create", slug, ["Library", "Create", slug],
                        "System picker; fictional fixtures were seeded")
            ctx.back()
            return slug
        ctx.step("create", slug, ["Library", "Create"], picker)
