# Atlas journey plugins

Each file in this folder is one **journey walker**. `atlas.py` discovers every
`*.py` file here automatically (files whose name starts with `_` are ignored) and
calls its `walk(ctx)` after the core walks. A lane adds or changes its own file
and never edits `atlas.py`, so merging five journey lanes does not mean five
whole-file conflicts on the core harness.

The core harness — CI-only/emulator guards, capture, the secure/black verdicts,
the positive tool-open gate, legs, deadline and reports — stays in
`tools/e2e/atlas.py` and is owned by the atlas/lead lanes.

## Add a walker

```python
"""Journey plugin: my journey (lane J2)."""

def walk(ctx):
    def first_screen():
        ctx.launch()
        if not ctx.tap(rid="swNavTools", timeout=8):
            return "Tools tab missing"
        ctx.wait_for(rid="swToolsSearch", timeout=12)
        ctx.capture("journeys", "j2-first", ["Library", "Tools"])
        return "captured"

    ctx.step("journeys", "j2-first", ["Library", "Tools"], first_screen)
```

- File name = plugin name (`j2_compress.py` in the CI log). Keep it unique to the
  lane while the lanes are unmerged; name it after the feature afterwards.
- `walk(ctx)` runs once per leg. `ctx.step(...)` catches a failure, records it in
  `report.json`'s `navigation_errors` and recovers the app; `ctx.deadline_reached()`
  is true after `ATLAS_MAX_MINUTES`.
- Put a screenshot in the report with `ctx.capture(...)` (or `ctx.capture_tool`
  for a tool screen). Every capture gets the XML/PNG pair and UI flags.
- Only fictional, self-generated fixtures. No secrets, no app-source or app-data
  injection, and the harness's CI-only guards are not bypassed.
- Run it only in CI: push to `ci/atlas-<slug>` (GitHub) or `cc/atlas-<slug>`
  (CircleCI). Never Gradle, an emulator or adb on a developer PC.

## ctx helpers

| helper | what it does |
| --- | --- |
| `ctx.launch()` | cold-start the shell and wait for the Library tab |
| `ctx.tap(rid=, text=, desc=, regex=, timeout=)` | fresh hierarchy, tap that node |
| `ctx.wait_for(rid=/text=/desc=/regex=, timeout=)` | bounded wait, returns the node |
| `ctx.wait_activity("CameraActivity", timeout=)` | wait until the top activity's simple name matches |
| `ctx.hierarchy()` | current uiautomator XML root |
| `ctx.current_window()` | `dumpsys activity` top-activity line |
| `ctx.back()` / `ctx.sleep(seconds)` | back key / bounded sleep |
| `ctx.open_tool_tile(tool_id, title)` | search the Tools hub and open the tile (verifies the query and taps the result row) |
| `ctx.capture_tool(tool_id, title, note=)` | capture a tool screen **with** the positive-open gate; returns `(record, reached)` |
| `ctx.tool_screen_verdict(tool_id)` | the pure gate verdict for the current screen |
| `ctx.import_fixture()` | import the generated PDF through DocumentsUI |
| `ctx.tab_to_fixture(name, tries=10)` | bounded TAB until the focused row is the fixture; ENTER only when it is |
| `ctx.open_create_sheet()` / `ctx.dismiss_sheet()` | the centre Create disc / close a sheet |
| `ctx.step(area, slug, path, action)` | run one step with error recovery + deadline |
| `ctx.capture(area, slug, path, note=, tool_id=)` | screenshot + XML + UI flags |
| `ctx.deadline_reached()` | wall-clock walk deadline reached |

`capture_tool` and `capture(..., tool_id=...)` apply the positive tool-open gate:
a tile counts only when the top activity/root is that tool's own screen (or its
declared picker). A GMS module error page, another tool's activity or the Tools
search results are failed captures and never count toward `coverage`.

## After atlas2 merges

The journey lanes port their existing walkers (J1 form photo, J2 compress,
J34 editor, J5 organize) into files here, one file per journey, and drop their
copies from `atlas.py`. One owner per journey: do not run both a core walk and a
plugin for the same screens.
