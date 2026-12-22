"""Private finish Library witness draft; runner-owned, exact stock, fictional only."""
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import time
from types import ModuleType
import xml.etree.ElementTree as ET

PRODUCT = "4c69dc662dfbd1e3c549b7ed84def7aa76940ac8"
V2_SHA256 = "90f65e7c58a1b8f9bfd121f50acb43e5d18d0e48d6f9a4f2260c71e06a01d325"
PROFILE_COUNTS = {"light": 85, "dark": 75, "hindi": 76, "font200": 77, "small24": 77}
TITLES = ("atlas-qa-fixture-paper", "atlas-qa-followup", "atlas-qa-reference")
REMOVED, RETAINED = "quartzqa", "papertrailqa"
NAME_HIT, NAME_MISS = "reference", "atlasunlistedqa"
PKG = "com.scanwhirl.app.test"
SHELL = "com.scanwhirl.app.ui.shell.ShellActivityCyan"
CAPTURES = {
    "finish-tags-before-add", "finish-tags-two-selected", "finish-tags-deselected",
    "finish-tags-both-after-relaunch", "finish-tags-removed-after-relaunch",
    "finish-tags-kept-after-relaunch", "finish-tags-name-hit", "finish-tags-name-miss",
}

# Diagnostic output is never a raw device dump. Only these fixture/control labels may leave
# the guarded process; arbitrary text and content descriptors must not be copied.
IDS = {
    "swDocList", "swDocName", "swDocMeta", "swDocMore", "swDocSelected", "swDocLock",
    "swNavLibrary", "swHomeSearch", "swHomeClear", "swNoMatches", "uxL1SearchStatus",
    "swSelCount", "swSelDone", "cbSelMore", "swSheetRoot", "swSheetTitle",
    "swSheetCommandRow", "swSheetCommandLabel", "swSheetCommands", "swSheetItems",
    "swSheetPrimary", "swSheetSecondary", "swSheetInput", "swSheetMessage",
}
LABELS = set(TITLES) | {REMOVED, RETAINED, NAME_HIT, NAME_MISS, "More", "Tags", "More actions",
                        "New tag", "Add tag", "Done", "Finish selection", "Clear search",
                        "Library", "No tags yet", "Loading tags…", "1 selected", "2 selected",
                        "Names, tags and page text"}
for count in (0, 1, 2):
    LABELS.add(f"{count} {'result' if count == 1 else 'results'} · Searching in All documents")
for query in (REMOVED, RETAINED, NAME_HIT, NAME_MISS):
    LABELS.add(f"No matches for “{query}”")
ROLES = {"CheckBox", "Button", "TextView", "LinearLayout", "FrameLayout", "EditText",
         "ImageButton", "ImageView", "ScrollView"}
BOOLEAN_FIELDS = ("enabled", "clickable", "checkable", "checked", "focused")


def need(ok, message):
    if not ok:
        raise AssertionError(message)


def load_v2(path):
    source = Path(path).read_bytes().replace(b"\r\n", b"\n")
    need(hashlib.sha256(source).hexdigest() == V2_SHA256, "Unexpected v2 Library helper source")
    # Only the exact approved source can run. No bytecode/cache write into the product tree.
    module = ModuleType("scanwhirl_finish_pinned_v2")
    exec(compile(source, "pinned-v2-tags", "exec"), module.__dict__)
    return module


def validate_pins(pins, env=os.environ):
    need(sys.platform.startswith("linux") and env.get("GITHUB_ACTIONS") == "true"
         and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME") == "push" and env.get("LEG") == "light",
         "Exact hosted Light proof only")
    need(pins["product_sha"] == PRODUCT and pins["stock_state_counts"] == PROFILE_COUNTS,
         "Require the exact finished product and all five authoritative stock legs")
    need(type(pins["stock_run"]) is int and pins["stock_run"] > 0
         and type(pins["apk_bytes"]) is int and pins["apk_bytes"] > 0
         and re.fullmatch(r"[0-9a-f]{64}", pins["apk_sha256"]),
         "Require named stock run and exact APK pins")
    need(re.fullmatch(r"refs/heads/review/[a-z0-9-]+", pins["review_ref"])
         and re.fullmatch(r"[0-9a-f]{40}", pins["wrapper_sha"])
         and (env.get("GITHUB_REF"), env.get("GITHUB_SHA")) == (pins["review_ref"], pins["wrapper_sha"]),
         "Wrong exact disposable wrapper ref/SHA")
    # The runner verifies official reports and artifacts before provisioning the emulator.
    # This is a second fail-closed check of passed binding, not independent GitHub retrieval.


