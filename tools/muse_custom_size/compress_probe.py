"""Direct fictional Compress field reach/validation, not an export test."""
import hashlib
from pathlib import Path
import re
import time
from xml.etree import ElementTree as ET

PKG = "com.scanwhirl.app.test"
D = 2.625
FIXTURE = "atlas-qa-fixture"
HINT = "Custom size, e.g. 500 KB"
NAME = FIXTURE + " - compressed"
LEVELS = ("toolSetupLevelBest", "toolSetupLevelBalanced", "toolSetupLevelSmaller", "toolSetupLevelSmallest")


def need(ok, stage):
    if not ok:
        raise AssertionError(stage)


def node(root, rid, parent=None, text=None):
    scope = root if parent is None else parent
    matches = [] if scope is None else [
        n for n in scope.iter("node") if n.get("package") == PKG
        and n.get("resource-id") == PKG + ":id/" + rid
        and (text is None or n.get("text") == text)
    ]
    need(len(matches) <= 1, "duplicate-" + rid)
    return matches[0] if matches else None


def flag(n, key="enabled"):
    return n is not None and n.get(key) == "true"


def rect(n):
    need(n is not None, "missing-bounds-node")
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    need(m is not None, "invalid-bounds-format")
    return tuple(map(int, m.groups()))


def inside(inner, outer):
    return (outer[0] <= inner[0] < inner[2] <= outer[2]
            and outer[1] <= inner[1] < inner[3] <= outer[3])


def full(n, min_dp, parent=None, control=False):
    a = rect(n)
    if control:
        need(flag(n) and flag(n, "clickable") and flag(n, "focusable"), "not-an-enabled-button")
    need(a[2] - a[0] >= round(48 * D) and a[3] - a[1] >= round(min_dp * D)
         and inside(a, (0, 0, 1080, 2400))
         and (parent is None or inside(a, rect(parent))), "not-fully-in-viewport")
    return a


def settled(ctx, check, seconds=24):
    until = time.monotonic() + seconds
    while True:
        try:
            return check(ctx.hierarchy(force=True))
        except AssertionError:
            if time.monotonic() >= until:
                raise
            time.sleep(0.35)


def ime(ctx):
    raw = ctx.adb("shell", "dumpsys", "input_method", check=True, timeout=10)
    displays = ctx.adb("shell", "dumpsys", "window", "displays", check=True, timeout=10)
    bits = [bool(int(s, 16 if s.startswith("0x") else 10) & 2) for s in
            re.findall(r"\bmImeWindowVis\s*[:=]\s*(0x[0-9a-fA-F]+|-?\d+)\b", raw)]
    service = [a == b == "true" for a, b in re.findall(
        r"\bmDecorViewVisible=(true|false)[^\n]*?\bmWindowVisible=(true|false)\b", raw)]
    inset_lines = [line for line in displays.splitlines()
                   if re.search(r"\bInsetsSource(?:\s+id=|:\s*\{).*?\b(?:mType|type)=ime\b", line)]
    signals = []
    visible_top = []
    for line in inset_lines:
        on = re.search(r"\b(?:mVisible|visible)=(true|false)\b", line)
        area = re.search(r"\b(?:mFrame|frame)=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", line)
        if on is None:
            continue
        signals.append(on.group(1) == "true")
        if on.group(1) == "true" and area:
            a = tuple(map(int, area.groups()))
            if a[2] > a[0] and a[3] > a[1]:
                visible_top.append(a[1])
    known = {"surface": signals, "decor": service, "visibility_bit": bits}
    if any(signals) and any(service + bits) and visible_top:
        return {"state": "visible", "visible_top_px": min(visible_top), **known}
    if signals and (service or bits) and not any(signals + service + bits):
        return {"state": "hidden", **known}
    return {"state": "unknown", **known}


def first(root):
    need(node(root, "swHeaderTitle", text="Compress") is not None, "wrong-tool")
    scroll = node(root, "toolSetupScroll")
    run = node(root, "toolSetupRun", text="Continue")
    button = node(root, "toolIntentCustomSize", text="Custom size")
    name = node(root, "toolSetupName", text=NAME)
    source = node(root, "toolSetupDocName", text=FIXTURE)
    note = [n for n in root.iter("node") if n.get("package") == PKG
            and n.get("text") == "New copy; original stays."]
    need(node(root, "toolSetupSection", text="Options") is not None and len(note) == 1
         and inside(rect(note[0]), rect(scroll)) and node(root, "swNameSuffix", text=".pdf") is not None and node(root, "toolSetupSource") is not None, "filename-context-or-selected-source-missing")
    source_host = node(root, "toolSetupSource")
    switch = [n for n in source_host.iter("node") if n.get("package") == PKG and n.get("text") == "Change"]
    need(len(switch) == 1, "selected-source-not-folded")
    full(switch[0], 48, scroll, control=True)
    need(flag(node(root, "toolSetupLevelBalanced"), "selected"), "balanced-not-selected")
    need(not any(flag(node(root, rid), "selected") for rid in LEVELS if rid != "toolSetupLevelBalanced"),
         "unexpected-second-preset")
    need(node(root, "toolIntentSizeError") is None and flag(run), "wrong-untouched-state")
    full(name, 51, scroll)
    full(source, 20, scroll)
    full(button, 48, scroll, control=True)
    full(run, 56, control=True)
    return button


