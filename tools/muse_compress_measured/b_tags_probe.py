"""Draft native B witness, exact stock APK, English API35 QA only.

The guarded caller supplies three already-imported fictional Library records and
a new evidence directory for the Atlas context. No fixture write/import, install,
direct app-storage inspection, entitlement override or protected-device action.
This is supplemental action evidence, not a stock/merge/release verdict.
"""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys
import time
import xml.etree.ElementTree as ET

PRODUCT = "2b900fb84a4e6d607dd666eddfba70f1ca24ccc8"
APK_SHA256 = "9a7c17dcc84098b3546561cc34955d7cb5c876ef42ecbbc9f02cf1c2b1b4cb6f"
APK_BYTES = 58_938_767
STOCK_RUN = 50928094898
PKG = "com.scanwhirl.app.test"
SHELL = "com.scanwhirl.app.ui.shell.ShellActivityCyan"
VIEWER = "com.scanwhirl.app.ui.DocumentViewerActivity"
WIDTH, HEIGHT, DPI = 1080, 2400, 420
MIN_TOUCH = math.ceil(48 * DPI / 160)
DEFAULT_FIXTURES = ("atlas-qa-fixture", "atlas-qa-fixture (organized)", "atlas-qa-fixture - hidden")
TAG = "quartzqa"
SEARCH_HINT = "Names, tags and page text"
VAULT_TITLE = "Vault info"
VAULT_NOTE = "This file stays in Library. See the Vault tab for available options."
AREA = "cohort-b-library"


def need(ok, message):
    if not ok:
        raise AssertionError(message)


def bounds(node):
    if node is None:
        return None
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if match:
        x1, y1, x2, y2 = box = tuple(map(int, match.groups()))
        if 0 <= x1 < x2 <= WIDTH and 0 <= y1 < y2 <= HEIGHT:
            return box
    return None


def inside(box, outer, strict_vertical=False):
    if box is None or outer is None:
        return False
    vertical = (outer[1] < box[1] and box[3] < outer[3]) if strict_vertical else (
        outer[1] <= box[1] and box[3] <= outer[3]
    )
    return outer[0] <= box[0] and box[2] <= outer[2] and vertical


def rid(node):
    return node.get("resource-id", "").partition("/")[-1]


def visible(root, *, id=None, text=None, desc=None, cls=None):
    if root is None:
        return []
    return [
        n for n in root.iter("node")
        if n.get("package") == PKG and bounds(n) is not None
        and (id is None or rid(n) == id)
        and (text is None or n.get("text") == text)
        and (desc is None or n.get("content-desc") == desc)
        and (cls is None or n.get("class") == cls)
    ]


def one(root, **query):
    candidates = visible(root, **query)
    need(len(candidates) == 1, f"Expected one visible owned node {query!r}; got {len(candidates)}")
    return candidates[0]


def touch(node, region=None, strict_vertical=False):
    box = bounds(node)
    need(box is not None and node.get("clickable") == node.get("enabled") == "true",
         "Target is not fully actionable")
    need(min(box[2] - box[0], box[3] - box[1]) >= MIN_TOUCH, f"Target shorter than 48dp: {box!r}")
    if region is not None:
        need(inside(box, bounds(region), strict_vertical), "Target clips in its scroll viewport")
    return box


def parents(root):
    return {child: node for node in root.iter() for child in node}


def activity_is(window, activity):
    relative = "." + activity.removeprefix("com.scanwhirl.app.")
    pattern = re.escape(PKG) + r"/(?:" + re.escape(activity) + "|" + re.escape(relative) + r")\b"
    return "ResumedActivity" in window and bool(re.search(pattern, window))