def safe_projection(root):
    out = ET.Element("library-diagnostic", {"scope": "synthetic-only-redacted-projection"})
    if root is None:
        out.set("state", "no-hierarchy")
        return out
    owned = [n for n in root.iter("node") if n.get("package") == PKG]
    visible_titles = {n.get("text") for n in owned
                      if n.get("resource-id", "").split("/")[-1] == "swDocName"}
    is_protected = any(n.get("resource-id", "").endswith("/swDocLock") or
                       "Protected" in [part.strip() for part in n.get("content-desc", "").split(",")]
                       for n in owned)
    if not owned or is_protected or not visible_titles <= set(TITLES):
        out.set("state", "withheld-unrecognized-or-protected")
        return out
    for item in owned:
        attrs = item.attrib
        name = attrs.get("resource-id", "").split("/")[-1]
        role = attrs.get("class", "").split(".")[-1]
        # Tags check rows carry no ID; use only the two approved exact names.
        if name not in IDS and not (role == "CheckBox" and attrs.get("content-desc") in (REMOVED, RETAINED)):
            continue
        node = ET.SubElement(out, "node")
        if name in IDS:
            node.set("id", name)
        if role in ROLES:
            node.set("role", role)
        rect = attrs.get("bounds", "")
        if re.fullmatch(r"\[\d{1,4},\d{1,4}\]\[\d{1,4},\d{1,4}\]", rect):
            node.set("bounds", rect)
        for prop in BOOLEAN_FIELDS:
            if attrs.get(prop) in ("true", "false"):
                node.set(prop, attrs[prop])
        for prop in ("text", "content-desc"):
            if attrs.get(prop) in LABELS:
                node.set(prop, attrs[prop])
            elif attrs.get(prop):
                node.set(prop, "[redacted]")
    return out


class ObservedContext:
    def __init__(self, native):
        self.native = native
        self.root = None

    def hierarchy(self, force=False):
        self.root = self.native.hierarchy(force=force)
        return self.root

    def __getattr__(self, name):
        return getattr(self.native, name)


def row_tag_summary(meta, tags):
    """Parse only the product's compact #first [+N] receipt, not putative hidden tags."""
    facts, sep, actual = meta.rpartition(" · #")
    if not sep:
        facts, actual = meta, ""
    first = tags[0] if tags else ""
    expected = first if len(tags) <= 1 else f"{first}\u00a0+{len(tags)-1}"
    need(actual == expected and re.match(r"^\d+[\u00a0 ]pages?,", facts) is not None,
         "Bound row's compact tag receipt differs from expected count/order")
    return {"facts": facts, "first_tag": first, "tag_count": len(tags)}


