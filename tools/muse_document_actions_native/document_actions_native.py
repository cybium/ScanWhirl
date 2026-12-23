"""One synthetic Library action witness for a detached exact stock Atlas checkout."""

import hashlib
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

LEGS = ("light", "hindi")
NEEDS_FIXTURE = True
PRODUCT = "47c488e831264663c6d41609902451c32ab2ee7f"
ATLAS_SOURCE = "3c7dd36641ee2a6ae4d70759f32936e5b4ba94253e26a529234707713c8153e9"
NAME = "document_actions_native"
PKG = "com.scanwhirl.app.test"
FIXTURE = "atlas-qa-fixture"
LEG = os.environ.get("LEG", "")
HINDI = LEG == "hindi"
MENU = "दस्तावेज़ के काम" if HINDI else "Document actions"
INFO = "तिजोरी की जानकारी" if HINDI else "Vault info"
GUIDANCE = (
    "यह फ़ाइल कागज़ात में ही रहेगी। उपलब्ध विकल्पों के लिए तिजोरी टैब देखें।"
    if HINDI else "This file stays in Library. See the Vault tab for available options."
)
ACK = "समझ गया" if HINDI else "Got it"
COMPRESS = "फ़ाइल छोटी करें" if HINDI else "Compress"
QUALITY = "गुणवत्ता" if HINDI else "Quality"
REQUIRED = [
    {"name": NAME + "-" + kind, "modes": ("targeted",), "legs": LEGS,
     "activity": "ShellActivityCyan", "package": PKG, "root": anchor,
     "text": re.escape(text)}
    for kind, anchor, text in (
        ("initial", "labelVault", INFO),
        ("guidance", "swSheetMessage", GUIDANCE),
        ("compress", "compressSourceName", FIXTURE))
]
BOX = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def _sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _guard(ctx):
    atlas = sys.modules.get("atlas")
    env = os.environ
    if not (atlas and sys.platform == "linux" and env.get("GITHUB_ACTIONS") == "true"
            and env.get("GITHUB_REPOSITORY", "").lower() == "cybium/scanwhirl"
            and atlas.PKG == PKG and atlas.API == "35" and atlas.LEG == LEG
            and LEG in LEGS and atlas.JOURNEY_FILTER == (NAME,) and ctx.name == NAME
            and re.fullmatch(r"emulator-\d+", env.get("ANDROID_SERIAL", ""))):
        raise AssertionError("not the approved single-journey hosted test profile")
    path = Path(atlas.__file__).resolve()
    checkout = path.parents[2]
    commit = subprocess.check_output(
        ["git", "-C", str(checkout), "rev-parse", "--verify", "HEAD"],
        text=True, timeout=6,
    ).strip()
    if commit != PRODUCT or _sha(path) != ATLAS_SOURCE:
        raise AssertionError("wrong product parent or stock Atlas harness")
    apk = Path(ctx.apk_path).resolve(strict=True)
    digest = env.get("DOCUMENT_ACTIONS_APK_SHA256", "")
    size = env.get("DOCUMENT_ACTIONS_APK_BYTES", "")
    temp = Path(env["RUNNER_TEMP"]).resolve(strict=True)
    if not (apk.is_relative_to(temp) and apk.name == "app-debug.apk"
            and re.fullmatch("[0-9a-f]{64}", digest) and size.isdecimal()
            and 0 < int(size) == apk.stat().st_size and _sha(apk) == digest):
        raise AssertionError("wrong artifact bytes or unsafe test APK location")
    if (atlas.WIDTH, atlas.HEIGHT, atlas.DENSITY) != (1080, 2400, 2.625):
        raise AssertionError("wrong screen profile; require 1080x2400 at 420dpi")
    return atlas


def _one(root, *, rid=None, text=None, desc=None, optional=False):
    nodes = [
        n for n in root.iter("node")
        if n.get("package") == PKG
        and (rid is None or n.get("resource-id", "").endswith(":id/" + rid))
        and (text is None or n.get("text") == text)
        and (desc is None or n.get("content-desc") == desc)
        and _box(n) is not None
    ]
    if optional and not nodes:
        return None
    if len(nodes) != 1:
        raise AssertionError(
            "expected one owned node %r, found %d" % ((rid, text, desc), len(nodes))
        )
    return nodes[0]


def _box(node):
    if node is None:
        return None
    m = BOX.fullmatch(node.get("bounds", ""))
    if m is None:
        return None
    out = tuple(map(int, m.groups()))
    return out if out[2] > out[0] and out[3] > out[1] else None


def _within(inner, outer, strict=False):
    return (outer[0] <= inner[0] < inner[2] <= outer[2]
            and (outer[1] < inner[1] < inner[3] < outer[3] if strict
                 else outer[1] <= inner[1] < inner[3] <= outer[3]))


def _target(node, outer, dp, strict=False):
    box = _box(node)
    # SwStyle floors the nominal dp, e.g. 52 * 2.625 becomes 136px.
    px = int(dp * 2.625)
    if not (box and _within(box, outer, strict)
            and min(box[2] - box[0], box[3] - box[1]) >= px
            and node.get("enabled") == "true" and node.get("clickable") == "true"):
        raise AssertionError("not a whole enabled %sdp action: %s" % (dp, box))
    return node


