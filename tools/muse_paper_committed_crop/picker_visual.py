"""Private exact-fixture PhotoPicker adapter. Never run this module directly.

The identity decision is pure Python: real thumbnail pixels + reviewed XML. The
future hosted wrapper supplies photo hashes, a clean synthetic emulator and the
existing proof-only exact product/APK guard. This module does not launch a picker.
"""
from dataclasses import dataclass
import hashlib
import math
import os
from pathlib import Path
import re
import tempfile
import xml.etree.ElementTree as ET

PHOTO = "com.google.android.providers.media.module"
ACTIVITY = PHOTO + "/com.android.providers.media.photopicker.PhotoPickerGetContentActivity"
WIDTH, HEIGHT = 1080, 2400
PICTURE = (800, 1080)
NAMES = ("02-B-edges.png", "03-C-record.png")
# Full PNG byte pins from the inherited proof's exact 1089fdd generator
# (stored DEFLATE blocks). Do not substitute the older host-compressed artwork.
CANONICAL_FIXTURE_REF = "1089fdd9126fb359c82b14d4fd79c4eb20c6c6bf"
SOURCE_SHA = ("0428802350ebf12df2bf391159d301fe8db91457dfa5563ec1f00a7639ed18ee",
              "c439ae013fac92f105cec9492fa23c9a06841e872edc4c522a07c35063e7af49")
PICTURES_ROOT = "/sdcard/Pictures"
PICTURES_DIR = PICTURES_ROOT + "/ScanWhirlFictionalBC"
B_INK, C_INK = (48, 69, 146), (117, 63, 111)
PINK, PAPER = (214, 42, 81), (253, 251, 245)
NAVY = (22, 46, 71)
# All point-centres sit inside broad, distinct, flat witness marks in the actual
# generated Workshop pages. Every mark is in the retained square y=140..940;
# the original y=130 top-band anchor is intentionally not used here.
MARKS = {
    "B": ((56, 542, PINK), (62, 589, PINK), (150, 369, B_INK),
          (150, 516, B_INK), (590, 166, B_INK), (731, 166, NAVY)),
    "C": ((56, 542, PAPER), (62, 589, PAPER), (150, 369, C_INK),
          (150, 516, C_INK), (590, 166, C_INK), (681, 170, C_INK)),
}
# Explicit geometry, not an unbounded transform/image search. Offline positives
# cover each; no assumption that the exact platform version chooses any one.
MODES = ("center_crop", "stretch", "letterbox")


class Stop(AssertionError):
    """Only a stable, nonsensitive failure code leaves the adapter."""
    def __init__(self, code):
        super().__init__(code)
        self.code = code


def need(ok, code):
    if not ok:
        raise Stop(code)


@dataclass(frozen=True)
class Raster:
    w: int
    h: int
    rows: object
    channels: int

    def rgb(self, x, y):
        if not 0 <= x < self.w or not 0 <= y < self.h:
            raise Stop("sample-outside-native-frame")
        return tuple(self.rows[y][x*self.channels:x*self.channels+3])


@dataclass(frozen=True)
class Tile:
    owner: object
    rect: tuple
    selected: bool


def active(window):
    return isinstance(window, str) and "ResumedActivity" in window and re.search(
        r"(?<!\S)" + re.escape(ACTIVITY) + r"(?=\s|$)", window) is not None


def bounds(node):
    matched = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    need(matched is not None, "bad-system-node-bounds")
    l,t,r,b = map(int, matched.groups())
    need(0 <= l < r <= WIDTH and 0 <= t < b <= HEIGHT, "offscreen-system-node")
    return l,t,r,b


def inside(a,b):
    return a[0] <= b[0] and a[1] <= b[1] and b[2] <= a[2] and b[3] <= a[3]


def nodes(root, ident):
    key = PHOTO + ":id/" + ident
    return [x for x in root.iter("node")
            if x.get("package") == PHOTO and x.get("resource-id") == key]


def exactly(items, code):
    need(len(items) == 1, code)
    return items[0]