def build_probe(v2, ctx, evidence_dir):
    one, visible, touch = v2.one, v2.visible, v2.touch

    class FinishProbe(v2.Probe):
        def __init__(self):
            super().__init__(ctx, TITLES, evidence_dir)
            self.at = time.monotonic() + 300
            self.phase = "exact-start"
            self.applied = ()
            self.checks = {}

        def docs(self, root, names, *, marked=()):
            found = [n.get("text") for n in visible(root, id="swDocName")]
            need(len(found) == len(names) and set(found) == set(names), "Wrong visible fixture set")
            report = {}
            for name in names:
                _, meta = self.ordinary(root, name)
                info = row_tag_summary(meta, self.applied if name in marked else ())
                need(not hasattr(self, "base") or info["facts"] == self.base[name],
                     "Visible named record facts changed")
                report[name] = info
            return report

        def library(self, root, *, marked=()):
            data = super().library(root, marked=marked)
            for name in self.names:
                row, _ = self.ordinary(root, name)
                need(row.get("class") != "android.widget.CheckBox" and row.get("checkable") == "false",
                     "Browse retains a selection role")
                need(not visible(row, id="swDocSelected"), "Browse retains a selection badge")
                touch(one(row, id="swDocMore", desc="More"), row)
            return data

        def selection(self, root, wanted, *, marked=()):
            data = super().selection(root, wanted, marked=marked)
            for name in self.names:
                row, _ = self.ordinary(root, name)
                need(not visible(row, id="swDocMore"), "Selected-mode row retains ordinary More")
            data["finish_target"] = touch(one(root, id="swSelDone", text="Finish selection"))
            data["more_target"] = touch(one(root, id="cbSelMore", desc="More"))
            return data

        def type_focused(self, root, field, locate, value):
            need(value in (REMOVED, RETAINED, NAME_HIT, NAME_MISS), "Unknown synthetic input")
            if field.get("focused") != "true":
                self.tap(root, field)
            def ready(r, *, exact=False):
                f = locate(r)
                need(f.get("class") == "android.widget.EditText"
                     and f.get("focused") == f.get("enabled") == "true",
                     "Expected native editable focus")
                if exact:
                    need(f.get("text") == value, "Real keyboard text differs from intended value")
                return f
            self.wait(ready, self.phase + " focused field")
            self.ctx.type_keys(value)
            self.wait(lambda r: ready(r, exact=True), self.phase + " exact hardware text")
            # This verified stock helper calls Back only when the native IME reports visible.
            # Do this at most once for this entry; the identical editor/query must settle after it.
            self.ctx.close_ime()

        def find_query(self, query, names, marked):
            root, _ = self.blank_query(marked)
            locate = lambda r: one(r, id="swHomeSearch", cls="android.widget.EditText")
            self.type_focused(root, locate(root), locate, query)
            def check(r):
                one(r, id="swNavLibrary", desc="Library")
                one(r, id="swHomeSearch", text=query)
                status = f"{len(names)} {'result' if len(names)==1 else 'results'} · Searching in All documents"
                one(r, id="uxL1SearchStatus", text=status)
                clear = touch(one(r, id="swHomeClear", desc="Clear search"))
                need(not visible(r, id="swSheetRoot"), "Search is not settled on Library")
                if not names:
                    one(r, id="swNoMatches", text=f"No matches for “{query}”")
                return {"query": query, "result_count": len(names), "clear_target": clear,
                        "rows": self.docs(r, names, marked=set(marked) & set(names))}
            return check

        def search_roundtrip(self, phase, query, names, marked, *, shot=False):
            self.phase = phase
            check = self.find_query(query, names, marked)
            _, receipt = self.wait(check, phase)
            self.checks[phase] = receipt
            if shot:
                self.shot(phase, ["Library", "Search", phase], check)
            self.clear(check, marked=marked)

        def editor(self, root, checked):
            sheet = self.sheet(root, "Tags")
            new = touch(one(sheet, id="swSheetPrimary", text="New tag"), sheet)
            done = touch(one(sheet, id="swSheetSecondary", text="Done"), sheet)
            out = {"new_tag_target": new, "done_target": done, "checkboxes": {}}
            if not checked:
                one(sheet, id="swSheetMessage", text="No tags yet")
                need(not visible(sheet, id="swSheetItems"), "Fresh editor not empty")
                return out
            items = one(sheet, id="swSheetItems")
            existing = visible(items, cls="android.widget.CheckBox")
            need(len(existing) == len(checked), "Unexpected or missing tag options")
            for tag, value in checked.items():
                cell = one(items, desc=tag, cls="android.widget.CheckBox")
                need(cell.get("checkable") == "true" and cell.get("checked") == str(value).lower(),
                     "Unexpected acknowledged checkbox state")
                out["checkboxes"][tag] = {"checked": value, "bounds": touch(cell, items)}
            return out

        def open_editor(self, selection_root, checked):
            self.tap(selection_root, one(selection_root, id="cbSelMore", desc="More"))
            root, (row, rect) = self.wait(self.tags_menu, self.phase + " real enabled Tags action")
            self.checks[self.phase + "-menu-target"] = rect
            self.tap(root, row)
            return self.wait(lambda r: self.editor(r, checked), self.phase + " loaded Tags")

        def add_once(self, selected_root, tag):
            need(tag in (REMOVED, RETAINED) and tag not in self.applied, "Repeated tag Add forbidden")
            self.phase = "add-" + tag
            root, _ = self.open_editor(selected_root, dict.fromkeys(self.applied, True))
            self.tap(root, one(self.sheet(root, "Tags"), id="swSheetPrimary", text="New tag"))
            def locate(r):
                return one(self.sheet(r, "New tag"), id="swSheetInput", cls="android.widget.EditText")
            root, field = self.wait(locate, self.phase + " native new tag field")
            self.type_focused(root, field, locate, tag)
            root, _ = self.wait(lambda r: one(self.sheet(r, "New tag"), id="swSheetInput", text=tag),
                                self.phase + " settled exact text")
            sheet = self.sheet(root, "New tag")
            self.checks[self.phase + "-button"] = self.tap(root, one(sheet, id="swSheetPrimary", text="Add tag"),
                                                           region=sheet)
            self.applied += (tag,)
            paired, receipt = self.wait(lambda r: self.selection(r, self.selected, marked=self.selected),
                                        self.phase + " saved metadata on exactly two selected rows")
            self.checks[self.phase + "-acknowledged"] = receipt
            return paired

        def finish_and_relaunch(self):
            self.finish_selection()  # Reuses measured same Finish control, expected selects/receipts.
            need(self.ctx.launch(), "Exact test app did not cold-relaunch")
            _, receipt = self.blank_query(self.selected)
            self.checks[self.phase + "-cold-ordinary"] = receipt

        def run(self):
            _, before = self.blank_query()
            self.base = {name: data["facts"] for name, data in before.items()}
            self.search_roundtrip("finish-tags-before-add", REMOVED, (), (), shot=True)

            self.phase = "selection-and-deselection"
            both, _ = self.select_two()
            self.shot("finish-tags-two-selected", ["Library", "Two selected"],
                      lambda r: self.selection(r, self.selected))
            both, _ = self.wait(lambda r: self.selection(r, self.selected), "before one deselection")
            first, _ = self.ordinary(both, self.names[0])
            self.tap(both, first)
            only_second = {self.names[1]}
            self.shot("finish-tags-deselected", ["Library", "Deselect first"],
                      lambda r: self.selection(r, only_second))
            root, _ = self.wait(lambda r: self.selection(r, only_second), "before reselect first")
            first, _ = self.ordinary(root, self.names[0])
            self.tap(root, first)
            both, _ = self.wait(lambda r: self.selection(r, self.selected), "both exact rows reselected")

            first_saved = self.add_once(both, REMOVED)
            self.add_once(first_saved, RETAINED)
            self.phase = "relaunch-after-add"
            self.finish_and_relaunch()
            self.search_roundtrip("search-first-after-add", REMOVED, self.names[:2], self.selected)
            self.search_roundtrip("search-second-after-add", RETAINED, self.names[:2], self.selected)

            self.phase = "remove-first-tag"
            both, _ = self.select_two(marked=self.selected)
            expected = {REMOVED: True, RETAINED: True}
            self.open_editor(both, expected)
            self.shot("finish-tags-both-after-relaunch", ["Library", "Tags", "Both tags checked"],
                      lambda r: self.editor(r, expected))
            root, _ = self.wait(lambda r: self.editor(r, expected), "before real Remove toggle")
            items = one(self.sheet(root, "Tags"), id="swSheetItems")
            first = one(items, desc=REMOVED, cls="android.widget.CheckBox")
            need(first.get("checked") == "true", "Only remove the actual checked tag")
            self.checks["remove-button"] = self.tap(root, first, region=items)
            self.applied = (RETAINED,)
            unchecked = {REMOVED: False, RETAINED: True}
            root, settled = self.wait(lambda r: self.editor(r, unchecked), "acknowledged removal and retained control")
            self.checks["remove-acknowledged"] = settled
            self.tap(root, one(self.sheet(root, "Tags"), id="swSheetSecondary", text="Done"))

            self.phase = "relaunch-after-remove"
            self.finish_and_relaunch()
            self.search_roundtrip("finish-tags-removed-after-relaunch", REMOVED, (), self.selected, shot=True)
            self.search_roundtrip("finish-tags-kept-after-relaunch", RETAINED, self.names[:2],
                                  self.selected, shot=True)
            self.search_roundtrip("finish-tags-name-hit", NAME_HIT, self.names[2:], self.selected, shot=True)
            self.search_roundtrip("finish-tags-name-miss", NAME_MISS, (), self.selected, shot=True)
            self.phase = "finished"
            self.blank_query(self.selected)
            need(set(self.evidence) == CAPTURES, "Missing required Library capture pairs")
            return self.checks, self.evidence

    return FinishProbe()


