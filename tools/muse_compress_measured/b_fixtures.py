"""Fictional fixture seeding and exact-name Android system selection for B only."""
import math
import re
import time
from pathlib import Path

from b_paper_probe import NAMES, FIXTURE_SHA256, Paper, digest

PKG = "com.scanwhirl.app.test"
DOCS = ("com.google.android.documentsui", "com.android.documentsui")
MEDIA = ("com.google.android.providers.media.module", "com.android.providers.media.module",
         "com.google.android.providers.media", "com.android.providers.media",
         "com.google.android.photopicker", "com.android.photopicker")
TITLES = ("atlas-qa-fixture-paper", "atlas-qa-followup", "atlas-qa-reference")
PROFILE = (1080, 2400)
PAGES = (
    Paper(800, 1080, ((300, 180, (19, 103, 116)), (520, 540, (28, 156, 106)))),
    Paper(800, 1080, ((300, 180, (154, 59, 44)), (520, 540, (31, 101, 161)))),
    Paper(800, 1080, ((300, 180, (102, 74, 28)), (520, 540, (129, 57, 148)))),
)
REMOTES = ("/sdcard/Download", "/sdcard/Android/data/com.scanwhirl.app.test/files/m07_fixtures")


def need(ok, msg):
    if not ok:
        raise AssertionError(msg)
    return ok


