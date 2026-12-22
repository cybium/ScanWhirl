"""One synthetic Documents save/undo witness. No CLI, no writes via a provider."""
import hashlib
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PRODUCT = "ff5a02d5e164e42670c6d6f2e78daac4e59ab125"
REPO = "cybium/ScanWhirl"
PKG = "com.scanwhirl.app.test"
OWNER = PKG + "/com.scanwhirl.app.ui.tools.ToolResultActivity"
TITLE = "atlas-qa-fixture"
RESULT = TITLE + " - compressed"
PDF = RESULT + ".pdf"
REL = "Documents/ScanWhirl/"
DIRECTORY = "/sdcard/" + REL.rstrip("/")
FILE = DIRECTORY + "/" + PDF
COLLECTION = "content://media/external/file"
PROJECTION = "_id:_display_name:relative_path:owner_package_name:is_pending:_size:mime_type"
FAMILY = re.compile(re.escape(RESULT) + r"(?: \([0-9]+\))?\.pdf")
HEX = r"[a-f0-9]{64}"
CAPTURES = ("docs-before-swipe", "docs-after-swipe", "docs-save-actions", "docs-undone")


def need(ok, reason):
    if not ok:
        raise AssertionError(reason)
    return ok


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def guard(ctx, output, binding):
    env = os.environ
    ref = binding.get("review_ref", "")
    stem = r"refs/heads/review/[a-z0-9-]+"
    need(sys.platform.startswith("linux") and env.get("GITHUB_ACTIONS") == "true"
         and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("RUNNER_OS") == "Linux" and env.get("GITHUB_EVENT_NAME") == "push"
         and env.get("GITHUB_REPOSITORY") == REPO and env.get("LEG") == "light"
         and re.fullmatch(stem, ref) and env.get("GITHUB_REF") == ref
         and binding.get("product") == PRODUCT and type(binding.get("stock")) is int
         and binding["stock"] > 0 and env.get("GITHUB_SHA") == binding.get("proof")
         and re.fullmatch(r"[a-f0-9]{40}", binding.get("proof", ""))
         and re.fullmatch(HEX, binding.get("apk_sha256", ""))
         and binding["apk_sha256"] != "0" * 64
         and type(binding.get("apk_bytes")) is int and binding["apk_bytes"] > 0,
         "docs-proof-host-and-exact-stock-pins")
    atlas = sys.modules.get(type(ctx).__module__)
    temp = Path(env["RUNNER_TEMP"]).resolve(strict=True)
    apk = Path(ctx.apk_path).resolve(strict=True)
    output = Path(output).resolve(strict=True)
    serial = env.get("ANDROID_SERIAL", "")
    need(atlas is not None and type(ctx) is atlas.JourneyContext and atlas.SERIAL == serial
         and re.fullmatch(r"emulator-[0-9]+", serial) and output.is_relative_to(temp)
         and apk.is_relative_to(temp) and apk.is_file() and apk.stat().st_size == binding["apk_bytes"]
         and digest(apk) == binding["apk_sha256"], "docs-proof-context-or-local-apk")
    harness = Path(atlas.__file__).resolve(strict=True)
    tree = harness.parents[2]
    need(tree.is_relative_to(temp) and harness == tree / "tools/e2e/atlas.py"
         and subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=tree,
                                     text=True, timeout=8).strip() == PRODUCT,
         "docs-proof-detached-product")
    devices = [x.split() for x in ctx.adb("devices", check=True, timeout=8).splitlines()
               if x.strip() and not x.startswith("List of devices")]
    need(devices == [[serial, "device"]] and shell(ctx, "getprop", "ro.kernel.qemu") == "1"
         and shell(ctx, "getprop", "ro.build.version.sdk") == "35"
         and (atlas.WIDTH, atlas.HEIGHT, atlas.DENSITY) == (1080, 2400, 2.625)
         and shell(ctx, "pm", "list", "packages", "com.scanwhirl.app") == "package:" + PKG,
         "docs-proof-only-pinned-test-emulator")
    apk_paths = shell(ctx, "pm", "path", PKG).splitlines()
    need(len(apk_paths) == 1 and apk_paths[0].startswith("package:"), "docs-proof-installed-member")
    member = apk_paths[0].removeprefix("package:")
    need(re.fullmatch(r"/data/app/[A-Za-z0-9_./~=+-]+/base\.apk", member)
         and f"/{PKG}-" in member
         and shell(ctx, "sha256sum", member, timeout=25).split() == [binding["apk_sha256"], member],
         "docs-proof-installed-apk")
    return atlas, output


def shell(ctx, *args, timeout=8):
    return ctx.adb("shell", shlex.join(str(x) for x in args), check=True, timeout=timeout)