def diagnostic(directory, stage, error, observed, accepted):
    if directory is None:
        return
    # No PNG, exception string/traceback, raw device XML or arbitrary app text. These files
    # are a bounded failure index and a projection, never a partial success artifact.
    raw = ET.tostring(safe_projection(observed), encoding="unicode")
    with (directory / "tags-failure-sanitized.xml").open("x", encoding="utf-8") as f:
        f.write(raw + "\n")
    report = {"status": "FAIL", "merge_evidence": False, "native_result": "not-accepted",
              "phase": stage, "kind": "assertion" if isinstance(error, AssertionError) else "other",
              "completed_observations": sorted(set(accepted)), "diagnostic": "tags-failure-sanitized.xml"}
    with (directory / "tags-failure-index.json").open("x", encoding="utf-8") as f:
        f.write(json.dumps(report, ensure_ascii=True, sort_keys=True) + "\n")


def walk_finish_tags(ctx, *, pins, v2_source, evidence_dir, diagnostic_dir=None):
    """Called once by separately guarded routine, with exactly the three seeded ordinary records."""
    validate_pins(pins)
    tmp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    evidence = Path(evidence_dir).resolve(strict=True)
    diag = Path(diagnostic_dir).resolve(strict=True) if diagnostic_dir is not None else None
    for folder in (evidence,) if diag is None else (evidence, diag):
        need(folder.is_dir() and tmp in folder.parents, "Outside approved disposable runner files")
    need(diag is None or (diag != evidence and diag not in evidence.parents and evidence not in diag.parents
                          and not any(diag.iterdir())), "Need clean separate diagnostic directory")
    v2 = load_v2(v2_source)
    v2.PRODUCT = PRODUCT
    v2.APK_BYTES, v2.APK_SHA256, v2.STOCK_RUN = pins["apk_bytes"], pins["apk_sha256"], pins["stock_run"]
    # Reuse the measured v2 device/profile, test package and file+installed APK checks.
    v2.verified_environment(ctx, TITLES)
    seen = ObservedContext(ctx)
    probe = build_probe(v2, seen, evidence)
    try:
        observations, files = probe.run()
    except Exception as error:
        diagnostic(diag, probe.phase, error, seen.root, probe.evidence)
        raise AssertionError("Finish Library witness not accepted in phase " + probe.phase) from None
    return {"status": "PASS", "product_sha": PRODUCT, "apk_sha256": pins["apk_sha256"],
            "stock_run": pins["stock_run"], "scope": "English API35 modern synthetic test app",
            "merge_evidence": False, "untouched_control": TITLES[2], "selected": list(TITLES[:2]),
            "removed": REMOVED, "retained": RETAINED, "observations": observations, "evidence": files}