def tiles(root):
    need(root is not None and root.get("rotation") == "0", "not-portrait-picker-hierarchy")
    grid = exactly(nodes(root, "picker_tab_recyclerview"), "missing-unique-picker-grid")
    grid_box = bounds(grid)
    thumbs = nodes(grid, "icon_thumbnail")
    need(len(thumbs) == 2, "expected-two-visible-synthetic-thumbnails")
    parents = {ch: par for par in grid.iter() for ch in par}
    found = []
    for image in thumbs:
        parent = parents.get(image)
        while parent is not None and parent is not grid and parent.get("package") == PHOTO:
            if parent.get("clickable") == "true":
                break
            parent = parents.get(parent)
        need(parent is not None and parent is not grid and parent.get("package")==PHOTO
             and parent.get("class") == "android.widget.FrameLayout"
             and parent.get("clickable") == parent.get("enabled") == "true"
             and image.get("enabled") == "true", "no-unique-enabled-stock-tile-owner")
        r = bounds(image)
        wid, high = r[2]-r[0], r[3]-r[1]
        need(inside(grid_box,r) and inside(bounds(parent),r) and min(wid,high) >= 126
             and abs(wid-high) <= 4, "clipped-or-unexpected-thumbnail")
        state = parent.get("selected")
        need(state in ("true","false") and image.get("selected") == state,
             "picker-selection-is-not-coherent")
        found.append(Tile(parent,r,state=="true"))
    n,m=found
    l,t,r,b=n.rect
    ll,tt,rr,bb=m.rect
    need(n.owner is not m.owner and (r <= ll or rr <= l or b <= tt or bb <= t),
         "overlapping-placeholder-thumbnails")
    return tuple(found)


def project(rect, mode):
    l,t,r,b = rect
    w,h = r-l,b-t
    sw,sh = PICTURE
    if mode == "stretch":
        return l,t,w/sw,h/sh
    k = (max if mode=="center_crop" else min)(w/sw,h/sh)
    return (l+r-sw*k)/2,(t+b-sh*k)/2,k,k


def witness(raw, rect, mode, label):
    l,t,r,b=rect
    ox,oy,sx,sy=project(rect,mode)
    passed = 0
    for x,y,expected in MARKS[label]:
        # Screen-native color patches; no date/filename/grid-order routing.
        at = [(round(ox+(x+dx)*sx),round(oy+(y+dy)*sy))
              for dx in (-6,0,6) for dy in (-6,0,6)]
        if not all(l+1 <= u < r-1 and t+1 <= v < b-1 for u,v in at):
            continue
        hits = sum(max(abs(a-b) for a,b in zip(raw.rgb(u,v),expected)) <= 21
                   for u,v in at)
        passed += hits >= 7
    return passed


def match(raw, actual_tiles, diagnostic=None):
    """Return B/C -> the owning native tiles, or fail before any user input.

    Both photos must match the same supported raster mapping. Multiple modes
    may agree if they resolve the *same* tile assignment, never if IDs differ.
    Each winning mode must also reject the other page on each proven tile.
    """
    need((raw.w,raw.h)==(WIDTH,HEIGHT) and raw.channels in (3,4), "wrong-native-png-profile")
    need(len(actual_tiles)==2, "wrong-native-tile-count")
    modes, summary = {}, {}
    for mode in MODES:
        score=[{c:witness(raw,t.rect,mode,c) for c in ("B","C")} for t in actual_tiles]
        summary[mode] = score
        hits=[tuple(c for c in ("B","C") if row[c]==len(MARKS[c])) for row in score]
        if sorted(hits) == [("B",),("C",)]:
            modes[mode] = tuple(h[0] for h in hits)
    if diagnostic is not None:
        diagnostic["marker_counts_by_geometry"] = summary
    assignments=set(modes.values())
    need(len(assignments)==1, "painted-pair-ambiguous-or-unrecognized")
    identity=assignments.pop()
    return {label: actual_tiles[i] for i,label in enumerate(identity)}, tuple(sorted(modes))