def pdf_bytes(title):
    """Three independently colored, asymmetric pages. No external fonts/assets/data."""
    need(title in TITLES, "Unexpected fictional title")
    objects = {
        1: b"<< /Type /Catalog /Pages 2 0 R >>",
        2: b"<< /Type /Pages /Kids [4 0 R 6 0 R 8 0 R] /Count 3 >>",
        3: b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    }
    for i, p in enumerate(PAGES):
        pid = 4 + 2 * i
        objects[pid] = (
            f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 800 1080] "
            f"/Resources << /Font << /F1 3 0 R >> >> /Contents {pid+1} 0 R >>"
        ).encode()
        text = [f"{title} / fictional page {i+1}", "Workshop 17 | registration sample", "No real content"]
        ops = ["q", "0.96 0.97 0.97 rg 0 0 800 1080 re f"]
        for j, (x, y, color) in enumerate(p.marks):
            comps = " ".join(f"{c/255:.8f}" for c in color)
            w, h = ((340, 118), (159, 181))[j]
            ops.append(f"{comps} rg {x - w//2} {p.height - y - h//2} {w} {h} re f")
        ops.extend(["0.08 0.12 0.14 rg", "BT /F1 30 Tf 72 992 Td"])
        for k, line in enumerate(text):
            if k:
                ops.append("0 -36 Td")
            ops.append(f"({line}) Tj")
        ops.extend(["ET", "Q"])
        content = ("\n".join(ops) + "\n").encode("ascii")
        objects[pid+1] = f"<< /Length {len(content)} >>\nstream\n".encode() + content + b"endstream"
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for key, payload in sorted(objects.items()):
        offsets.append(len(out))
        out += f"{key} 0 obj\n".encode() + payload + b"\nendobj\n"
    xref = len(out)
    out += ("xref\n0 10\n0000000000 65535 f \n" + "".join(
        f"{start:010d} 00000 n \n" for start in offsets
    ) + f"trailer\n<< /Size 10 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)


def rid(node):
    return node.get("resource-id", "").split("/")[-1]


def box(n):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if m is None:
        return None
    l, t, r, b = map(int, m.groups())
    return (l,t,r,b) if 0 <= l < r <= PROFILE[0] and 0 <= t < b <= PROFILE[1] else None


def hits(root, packages, *, text=None, desc=None, ident=None):
    return [] if root is None else [
        n for n in root.iter("node") if n.get("package") in packages and box(n)
        and (text is None or n.get("text") == text)
        and (desc is None or n.get("content-desc") == desc)
        and (ident is None or rid(n) == ident)
    ]


def single(nodes, why):
    need(len(nodes) == 1, f"{why}: expected one exact node, saw {len(nodes)}")
    return nodes[0]


def poll(ctx, test, why, seconds=12):
    start = time.monotonic()
    while time.monotonic() < start + seconds:
        root = ctx.hierarchy(force=True)
        owner = ctx.current_window()
        if root is not None and test(root, owner):
            return root, owner
        ctx.sleep(.3)
    raise AssertionError(why)


def resumed(owner, packages):
    return "ResumedActivity" in owner and any(f" {p}/" in owner for p in packages)


def activate(ctx, root, leaf):
    p = {ch: parent for parent in root.iter("node") for ch in parent}
    node = leaf
    while node is not None and node.get("package") == leaf.get("package"):
        if node.get("clickable") == "true" and node.get("enabled") == "true":
            need(box(node), "Exact clickable ancestor not visible")
            need(ctx.tap_node(root, node), "Actual target activation failed")
            return
        node = p.get(node)
    raise AssertionError("No enabled ancestor for the exact target")


def documents(ctx):
    root, owner = poll(ctx, lambda r,w: resumed(w,DOCS+MEDIA),
                       "Neither known Android system picker opened", 15)
    if resumed(owner, DOCS):
        return root
    # Android GET_CONTENT can start in MediaProvider. Use its real Browse action.
    # Never re-target the intent or synthesize an activity result.
    browse = hits(root, MEDIA, text="Browse")
    if not browse:
        overflow = hits(root, MEDIA, desc="More options")
        activate(ctx, root, single(overflow,"MediaProvider Browse menu"))
        root, _ = poll(ctx, lambda r,w: resumed(w,MEDIA) and len(hits(r,MEDIA,text="Browse"))==1,
                       "Native Photo Picker did not offer Browse", 8)
        browse = hits(root, MEDIA, text="Browse")
    activate(ctx, root, single(browse,"MediaProvider Browse"))
    return poll(ctx, lambda r,w: resumed(w,DOCS), "Browse did not reach DocumentsUI", 12)[0]


def file_rows(root, name):
    # Android's roots drawer can leave background filenames in accessibility.
    if hits(root,DOCS,ident="roots_list"):
        return []
    panes=hits(root,DOCS,ident="dir_list")
    return hits(panes[0],DOCS,text=name,ident="title") if len(panes)==1 else []


def folder_row(ctx, names, *, pdf_ok):
    root = documents(ctx)
    if all(len(file_rows(root,n))==1 for n in names):
        return root
    def named_folder(labels):
        root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and (len(hits(r,DOCS,ident="roots_list"))==1 or len(hits(r,DOCS,desc="Show roots"))==1),
                    "DocumentsUI did not expose real roots", 8)
        if not hits(root,DOCS,ident="roots_list"):
            activate(ctx,root,single(hits(root,DOCS,desc="Show roots"),"DocumentsUI roots"))
        def roots(r, label):
            drawers=hits(r,DOCS,ident="roots_list")
            return hits(drawers[0],DOCS,text=label,ident="title") if len(drawers)==1 else []
        root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and any(len(roots(r,l))==1 for l in labels),
                    "Named DocumentsUI root absent from actual open drawer", 8)
        choice=next(roots(root,l) for l in labels if len(roots(root,l))==1)
        activate(ctx,root,choice[0])
        root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and not hits(r,DOCS,ident="roots_list") and len(hits(r,DOCS,ident="dir_list"))==1,
                    "DocumentsUI roots did not close", 8)
        return root
    root=named_folder(("Downloads","Download"))
    try:
        return poll(ctx,lambda r,w:resumed(w,DOCS) and all(
            len(file_rows(r,n))==1 for n in names),"Exact filename(s) not found",6)[0]
    except AssertionError:
        if not pdf_ok:
            raise
    # Existing app-test fixture SAF provider is application/pdf only.
    root=named_folder(("ScanWhirl test fixtures",))
    root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and (
        all(len(file_rows(r,n))==1 for n in names) or
        len(file_rows(r,"fixtures"))==1),
        "Exact SAF-owned PDF or its named folder missing",8)
    if not all(len(file_rows(root,n))==1 for n in names):
        activate(ctx,root,single(file_rows(root,"fixtures"),"Exact fixture folder"))
    return poll(ctx,lambda r,w:resumed(w,DOCS) and all(
        len(file_rows(r,n))==1 for n in names),"Exact SAF-owned PDF missing",8)[0]