def target(root, matched_text, allowed, *, keyboard=None):
    need(node(root, "swHeaderTitle", text="Compress") is not None, "wrong-target-screen")
    entry = node(root, "toolSetupTarget", text=matched_text)
    need(entry is not None and entry.get("class", "").endswith("EditText") and flag(entry, "focused"),
         "original-size-field-not-focused")
    box = full(entry, 52, node(root, "toolSetupScroll"))
    run = node(root, "toolSetupRun", text="Continue")
    footer = full(run, 56)
    need(flag(run) is allowed and box[3] <= footer[1], "target-or-continue-state")
    if keyboard is not None:
        need(keyboard["state"] == "visible" and footer[3] <= keyboard["visible_top_px"],
             "keyboard-occludes-field-or-continue")
    return box, footer


def capture(ctx, evidence, files, slug, inspect):
    r = ctx.capture("compress", slug, ["Tools", "Compress", "Exact custom size"],
                    tool_id="compress")
    need(r["capture_status"] == "ok" and not r["secure"], "not-an-ordinary-capture")
    tree = ET.parse(evidence / r["xml"]).getroot()
    result = inspect(tree)
    for ext in ("png", "xml"):
        p = evidence / r[ext]
        files[p.name] = hashlib.sha256(p.read_bytes()).hexdigest()
    return result


def walk_compress(ctx, *, evidence_dir, binding, mark):
    out = Path(evidence_dir)
    scope = {"status": "PASS", "merge_evidence": False, "product_sha": binding["product"],
             "apk_sha256": binding["apk_sha256"], "stock_run": binding["stock"],
             "fixture": FIXTURE, "output_created": False, "external_share": False}
    mark("open-exact-compress")
    opened, _ = ctx.open_tool_tile("compress", "Compress")
    need(opened and ctx.wait_activity("ToolSetupActivity"), "compress-setup-did-not-open")
    root = ctx.hierarchy(force=True)
    source = node(root, "toolSetupSource")
    exact = node(root, "toolSetupDocName", parent=source, text=FIXTURE)
    need(source is not None and exact is not None and ctx.tap_node(root, exact),
         "exact-source-is-not-selectable")
    mark("settle-initial-setup")
    settled(ctx, first)
    before = ime(ctx)
    need(before["state"] == "hidden", "first-paint-already-occluded")
    files = {}
    mark("capture-first-viewport")
    capture(ctx, out, files, "compress-first-paint-custom-size", first)
    root = ctx.hierarchy(force=True)
    mark("confirm-first-viewport-before-tap")
    btn = first(root)
    mark("tap-custom-size")
    need(ctx.tap_node(root, btn), "custom-size-tap-refused")

    def opened_blank(tree):
        before = ime(ctx)
        return target(tree, HINT, True, keyboard=before), before

    mark("settle-focused-field-and-keyboard-after-first-tap")
    settled(ctx, opened_blank)
    before = ime(ctx)
    mark("capture-focused-field-and-keyboard")
    field, footer = capture(ctx, out, files, "compress-custom-size-actual-keyboard",
                    lambda tree: target(tree, HINT, True, keyboard=before))
    after = ime(ctx)
    need(after["state"] == "visible" and field[3] <= footer[1] and footer[3] <= after["visible_top_px"],
         "keyboard-or-rectangle-changed-during-capture")
    mark("confirm-original-choice-and-type")
    scope["ime_before_after"] = [before, after]
    scope["full_focused_field_dp"] = [round((field[2]-field[0])/D, 2), round((field[3]-field[1])/D, 2)]
    ctx.back()
    settled(ctx, lambda _: need(ime(ctx)["state"] == "hidden", "could-not-observe-initial-ime-hide"))
    for _ in range(6):
        root = ctx.hierarchy(force=True)
        try:
            btn = first(root)
            break
        except AssertionError:
            ctx.scroll_node(node(root, "toolSetupScroll"), up=True)
    else:
        raise AssertionError("initial-shortcut-changed-the-filename-or-preset")
    need(ctx.tap_node(root, btn), "could-not-reopen-same-custom-size-field")
    settled(ctx, opened_blank)
    scope["opening_only_kept_filename_and_default_preset"] = True
    ctx.adb("shell", "input", "text", "175%sKB", check=True, timeout=10)
    settled(ctx, lambda tree: target(tree, "175 KB", True, keyboard=ime(ctx)))
    need(node(ctx.hierarchy(force=True), "toolIntentSizeError") is None, "valid-size-still-had-error")
    ctx.adb("shell", "input", "text", "x", check=True, timeout=10)
    settled(ctx, lambda tree: target(tree, "175 KBx", False, keyboard=ime(ctx)))
    need(ime(ctx)["state"] == "visible", "unexpected-ime-dismissal")
    ctx.back()
    settled(ctx, lambda _: need(ime(ctx)["state"] == "hidden", "could-not-observe-ime-hide"))
    for _ in range(4):
        root = ctx.hierarchy(force=True)
        error = node(root, "toolIntentSizeError", text="Type a size like 500 KB or 2 MB.")
        if error is not None:
            break
        ctx.scroll_node(node(root, "toolSetupScroll"))
    else:
        raise AssertionError("expected-inline-invalid-size-error-missing")
    # Reveal the same named preset, scrolling only in the known setup body.
    for _ in range(6):
        root = ctx.hierarchy(force=True)
        preset = node(root, "toolSetupLevelBalanced")
        if preset is not None and rect(preset)[3] - rect(preset)[1] >= round(48 * D):
            break
        ctx.scroll_node(node(root, "toolSetupScroll"), up=True)
    else:
        raise AssertionError("balanced-preset-not-reached")
    need(not flag(preset, "selected") and ctx.tap_node(root, preset), "balanced-reset-tap-refused")
    settled(ctx, lambda tree: need(flag(node(tree, "toolSetupLevelBalanced"), "selected"),
                                  "preset-did-not-resume"))
    for _ in range(6):
        root = ctx.hierarchy(force=True)
        if node(root, "toolIntentCustomSize") is not None:
            btn = node(root, "toolIntentCustomSize", text="Custom size")
            if btn is not None and rect(btn)[3] - rect(btn)[1] >= round(48 * D):
                break
        ctx.scroll_node(node(root, "toolSetupScroll"), up=True)
    else:
        raise AssertionError("could-not-reach-shortcut-again")
    need(ctx.tap_node(root, btn), "reset-shortcut-tap-refused")
    settled(ctx, opened_blank)
    need(ime(ctx)["state"] == "visible", "cannot-dismiss-real-ime")
    ctx.back()
    settled(ctx, lambda _: need(ime(ctx)["state"] == "hidden", "could-not-observe-ime-hide"))
    for _ in range(6):
        root = ctx.hierarchy(force=True)
        if node(root, "toolSetupName", text=NAME) is not None and flag(node(root, "toolSetupLevelBalanced"), "selected"):
            break
        ctx.scroll_node(node(root, "toolSetupScroll"), up=True)
    else:
        raise AssertionError("original-name-or-preset-changed")
    mark("visible-input-and-preset-reset-passed")
    scope.update({"invalid_rejected_without_run": True, "valid_175_kb_enabled_continue": True,
                  "balanced_reset_same_field_and_filename": True, "raw_png_xml_sha256": files})
    return scope