def owned_tree(ctx, atlas):
    tree = ctx.hierarchy(force=True)
    raw = atlas._XML.get("raw")
    win = ctx.current_window()
    need(tree is not None and raw and tree.get("rotation") == "0"
         and "ResumedActivity" in win and re.search(re.escape(OWNER) + r"(?=[ }]|$)", win),
         "docs-proof-not-ordinary-result")
    return tree, raw


def node(root, rid, optional=False):
    found = [n for n in root.iter("node") if n.get("package") == PKG
             and n.get("resource-id") == PKG + ":id/" + rid]
    need(len(found) <= 1 and (optional or found), "docs-proof-view-" + rid)
    return found[0] if found else None


def words(n):
    return " ".join((n.get("text") or n.get("content-desc") or "").split())


def box(n):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    need(m, "docs-proof-malformed-geometry")
    l, t, r, b = map(int, m.groups())
    need(0 <= l < r <= 1080 and 0 <= t < b <= 2400, "docs-proof-off-screen")
    return l, t, r, b


def contained(outer, inner):
    l, t, r, b = outer
    x, y, U, V = inner
    return l <= x < U <= r and t <= y < V <= b


def active(n, label, min_height=126, *, width=126):
    l, t, r, b = box(n)
    need(words(n) == label and n.get("enabled") == n.get("clickable") == "true"
         and r-l >= width and b-t >= min_height, "docs-proof-incomplete-" + label.lower().replace(" ", "-"))
    return l, t, r, b


def footer(root):
    dock = box(node(root, "rsBottomBar"))
    share = active(node(root, "toolResultShare"), "Share", 147)
    rail = box(node(root, "swStripScroll"))
    need(contained(dock, share) and contained(dock, rail) and share[3] <= rail[1],
         "docs-proof-obstructed-footer")
    summary = words(node(root, "toolResultName"))
    amount = words(node(root, "toolResultSummary"))
    need("In your Library" in summary and "original kept" in summary and summary.endswith(RESULT),
         "docs-proof-wrong-library-result")
    return dock, share, rail, summary, amount


def unsaved(root, expected=None):
    facts = footer(root)
    if expected is not None:
        need(facts == expected, "docs-proof-footer-or-original-result-changed")
    save = active(node(root, "toolResultAlsoSave"), "Save to Documents")
    need(contained(facts[2], save) and node(root, "snackUndo", True) is None,
         "docs-proof-not-unambiguously-unsaved")
    where = node(root, "rsMoreLocation", True)
    need(where is None or "Saved to Documents" not in words(where), "docs-proof-stale-location-receipt")
    return facts, save


def saved(root, expected):
    compared = footer(root)
    need(compared == expected, "docs-proof-saved-footer-or-result-changed")
    save = node(root, "toolResultAlsoSave")
    need(save.get("enabled") == "false" and words(save) == "Saved to Documents"
         and contained(expected[2], box(save)), "docs-proof-not-durable-save-control")
    where = words(node(root, "rsMoreLocation"))
    need(where == "Saved to Documents/ScanWhirl · " + PDF, "docs-proof-wrong-durable-save-location")
    snack = node(root, "snackMessage")
    need(words(snack) == "Saved to Documents/ScanWhirl: " + PDF, "docs-proof-wrong-created-snackbar")
    op, un = node(root, "snackOpen"), node(root, "snackUndo")
    ob, ub, mb = active(op, "Open"), active(un, "Undo"), box(snack)
    parents = {child: p for p in root.iter() for child in p}
    card = parents.get(un)
    wrapper = parents.get(card)
    need(card is not None and wrapper is not None and parents.get(op) is card
         and parents.get(snack) is card, "docs-proof-not-one-true-snackbar")
    cb, wb = box(card), box(wrapper)
    need(contained(wb, cb) and all(contained(cb, b) for b in (mb, ob, ub))
         and wb[3] <= expected[0][1] and all(b[3] <= expected[1][1] for b in (mb, ob, ub))
         and ob[2] <= ub[0] and mb[2] <= ob[0], "docs-proof-snackbar-overlaps-footer")
    return ub, {"snackbar_px": list(wb), "message_px": list(mb), "open_px": list(ob),
                "undo_px": list(ub), "footer_px": list(expected[0]), "share_px": list(expected[1])}


