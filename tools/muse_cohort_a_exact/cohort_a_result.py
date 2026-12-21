"""Cohort A native Result adapter. Only copied into a throwaway, hosted stock checkout."""
import hashlib
import json
import os
from pathlib import Path
import re

APP = "com.scanwhirl.app.test"
ACTIONS = [
    ("toolResultOpen", "Open"),
    ("toolResultAlsoSave", "Save to Documents"),
    ("toolResultSave", "Choose another location"),
    ("toolResultLibrary", "Show in library"),
    ("v2t_protect_copy", "Protect this copy"),
    ("rsAdjust", "Adjust"),
    ("toolResultUndo", "Remove copy"),
]
ROUTE = ["Synthetic QA", "Compress", "Result action groups"]


def needs(ok, label):
    if not ok:
        raise AssertionError(label)


def file_digest(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def nodes(scope, rid):
    return [node for node in scope.iter("node") if
            node.get("resource-id") == APP + ":id/" + rid and node.get("package") == APP]


def one(root, rid):
    found = nodes(root, rid)
    needs(len(found) == 1, "Missing or ambiguous own node: " + rid)
    return found[0]


def box(n):
    vals = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    needs(vals is not None, "Node has no visible bounds")
    x, y, xx, yy = map(int, vals.groups())
    needs(x < xx and y < yy, "Node has empty visible bounds")
    return x, y, xx, yy


def inside(outer, inner):
    return outer[0] <= inner[0] < inner[2] <= outer[2] and outer[1] <= inner[1] < inner[3] <= outer[3]


def full(root, node, dp, hit, interactive):
    x, y, xx, yy = box(node)
    needs(inside(box(root), box(node)) and min(xx-x, yy-y) >= dp*hit, "Clipped native target")
    if interactive:
        needs(node.get("clickable") == node.get("enabled") == "true", "Inactive native target")


def effective(text, field, pattern):
    found = re.findall(rf"(?m)^(Physical|Override) {field}:\s*({pattern})[ \t]*$", text)
    real = [value for key, value in found if key == "Physical"]
    overlay = [value for key, value in found if key == "Override"]
    needs(len(real) == 1 and len(overlay) <= 1, "Unverified compact dimension")
    return overlay[0] if overlay else real[0]


def guard(ctx):
    exact = os.environ.get("MUSE_COHORT_PRODUCT", "")
    digest = os.environ.get("MUSE_COHORT_APK_SHA256", "")
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                "GITHUB_REPOSITORY": "cybium/ScanWhirl", "ATLAS_JOURNEYS": "w5b_results",
                "LEG": "small24"}
    needs(all(os.environ.get(k) == v for k, v in expected.items())
          and re.fullmatch(r"[a-f0-9]{40}", exact) and re.fullmatch(r"[a-f0-9]{64}", digest)
          and re.fullmatch(r"emulator-\d+", os.environ.get("ANDROID_SERIAL", ""))
          and file_digest(ctx.apk_path) == digest,
          "Only a separately pinned exact hosted test APK and source")
    needs(ctx.adb("shell", "getprop", "ro.kernel.qemu", check=True).strip() == "1"
          and ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip() == "24"
          and effective(ctx.adb("shell", "wm", "size", check=True), "size", r"\d+x\d+") == "640x1136"
          and effective(ctx.adb("shell", "wm", "density", check=True), "density", r"\d+") == "320",
          "Expected exact API24 320dp stock profile; no native input sent")
    return exact, digest


def documents_fingerprint(ctx):
    # Read only the known public Documents directory of the disposable seeded test emulator.
    # No app internal, Vault, provider or arbitrary paths. No file content/name is published.
    shell = ('d=/sdcard/Documents/ScanWhirl; '
             'if [ -d "$d" ]; then ls -A "$d" || exit 42; fi')
    listing = ctx.adb("shell", shell, check=True).strip()
    needs(len(listing) <= 12000, "Unexpected synthetic Documents listing")
    return hashlib.sha256(listing.encode("utf-8")).hexdigest()


def current(ctx):
    needs("com.scanwhirl.app.test/com.scanwhirl.app.ui.tools.ToolResultActivity" in ctx.current_window(),
          "Not the known Result foreground")
    root = ctx.hierarchy(force=True)
    needs(root is not None, "No live Result hierarchy")
    return root


def state(root):
    facts = one(root, "toolResultName").get("text", "")
    share = one(root, "toolResultShare")
    dock = one(root, "rsBottomBar")
    full(dock, share, 2, 56, True)
    labels = tuple(" ".join(line.split()) for line in facts.splitlines())
    needs(labels == ("In your Library · original kept", "atlas-qa-fixture - compressed")
          and not nodes(root, "rsMoreLocation") and not nodes(root, "swSheetRoot"),
          "Unexpected Copy name, save receipt or modal")
    return facts, box(share)


