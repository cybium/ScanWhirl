"""Private source-only Paper receipt. Do not execute without a reviewed hosted binder."""
from dataclasses import dataclass
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile

PRODUCT="0b2d13c67f92d3cef85c7d0f670671d6dbc7ffd1"
PKG="com.scanwhirl.app.test"
TITLE="atlas-qa-fixture-paper"
COPY=TITLE+" (edited)"
SLUG="paper-committed-crop"
REF="refs/heads/review/muse-paper-committed-crop"
COUNTS={"light":85,"dark":75,"hindi":76,"font200":77,"small24":77}
FIXTURE_PDF_SHA="91e3dae3c59176283aa88465ebbfe766cc7e94d899eb0363c19c9f406c66069a"
LEGACY="1cab92bdc26fe8f6def727180b9f1263875a9c4b136f2b63b882c54eb73d5c47"
PICKER_SOURCE="30738501531d0075f4981d712dc0896c4f09b834e43e65986f6a39d61b2a1dfc"
FIXTURES_SOURCE="457375a6c0ad09586b34da93e509d6f2e1420721b60f2dd5fa2970eb1684eabb"
STOCK_PICKER="com.google.android.providers.media.module/com.android.providers.media.photopicker.PhotoPickerGetContentActivity"
ID=re.compile(r"[0-9a-f]{8}")
SHA=re.compile(r"[0-9a-f]{64}")

def need(ok, msg):
    if not ok: raise AssertionError(msg)
    return ok

def digest(data):
    return hashlib.sha256(data).hexdigest()

def load_source(path, sha, name):
    p=Path(path)
    need(p.is_file() and not p.is_symlink() and p.stat().st_size<120_000,"unowned pinned proof source")
    need(digest(p.read_bytes())==sha,"proof-source digest mismatch")
    spec=importlib.util.spec_from_file_location(name,p)
    mod=importlib.util.module_from_spec(spec)
    sys.modules[name]=mod
    spec.loader.exec_module(mod)
    return mod

