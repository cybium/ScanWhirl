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

LEGS = ()          # empty = every leg; ("light", "dark") restricts it
REQUIRED = [
    # The leg FAILS when this screen is not reached and captured.
    {"name": "j2-compress-setup", "activity": "ToolSetupActivity",
     "root": "toolSetupRun"},
]
OPTIONAL = [
    # Reported but never fails the leg.
    {"name": "j2-compress-options", "activity": "ToolSetupActivity"},
]

# These states must look different. Identical image hashes for a declared pair
# (or any two members of a group) fail the leg; identical undeclared frames are
# only INFO. Use it for e.g. before/after screens, not for look-alike pickers.
MUST_DIFFER = [
    ("j2-compress-setup", "j2-result"),
]


def walk(ctx):
    def first_screen():
        ctx.launch()
        if not ctx.tap(rid="swNavTools", timeout=8):
            return "Tools tab missing"
        ctx.wait_for(rid="swToolsSearch", timeout=12)
        ctx.capture("journeys", "j2-first", ["Library", "Tools"],
                    state="j2-compress-setup")
        return "captured"

    ctx.step("journeys", "j2-first", ["Library", "Tools"], first_screen)
```

- File name = plugin name (`j2_compress.py` in the CI log). Keep it unique to the
  lane while the lanes are unmerged; name it after the feature afterwards.
- `REQUIRED` states are the merge contract: each names its expected activity,
  root anchor id, text, package and/or the positive tool gate (`"tool": "id"`).
  A captured state records the evidence, the PNG and its sha256; a missing or
  failed one fails the leg.
- `MUST_DIFFER` pairs/groups declare screens that have to look different; an
  identical hash inside one fails the leg. Every other identical frame is INFO.
- `walk(ctx)` runs once per leg. `ctx.step(...)` catches a failure, records it in
  `report.json`'s `navigation_errors` and recovers the app; `ctx.deadline_reached()`
  is true after `ATLAS_MAX_MINUTES`.
- Put a screenshot in the report with `ctx.capture(..., state=...)` (or
  `ctx.capture_tool(..., state=...)` for a tool screen). Every capture gets the
  XML/PNG pair and UI flags. Identical frames between required states are only a
  failure inside a declared `MUST_DIFFER` pair/group; every other identical pair
  is INFO. Do not declare look-alike picker screens as must-differ.
- Plugins use `ctx` only; do not `import atlas`. The harness aliases the running
  module, but helpers called through a second import would not reach the report.
- Targeted mode runs the core smoke and only the named plugins. If your walker
  needs the imported fixture, set `NEEDS_FIXTURE = True` at module level and the
  harness imports it before your walk.
- For a real downgrade test set `NEEDS_OLD_APK = True`; the build job then builds
  the 1.3.0 test APK (same applicationId and same debug key) and sets
  `ctx.old_apk_path`. Install it with
  `ctx.adb("install", "-r", "-d", ctx.old_apk_path)`, verify
  `versionName=1.3.0`, then restore 1.3.1 with
  `ctx.adb("install", "-r", ctx.apk_path)` before the walk continues. Normal runs
  never build the old APK. Limit it with `LEGS = ("light",)` if one leg is enough.
- If your walker switches the app locale (e.g. J34's Hindi detour), restore it
  to the leg's locale at the end.
- Only fictional, self-generated fixtures. No secrets, no app-source or app-data
  injection, and the harness's CI-only guards are not bypassed.
- Run it only in CI: push to `ci/atlas-<slug>` (GitHub) or `cc/atlas-<slug>`
  (CircleCI). Never Gradle, an emulator or adb on a developer PC.
- Correction rounds: `ATLAS_JOURNEYS=<your plugin>` runs the core smoke plus only
  that plugin; it is not merge evidence. The full atlas is mandatory for merge.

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
| `ctx.close_ime()` | Back only when Atlas detects a visible keyboard |
| `ctx.apk_path` / `ctx.old_apk_path` | 1.3.1 APK under test / 1.3.0 downgrade APK (present when a plugin declares `NEEDS_OLD_APK = True`) |
| `ctx.adb(*args, timeout=45)` | one counted adb call (install, launch, version checks) |
| `ctx.open_tool_tile(tool_id, title)` | search the Tools hub and open the tile (verifies the query and taps the result row) |
| `ctx.capture_tool(tool_id, title, note=, state=)` | capture a tool screen **with** the positive-open gate; returns `(record, reached)`; pass `state=` to satisfy a REQUIRED state |
| `ctx.tool_screen_verdict(tool_id)` | the pure gate verdict for the current screen |
| `ctx.import_fixture()` | import the generated PDF through DocumentsUI |
| `ctx.wait_for_picker(timeout=)` | wait for the system document/photo picker |
| `ctx.tab_to_fixture(name, tries=10)` | bounded TAB until the focused row is the fixture; ENTER only when it is |
| `ctx.open_create_sheet()` / `ctx.dismiss_sheet()` | the centre Create disc / close a sheet |
| `ctx.step(area, slug, path, action, required=True)` | run one step with error recovery + deadline |
| `ctx.capture(area, slug, path, note=, tool_id=, state=, image_bytes=)` | screenshot + XML + UI flags, and record a declared state; `image_bytes` supplies a plugin-rendered frame |
| `ctx.type_text(text)` | type ASCII normally; with ADBKeyBoard active (Hindi leg) commit the exact text |
| `ctx.scroll_page(up=)` / `ctx.scroll_node(node, up=, horizontal=)` | scroll a page / a node |
| `ctx.find(root, rid=/text=/…)` / `ctx.tap_node(root, node)` | find / tap a node from a hierarchy |
| `ctx.wait_for_any([{…}, {…}], timeout=)` | first matching node from several matchers |
| `ctx.select_picker_photos(count=2)` / `ctx.confirm_picker()` | select fictional photos / press Add/Done |
| `ctx.recover(reason)` | leave a lost screen: Back, then cold relaunch |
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