class Fixtures:
    original_title = TITLES[0]
    original_pages = PAGES

    def __init__(self, source):
        self.photo_inputs=tuple(Path(source).resolve()/n for n in NAMES)
        need(all(p.is_file() and digest(p)==FIXTURE_SHA256[p.name] for p in self.photo_inputs),
             "Missing or mismatched registered B/C inputs")

    def stage(self, ctx, temp):
        temp=Path(temp)
        need(temp.is_dir(),"Exact runner scratch folder missing")
        for path in REMOTES:
            ctx.adb("shell","mkdir","-p",path,check=True,timeout=12)
        for title in TITLES:
            pdf=temp/(title+".pdf")
            pdf.write_bytes(pdf_bytes(title))
            for folder in REMOTES:
                self._put(ctx,pdf,folder)
        for photo in self.photo_inputs:
            self._put(ctx,photo,REMOTES[0])

    @staticmethod
    def _put(ctx, path, remote):
        location=remote+"/"+path.name
        ctx.adb("push",str(path),location,check=True,timeout=35)
        ctx.adb("shell","test","-s",location,check=True,timeout=12)
        if remote==REMOTES[0]:
            ctx.adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                    "-d","file://"+location,check=True,timeout=12)

    def pick_two(self, ctx, names):
        need(tuple(names)==NAMES, "Unexpected real picker inputs")
        root=folder_row(ctx,names,pdf_ok=False)
        first=single(file_rows(root,names[0]),"Source B exact filename")
        l,t,r,b=box(first);x=(l+r)//2;y=(t+b)//2
        need(min(r-l,b-t)>=12,"Exact filename is clipped")
        ctx.adb("shell","input","swipe",str(x),str(y),str(x),str(y),"900",check=True,timeout=12)
        root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and len(hits(r,DOCS,text="1 selected"))==1,
                    "DocumentsUI did not confirm one selected exact item",8)
        second=single(file_rows(root,names[1]),"Source C exact filename")
        activate(ctx,root,second)
        root,_=poll(ctx,lambda r,w:resumed(w,DOCS) and len(hits(r,DOCS,text="2 selected"))==1,
                    "DocumentsUI did not confirm two selected exact items",8)
        confirm=[n for n in hits(root,DOCS) if rid(n) in ("menu_open","action_menu_select")
                 and (n.get("text") in ("Open","Select") or n.get("content-desc") in ("Open","Select"))]
        if not confirm:
            candidates=hits(root,DOCS,text="Open")
            confirm=[n for n in candidates if n.get("clickable")=="true" and n.get("enabled")=="true"]
        activate(ctx,root,single(confirm,"Positive Android multi-selection Open"))
        need(ctx.wait_activity("PhotoCropFlowActivity",timeout=20),"Exact two-photo selection did not open intake")

    @staticmethod
    def import_exact(ctx, title):
        need(title in TITLES,"Unknown fictional original")
        need(ctx.launch() and ctx.open_create_sheet(),"Actual Library Create did not open")
        need(ctx.tap(rid="swCreateImport",timeout=10),"Visible Import PDF action missing")
        wanted=title+".pdf"
        ready,_=poll(ctx,lambda r,w:resumed(w,DOCS+MEDIA) or len(hits(
            r,(PKG,),text="Before you import",ident="swSheetTitle"))==1,
            "Import did not show document picker or known prep notice",16)
        if hits(ready,(PKG,),text="Before you import",ident="swSheetTitle"):
            activate(ctx,ready,single(hits(ready,(PKG,),text="Import",ident="swSheetPrimary"),
                                      "Known import prep action"))
        root=folder_row(ctx,(wanted,),pdf_ok=True)
        activate(ctx,root,single(file_rows(root,wanted),"Exact original PDF filename"))
        need(ctx.wait_activity("DocumentViewerActivity",timeout=45),"Exact original failed to open")
        _,_=poll(ctx,lambda r,w:resumed(w,(PKG,)) and
                 len(hits(r,(PKG,),text=title,ident="docName"))==1 and
                 len(hits(r,(PKG,),ident="ux130_l4_select_pages"))==1 and
                 any(n.get("text","").startswith("3 pages") for n in hits(r,(PKG,),ident="pageCount")),
                 "Named ordinary raster document did not reach usable viewer",18)
        ctx.back()
        root,_=poll(ctx,lambda r,w:resumed(w,(PKG,)) and (
            bool(hits(r,(PKG,),ident="swHomeSearch")) or
            len(hits(r,(PKG,),text="Keep imported document?",ident="swSheetTitle"))==1),
            "Explicit Keep or return to Library missing",12)
        if hits(root,(PKG,),text="Keep imported document?",ident="swSheetTitle"):
            activate(ctx,root,single(hits(root,(PKG,),text="Keep",ident="swSheetPrimary"),
                                    "Explicit synthetic Keep action"))
        poll(ctx,lambda r,w:resumed(w,(PKG,)) and len(hits(r,(PKG,),text=title,ident="swDocName"))==1,
             "Exact imported record not persisted in Library",16)
