"""Private draft. Only imported by the exact B proof-only hosted adapter; never stock Atlas.

walk_paper takes the stock JourneyContext and a fixture adapter. See accompanying notes.
No seeding, picker guesses, retry dispatch, synthetic intents, file export or publish here.
"""
from dataclasses import dataclass
import hashlib
import math
import os
from pathlib import Path
import re
import statistics
import tempfile
import xml.etree.ElementTree as ET

from uitool import _png_pixels

APP = "com.scanwhirl.app.test"
PRODUCT = "2b900fb84a4e6d607dd666eddfba70f1ca24ccc8"
APK = "9a7c17dcc84098b3546561cc34955d7cb5c876ef42ecbbc9f02cf1c2b1b4cb6f"
SLUG = "muse_b_paper"
PROFILE = (1080, 2400)
DENSITY = 2.625
CROP = (112, 64, 768, 970)
COLOUR_TOL = 19  # JPEG/render, not exact source file bytes
SOURCE_COORD_TOL = 12
NAMES = ("02-B-edges.png", "03-C-record.png")
FIXTURE_SHA256 = {
    NAMES[0]: "0428802350ebf12df2bf391159d301fe8db91457dfa5563ec1f00a7639ed18ee",
    NAMES[1]: "c439ae013fac92f105cec9492fa23c9a06841e872edc4c522a07c35063e7af49",
}
B_TRIM = ((56, 551, (214, 42, 81)), (367, 1019, (211, 121, 17)))
B_RETAIN = ((670, 97, (18, 138, 81)), (718, 130, (18, 138, 81)),
            (731, 163, (22, 46, 71)), (590, 130, (48, 69, 146)))
ACTIVITY = {
    "Library": "com.scanwhirl.app.ui.shell.ShellActivityCyan",
    "Document": "com.scanwhirl.app.ui.DocumentViewerActivity",
    "Editor": "com.scanwhirl.app.ui.PageViewerActivity",
    "Intake": "com.scanwhirl.app.ui.tools.PhotoCropFlowActivity",
}


@dataclass(frozen=True)
class Paper:
    """Witnesses on full portrait input: (x, y, (r,g,b)) tuples, not screen coordinates."""
    width: int
    height: int
    marks: tuple


B = Paper(800, 1080, B_RETAIN + B_TRIM)
B_INSIDE = Paper(800, 1080, B_RETAIN)
C = Paper(800, 1080, ((590, 130, (117, 63, 111)), (681, 170, (117, 63, 111))))
B_CROPPED = Paper(CROP[2] - CROP[0], CROP[3] - CROP[1],
                  tuple((x - CROP[0], y - CROP[1], rgb) for x, y, rgb in B_RETAIN))


def need(value, label):
    if not value:
        raise AssertionError(label)
    return value