def media_rows(ctx, saved_id=None):
    where = "relative_path='Documents/ScanWhirl/' AND (_display_name='" + PDF + \
            "' OR _display_name LIKE '" + RESULT + " (%).pdf')"
    uri = COLLECTION if saved_id is None else COLLECTION + "/" + saved_id
    args = ("content", "query", "--user", "0", "--uri", uri, "--projection", PROJECTION)
    text = shell(ctx, *args, "--where", where) if saved_id is None else shell(ctx, *args)
    if text == "No result found.":
        return []
    pattern = re.compile(r"Row: [0-9]+ _id=([0-9]+), _display_name=([^,\r\n]+), "
                         r"relative_path=([^,\r\n]+), owner_package_name=([^,\r\n]+), "
                         r"is_pending=([01]), _size=([0-9]+), mime_type=([^,\r\n]+)")
    rows = []
    for line in text.splitlines():
        m = pattern.fullmatch(line)
        need(m, "docs-proof-media-query-unreadable-not-zero")
        i, n, path, own, pending, size, mime = m.groups()
        need(FAMILY.fullmatch(n) and path == REL, "docs-proof-unexpected-media-identity")
        rows.append((i, n, own, pending, int(size), mime))
    need(rows and len(rows) <= 8 and len({row[0] for row in rows}) == len(rows),
         "docs-proof-media-query-unknown-not-zero")
    return rows


def public_file(ctx):
    # Two positive-readable parents. Missing path is not masked by an unknown permission.
    quoted = shlex.quote(DIRECTORY)
    family_glob = shlex.quote(DIRECTORY + "/" + RESULT + " (") + "*" + shlex.quote(").pdf")
    script = f"""
set -eu
d={quoted}
test -r /sdcard && test -x /sdcard
if ! test -d /sdcard/Documents; then
  test ! -e /sdcard/Documents && printf 'ABSENT\\n'
  exit
fi
test -r /sdcard/Documents && test -x /sdcard/Documents
if ! test -d "$d"; then
  test ! -e "$d" && printf 'ABSENT\\n'
  exit
fi
test -r "$d" && test -x "$d"
for p in {family_glob}; do
  if test -e "$p" || test -L "$p"; then exit 31; fi
done
p={shlex.quote(FILE)}
if ! test -e "$p"; then
  test ! -L "$p" && printf 'ABSENT\\n'
  exit
fi
test ! -L "$p" && test -f "$p" && test -r "$p"
test "$(head -c 5 "$p")" = '%PDF-'
h=$(sha256sum "$p")
s=$(stat -c %s "$p")
printf '%s %s\\n' "${{h%% *}}" "$s"
"""
    text = shell(ctx, "sh", "-c", script)
    if text == "ABSENT":
        return None
    m = re.fullmatch("(" + HEX + r") ([1-9][0-9]*)", text)
    need(m, "docs-proof-public-file-unreadable-not-absent")
    return m.group(1), int(m.group(2))


def library_fingerprints(ctx):
    # Exact two ordinary raster names, metadata name only; no other content, storage writes, or DB.
    script = f"""
set -eu
test -d files/documents && test -r files/documents && test -x files/documents
for d in files/documents/*; do
  test -d "$d" || continue
  test ! -L "$d" && test -f "$d/meta.txt" && test ! -L "$d/meta.txt" || continue
  IFS= read -r n < "$d/meta.txt"
  case "$n" in
    {shlex.quote(TITLE)}) kind=source ;;
    {shlex.quote(RESULT)}) kind=result ;;
    *) continue ;;
  esac
  test ! -e "$d/locked.meta" && test ! -e "$d/vault.flag"
  p="$d/scan.pdf"
  test ! -L "$p" && test -f "$p" && test -r "$p"
  test "$(head -c 5 "$p")" = '%PDF-'
  h=$(sha256sum "$p")
  s=$(stat -c %s "$p")
  printf '%s %s %s\\n' "$kind" "${{h%% *}}" "$s"
done
"""
    result = {}
    for line in shell(ctx, "run-as", PKG, "sh", "-c", script).splitlines():
        m = re.fullmatch(r"(source|result) (" + HEX + r") ([1-9][0-9]*)", line)
        need(m and m.group(1) not in result, "docs-proof-ambiguous-known-library-pdf")
        result[m.group(1)] = m.group(2), int(m.group(3))
    need(set(result) == {"source", "result"}, "docs-proof-library-bytes-unavailable")
    return result


def absence(ctx, saved_id=None):
    need(not media_rows(ctx) and public_file(ctx) is None, "docs-proof-documents-copy-exists")
    if saved_id is not None:
        need(not media_rows(ctx, saved_id), "docs-proof-undo-left-the-exact-media-row")


def screen(ctx, xml):
    png = ctx.adb("exec-out", "screencap", "-p", binary=True, check=True, timeout=3)
    need(isinstance(png, bytes) and 24 < len(png) < 3_000_000
         and png[:8] == b"\x89PNG\r\n\x1a\n" and png[12:16] == b"IHDR"
         and struct.unpack(">II", png[16:24]) == (1080, 2400), "docs-proof-no-native-image")
    need(isinstance(xml, bytes) and 64 < len(xml) < 2_000_000
         and ET.fromstring(xml).get("rotation") == "0", "docs-proof-no-native-hierarchy")
    return png, xml