def verified_environment(ctx, fixture_names):
    # Fail before any device call on Windows, a handset, a non-push event or a production ref.
    need(sys.platform.startswith("linux"), "Hosted Linux Android runner only")
    need(os.environ.get("GITHUB_ACTIONS") == "true"
         and os.environ.get("GITHUB_REPOSITORY", "").lower() == "cybium/scanwhirl"
         and os.environ.get("GITHUB_EVENT_NAME") == "push"
         and re.fullmatch(r"refs/heads/review/[a-z0-9-]+", os.environ.get("GITHUB_REF", ""))
         and re.fullmatch(r"[0-9a-f]{40}", os.environ.get("GITHUB_SHA", "")),
         "Expected the guarded public ScanWhirl review dispatch")
    names = tuple(fixture_names)
    need(len(names) == len(set(names)) == 3 and all(
        type(n) is str and re.fullmatch(r"atlas-qa-[A-Za-z0-9 ()_-]{1,45}", n) and TAG not in n.lower()
        for n in names), "Need exactly three distinct allowed synthetic filenames, in selected/selected/control order")
    serial = os.environ.get("ANDROID_SERIAL", "")
    need(re.fullmatch(r"emulator-\d+", serial), "One disposable emulator serial required")
    devices = ctx.adb("devices", timeout=15, check=True).splitlines()
    active = [line.split() for line in devices if line.strip() and not line.startswith("List of devices")]
    need(active == [[serial, "device"]], "Unexpected number, kind or state of attached Android endpoints")
    need(ctx.adb("shell", "getprop", "ro.kernel.qemu", timeout=15, check=True).strip() == "1"
         and ctx.adb("shell", "getprop", "ro.build.version.sdk", timeout=15, check=True).strip() == "35",
         "Expected API35 emulator, not a physical device")
    for prop, expected in (("size", "1080x2400"), ("density", str(DPI))):
        data = ctx.adb("shell", "wm", prop, timeout=15, check=True)
        values = re.findall(rf"(?m)^(?:Override|Physical) {prop}:\s*(\S+)\s*$", data)
        need(values and values[-1] == expected, f"Unexpected effective display {prop}")
    need(ctx.adb("shell", "settings", "get", "system", "font_scale", timeout=10, check=True).strip()
         in ("1", "1.0"), "Expected the exact modern 1.0 text-size profile")

    apk = Path(ctx.apk_path)
    need(apk.is_file() and apk.stat().st_size == APK_BYTES, "Wrong or missing stock APK file")
    fingerprint = hashlib.sha256()
    with apk.open("rb") as source:
        for block in iter(lambda: source.read(1 << 20), b""):
            fingerprint.update(block)
    need(fingerprint.hexdigest() == APK_SHA256, "Wrong stock APK digest")
    installed = ctx.adb("shell", "pm", "path", PKG, timeout=15, check=True).splitlines()
    need(len(installed) == 1
         and re.fullmatch(r"package:/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk", installed[0])
         and f"/{PKG}-" in installed[0], "Expected one isolated test APK")
    raw = ctx.adb("exec-out", "cat", installed[0].removeprefix("package:"),
                  timeout=25, binary=True, check=True)
    need(len(raw) == APK_BYTES and hashlib.sha256(raw).hexdigest() == APK_SHA256,
         "Installed test APK is not the exact stock APK")
    return names