def add_button(root):
    bar=exactly(nodes(root,"picker_bottom_bar"),"missing-unique-native-picker-footer")
    button=exactly(nodes(bar,"button_add"),"missing-native-add-button")
    l,t,r,b=bounds(button)
    need(button.get("class")=="android.widget.Button" and button.get("clickable")=="true"
         and button.get("enabled")=="true" and button.get("text")=="Add (2)"
         and min(r-l,b-t)>=126 and inside(bounds(bar),bounds(button)),
         "native-add-two-not-enabled-or-complete")
    return button


def authenticate_named_bytes(items):
    items=tuple(items)
    need(tuple(name for name,_ in items)==NAMES, "exact-pinned-fictional-filenames-required")
    need(all(isinstance(data,bytes) and 0<len(data)<4_000_000 for _,data in items),
         "missing-bounded-fictional-source")
    actual=tuple(hashlib.sha256(data).hexdigest() for _,data in items)
    need(actual==SOURCE_SHA, "wrong-fictional-source-hash")


def inputs(paths):
    values=tuple(map(Path,paths))
    need(tuple(p.name for p in values)==NAMES, "exact-pinned-fictional-filenames-required")
    for file in values:
        need(file.is_file() and not file.is_symlink() and 0<file.stat().st_size<4_000_000,
             "missing-bounded-fictional-source")
    authenticate_named_bytes((p.name,p.read_bytes()) for p in values)
    return values


def phone_plan():
    """Only two approved media destinations; no PDF or other seed uploads."""
    return tuple((name,PICTURES_DIR+"/"+name,sha) for name,sha in zip(NAMES,SOURCE_SHA))


def stage_photo_pair(ctx, paths):
    """Future exact hosted runner only; files staged is not media indexed.

    Do not use alongside inherited Fixtures.stage or Atlas.seed. The actual
    resumed picker must still show and color-identify both selected sources.
    """
    exact_fixture_gate(ctx)
    supplied=inputs(paths)
    ctx.adb("shell","mkdir","-p",PICTURES_ROOT,check=True,timeout=12)
    # Refuse a reused media directory. Never overwrite, clear or delete it.
    ctx.adb("shell","mkdir",PICTURES_DIR,check=True,timeout=12)
    for f,(name,to,sha) in zip(supplied,phone_plan()):
        need(f.name==name,"photo-stage-source-mismatch")
        ctx.adb("push",str(f),to,check=True,timeout=35)
        seen=ctx.adb("shell","sha256sum",to,check=True,timeout=12).strip().split()
        need(seen==[sha,to],"photo-stage-bytes-not-verified")
        ctx.adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                "-d","file://"+to,check=True,timeout=12)
    return {"staged_and_rehashed":NAMES,"media_indexing":"awaiting-native-painted-witness"}


def exact_fixture_gate(ctx):
    env=os.environ
    # The caller's exact B-probe guard is still mandatory and must have passed.
    # This is not a substitute for the future newer exact APK/public ref pins.
    need(env.get("GITHUB_ACTIONS")=="true" and env.get("RUNNER_ENVIRONMENT")=="github-hosted"
         and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl" and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),
         "not-approved-hosted-fixture-worker")
    need(ctx.adb("shell","getprop","ro.kernel.qemu",check=True).strip()=="1"
         and ctx.adb("shell","getprop","ro.build.version.sdk",check=True).strip()=="35",
         "not-api35-fixture-emulator")


def descriptor(actual_tiles):
    return tuple((t.rect,t.selected,bounds(t.owner)) for t in actual_tiles)


def focused_picker(ctx):
    if not active(ctx.current_window()):
        return False
    output=ctx.adb("shell","dumpsys","window","windows",check=True,timeout=15)
    targets=[line.strip().split("=",1)[1] for line in output.splitlines()
             if line.strip().startswith("mCurrentFocus=")]
    return (len(targets)==1 and re.search(r"(?<!\S)"+re.escape(ACTIVITY)+r"(?=[\s}])",targets[0]) is not None)