def guard(ctx, binding):
    env=os.environ
    need(sys.platform=="linux" and env.get("GITHUB_ACTIONS")=="true" and
         env.get("RUNNER_ENVIRONMENT")=="github-hosted" and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME")=="push" and env.get("GITHUB_REF")==REF and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),"isolated hosted witness only")
    need(binding["product_sha"]==PRODUCT and binding["stock_counts"]==COUNTS
         and all(type(binding[k]) is int for k in ("gate_run","stock_run","apk_bytes"))
         and 0<binding["gate_run"]<binding["stock_run"] and 54_000_000<binding["apk_bytes"]<65_000_000
         and SHA.fullmatch(binding["apk_sha256"])
         and binding["proof_sha"]==env.get("GITHUB_SHA")
         and re.fullmatch(r"[0-9a-f]{40}",binding["proof_sha"]),"missing official provenance")
    temp=Path(env["RUNNER_TEMP"]).resolve(strict=True)
    out=Path(env["OUT"]).resolve(strict=True)
    apk=Path(ctx.apk_path).resolve(strict=True)
    need(temp in out.parents and temp in apk.parents and apk.is_file()
         and apk.stat().st_size==binding["apk_bytes"] and digest(apk.read_bytes())==binding["apk_sha256"],"wrong stored APK")
    serial=env["ANDROID_SERIAL"]
    lines=ctx.adb("devices",check=True,timeout=12).strip().splitlines()
    need(lines==["List of devices attached",serial+"\tdevice"], "expected one fresh hosted emulator")
    need(ctx.adb("shell","getprop","ro.kernel.qemu",check=True,timeout=12).strip()=="1" and
         ctx.adb("shell","getprop","ro.build.version.sdk",check=True,timeout=12).strip()=="35","wrong device profile")
    for key,expected in (("size","1080x2400"),("density","420")):
        value=ctx.adb("shell","wm",key,check=True,timeout=12)
        found=re.findall(r"(?m)^(?:Physical|Override) "+key+r":\s*(\S+)\s*$",value,re.I)
        need(bool(found) and len(found)<=2 and found[-1]==expected,"wrong native display profile")
    line=ctx.adb("shell","pm","path",PKG,check=True,timeout=12).strip()
    need(re.fullmatch(r"package:/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk",line) and
         "/"+PKG+"-" in line,"wrong installed QA package")
    installed=ctx.adb("exec-out","cat",line.removeprefix("package:"),check=True,binary=True,timeout=25)
    need(len(installed)==binding["apk_bytes"] and digest(installed)==binding["apk_sha256"],"installed APK differs")
    return out

def exact_component(line):
    return re.search(r"(?<!\S)"+re.escape(STOCK_PICKER)+r"(?=[\s}]|$)",line) is not None

def owner_flags(ctx):
    # Do not call ctx.hierarchy here: it may repair a system overlay with input.
    # Read both halves independently, even if one fails, and retain no lines/packages.
    states={}
    for label,verb,kind,pat in (
        ("resumed","activity","activities",r"(?m)^\s*(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=](.*)$"),
        ("focused","window","windows",r"(?m)^\s*mCurrentFocus\s*=(.*)$"),
    ):
        try:
            args=["shell","dumpsys",verb]+([kind] if kind else [])
            raw=ctx.adb(*args,check=True,timeout=12)
            matches=re.findall(pat,raw)
            states[label]=bool(matches) and all(exact_component(line) for line in matches)
        except Exception:
            states[label]=False
    return states

def picker_adapter(visual, paths, report_failure):
    class Fixture:
        def pick_two(self,ctx,names):
            checks={"resumed":False,"focused":False}
            def both(context):
                checks.update(owner_flags(context))
                return checks["resumed"] and checks["focused"]
            def failure(report):
                # Report only fixed phase, independently observed booleans, and
                # a stable code. Do not expose raw external context or window IDs.
                steps={"wait-real-picker","before-B","before-C","before-confirm","after-confirm"}
                stage=report.get("phase")
                report_failure({"stage":stage if stage in steps else "other",
                                "allowlisted_picker_resumed":checks["resumed"],
                                "allowlisted_picker_focused":checks["focused"]})
            # The adapter is a freshly loaded local module, not the prior module
            # used by any other lane. Reuse its proven pixel/selection anchors.
            need(visual.ACTIVITY==STOCK_PICKER,"unexpected picker source")
            saved=visual.focused_picker
            visual.focused_picker=both
            try:
                visual.picks(ctx,names,paths,failure=failure)
            finally:
                visual.focused_picker=saved
    return Fixture()

@dataclass(frozen=True)
class Record:
    """Wrapper proves exact ordinary raster title & scope before constructing."""
    id:str
    pdf_sha256:str
    pdf_bytes:int
    page_sha256:tuple

def exact_storage(inventory, names):
    records=inventory(tuple(names))
    need(type(records) is dict and set(records)==set(names),"unexpected ordinary fixture inventory")
    for title,rec in records.items():
        need(rec.__class__ is Record and ID.fullmatch(rec.id) and SHA.fullmatch(rec.pdf_sha256)
             and type(rec.pdf_bytes) is int and 512<=rec.pdf_bytes<=32_000_000
             and len(rec.page_sha256)==(5 if title==COPY else 3)
             and all(SHA.fullmatch(s) for s in rec.page_sha256),"unproven owned file fingerprint")
    need(len({r.id for r in records.values()})==len(names),"duplicate document IDs")
    return records


STORAGE=r"""
set -eu
case "$(pwd -P)" in
  /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;;
  *) exit 30;;
esac
test "$(id -u)" -ge 10000
test -d files && test ! -L files
test -d files/documents && test ! -L files/documents
for dir in files/digital_documents_v1 files/digital_trash_v1 files/trash; do
  test ! -L "$dir"
  if test -e "$dir"; then
    test -d "$dir"
    for node in "$dir"/* "$dir"/.[!.]* "$dir"/..?*; do
      if test -e "$node" || test -L "$node"; then exit 31; fi
    done
  fi
done
a=0; b=0; target=
for dir in files/documents/* files/documents/.[!.]* files/documents/..?*; do
  if ! test -e "$dir" && ! test -L "$dir"; then continue; fi
  test -d "$dir" && test ! -L "$dir"
  id="${dir##*/}"
  case "$id" in ????????) ;; *) exit 32;; esac
  case "$id" in *[!0123456789abcdef]*) exit 32;; esac
  for marker in locked.meta vault.flag pages.v1; do
    test ! -e "$dir/$marker" && test ! -L "$dir/$marker"
  done
  meta="$dir/meta.txt"
  test -f "$meta" && test ! -L "$meta" && test "$(wc -c < "$meta")" -le 65536
  IFS= read -r title < "$meta"
  case "$title" in
    'atlas-qa-fixture-paper') test "$a" -eq 0; a=1;;
    'atlas-qa-fixture-paper (edited)') test "$b" -eq 0; b=1; target="$dir";;
    *) exit 33;;
  esac
done
test "$a$b" = "$expect"
if test "$mode" = copy; then
  test "$expect" = 11 && test "$target" = "files/documents/$wanted"
  pdf="$target/scan.pdf"
  test -f "$pdf" && test ! -L "$pdf"
  test "$(wc -c < "$pdf")" -eq "$wanted_size"
  h="$(sha256sum "$pdf")"; test "$wanted_sha" = "${h%% *}"
  cat "$pdf"
  exit 0
fi
for dir in files/documents/*; do
  IFS= read -r title < "$dir/meta.txt"
  pdf="$dir/scan.pdf"
  test -f "$pdf" && test ! -L "$pdf"
  len="$(wc -c < "$pdf" | tr -d '[:space:]')"
  test "$len" -ge 512 && test "$len" -le 32000000
  h="$(sha256sum "$pdf")"
  printf '%s|%s|%s|%s' "$title" "${dir##*/}" "$len" "${h%% *}"
  pages=0
  for image in "$dir"/*.jpg; do
    name="$(printf 'page_%03d.jpg' "$pages")"
    test "$image" = "$dir/$name" && test -f "$image" && test ! -L "$image"
    len="$(wc -c < "$image" | tr -d '[:space:]')"
    test "$len" -ge 128 && test "$len" -le 16000000
    h="$(sha256sum "$image")"
    printf '|%s' "${h%% *}"
    pages=$((pages+1))
  done
  case "$title" in 'atlas-qa-fixture-paper') test "$pages" -eq 3;; *) test "$pages" -eq 5;; esac
  printf '\n'
done
printf '%s\n' FICTIONAL_SCOPE_COMPLETE
"""

def storage_adapter(ctx):
    def transfer(script, binary=False):
        args=("exec-out","run-as",PKG,"sh","-c",shlex.quote(script))
        return ctx.adb(*args,check=True,binary=binary,timeout=30)
    def inventory(names):
        need(names in ((TITLE,),(TITLE,COPY)),"unapproved raster fixture set")
        script=("mode=stats\nexpect="+("11" if len(names)==2 else "10")+"\n"+STORAGE)
        raw=transfer(script)
        lines=raw.strip().splitlines()
        need(len(lines)==len(names)+1 and lines[-1]=="FICTIONAL_SCOPE_COMPLETE","wrong owned fixture receipt")
        rows={}
        for item in lines[:-1]:
            title,id_,length,sha,*pages=item.split("|")
            need(title in names and title not in rows and ID.fullmatch(id_) and length.isdecimal()
                 and SHA.fullmatch(sha) and all(SHA.fullmatch(h) for h in pages),"ambiguous raster receipt")
            rows[title]=Record(id_,sha,int(length),tuple(pages))
        return rows
    def copy(rec):
        need(rec.__class__ is Record and ID.fullmatch(rec.id) and SHA.fullmatch(rec.pdf_sha256)
             and 512<=rec.pdf_bytes<=32_000_000 and len(rec.page_sha256)==5
             and inventory((TITLE,COPY))[COPY]==rec,"copy identity moved")
        script=(f"mode=copy\nexpect=11\nwanted={rec.id}\nwanted_size={rec.pdf_bytes}\nwanted_sha={rec.pdf_sha256}\n"+STORAGE)
        return transfer(script,binary=True)
    return inventory,copy


def crop_before_save(b,w):
    ctx=w.ctx
    b.open_page(ctx,TITLE,2,5,True)
    w.paper("Editor","b-before-manual-crop",lambda r:b.editor_frame(r,2,5),b.B)
    root=b.wait(ctx,"Editor",lambda r:b.editor_frame(r,2,5))
    b.tap(ctx,root,b.one(b.one(root,"pageDock"),desc="Crop"))
    w.paper("Editor",None,b.crop_frame,b.B)
    root=b.wait(ctx,"Editor",b.crop_frame)
    host=b.box(b.crop_frame(root))
    geom=b.fit(host,b.B)
    left,top,right,bottom=b.CROP
    tl,br="Top-left corner","Bottom-right corner"
    b.gesture(ctx,host,geom,b.one(b.crop_frame(root),desc=tl),(0,0),(left,top))
    root=b.wait(ctx,"Editor",b.crop_frame)
    b.gesture(ctx,host,geom,b.one(b.crop_frame(root),desc=br),(b.B.width,b.B.height),(right,bottom))
    def aligned(r):
        node=b.crop_frame(r)
        need(b.box(node)==host,"crop host moved")
        x,y,s=geom
        for desc,(u,v) in ((tl,(left,top)),(br,(right,bottom))):
            l,t,r2,d=b.box(b.one(node,desc=desc))
            need(abs((l+r2)/2-(x+u*s))<=b.SOURCE_COORD_TOL*s+2 and
                 abs((t+d)/2-(y+v*s))<=b.SOURCE_COORD_TOL*s+2,"actual crop handles did not move to target")
        return node
    w.paper("Editor","b-free-crop-registration",aligned,b.B_INSIDE)
    root=b.wait(ctx,"Editor",aligned)
    b.tap(ctx,root,b.one(root,"btnApplyCrop",text="Apply crop"))
    w.paper("Editor","b-after-manual-crop",lambda r:b.editor_frame(r,2,5),
            b.B_CROPPED,alternatives=(b.B,b.C),cropped=True)
    b.close_editor(ctx,2,5)
    b.wait(ctx,"Document",lambda r:b.document(r,TITLE,True))

def rendered_committed_pdf(b, data, file, order):
    # Poppler must be supplied/verified by the hosted binder; never download or
    # install from this helper. Only the exact synthetic copy enters this stage.
    need(isinstance(data,bytes) and len(data)==file.pdf_bytes and digest(data)==file.pdf_sha256
         and data.startswith(b"%PDF-"),"committed synthetic PDF differs from its storage receipt")
    with tempfile.TemporaryDirectory(prefix="owned-fictional-pdf-") as tmp:
        path=Path(tmp)/"saved.pdf"
        path.write_bytes(data)
        info=subprocess.check_output(["pdfinfo",str(path)],timeout=15,stderr=subprocess.PIPE).decode("utf-8",errors="replace")
        need(re.findall(r"(?m)^Pages:\s*(\d+)\s*$",info)==["5"],"saved PDF is not exactly five pages")
        out=[]
        for n,spec in enumerate(order,1):
            stem=Path(tmp)/"page"
            subprocess.run(["pdftoppm","-f",str(n),"-l",str(n),"-singlefile","-scale-to","1000","-png",str(path),str(stem)],
                           check=True,timeout=15,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
            png=stem.with_suffix(".png")
            raw=b._png_pixels(png)
            png.unlink()
            w,h=raw[:2]
            need(250<=w<=1000 and 250<=h<=1000 and abs(w/h-spec.width/spec.height)<0.035,"unexpected committed paper geometry")
            bounds=(0,0,w,h)
            cropped=n==2
            need(b.paper_matches(raw,bounds,spec,b.SOURCE_COORD_TOL if cropped else 0),"saved PDF page did not paint the required identity")
            alternatives=[p for p in (*order,b.B) if p!=spec]
            need(not any(b.paper_matches(raw,bounds,q) for q in alternatives),"committed page identity is ambiguous")
            if cropped:b.no_trim(raw,bounds)
            out.append({"index":n,"render_fingerprint":b.fingerprint(raw,bounds,spec)})
    return out

def walk(ctx, *, binding, sources, photo_inputs, fixture_sha256, report_failure, report_stage):
    """Requires earlier real Library import of only the approved A, and seeded B/C."""
    out=guard(ctx,binding)
    need("b_paper_probe" not in sys.modules,"binder must not preload alternate helper")
    b=load_source(sources["legacy"],LEGACY,"b_paper_probe")
    v=load_source(sources["visual"],PICKER_SOURCE,"_paper_committed_picker")
    canonical=load_source(sources["fixtures"],FIXTURES_SOURCE,"_paper_committed_fixtures")
    inventory,read_committed_copy=storage_adapter(ctx)
    need(fixture_sha256==FIXTURE_PDF_SHA and digest(canonical.pdf_bytes(TITLE))==FIXTURE_PDF_SHA
         and len(canonical.PAGES)==3,"uncalibrated fictional three-page source")
    originals=tuple(b.Paper(p.width,p.height,p.marks) for p in canonical.PAGES)
    need(len(set(originals))==3,"non-distinct three-page baseline")
    v.inputs(photo_inputs)
    w=b.Witness(ctx,out)
    report_stage("open-and-pin-original")
    ctx.launch()
    need(ctx.tap(rid="swNavLibrary",timeout=8),"native Library unavailable")
    b.open_library_record(ctx,TITLE)
    original=exact_storage(inventory,(TITLE,))[TITLE]
    before=b.read_pages(w,TITLE,originals,draft=False)
    picker=picker_adapter(v,photo_inputs,report_failure)

    def intake(cancel):
        b.start_batch(ctx,TITLE,picker)
        w.paper("Intake","intake-cancel-first-photo" if cancel else None,lambda r:b.intake(r,1),b.B,alternatives=(b.C,))
        r=b.wait(ctx,"Intake",lambda r:b.intake(r,1))
        b.tap(ctx,r,b.one(r,"toolCropApply",text="Next photo"))
        w.paper("Intake","intake-cancel-second-photo" if cancel else "intake-confirm-both",
                lambda r:b.intake(r,2),b.C,alternatives=(b.B,))
        r=b.wait(ctx,"Intake",lambda r:b.intake(r,2))
        target=b.one(r,"photoCropCancel",desc="Cancel adding photos") if cancel else b.one(r,"toolCropApply",text="Add 2 photos")
        b.tap(ctx,r,target)
        b.after_batch(ctx,TITLE,not cancel)
    report_stage("cancel-real-photo-intake")
    intake(True)
    r,_=w.capture("Document","b-cancel-restored-no-draft")
    b.document(r,TITLE,False)
    need(b.read_pages(w,TITLE,originals,draft=False)==before and exact_storage(inventory,(TITLE,))[TITLE]==original,
         "canceled intake changed original pages")
    report_stage("insert-two-verified-photos")
    intake(False)
    report_stage("apply-manual-free-crop")
    crop_before_save(b,w)
    committed_order=(originals[0],b.B_CROPPED,b.C,originals[1],originals[2])
    # Original must still be the only persisted document: this Crop is on the
    # pending Insert draft, not on a copy made before the edit.
    need(exact_storage(inventory,(TITLE,))[TITLE]==original,"intermediate copy or original mutation before save")
    report_stage("save-one-copy-after-crop")
    r=b.wait(ctx,"Document",lambda r:b.document(r,TITLE,True))
    b.tap(ctx,r,b.one(r,"btnDraftSave",text="Save copy"))
    b.wait(ctx,"Document",lambda r:b.one(r,"swSheetTitle",text="Save as new copy"))
    ctx.close_ime()
    def save(r):
        b.one(r,"swSheetTitle",text="Save as new copy")
        need(b.one(r,"swSheetInput").get("text")==COPY,"not the exact synthetic copy title")
        return b.clickable(b.one(r,"swSheetPrimary",text="Save"))
    r=b.wait(ctx,"Document",save)
    b.tap(ctx,r,save(r))  # only save in the entire journey
    b.open_library_record(ctx,COPY,must_also_show=TITLE,witness=w)
    rows=exact_storage(inventory,(TITLE,COPY))
    need(rows[TITLE]==original,"original stored bytes changed after save")
    report_stage("render-five-committed-pdf-pages")
    verified=rendered_committed_pdf(b,read_committed_copy(rows[COPY]),rows[COPY],committed_order)
    # Reopen copy from Library (no draft) and prove its own five visible pages.
    report_stage("reopen-saved-copy-and-five-pages")
    b.open_page(ctx,COPY,1,5,False)
    observed={}
    for at,spec in enumerate(committed_order,1):
        if at>1:b.go(ctx,at-1,at,5)
        observed[at]=w.paper("Editor",f"saved-paper-{at}",lambda r:b.editor_frame(r,at,5),
                             spec,[p for p in (*committed_order,b.B) if p!=spec],cropped=(at==2))
    b.close_editor(ctx,5,5)
    need(len(observed)==5 and len(set(observed.values()))==5,"committed copy page identity incomplete")
    need(exact_storage(inventory,(TITLE,COPY))[TITLE]==original,"original changed during proof")
    return {"product_sha":PRODUCT,"apk_sha256":binding["apk_sha256"],"merge_evidence":False,
            "saved_copy_once_after_manual_crop":True,"original_pdf_sha256":original.pdf_sha256,
            "original_page_sha256":list(original.page_sha256),"committed_copy_pdf_sha256":rows[COPY].pdf_sha256,
            "committed_copy_bytes":rows[COPY].pdf_bytes,
            "page_order":["A1","B-cropped","C","A2","A3"],"committed_pdf_page_receipts":verified,
            "raw_png_xml_sha256":w.evidence}