class Probe:
    def __init__(self, ctx, names, evidence_dir):
        self.ctx = ctx
        self.names = names
        self.selected = set(names[:2])
        self.at = time.monotonic() + 260
        self.evidence = {}
        if evidence_dir is None:
            atlas = sys.modules.get(type(ctx).__module__)
            evidence_dir = getattr(atlas, "OUT", None)
        need(evidence_dir is not None, "Provide the Atlas context's live evidence directory")
        self.directory = Path(evidence_dir).resolve(strict=True)
        need(self.directory.is_dir(), "Evidence destination is not a directory")

    def wait(self, check, label, *, activity=SHELL, seconds=16):
        stop = min(self.at, time.monotonic() + seconds)
        last = "wrong or unavailable activity"
        while time.monotonic() < stop:
            if activity_is(self.ctx.current_window() or "", activity):
                try:
                    root = self.ctx.hierarchy(force=True)
                    need(root is not None, "hierarchy unavailable")
                    return root, check(root)
                except AssertionError as exc:
                    last = str(exc)
            self.ctx.sleep(0.35)
        raise AssertionError(f"{label}: {last}")

    def tap(self, root, node, *, region=None, strict_vertical=False):
        rect = touch(node, region, strict_vertical)
        need(self.ctx.tap_node(root, node), "Could not deliver app-owned tap")
        return rect

    def shot(self, slug, trail, check, *, activity=SHELL):
        _, before = self.wait(check, slug, activity=activity)
        record = self.ctx.capture(AREA, slug, trail, note=json.dumps(before, sort_keys=True))
        need(isinstance(record, dict) and record.get("capture_status") == "ok"
             and record.get("secure") is False and activity_is(record.get("window", ""), activity),
             f"{slug}: not an ordinary owned captured frame")
        paths = []
        for key in ("png", "xml"):
            name = record.get(key, "")
            need(re.fullmatch(r"[0-9]+-[a-z0-9-]+\." + key, name), "Unexpected capture filename")
            p = self.directory / name
            need(p.is_file() and p.resolve().parent == self.directory,
                 "Missing or out-of-scope capture")
            paths.append(p)
        raw_png, raw_xml = (p.read_bytes() for p in paths)
        need(raw_png[:8] == b"\x89PNG\r\n\x1a\n"
             and int.from_bytes(raw_png[16:20], "big") == WIDTH
             and int.from_bytes(raw_png[20:24], "big") == HEIGHT, "Wrong native PNG geometry")
        inside_capture = check(ET.fromstring(raw_xml))
        _, after = self.wait(check, slug, activity=activity)
        need(before == inside_capture == after, f"{slug}: capture did not bracket the same settled state")
        self.evidence[slug] = {"observation": before, "png": paths[0].name, "xml": paths[1].name,
                               "png_sha256": hashlib.sha256(raw_png).hexdigest(),
                               "xml_sha256": hashlib.sha256(raw_xml).hexdigest()}

    def ordinary(self, root, name, *, listing=None):
        listing = one(root, id="swDocList") if listing is None else listing
        label = one(listing, id="swDocName", text=name)
        links = parents(listing)
        card = links.get(label)
        while card is not None and card is not listing and card.get("clickable") != "true":
            card = links.get(card)
        need(card is not None and card is not listing, "Document has no bound clickable card")
        need(inside(bounds(label), bounds(card)), "Document identity is clipped")
        desc = card.get("content-desc", "")
        need(desc.startswith(name + ",") or desc.startswith("New · " + name + ","),
             "Cannot establish document card's presented identity")
        # The exact English accessible description contains a dedicated Protected field
        # for locked/Vault cards. Fail before acting or capturing, even if an icon is hidden.
        need("Protected" not in [part.strip() for part in desc.split(",")]
             and not visible(card, id="swDocLock"), "Protected or uncertain fixture; stop")
        meta = one(card, id="swDocMeta")
        need(inside(bounds(meta), bounds(card)), "Record metadata is clipped")
        return card, meta.get("text", "")

    def docs(self, root, names, *, marked=()):
        found = [n.get("text") for n in visible(root, id="swDocName")]
        need(len(found) == len(names) and set(found) == set(names), "Wrong visible fixture identity set")
        tags = set(marked)
        report = {}
        for name in names:
            _, meta = self.ordinary(root, name)
            pieces = meta.rsplit(" · #", 1)
            tag = pieces[1] if len(pieces) == 2 else ""
            need(tag == (TAG if name in tags else ""), "Tag metadata differs from expected selected scope")
            original = pieces[0]
            need(re.match(r"^\d+[\u00a0 ]pages?,", original) is not None,
                 "Record metadata lacks actual page count")
            if hasattr(self, "base"):
                need(original == self.base[name], "Tag/Vault Info changed visible record facts")
            report[name] = {"facts": original, "tag": tag}
        return report

    def library(self, root, *, marked=()):
        one(root, id="swNavLibrary", desc="Library")
        one(root, id="swHomeSearch", text=SEARCH_HINT)
        need(not visible(root, id="swHomeClear") and not visible(root, id="swSheetRoot")
             and not visible(root, id="swSelCount"), "Not a settled no-filter Library")
        return self.docs(root, self.names, marked=marked)

    def query(self, root, *, result_names, marked):
        one(root, id="swNavLibrary", desc="Library")
        one(root, id="swHomeSearch", text=TAG)
        one(root, id="uxL1SearchStatus",
            text=f"{len(result_names)} results · Searching in All documents")
        need(not visible(root, id="swSheetRoot"), "Search obscured by other sheet")
        if not result_names:
            one(root, text=f"No matches for “{TAG}”")
        return {"query": TAG, "result_count": len(result_names),
                "rows": self.docs(root, result_names, marked=marked)}

    def blank_query(self, marked=()):
        return self.wait(lambda root: self.library(root, marked=marked), "unfiltered Library")

    def type_exact(self, root, field, locate, label):
        # A native focus change can resize/rebuild Library chrome. Never inject
        # text into a field merely because its preceding tap had known bounds.
        if field.get("focused") != "true":
            self.tap(root, field)
        def focused(r):
            n = locate(r)
            need(n.get("class") == "android.widget.EditText" and
                 n.get("focused") == n.get("enabled") == "true",
                 "Native editable field has not acquired focus")
            return n
        self.wait(focused, label + " native focus")
        self.ctx.type_keys(TAG)
        try:
            return self.wait(lambda r: self.typed(focused(r)), label + " exact key entry")
        except AssertionError:
            # Diagnostic contains no document/title text or raw hierarchy.
            root = self.ctx.hierarchy(force=True)
            fields = [] if root is None else [n for n in visible(root,id=rid(field))
                      if n.get("class") == "android.widget.EditText"]
            print(label, "field state:", [{"focused": f.get("focused"), "bounds": f.get("bounds"),
                  "expected": f.get("text")==TAG,
                  "expected_prefix_length": next((i for i,(a,b) in enumerate(
                      zip(f.get("text",""),TAG)) if a!=b), min(len(f.get("text","")),len(TAG)))}
                  for f in fields], flush=True)
            raise

    @staticmethod
    def typed(field):
        need(field.get("text") == TAG, "Actual editable text did not match exact ASCII tag")
        return field

    def search(self, *, result_names, marked=()):
        root, _ = self.blank_query(marked)
        field = one(root, id="swHomeSearch", text=SEARCH_HINT, cls="android.widget.EditText")
        self.type_exact(root,field,lambda r: one(r,id="swHomeSearch",cls="android.widget.EditText"),
                        "Library tag search")
        # Existing Atlas hides an observable keyboard. Never issue a blind Back.
        self.ctx.close_ime()
        check = lambda r: self.query(r, result_names=result_names, marked=set(marked) & set(result_names))
        self.wait(check, "settled scoped search")
        return check

    def clear(self, query_check, *, marked=()):
        root, _ = self.wait(query_check, "search before Clear")
        self.tap(root, one(root, id="swHomeClear", desc="Clear search"))
        self.blank_query(marked)

    def selection(self, root, wanted, *, marked=()):
        data = self.docs(root, self.names, marked=marked)
        count = f"{len(wanted)} selected"
        one(root, id="swSelCount", text=count)
        one(root, id="swSelDone", text="Finish selection")
        need(not visible(root, id="swSheetRoot"), "Selection is covered by another sheet")
        for name in self.names:
            card, _ = self.ordinary(root, name)
            chosen = name in wanted
            need(card.get("class") == "android.widget.CheckBox" and card.get("checkable") == "true"
                 and card.get("checked") == ("true" if chosen else "false"),
                 "The actual bound row's checked state differs from selected scope")
            if chosen:
                one(card, id="swDocSelected")
            else:
                need(not visible(card, id="swDocSelected"), "The control or a wrong row is selected")
        return {"selection_count": len(wanted), "selected": sorted(wanted), "rows": data}

    def select_two(self, *, marked=()):
        root, _ = self.blank_query(marked)
        first, _ = self.ordinary(root, self.names[0])
        x1, y1, x2, y2 = touch(first)
        x, y = (x1 + x2) // 2, (y1 + y2) // 2
        self.ctx.adb("shell", "input", "swipe", x, y, x, y, 900, timeout=12, check=True)
        root, _ = self.wait(lambda r: self.selection(r, {self.names[0]}, marked=marked),
                            "first chosen document")
        second, _ = self.ordinary(root, self.names[1])
        self.tap(root, second)
        return self.wait(lambda r: self.selection(r, self.selected, marked=marked),
                         "exactly two intended documents selected")

    def sheet(self, root, title):
        sheet = one(root, id="swSheetRoot")
        one(sheet, id="swSheetTitle", text=title)
        return sheet

    def tags_menu(self, root):
        sheet = self.sheet(root, "More actions")
        commands = one(sheet, id="swSheetCommands")
        label = one(commands, id="swSheetCommandLabel", text="Tags")
        row = parents(commands).get(label)
        need(row is not None and rid(row) == "swSheetCommandRow", "Tags lacks its exact command row")
        rect = touch(row, commands)
        need(inside(bounds(label), rect), "Tags label clips outside its command")
        return row, rect

    def tags_editor(self, root, *, checked):
        sheet = self.sheet(root, "Tags")
        new = one(sheet, id="swSheetPrimary", text="New tag")
        done = one(sheet, id="swSheetSecondary", text="Done")
        touch(new, sheet)
        touch(done, sheet)
        if checked:
            items = one(sheet, id="swSheetItems")
            control = one(items, desc=TAG, cls="android.widget.CheckBox")
            tag_box = touch(control, items)
            need(control.get("checkable") == control.get("checked") == "true",
                 "Persisted common tag did not reopen checked on both selected records")
            return {"title": "Tags", "tag": TAG, "checked": True, "checkbox": tag_box}
        one(sheet, id="swSheetMessage", text="No tags yet")
        need(not visible(sheet, id="swSheetItems"), "Expected a fresh empty tag editor")
        return {"title": "Tags", "empty": True}

    def open_tags(self, selection_root, *, checked=False):
        more = one(selection_root, id="cbSelMore", desc="More")
        self.tap(selection_root, more)
        root, (row, _) = self.wait(self.tags_menu, "eligible native Tags command")
        # More actions enables Tags only when both exact chosen rows canTag; editor
        # enabling New tag repeats the eligibility read on ordinary repository records.
        self.tap(root, row)
        return self.wait(lambda r: self.tags_editor(r, checked=checked), "loaded Tags editor")

    def add_tag(self, root):
        self.tap(root, one(self.sheet(root, "Tags"), id="swSheetPrimary", text="New tag"))
        def input_ready(r, exact=False):
            sheet = self.sheet(r, "New tag")
            field = one(sheet, id="swSheetInput", cls="android.widget.EditText")
            if exact:
                need(field.get("text") == TAG, "New tag input differs from exact typed tag")
            return field
        root, field = self.wait(input_ready, "New tag edit field")
        self.type_exact(root,field,input_ready,"New tag name")
        self.ctx.close_ime()
        root, _ = self.wait(lambda r: input_ready(r, True), "New tag editor with exact text after keyboard dismissal attempt")
        sheet = self.sheet(root, "New tag")
        self.tap(root, one(sheet, id="swSheetPrimary", text="Add tag"), region=sheet)

    def finish_selection(self):
        root, _ = self.wait(lambda r: self.selection(r, self.selected, marked=self.selected),
                            "selected tagged documents before Finish selection")
        self.tap(root, one(root, id="swSelDone", text="Finish selection"))
        self.blank_query(self.selected)

    def vault_row(self, root):
        sheet = self.sheet(root, "Document actions") if visible(root, id="swSheetTitle") else (
            one(root, id="swSheetRoot")
        )
        content = one(sheet, id="swSheetContent")
        link = parents(sheet)
        node = link.get(content)
        while node is not None and node.get("class") != "android.widget.ScrollView":
            node = link.get(node)
        need(node is not None and node.get("scrollable") == "true", "Missing document sheet scroll viewport")
        return sheet, content, node

    def show_vault_note(self):
        root, _ = self.blank_query(self.selected)
        card, _ = self.ordinary(root, self.names[0])
        self.tap(root, one(card, id="swDocMore", desc="More"), region=card)
        def bound(r):
            sheet = self.sheet(r, "Document actions")
            content = one(sheet, id="swSheetContent")
            one(content, text=self.names[0])
            return self.vault_row(r)
        root, (_, content, viewport) = self.wait(bound, "document actions bound to selected ordinary original")
        for _ in range(7):
            def locate():
                row = one(content, id="rowMoreVault", desc=VAULT_TITLE)
                label = one(row, id="labelVault", text=VAULT_TITLE)
                rect = touch(row, viewport, True)
                need(inside(bounds(label), rect), "Vault Info label not fully inside its action")
                return row, rect
            try:
                row, rect = locate()
            except AssertionError:
                need(time.monotonic() < self.at, "Vault Info reveal reached the section deadline")
                need(self.ctx.scroll_node(viewport), "Cannot scroll the owned document actions viewport")
                root, (_, content, viewport) = self.wait(self.vault_row, "scroll to Vault Info")
                continue
            self.tap(root, row, region=viewport, strict_vertical=True)
            return rect
        raise AssertionError("Vault Info is not wholly reachable within seven viewport observations")

    def vault_note(self, root):
        sheet = self.sheet(root, VAULT_TITLE)
        message = one(sheet, id="swSheetMessage", text=VAULT_NOTE)
        done = one(sheet, id="swSheetPrimary", text="Got it")
        rect = touch(done, sheet)
        need(inside(bounds(message), bounds(sheet)) and rect[1] >= bounds(message)[3],
             "Vault Info message/action overlap or clip")
        need(not visible(sheet, id="rowMoreVault") and not visible(sheet, id="swSheetSecondary"),
             "Expected a note only, not another destination or file action")
        return {"title": VAULT_TITLE, "message": VAULT_NOTE, "acknowledge": rect}

    def ordinary_viewer(self, root):
        one(root, id="docName", text=self.names[0])
        count = re.match(r"^\d+", self.base[self.names[0]]).group()
        expected = rf"{count} pages?\s+·\s+\S"
        line = one(root, id="pageCount").get("text", "")
        need(re.match(expected, line) is not None, "Reopened document's page count does not match")
        need(not visible(root, id="swSheetRoot"), "Reopened ordinary viewer is obscured")
        return {"name": self.names[0], "meta": line}

    def run(self):
        _, before = self.blank_query()
        self.base = {name: data["facts"] for name, data in before.items()}
        missing = self.search(result_names=())
        self.shot("b-tags-absent-before", ["Library", "Search", "Before adding the tag"], missing)
        self.clear(missing)

        root, _ = self.select_two()
        self.shot("b-tags-two-selected", ["Library", "Select two"],
                  lambda r: self.selection(r, self.selected))
        root, _ = self.wait(lambda r: self.selection(r, self.selected), "selection before Tags")
        root, _ = self.open_tags(root)
        self.add_tag(root)
        # The received metadata on both cards is the settle condition before a cold
        # restart; never force-stop while the asynchronous write is still undecided.
        self.finish_selection()
        need(self.ctx.launch(), "Test package did not cold-relaunch")
        self.blank_query(self.selected)

        found = self.search(result_names=tuple(self.names[:2]), marked=self.selected)
        self.shot("b-tags-persisted-search", ["Library", "Search", "After cold relaunch"], found)
        self.clear(found, marked=self.selected)
        root, _ = self.select_two(marked=self.selected)
        self.open_tags(root, checked=True)
        self.shot("b-tags-persisted-checked", ["Library", "Two selected", "More actions", "Tags"],
                  lambda r: self.tags_editor(r, checked=True))
        root, _ = self.wait(lambda r: self.tags_editor(r, checked=True), "Tags Done")
        self.tap(root, one(self.sheet(root, "Tags"), id="swSheetSecondary", text="Done"))
        self.finish_selection()

        info_target = self.show_vault_note()
        self.shot("b-vault-info-note", ["Library", "Document actions", "Vault info"], self.vault_note)
        root, _ = self.wait(self.vault_note, "Vault Info acknowledgment")
        self.tap(root, one(self.sheet(root, VAULT_TITLE), id="swSheetPrimary", text="Got it"))
        root, _ = self.blank_query(self.selected)
        card, _ = self.ordinary(root, self.names[0])
        self.tap(root, card)
        self.wait(self.ordinary_viewer, "same ordinary source reopened", activity=VIEWER)
        self.ctx.back()
        self.blank_query(self.selected)
        return {"product_sha": PRODUCT, "apk_sha256": APK_SHA256, "stock_run": STOCK_RUN,
                "scope": "English API35 411.4dp isolated QA; supplemental action evidence",
                "selected": list(self.names[:2]), "control": self.names[2], "vault_info_target": info_target,
                "ordinary_reopen": self.names[0], "evidence": self.evidence}


def walk_tags_and_vault(ctx, fixture_names=DEFAULT_FIXTURES, *, evidence_dir=None):
    """Return the observations or raise. Caller must give this a required step."""
    names = verified_environment(ctx, fixture_names)
    return Probe(ctx, names, evidence_dir).run()