def tap_at(ctx, b):
    shell(ctx, "input", "tap", (b[0]+b[2])//2, (b[1]+b[3])//2, timeout=3)


def poll(ctx, timeout, check, reason):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = check()
        if value is not None:
            return value
        ctx.sleep(.15)
    raise AssertionError(reason)


def save_steps(ctx, *, binding, evidence_dir, already_open=False):
    """Use one existing fictional Compress result or open a new one once. Never taps Open/Share."""
    atlas, output = guard(ctx, evidence_dir, binding)
    if not already_open:
        # Only this known route is reused from verified 9c5e1ed. It doesn't invoke its older
        # product guard, generic scroll_page(), or the former Compare switch itinerary.
        from result_proof_controls import open_compressed_fixture
        open_compressed_fixture(ctx)
    need(not atlas.has_secure_flag(), "docs-proof-secure-window")
    tree, xml = owned_tree(ctx, atlas)
    facts, chip = unsaved(tree)
    absence(ctx)
    originals = library_fingerprints(ctx)
    need(library_fingerprints(ctx) == originals, "docs-proof-library-digests-not-settled")
    frames = {CAPTURES[0]: screen(ctx, xml)}
    mid = (chip[0]+chip[2])//2
    start, end = chip[3]-24, chip[1]+24
    need(start-end >= 72, "docs-proof-too-short-vertical-drag")
    shell(ctx, "input", "swipe", mid, start, mid, end, 420, timeout=4)
    # A delayed save, pending thumbnail, or stale XML cannot masquerade as a harmless browse.
    for _ in range(3):
        ctx.sleep(.75)
        absence(ctx)
        tree, xml = owned_tree(ctx, atlas)
        _, same = unsaved(tree, facts)
        need(same == chip, "docs-proof-vertical-drag-changed-active-control")
    frames[CAPTURES[1]] = screen(ctx, xml)
    absence(ctx)
    tap_at(ctx, chip)  # The sole intentional filesystem-producing UI action.

    def published():
        r = media_rows(ctx)
        if not r:
            return None
        need(len(r) == 1, "docs-proof-save-created-ambiguous-copy-count")
        ident, name, owner, pend, size, mime = r[0]
        need(name == PDF and owner == PKG and mime == "application/pdf", "docs-proof-foreign-copy")
        if pend == "1":
            return None
        need(size == originals["result"][1] and public_file(ctx) == originals["result"],
             "docs-proof-saved-file-not-the-library-result")
        return ident, time.monotonic()

    row, appeared = poll(ctx, 9, published, "docs-proof-deliberate-save-did-not-publish")
    # Use one XML-first proof pair for the actual hit target. No ctx.capture or second hierarchy
    # between this exact positive snackbar XML and its tap. The stock timeout is six seconds.
    bounce = time.monotonic()
    tree, xml = owned_tree(ctx, atlas)
    undo, geometry = saved(tree, facts)
    frames[CAPTURES[2]] = screen(ctx, xml)
    need(time.monotonic() - appeared < 4.1 and time.monotonic() - bounce < 2.7,
         "docs-proof-undo-window-too-old")
    tap_at(ctx, undo)

    def removed():
        family = media_rows(ctx)
        if family or media_rows(ctx, row) or public_file(ctx) is not None:
            return None
        return True

    poll(ctx, 9, removed, "docs-proof-native-undo-left-the-copy")
    tree, xml = owned_tree(ctx, atlas)
    unsaved(tree, facts)
    need(library_fingerprints(ctx) == originals, "docs-proof-undo-or-save-changed-library-pdf")
    absence(ctx, row)
    frames[CAPTURES[3]] = screen(ctx, xml)
    paths = {(slug, ext): output / (slug + "." + ext) for slug in CAPTURES for ext in ("png", "xml")}
    need(all(not p.exists() and not p.is_symlink() for p in paths.values()), "docs-proof-existing-output")
    hashes = {}
    # Only reached after complete positive and negative evidence. No raw provider records or PDFs.
    for slug, (png, xml) in frames.items():
        for ext, payload in (("png", png), ("xml", xml)):
            path = paths[(slug, ext)]
            with path.open("xb") as f:
                f.write(payload)
            hashes[path.name] = hashlib.sha256(payload).hexdigest()
    return {"status": "PASS", "product": PRODUCT, "stock": binding["stock"],
            "proof": binding["proof"], "apk_sha256": binding["apk_sha256"], "merge_evidence": False,
            "scope": "fictional 411.4dp API35 .test emulator; no external Open or Share invocation",
            "name": PDF, "owner": PKG, "published_copy_counts": [0, 0, 1, 0],
            "public_copy_sha256": originals["result"][0], "public_copy_bytes": originals["result"][1],
            "same_library_pdf_fingerprints": True, "swipe_px": [mid, start, mid, end],
            "save_actions_geometry": geometry, "raw_png_xml_sha256": hashes}