def settled_group(root):
    rail = one(root, "swStripScroll")
    doc = one(root, "rsBottomBar")
    pager = one(root, "museResultRailPager")
    full(doc, pager, 2, 48, True)
    needs(box(rail)[2] <= box(pager)[0], "Pager overlaps physical action viewport")
    label = one(pager, "museResultRailCue").get("text", "")
    cells = one(rail, "swStripContent")
    counter = one(pager, "museResultRailPosition").get("text", "")
    match = re.fullmatch(r"([1-8]) / ([2-8])", counter)
    needs(match is not None, "Expected live group x / total")
    page, total = map(int, match.groups())
    needs(page <= total and label == ("Start" if page == total else "More"),
          "Unexpected settled navigation state")
    seen = []
    for rid, title in ACTIONS:
        found = nodes(cells, rid)
        if found:
            needs(len(found) == 1, "Duplicate live action")
            action = found[0]
            # Protect may be truthfully disabled; do not require enabling it for a picture.
            full(rail, action, 2, 48, rid != "v2t_protect_copy")
            text = one(action, "swStripLabel")
            needs(text.get("text") == title and action.get("content-desc") == title
                  and inside(box(action), box(text)), "Wrong or clipped visible action label")
            # A clipped logical View can still own a UIAutomator node; require actual trailing
            # clearance at the exact compact profile, then cold-check the printed glyphs in PNG.
            needs(box(action)[0] <= box(text)[0] < box(text)[2] < box(action)[2]
                  and box(action)[2] <= box(rail)[2] - 8, "Action crops against the rail or cell edge")
            seen.append((rid, box(action)))
    needs(seen and all(a[1][2] <= b[1][0] for a, b in zip(seen, seen[1:])),
          "Empty, overlapped or out-of-order observed group")
    return pager, page, total, [rid for rid, _ in seen]


def wait_group(ctx, expected):
    for _ in range(10):
        root = current(ctx)
        counter = one(root, "museResultRailPosition").get("text", "")
        if counter.startswith(str(expected) + " / "):
            return root, settled_group(root)
        ctx.sleep(.25)
    raise AssertionError("Pager tap did not land on the expected real group")


def probe(ctx):
    product, apk = guard(ctx)
    before = documents_fingerprint(ctx)
    root = current(ctx)
    original = state(root)
    pager, page, total, actions = settled_group(root)
    needs(page == 1, "Proof must start from first real group")
    initial = actions
    all_groups = []
    evidence = {}
    for expected in range(1, total+1):
        needs(page == expected and state(root) == original, "Result changed during navigation")
        all_groups.append(actions)
        cap = ctx.capture("cohort-a-result", f"cohort-a-action-group-{page}", ROUTE,
                          "Live exact Result; intentional pager only")
        needs(cap.get("capture_status") == "ok" and cap.get("secure") is False, "No ordinary stable evidence")
        out = Path(os.environ["OUT"])
        for kind in ("png", "xml"):
            name = cap[kind]
            needs(Path(name).name == name and (out/name).is_file(), "Unexpected capture entry")
            evidence[name] = file_digest(out/name)
        if page == total:
            break
        # The only input in this loop is a positive on-screen pager tap; never any result action.
        needs(ctx.tap_node(root, pager), "Pager input was not dispatched")
        root, (pager, page, observed_total, actions) = wait_group(ctx, page+1)
        needs(observed_total == total, "Unexpected regroup during an unchanged fixture")
    needs([rid for group in all_groups for rid in group] == [rid for rid, _ in ACTIONS]
          and all_groups[-1][-1] == "toolResultUndo", "Incomplete terminal action or changed membership")
    needs(ctx.tap_node(root, pager), "Pager wrap tap was not dispatched")
    root, (_, page, observed_total, actions) = wait_group(ctx, 1)
    needs(page == 1 and observed_total == total and actions == initial and state(root) == original
          and documents_fingerprint(ctx) == before,
          "Wrap did not restore the first complete group, or Documents listing changed")
    cap = ctx.capture("cohort-a-result", "cohort-a-first-group-restored", ROUTE,
                      "Same original-kept receipt, same actions, same public Documents listing")
    needs(cap.get("capture_status") == "ok" and cap.get("secure") is False, "No native wrap proof")
    for kind in ("png", "xml"):
        name = cap[kind]
        needs(Path(name).name == name, "Unexpected wrap capture entry")
        evidence[name] = file_digest(out/name)
    (out / "cohort-a-result-native.json").write_text(json.dumps({
        "synthetic_only": True, "merge_evidence": False, "product_sha": product, "apk_sha256": apk,
        "groups": all_groups, "pager_taps": total, "result_action_taps": 0, "share_taps": 0,
        "public_documents_listing_unchanged": True, "capture_sha256": evidence,
    }, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return "Intentional result group loop and same output identity; no action tapped"