def owned_geometry(ctx):
    root = ctx.hierarchy(force=True)
    if node(root, "swHeaderTitle", text="Compress") is None:
        return {"exact_compress_window": False}
    profile = {"exact_compress_window": True, "ime": ime(ctx), "owned": {}}
    for ident in ("toolSetupScroll", "toolSetupTarget", "toolSetupRun",
                  "toolIntentCustomSize", "toolSetupName", "toolSetupLevelBalanced"):
        v = node(root, ident)
        if v is not None:
            profile["owned"][ident] = {"rect": rect(v), "focused": flag(v, "focused"),
                "enabled": flag(v), "scrollable": flag(v, "scrollable"),
                "is_original_edit_text": v.get("class", "").endswith("EditText") and ident == "toolSetupTarget"}
    return profile


def diagnostic_geometry(ctx, stage):
    """Observe first press unchanged; if safe, try ONE deliberate low-risk gutter swipe separately."""
    original = owned_geometry(ctx)
    result = {"last_stage": stage, "first_observation": original, "gutter_attempted": False}
    if stage != "settle-focused-field-and-keyboard-after-first-tap" or not original["exact_compress_window"]:
        return result
    views = original["owned"]
    kb = original["ime"]
    field = views.get("toolSetupTarget", {})
    scroll = views.get("toolSetupScroll", {})
    if kb.get("state") != "visible" or not field.get("is_original_edit_text") or not field.get("focused") or not scroll.get("scrollable"):
        return result
    left, top, right, bottom = scroll["rect"]
    limit = min(bottom, kb["visible_top_px"])
    if left > 10 or right < 1000 or limit - top < 160:
        return result
    # 16px from viewport edge stays outside the observed 42px page controls.
    # No navigation/export action or arbitrary keyboard-coordinate injection.
    ctx.adb("shell", "input", "swipe", left+16, limit-30, left+16, top+40, 450,
            check=True, timeout=12)
    ctx.sleep(1.0)
    result["gutter_attempted"] = True
    result["after_gutter"] = owned_geometry(ctx)
    return result