def _fixture(root):
    if _one(root, rid="swSheetRoot", optional=True) is not None:
        raise AssertionError("Library is covered by a sheet")
    _one(root, rid="swHomeSearch")
    name = _one(root, rid="swDocName", text=FIXTURE)
    parents = {child: parent for parent in root.iter() for child in parent}
    node = parents.get(name)
    while node is not None:
        if node.get("package") == PKG and node.get("clickable") == "true":
            more = _one(node, rid="swDocMore")
            return _target(more, _box(node), 48)
        node = parents.get(node)
    raise AssertionError("exact fixture card owner missing")


def _sheet(root, title):
    sheet = _one(root, rid="swSheetRoot")
    _one(sheet, rid="swSheetTitle", text=title)
    _target(_one(sheet, rid="swSheetClose"), _box(sheet), 48)
    return sheet


def _menu(root):
    sheet = _sheet(root, MENU)
    content = _one(sheet, rid="swSheetContent")
    _one(content, text=FIXTURE)
    parents = {child: parent for parent in sheet.iter() for child in parent}
    scroll = parents.get(content)
    while scroll is not None and scroll.get("class") != "android.widget.ScrollView":
        scroll = parents.get(scroll)
    if scroll is None or scroll.get("scrollable") != "true" or not _box(scroll):
        raise AssertionError("the ordinary menu body has no active viewport")
    row = _target(_one(content, rid="rowMoreVault", desc=INFO), _box(scroll), 52, True)
    label = _box(_one(row, rid="labelVault", text=INFO))
    # Matched exact baseline's uncut label heights at this font, not its clipped Library row.
    if not _within(label, _box(row), True) or label[3] - label[1] < (62 if HINDI else 58):
        raise AssertionError("the whole localized Vault info label is not exposed")
    return content, row


def _guidance(root):
    sheet = _sheet(root, INFO)
    message = _box(_one(sheet, rid="swSheetMessage", text=GUIDANCE))
    if not _within(message, _box(sheet), True):
        raise AssertionError("guidance copy is outside the viewport")
    return _target(_one(sheet, rid="swSheetPrimary", text=ACK), _box(sheet), 56)


def _compress(root):
    sheet = _sheet(root, COMPRESS)
    _one(sheet, rid="compressSourceName", text=FIXTURE)
    mode = _one(sheet, rid="compressModeQuality", text=QUALITY)
    if mode.get("class") != "android.widget.RadioButton" or mode.get("checked") != "true":
        raise AssertionError("not the ordinary Compress configuration default")
    return _target(_one(sheet, rid="swSheetClose"), _box(sheet), 48)


def _wait(ctx, validate, timeout=14):
    until = time.monotonic() + timeout
    error = AssertionError("no app hierarchy")
    while time.monotonic() < until:
        root = ctx.hierarchy(force=True)
        window = ctx.current_window()
        if (root is not None
                and sys.modules["atlas"].top_screen(window) == (PKG, "ShellActivityCyan")):
            try:
                return root, validate(root)
            except AssertionError as exc:
                error = exc
        ctx.sleep(0.3)
    raise error


def _capture(ctx, atlas, kind, label, validate, note):
    record = ctx.capture("document-actions-native", NAME + "-" + kind,
                         ["Library", FIXTURE, label], note, state=NAME + "-" + kind)
    if record.get("capture_status") != "ok" or record.get("secure") is not False:
        raise AssertionError("capture is not an ordinary raw native frame")
    base = record.get("xml", "")
    if not re.fullmatch(r"\d+-[a-z0-9-]+\.xml", base):
        raise AssertionError("unexpected evidence XML basename")
    validate(ET.parse(atlas.OUT / base).getroot())


def _tap(ctx, root, target):
    if not ctx.tap_node(root, target):
        raise AssertionError("native tap did not dispatch")


def walk(ctx):
    atlas = _guard(ctx)

    def action():
        root, more = _wait(ctx, _fixture)
        _tap(ctx, root, more)
        root, _ = _wait(ctx, _menu)
        _capture(ctx, atlas, "initial", INFO, _menu,
                 "First settled exact Library menu, no swipe; full Vault info row and label.")
        root, (_, row) = _wait(ctx, _menu)
        _tap(ctx, root, row)
        _wait(ctx, _guidance)
        _capture(ctx, atlas, "guidance", INFO, _guidance,
                 "Real guidance opened; explicitly says the fictional file stays in Library.")
        root, acknowledge = _wait(ctx, _guidance)
        _tap(ctx, root, acknowledge)
        root, more = _wait(ctx, _fixture)
        _tap(ctx, root, more)
        root, (menu, _) = _wait(ctx, _menu)
        compress = _target(_one(menu, rid="rowMoreCompress", desc=COMPRESS), _box(menu), 52)
        _tap(ctx, root, compress)
        _wait(ctx, _compress)
        _capture(ctx, atlas, "compress", COMPRESS, _compress,
                 "Actual source-bound configuration opened; no compression was submitted.")
        root, close = _wait(ctx, _compress)
        _tap(ctx, root, close)
        _wait(ctx, _fixture)
        return "Opened and dismissed ordinary guidance and Compress; same fixture remains in Library."

    # The journey runner records a raised failure without taking a diagnostic frame
    # of any unexpected activity. Upload only the declared captures after PASS.
    return action()