def raw_picker_hierarchy():
    # JourneyContext.hierarchy() may dismiss a system overlay. Ownership probing
    # must instead read only; an unexpected window must never receive input.
    from uitool import dump_xml
    raw=dump_xml()
    need(isinstance(raw,bytes) and 0<len(raw)<2_000_000,"missing-bounded-native-xml")
    try:
        return ET.fromstring(raw)
    except ET.ParseError:
        raise Stop("unparseable-native-xml") from None


def native_snapshot(ctx, report):
    """Bracket the native pixels with fresh read-only hierarchy and exact focus."""
    from uitool import _png_pixels
    need(focused_picker(ctx),"provider-not-resumed-and-focused")
    report["owner"]="stock-mediaprovider"
    old_root=raw_picker_hierarchy()
    if old_root is not None:
        report["visible_provider_thumbnail_count"]=len(nodes(old_root,"icon_thumbnail"))
    old=tiles(old_root)
    report["first_safe_tiles"]=descriptor(old)
    image=ctx.adb("exec-out","screencap","-p",binary=True,check=True,timeout=20)
    need(focused_picker(ctx),"provider-left-during-capture")
    root=raw_picker_hierarchy()
    need(focused_picker(ctx),"provider-lost-focus-during-hierarchy")
    fresh=tiles(root)
    need(descriptor(old)==descriptor(fresh),"picker-layout-or-selection-changed-during-frame")
    need(isinstance(image,bytes) and 0<len(image)<8_000_000,"picker-frame-over-bound")
    report["attempted_native_frame_sha256"]=hashlib.sha256(image).hexdigest()
    with tempfile.TemporaryDirectory(prefix="synthetic-picker-read-") as folder:
        p=Path(folder)/"picker.png"
        p.write_bytes(image)
        try:
            raw=Raster(*_png_pixels(p))
        except (OSError,ValueError,NotImplementedError) as exc:
            raise Stop("unusable-picker-png") from exc
        mapping,modes=match(raw,fresh,diagnostic=report)
    report["agreed_modes"]=modes
    report["painted_fixture_labels"]=tuple(sorted(mapping))
    report["media_indexing"]="both-pinned-pictures-visibly-resolved-in-active-native-picker"
    return root,mapping


def picks(ctx, names, photo_inputs, *, failure=None):
    """Called by B Fixtures.pick_two only after the real Photos action.

    failure(report) is optional and should archive this sanitized JSON in the
    audited exact runner; it never receives raw pixels, XML or provider dates.
    """
    exact_fixture_gate(ctx)
    need(tuple(names)==NAMES, "unexpected-paper-inputs")
    inputs(photo_inputs)
    report={"phase":"wait-real-picker","owner":"unverified"}
    try:
        # Sole wait for the real system picker to open. No taps on unexpected
        # activities, modal dialogs, or a supposed Browse fallback.
        for _ in range(9):
            if focused_picker(ctx):
                break
            ctx.sleep(.33)
        else:
            raise Stop("approved-native-photo-picker-did-not-open")
        expected=set()
        for label in ("B","C"):
            report={"phase":"before-"+label,"owner":"unverified"}
            r,owners=native_snapshot(ctx,report)
            seen={i for i,t in owners.items() if t.selected}
            need(seen==expected,"unexpected-stale-selected-fixtures")
            need(focused_picker(ctx),"provider-lost-focus-before-tile")
            need(ctx.tap_node(r,owners[label].owner),"actual-synthetic-tile-tap-failed")
            expected.add(label)
        report={"phase":"before-confirm","owner":"unverified"}
        r,owners=native_snapshot(ctx,report)
        need(all(t.selected for t in owners.values()),"both-specific-fixtures-not-selected")
        need(focused_picker(ctx),"provider-lost-focus-before-confirm")
        need(ctx.tap_node(r,add_button(r)),"native-add-two-tap-failed")
        report={"phase":"after-confirm","owner":"unverified"}
        need(ctx.wait_activity("PhotoCropFlowActivity",timeout=20),"app-intake-not-reached")
        # The inherited paper proof validates exact B then C actual intake,
        # pending/cancel state and later B Crop. No receipt asserted here.
    except Stop as exc:
        if failure is not None:
            failure(dict(report,code=exc.code))
        raise