def digest(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def guard(ctx):
    env = os.environ
    need(env.get("GITHUB_ACTIONS") == "true"
         and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and env.get("LEG") == "light" and env.get("ATLAS_JOURNEYS") == SLUG
         and env.get("MUSE_FEATURE_PRODUCT_SHA") == PRODUCT
         and env.get("MUSE_FEATURE_APK_SHA256") == APK
         and re.fullmatch(r"emulator-\d+", env.get("ANDROID_SERIAL", "")),
         "exact hosted B rider only")
    need(digest(Path(ctx.apk_path)) == APK, "different APK bytes")

    def wm(field, which, format_re):
        observed = re.findall(rf"(?m)^(Physical|Override) {field}:\s*({format_re})[ \t]*\r?$",
                              ctx.adb("shell", "wm", field, check=True))
        physical = [v for mode, v in observed if mode == "Physical"]
        alternate = [v for mode, v in observed if mode == "Override"]
        need(len(physical) == 1 and len(alternate) <= 1, f"unknown effective {field}")
        return (alternate or physical)[0]

    need(ctx.adb("shell", "getprop", "ro.kernel.qemu", check=True).strip() == "1"
         and ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip() == "35"
         and wm("size", "Size", r"\d+x\d+") == "1080x2400"
         and wm("density", "Density", r"\d+") == "420", "unexpected emulator profile")
    return Path(need(env.get("OUT"), "proof-only capture directory required")).resolve()


def owned(scope, rid=None, text=None, desc=None):
    return [n for n in scope.iter("node")
            if n.get("package") == APP
            and (rid is None or n.get("resource-id") == f"{APP}:id/{rid}")
            and (text is None or n.get("text") == text)
            and (desc is None or n.get("content-desc") == desc)]


def one(scope, rid=None, text=None, desc=None, optional=False):
    hits = owned(scope, rid, text, desc)
    if optional and not hits:
        return None
    need(len(hits) == 1, f"expected unique owned control {(rid, text, desc)}")
    return hits[0]


def box(n):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    need(m is not None, "missing UI bounds")
    l, t, r, b = map(int, m.groups())
    need(0 <= l < r <= PROFILE[0] and 0 <= t < b <= PROFILE[1], "empty/offscreen bounds")
    return l, t, r, b


def clickable(n, min_dp=48):
    l,t,r,b = box(n)
    need(n.get("package") == APP and n.get("enabled") == n.get("clickable") == "true"
         and min(r-l,b-t) >= math.floor(min_dp * DENSITY), "clipped, foreign or inactive target")
    return n


def ancestor(root, candidate):
    parents = {child: par for par in root.iter("node") for child in par}
    while candidate is not None and candidate.get("package") == APP:
        if candidate.get("clickable") == "true":
            return candidate
        candidate = parents.get(candidate)
    raise AssertionError("no owned clickable ancestor")


def tap(ctx, root, n):
    need(ctx.tap_node(root, clickable(n)), "real owned button not tapped")


def is_activity(window, activity):
    return re.search(r"(?<!\S)" + re.escape(APP + "/" + ACTIVITY[activity]) + r"(?=\s|$)",
                     window) is not None


def wait(ctx, activity, verify):
    last = None
    for _ in range(12):
        try:
            need(is_activity(ctx.current_window(), activity), f"not native {activity}")
            root = need(ctx.hierarchy(force=True), "missing native hierarchy")
            verify(root)
            return root
        except AssertionError as exc:
            last = exc
            ctx.sleep(0.25)
    raise AssertionError(f"{activity} never settled: {last}") from last


def fit(b, spec):
    x,y,r,d = b
    k = min((r-x)/spec.width, (d-y)/spec.height)
    return ((x+r-spec.width*k)/2, (y+d-spec.height*k)/2, k)


def rgb_at(raw, x, y):
    w,h,rows,channels = raw
    x,y = round(x),round(y)
    need(0 <= x < w and 0 <= y < h, "pixel witness escaped captured display")
    return tuple(rows[y][x*channels:x*channels+3])


def close_colour(observed, rgb):
    return max(abs(a-b) for a,b in zip(observed,rgb)) <= COLOUR_TOL


def paper_matches(raw, bounds, spec, tolerance=0):
    x0,y0,s = fit(bounds, spec)
    for x,y,rgb in spec.marks:
        # Median of 13-source-pixel patch. For the applied crop allow the small
        # measured gesture tolerance by searching around its expected translated mark.
        def patch(dx,dy):
            p = [rgb_at(raw,x0+(x+dx+u)*s,y0+(y+dy+v)*s)
                 for u,v in ((0,0),(-6,0),(6,0),(0,-6),(0,6))]
            return close_colour(tuple(statistics.median(c) for c in zip(*p)), rgb)
        offsets = (0, -tolerance, tolerance) if tolerance else (0,)
        if not any(patch(dx,dy) for dx in offsets for dy in offsets):
            return False
    return True


def no_trim(raw, bounds):
    x,y,s = fit(bounds, B_CROPPED)
    # Require neither trimmed color in sampled painted paper, not just at an old coordinate.
    samples = [rgb_at(raw,x+i*s,y+j*s) for j in range(6,B_CROPPED.height-6,8)
               for i in range(6,B_CROPPED.width-6,8)]
    need(all(sum(close_colour(observed,rgb) for observed in samples) < 4
             for _,_,rgb in B_TRIM), "a trimmed mark survived the applied crop")


def fingerprint(raw, bounds, spec):
    x,y,s = fit(bounds, spec)
    return hashlib.sha256(bytes(c for j in range(3,48) for i in range(3,48)
        for c in rgb_at(raw,x+i*spec.width*s/50,y+j*spec.height*s/50))).hexdigest()


class Witness:
    def __init__(self, ctx, out):
        self.ctx, self.out, self.evidence = ctx, out, {}

    def paper(self, activity, slug, frame, spec, alternatives=(), cropped=False):
        root = wait(self.ctx, activity, frame)
        bounds = box(frame(root))
        # A fresh accessibility ordinal can predate the asynchronous bitmap. Read
        # actual pixels, with only one bounded pixel-settle retry and no retapping.
        with tempfile.TemporaryDirectory(prefix="b-paper-pixels-") as tmp:
            probe = Path(tmp) / "native.png"
            for delay in (.35, .9):
                self.ctx.sleep(delay)
                png = self.ctx.adb("exec-out", "screencap", "-p", binary=True,
                                   check=True, timeout=20)
                probe.write_bytes(png)
                raw = _png_pixels(probe)
                need(raw[:2] == PROFILE, "nonprofile screenshot")
                if paper_matches(raw,bounds,spec,SOURCE_COORD_TOL if cropped else 0):
                    break
            else:
                raise AssertionError(f"{slug}: expected painted registration not found; "
                                     "a prestage automatic crop, stale raster or wrong picker item is not manual proof")
        if slug is None:
            # No screenshots from unneeded intermediate substeps will be published.
            settled = need(self.ctx.hierarchy(force=True), "missing post-raster hierarchy")
            need(is_activity(self.ctx.current_window(), activity) and box(frame(settled)) == bounds,
                 "paper moved after pixel read")
            need(not any(paper_matches(raw,bounds,p) for p in alternatives), "ambiguous painted paper")
            return fingerprint(raw,bounds,spec)

        recorded, native = self.capture(activity, slug, png)
        need(native.read_bytes() == png, "raw screenshot changed after capture")
        need(box(frame(recorded)) == bounds, "captured paper hierarchy moved")
        need(not any(paper_matches(raw,bounds,p) for p in alternatives), "ambiguous painted paper")
        if cropped:
            no_trim(raw,bounds)
        return fingerprint(raw,bounds,spec)

    def capture(self, activity, slug, png=None):
        rec = self.ctx.capture(SLUG, slug, ["Fictional B paper proof", slug], image_bytes=png)
        need(rec.get("capture_status") == "ok" and rec.get("secure") is False
             and is_activity(rec.get("window",""),activity) and rec.get("screen_size") == list(PROFILE),
             "no positive exact activity + raw capture (no secure screen bypass)")
        pair = tuple(self.out / need(Path(rec[e]).name == rec[e] and rec[e].endswith("." + e)
                                     and rec[e], "unsafe capture name") for e in ("png","xml"))
        native, xml = pair
        recorded = ET.parse(xml).getroot()
        need(recorded.get("rotation") == "0", "not a portrait capture")
        for p in pair:
            self.evidence[p.name] = digest(p)
        return recorded, native


def document(root, title, draft=None):
    need(one(root,"docName").get("text") == title, "wrong Library record")
    need(one(root,"swSheetRoot",optional=True) is None, "document obscured by a sheet")
    header = one(root,"draftHeader",optional=True)
    if draft is False:
        need(header is None and one(root,"btnDraftSave",optional=True) is None, "unwanted draft")
    elif draft is True:
        need(header is not None and re.fullmatch(r"Draft \u00b7 5 pages \u00b7 \d+ changes?",
                                                  header.get("text","")),
             "no durable five-page draft")
    return one(root,"pageList")


def editor_frame(root, n, total):
    need(one(root,"swSheetRoot",optional=True) is None, "editor obscured")
    one(root,"pageDock")
    need(one(root,"pageIndicator").get("content-desc") == f"Go to page. Page {n} of {total}",
         "editor did not settle on the exact slot")
    return one(root,"pageImage",desc=f"Page {n} of {total}")


def page_card(root, title, n, total, draft=None):
    grid = document(root,title,draft)
    return one(grid,desc=f"Page {n} of {total}")


def open_page(ctx, title, n, total, draft=None):
    root = wait(ctx,"Document",lambda r:document(r,title,draft))
    for step in range(3):
        grid = document(root,title,draft)
        card = one(grid,desc=f"Page {n} of {total}",optional=True)
        if card is not None:
            xl,yt,xr,yb = box(card)
            if min(xr-xl,yb-yt) >= math.floor(48*DENSITY):
                tap(ctx,root,card)
                break
        need(step < 2 and ctx.scroll_node(grid,up=True), "initial page card not reachable")
        root = wait(ctx,"Document",lambda r:document(r,title,draft))
    else:
        raise AssertionError("initial page card not reachable")
    return wait(ctx,"Editor",lambda r:editor_frame(r,n,total))


def go(ctx, origin, target, total):
    root = wait(ctx,"Editor",lambda r:editor_frame(r,origin,total))
    tap(ctx,root,one(root,"pageIndicator"))
    root = wait(ctx,"Editor",lambda r:one(r,"swSheetTitle",text="Go to page"))
    field = one(root,"swSheetInput")
    tap(ctx,root,field)
    ctx.type_keys(str(target))
    ctx.close_ime()
    def ready(r):
        one(r,"swSheetTitle",text="Go to page")
        need(one(r,"swSheetInput").get("text") == str(target),"typed wrong page")
        return clickable(one(r,"swSheetPrimary",text="Go"))
    root = wait(ctx,"Editor",ready)
    tap(ctx,root,ready(root))
    return wait(ctx,"Editor",lambda r:editor_frame(r,target,total))


def close_editor(ctx, page, total):
    root = wait(ctx,"Editor",lambda r:editor_frame(r,page,total))
    tap(ctx,root,one(root,"btnClose"))
    ctx.wait_activity("DocumentViewerActivity",timeout=10)


def start_batch(ctx, title, fixture):
    root = wait(ctx,"Document",lambda r:document(r,title,False))
    tap(ctx,root,one(root,"ux130_l4_select_pages"))
    root = wait(ctx,"Document",lambda r:one(r,"selectionActionBar"))
    tap(ctx,root,page_card(root,title,1,3,False))
    root = wait(ctx,"Document",lambda r:one(r,"selCount",text="1 selected"))
    tap(ctx,root,one(one(root,"selectionActionBar"),desc="More"))
    root = wait(ctx,"Document",lambda r:one(r,"draftMoreRows"))
    row = one(one(root,"draftMoreRows"),text="Insert pages here")
    tap(ctx,root,ancestor(root,row))
    root = wait(ctx,"Document",lambda r:one(r,"swSheetTitle",text="Add pages from"))
    tap(ctx,root,one(one(root,"swSheetItems"),desc="Photos"))
    # Adapter owns the exact real multi-picker only. No blind recent-coordinate
    # replays or injected result intents. Paper evidence below verifies actual order.
    fixture.pick_two(ctx,NAMES)


def intake(r,n):
    one(r,"photoCropOrdinal",text=f"Photo {n} of 2")
    clickable(one(r,"toolCropApply",text="Next photo" if n == 1 else "Add 2 photos"))
    clickable(one(r,"photoCropCancel",desc="Cancel adding photos"))
    return one(one(r,"photoCropStage"),"toolCropView")


def after_batch(ctx,title,draft):
    root = wait(ctx,"Document",lambda r:document(r,title))
    close = one(root,"btnSelClose",optional=True)
    if close is not None:
        tap(ctx,root,close)
    return wait(ctx,"Document",lambda r:document(r,title,draft))


def open_library_record(ctx,title, must_also_show=None, witness=None):
    def ready(r):
        one(r,"swNavLibrary")
        if must_also_show is not None:
            one(r,"swDocName",text=must_also_show)
        return ancestor(r,one(r,"swDocName",text=title))
    root = wait(ctx,"Library",ready)
    if witness is not None:
        saved_root, _ = witness.capture("Library", "b-exact-copy-and-original")
        ready(saved_root)
        root = wait(ctx,"Library",ready)
    tap(ctx,root,ready(root))
    return wait(ctx,"Document",lambda r:document(r,title,False))


def read_pages(witness,title,pages,label=None,draft=None,only=None):
    total = len(pages)
    plan = list(range(1,total+1)) if only is None else list(only)
    # Start from first ordinary card; the scroll-jump to the inserted card is not
    # itself part of this proof. Never inject an activity intent to skip navigation.
    ctx = witness.ctx
    open_page(ctx,title,1,total,draft)
    fingerprints = {}
    n = 1
    for target in plan:
        if n != target:
            go(ctx,n,target,total)
        n = target
        p = pages[n-1]
        fingerprints[n] = witness.paper("Editor",f"{label}-paper-{n}" if label else None,
            lambda r:editor_frame(r,n,total),p,alternatives=[q for q in pages if q != p])
    close_editor(ctx,n,total)
    return fingerprints


def crop_frame(root):
    one(root,"museCropHeading",text="Crop")
    need(one(root,"chipCropFree",text="Free").get("checked") == "true","Free preset not selected")
    clickable(one(root,"btnApplyCrop",text="Apply crop"))
    return one(root,"cropView")


def gesture(ctx, host, geometry, handle, start, stop):
    x,y,s = geometry
    l,t,r,b = host
    a = (max(l+3,min(r-3,round(x+start[0]*s))),max(t+3,min(b-3,round(y+start[1]*s))))
    z = (round(x+stop[0]*s),round(y+stop[1]*s))
    q = box(handle)
    need(q[0] <= a[0] < q[2] and q[1] <= a[1] < q[3]
         and l <= z[0] < r and t <= z[1] < b,"gesture not anchored at actual visible crop corner")
    ctx.adb("shell","input","touchscreen","swipe",*a,*z,430,check=True,timeout=10)


def crop_b(witness,title):
    ctx = witness.ctx
    open_page(ctx,title,2,5,False)
    witness.paper("Editor","b-before-manual-crop",lambda r:editor_frame(r,2,5),B)
    root = wait(ctx,"Editor",lambda r:editor_frame(r,2,5))
    tap(ctx,root,one(one(root,"pageDock"),desc="Crop"))
    witness.paper("Editor",None,crop_frame,B)
    root = wait(ctx,"Editor",crop_frame)
    host = box(crop_frame(root))
    geom = fit(host,B)
    left,top,right,bottom = CROP
    corner_tl,corner_br = "Top-left corner", "Bottom-right corner"
    gesture(ctx,host,geom,one(crop_frame(root),desc=corner_tl),(0,0),(left,top))
    root = wait(ctx,"Editor",crop_frame)
    gesture(ctx,host,geom,one(crop_frame(root),desc=corner_br),(B.width,B.height),(right,bottom))
    def moved(r):
        node = crop_frame(r)
        need(box(node) == host,"crop host changed")
        x,y,s = geom
        for desc,(u,v) in ((corner_tl,(left,top)),(corner_br,(right,bottom))):
            l,t,r2,b = box(one(node,desc=desc))
            need(abs((l+r2)/2 - (x+u*s)) <= SOURCE_COORD_TOL*s+2
                 and abs((t+b)/2 - (y+v*s)) <= SOURCE_COORD_TOL*s+2,
                 f"{desc} did not move to the actual target")
        return node
    witness.paper("Editor","b-free-crop-registration",moved,B_INSIDE)
    root = wait(ctx,"Editor",moved)
    tap(ctx,root,one(root,"btnApplyCrop",text="Apply crop"))
    witness.paper("Editor","b-after-manual-crop",lambda r:editor_frame(r,2,5),
                  B_CROPPED,alternatives=(B,C),cropped=True)
    close_editor(ctx,2,5)
    wait(ctx,"Document",lambda r:document(r,title,True))


def walk_paper(ctx, *, fixture):
    """Run only in reviewed exact wrapper, with clean fixture preloaded via real Library UI."""
    out = guard(ctx)
    title = getattr(fixture,"original_title","")
    need(re.fullmatch(r"atlas-qa-fixture(?:-paper)?",title),"only named fictional baseline")
    copy = title + " (edited)"
    originals = tuple(fixture.original_pages)
    need(len(originals) == len(set(originals)) == 3
         and all(isinstance(p,Paper) and p.width > 100 and p.height > 100 and len(p.marks) >= 2
                 and all(13 <= x < p.width-13 and 13 <= y < p.height-13
                         and len(rgb) == 3 for x,y,rgb in p.marks) for p in originals),
         "independent three-page painted original fixture registration required")
    paths = {p.name:p for p in map(Path,fixture.photo_inputs)}
    need(set(paths) == set(NAMES) and all(digest(paths[n]) == FIXTURE_SHA256[n] for n in NAMES),
         "expected exact fictional Workshop B/C assets")
    witness = Witness(ctx,out)
    ctx.launch()
    need(ctx.tap(rid="swNavLibrary",timeout=8),"Library tab missing")
    open_library_record(ctx,title)
    before = read_pages(witness,title,originals,draft=False)

    start_batch(ctx,title,fixture)
    witness.paper("Intake","intake-cancel-first-photo",lambda r:intake(r,1),B,alternatives=(C,))
    root = wait(ctx,"Intake",lambda r:intake(r,1))
    tap(ctx,root,one(root,"toolCropApply",text="Next photo"))
    witness.paper("Intake","intake-cancel-second-photo",lambda r:intake(r,2),C,alternatives=(B,))
    root = wait(ctx,"Intake",lambda r:intake(r,2))
    tap(ctx,root,one(root,"photoCropCancel",desc="Cancel adding photos"))
    after_batch(ctx,title,False)
    canceled_root, _ = witness.capture("Document", "b-cancel-restored-no-draft")
    document(canceled_root,title,False)
    canceled = read_pages(witness,title,originals,draft=False)
    need(canceled == before,"a real paper viewport changed after cancel")

    start_batch(ctx,title,fixture)
    witness.paper("Intake",None,lambda r:intake(r,1),B,alternatives=(C,))
    root = wait(ctx,"Intake",lambda r:intake(r,1))
    tap(ctx,root,one(root,"toolCropApply",text="Next photo"))
    witness.paper("Intake","intake-confirm-both",lambda r:intake(r,2),C,alternatives=(B,))
    root = wait(ctx,"Intake",lambda r:intake(r,2))
    tap(ctx,root,one(root,"toolCropApply",text="Add 2 photos"))
    after_batch(ctx,title,True)
    ordered = (originals[0],B,C,originals[1],originals[2])
    read_pages(witness,title,ordered,draft=True)

    root = wait(ctx,"Document",lambda r:document(r,title,True))
    tap(ctx,root,one(root,"btnDraftSave",text="Save copy"))
    root = wait(ctx,"Document",lambda r:one(r,"swSheetTitle",text="Save as new copy"))
    ctx.close_ime()
    def save(r):
        one(r,"swSheetTitle",text="Save as new copy")
        need(one(r,"swSheetInput").get("text") == copy,"unexpected synthetic copy name")
        return clickable(one(r,"swSheetPrimary",text="Save"))
    root = wait(ctx,"Document",save)
    tap(ctx,root,save(root))
    open_library_record(ctx,copy,must_also_show=title,witness=witness)
    saved = read_pages(witness,copy,ordered,draft=False)
    crop_b(witness,copy)
    neighbors = read_pages(witness,copy,ordered,draft=True,only=(1,3))
    need(neighbors == {i:saved[i] for i in (1,3)},"a neighboring painted paper changed")
    return {"product_sha":PRODUCT,"apk_sha256":APK,"merge_evidence":False,
            "cancelled_batch_kept_three_painted_pages":True,
            "saved_named_copy_five_painted_pages":True, "manual_crop_slot":2,
            "crop_is_unsaved_draft":True,"unchanged_rendered_neighbors":[1,3],
            "raw_png_xml_sha256":witness.evidence}
