"""Synthetic ordinary page-2 Crop Apply, cold draft reentry, and preserved-source Save copy."""
import hashlib,json,math,os,re,shlex,struct,subprocess,sys,tempfile,time
from pathlib import Path
from xml.etree import ElementTree as ET

from prepare import HERE, HELPERS, PRODUCT, FOCUSED, FOCUS_RUN, REF, need

PKG="com.scanwhirl.app.test"
TITLE="atlas-qa-fixture"
COPY="atlas-qa-fixture (edited)"
DENSITY=2.625
PROFILE=(1080,2400)
FIXTURE_SHA="5fbf741370c9e7d6f2338a18041fd3dfa6c1667fd903f771aa5e7750314ecc09"
ASSETS={"original-page-two","frame-before-apply","cold-draft-page-two","save-copy-name",
        "separate-library-copy","copy-page-two"}
PATTERN=re.compile(r"files/(?:documents/[a-f0-9]{8}/(?:scan\.pdf|page_00[012]\.jpg)|drafts/[a-f0-9]{8}/(?:draft\.txt|r_0\.jpg))")
SHA=re.compile(r"[a-f0-9]{64}")
NAMES=("page_000.jpg","page_001.jpg","page_002.jpg")

UID_CHECK=r"""
set -eu
case "$(pwd -P)" in /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;; *) exit 30;; esac
test "$(id -u)" -ge 10000
test -d files && test ! -L files
"""
INVENTORY=UID_CHECK+r"""
test -d files/documents && test ! -L files/documents
test -d shared_prefs && test ! -L shared_prefs
p=shared_prefs/scanwhirl_prefs.xml
test -f "$p" && test ! -L "$p" && test "$(wc -c < "$p")" -le 262144
auto="$(grep -F 'name="auto_copy_to_documents"' "$p" || :)"
searchable="$(grep -F 'name="make_searchable"' "$p" || :)"
if test -n "$auto"; then
  test "$(printf '%s\n' "$auto" | wc -l)" -eq 1
  printf '%s\n' "$auto" | grep -Ex '[[:space:]]*<boolean name="auto_copy_to_documents" value="false" ?/>[[:space:]]*' >/dev/null
fi
test "$(printf '%s\n' "$searchable" | wc -l)" -eq 1
printf '%s\n' "$searchable" | grep -Ex '[[:space:]]*<boolean name="make_searchable" value="false" ?/>[[:space:]]*' >/dev/null
for d in files/digital_documents_v1 files/trash files/digital_trash_v1; do
  test ! -L "$d"
  if test -e "$d"; then
    test -d "$d"
    for f in "$d"/* "$d"/.[!.]* "$d"/..?*; do test ! -e "$f" && test ! -L "$f" || exit 31; done
  fi
done
for d in files/documents/* files/documents/.[!.]* files/documents/..?*; do
  if ! test -e "$d" && ! test -L "$d"; then continue; fi
  test -d "$d" && test ! -L "$d"
  id="$(basename "$d")"
  case "$id" in ????????) ;; *) exit 32;; esac
  case "$id" in *[!0123456789abcdef]*) exit 32;; esac
  for flag in vault.flag locked.meta pages.v1; do test ! -e "$d/$flag" && test ! -L "$d/$flag"; done
  test -f "$d/meta.txt" && test ! -L "$d/meta.txt" && test "$(wc -c < "$d/meta.txt")" -le 65536
  IFS= read -r name < "$d/meta.txt"
  case "$name" in 'atlas-qa-fixture'|'atlas-qa-fixture (edited)') ;; *) exit 33;; esac
  printf '%s|%s\n' "$id" "$name"
done
printf 'CROP_COPY_SCOPE_ONLY\n'
"""

def sha(data):
    return hashlib.sha256(data).hexdigest()

def shell(ctx, script):
    return ctx.adb("shell","run-as",PKG,"sh","-c",shlex.quote(script),check=True,timeout=15)

def inventory(ctx):
    rows=shell(ctx,INVENTORY).splitlines()
    need(2<=len(rows)<=3 and rows[-1]=="CROP_COPY_SCOPE_ONLY","Unexpected app-owned inventory")
    found={}
    for row in rows[:-1]:
        i,n=row.split("|")
        need(re.fullmatch(r"[a-f0-9]{8}",i) and n in (TITLE,COPY) and n not in found and i not in found.values(),
             "Beyond exact fixture records")
        found[n]=i
    return found

def file_info(ctx,path,optional=False):
    need(PATTERN.fullmatch(path),"Not the dedicated app-owned fixture member")
    dirs=path.split("/")
    guard="\n".join(f"test ! -L {'/'.join(dirs[:i])}" for i in range(2,len(dirs)+1))
    absent=f"if test ! -e {path}; then printf CROP_FIXTURE_ABSENT; exit 0; fi\n" if optional else ""
    cap=100_000 if path.endswith("/draft.txt") else 5_000_000
    script=(UID_CHECK+guard+"\n"+absent+f"test -f {path}\n"
            +f'n="$(wc -c < {path} | tr -d \'[:space:]\')"\n'
            +f'test "$n" -gt 0 && test "$n" -le {cap}\n'
            +f"printf '%s|' \"$n\"\nsha256sum {path} | cut -d' ' -f1\n")
    row=shell(ctx,script).strip()
    if optional and row=="CROP_FIXTURE_ABSENT": return None
    m=re.fullmatch(r"([1-9][0-9]{0,6})\|([a-f0-9]{64})",row)
    need(m and 0<int(m[1])<=cap,"Owned bounded source fingerprint missing")
    return int(m[1]),m[2]

def read_owned(ctx,path,expected=None):
    pair=file_info(ctx,path)
    if expected is not None: need(pair==expected,"Owned file changed before read")
    data=ctx.adb("exec-out","run-as",PKG,"cat",path,check=True,binary=True,timeout=20)
    need((len(data),sha(data))==pair,"Owned bytes changed during read")
    return data

def originals(ctx,i):
    return {s:file_info(ctx,f"files/documents/{i}/{s}") for s in ("scan.pdf",*NAMES)}

def jpeg_size(data):
    need(data[:2]==b"\xff\xd8" and data[-2:]==b"\xff\xd9","Actual complete owned JPEG required")
    i=2
    while i+4<len(data):
        need(data[i]==255,"Malformed owned JPEG segment")
        tag=data[i+1]
        seg=int.from_bytes(data[i+2:i+4],"big")
        need(2<=seg<=len(data)-i-2,"JPEG segment escaped input")
        if tag in (0xC0,0xC1,0xC2):
            y,x=struct.unpack(">HH",data[i+5:i+9])
            need(100<=min(x,y)<=max(x,y)<=6500,"Unexpected owned JPEG bounds")
            return x,y
        need(tag not in (0xD9,0xDA),"No JPEG dimensions")
        i+=2+seg
    raise AssertionError("No owned raster dimensions")

def draft(ctx,i,base):
    d=f"files/drafts/{i}"
    body=read_owned(ctx,f"{d}/draft.txt").decode("utf-8").splitlines()
    need(body[0]=="scanwhirl-draft-v1" and f"base={i}" in body and "changes=1" in body and "next=1" in body,
         "Not a single durable edit on the named base")
    rows=[q[2:].split("\t") for q in body if q.startswith("p=")]
    need(len(rows)==3 and all(len(r)==5 for r in rows),"Wrong durable draft page count")
    for k,(row,name) in enumerate(zip(rows,NAMES)):
        need(row[:3]==[name,base[name][1],"r_0.jpg" if k==1 else "-"],"Wrong changed slot, order, or underlying bytes")
    return read_owned(ctx,f"{d}/r_0.jpg")

def center(b):
    return tuple(round((b[i]+b[i+2])/2) for i in (0,1))

def pdf_proof(pdf,expected,specs,tmp,paper,pixels):
    need(pdf.startswith(b"%PDF-"),"Actual committed PDF required")
    env=dict(os.environ,LC_ALL="C")
    def pop(name,*args):
        result=subprocess.check_output(["/usr/bin/"+name,*map(str,args)],env=env,timeout=30)
        need(len(result)<90_000,"Unexpected PDF renderer output")
        return result.decode("utf-8")
    with tempfile.TemporaryDirectory(dir=tmp,prefix="fictional-ordinary-pages-") as temp:
        root=Path(temp); doc=root/"owned.pdf"; doc.write_bytes(pdf)
        info=pop("pdfinfo",doc)
        need(re.findall(r"(?m)^Pages:\s+(\d+)\s*$",info)==["3"] and
             re.findall(r"(?m)^Encrypted:\s+(\w+)",info)==["no"],"Not an ordinary three-page PDF")
        pop("pdfimages","-j","-f",1,"-l",3,doc,root/"image")
        emb=sorted(root.glob("image-*"))
        need([f.name for f in emb]==[f"image-{i:03}.jpg" for i in range(3)],"Expected 3 actual embedded JPEGs")
        for f,pair in zip(emb,expected):
            data=f.read_bytes()
            need((len(data),sha(data))==pair,"Actual embedded JPEG differs from intended ordered page")
        pop("pdftoppm","-f",1,"-l",3,"-r",120,"-png",doc,root/"paint")
        rendered=sorted(root.glob("paint-*.png"))
        need(len(rendered)==3,"PDF did not render all three pages")
        for f,spec in zip(rendered,specs):
            need(0<f.stat().st_size<=6_000_000,"Unexpected host raster size")
            rgba=pixels(f)
            need(paper.paper_matches(rgba,(0,0,*rgba[:2]),spec,12),"Missing ordered registered image content in real PDF")
    return True

def keyboard_window_state(dump):
    """Classify the visible IME window from physically reported Android inset frames."""
    pattern=(r"\b(?:type|mType)=ime[ \t]+(?:frame|mFrame)="
             r"\[(-?\d+),(-?\d+)\](?:\s*-\s*)?\[(-?\d+),(-?\d+)\]"
             r"[^\r\n]{0,150}?[ \t](?:visible|mVisible)=(true|false)\b")
    entries={(int(a),int(b),int(c),int(d),visible=="true") for a,b,c,d,visible in re.findall(pattern,dump)}
    if any(vis and c>a and d>b for a,b,c,d,vis in entries):
        return "visible"
    if entries and not any(q[4] for q in entries):
        return "hidden"
    return "unknown"

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "GITHUB_REPOSITORY":"cybium/ScanWhirl","GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,"LEG":"light"}.items())
         and re.fullmatch(r"emulator-\d+",e.get("ANDROID_SERIAL","")),"Exact disposable hosted route only")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"ordinary-crop-copy-native"
    out=lane/"raw"; out.mkdir()
    diag=lane/"diagnostics"; diag.mkdir()
    phase="host-and-apk"; checks={}; stages={}; frames={}; ctx=None; atlas=None
    try:
        bind=json.loads((lane/"one-stock.json").read_text())
        apk=Path(e["APK"]).resolve(strict=True)
        root=lane/"product"
        need(bind["product"]==PRODUCT and bind["proof"]==e["GITHUB_SHA"] and bind["helpers"]==HELPERS
             and bind["focused"]==FOCUSED and bind["focused_run"]==FOCUS_RUN and apk==lane/"app-debug.apk"
             and sha(apk.read_bytes())==bind["apk_sha256"] and Path(e["OUT"]).resolve()==out
             and subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
             "Detached product and installed test binary must match")
        sys.path[:0]=[str(root/"tools/e2e"),str(lane/"helpers"/"tools/muse_compress_measured")]
        import atlas,b_fixtures as fixture,b_paper_probe as p,b_tags_probe as guard
        import exercise as r4,compress_fixture as authored
        from compress_fixture_setup import isolate
        from uitool import _png_pixels
        ctx=atlas.JourneyContext("muse-ordinary-crop-copy")
        guard.PRODUCT=PRODUCT; guard.APK_SHA256=bind["apk_sha256"]
        guard.APK_BYTES=bind["apk_bytes"]; guard.STOCK_RUN=bind["focused_run"]
        guard.verified_environment(ctx,fixture.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(*PROFILE,DENSITY),"Wrong modern QA display")
        atlas.declare_core_states()

        def focused():
            dump=ctx.adb("shell","dumpsys","window","displays",check=True,timeout=10)
            lines=[s.strip() for s in dump.splitlines() if s.strip().startswith("mCurrentFocus=")]
            return atlas.top_screen(lines[0]) if len(lines)==1 else ("","")

        def scope(k):
            pkg,act=k
            return act if pkg==PKG and act in ("ShellActivityCyan","DocumentViewerActivity","PageViewerActivity") else (
                "other" if pkg else "unknown")

        def settle(act,find):
            end=time.monotonic()+38
            prior=None
            while time.monotonic()<end:
                q=ctx.hierarchy(force=True)
                resumed=atlas.top_screen(ctx.current_window()); focus=focused()
                n=None
                if q is not None and resumed==focus==(PKG,act):
                    try: n=find(q)
                    except AssertionError: pass
                a=stages.setdefault(phase,[])
                a.append({"resumed":scope(resumed),"focused":scope(focus),"hierarchy":q is not None,"owned_node":n is not None})
                del a[:-7]
                if n is not None:
                    hit=(resumed,focus,n.get("bounds"))
                    if prior==hit: return q,n
                    prior=hit
                else: prior=None
                ctx.sleep(.35)
            raise AssertionError("Expected owned focus and mounted control did not settle")

        def click(n):
            x,y=center(p.box(p.clickable(n)))
            ctx.adb("shell","input","tap",x,y,check=True,timeout=10)
            atlas.invalidate_hierarchy()

        def document(r,name,pending):
            p.one(r,"docName",text=name)
            need(any(n.get("text","").startswith("3 pages") for n in p.owned(r,"pageCount")),"Wrong named card/page count")
            d=p.one(r,"btnDraftSave",optional=True)
            need((d is not None)==pending,"Wrong ordinary draft status")
            return p.one(r,"pageList")

        def library(r,name,both=False):
            if both:
                p.one(r,"swDocName",text=TITLE);p.one(r,"swDocName",text=COPY)
            return p.ancestor(r,p.one(r,"swDocName",text=name))

        def open_document(name,pending,both=False):
            q,node=settle("ShellActivityCyan",lambda r:library(r,name,both))
            click(node)
            return settle("DocumentViewerActivity",lambda r:document(r,name,pending))

        def editor(r): return p.editor_frame(r,2,3)

        def edit_two(name,pending):
            _,tile=settle("DocumentViewerActivity",lambda r:p.one(document(r,name,pending),desc="Page 2 of 3"))
            click(tile)
            return settle("PageViewerActivity",editor)

        def frame(slug,act,find,spec=None,area=None):
            _,before=settle(act,find)
            ctx.sleep(.55)
            rec=ctx.capture("muse-ordinary-crop-copy",slug,["Library","Edit page 2","Crop","Save copy",slug])
            want=(PKG,act)
            need(rec.get("capture_status")=="ok" and rec.get("secure") is False and focused()==want
                 and atlas.top_screen(rec.get("window"))==want and atlas.top_screen(ctx.current_window())==want,
                 "No verified owned nonsecure capture")
            pair={}
            for ext in ("png","xml"):
                n=rec.get(ext,"")
                need(re.fullmatch(r"\d{3}-"+slug+r"\."+ext,n),"Unexpected native filename")
                f=out/n
                need(f.is_file() and not f.is_symlink() and f.resolve().parent==out and
                     0<f.stat().st_size<4_000_000,"Unsafe evidence")
                pair[ext]=f
            tree=ET.parse(pair["xml"]).getroot()
            need(tree.tag=="hierarchy" and tree.get("rotation")=="0","Not native portrait hierarchy")
            node=find(tree)
            need(p.box(node)==p.box(before),"The captured native control shifted")
            if spec is not None:
                rgba=_png_pixels(pair["png"])
                need(rgba[:2]==PROFILE and p.paper_matches(rgba,area or p.box(node),spec,12),"Wrong painted page")
            frames[slug]=tuple(pair.values())
            return node

        def cold_shell():
            ctx.adb("shell","am","force-stop",PKG,timeout=25,check=True)
            ctx.adb("shell","am","start","-W","-f","0x10008000","-n",atlas.SHELL,timeout=35,check=True)
            atlas.invalidate_hierarchy()

        phase="launch-own-light-library"
        need(ctx.launch(),"Ordinary Library could not start")
        _,mode,action=r4.settled_library(ctx,atlas)
        if mode=="Dark":
            click(action);r4.settled_library(ctx,atlas,expected="Light")
        def prefs_phase(name):
            nonlocal phase
            phase=name
        isolate(ctx,atlas,prefs_phase)
        phase="pin-public-fictional-seed"
        data=authored.pdf_bytes(fixture.TITLES[0])
        need(len(data)==1876 and sha(data)==FIXTURE_SHA and atlas.FIXTURE_PDF==TITLE+".pdf",
             "Wrong previously validated fictional PDF")
        need(tuple(fixture.REMOTES)==("/sdcard/Download","/sdcard/Android/data/com.scanwhirl.app.test/files/m07_fixtures"),
             "Unexpected fixture provider paths")
        seed=lane/atlas.FIXTURE_PDF
        with seed.open("xb") as f:f.write(data)
        for remote in fixture.REMOTES:
            ctx.adb("shell","mkdir","-p",remote,check=True,timeout=12)
            fixture.Fixtures._put(ctx,seed,remote)
        phase="stock-named-pdf-import"
        need(ctx.import_fixture(),"Existing real Create PDF import did not complete")
        phase="owned-ordinary-library-record"
        open_document(TITLE,False)
        checks["named_ordinary_three_page_viewer"]=True
        ids=inventory(ctx)
        need(set(ids)=={TITLE},"Expected sole named ordinary source")
        original_id=ids[TITLE]
        phase="original-fingerprints"
        original=originals(ctx,original_id)
        checks["original_pdf_sha256"]=original["scan.pdf"][1]
        checks["original_jpg_sha256"]=[original[n][1] for n in NAMES]
        a=f"files/documents/{original_id}"
        original_pdf=read_owned(ctx,f"{a}/scan.pdf",original["scan.pdf"])
        source_b=read_owned(ctx,f"{a}/page_001.jpg",original["page_001.jpg"])
        ow,oh=jpeg_size(source_b)
        need(abs(ow/oh-800/1080)<.007 and len({original[n][1] for n in NAMES})==3
             and file_info(ctx,f"files/drafts/{original_id}/draft.txt",optional=True) is None,
             "Wrong raster fixture or an existing draft")
        specs=tuple(authored.PAGES)
        phase="host-render-original-ordered-pages"
        pdf_proof(original_pdf,[original[n] for n in NAMES],specs,lane,p,_png_pixels)
        checks["original_pdf_rendered_order_1_2_3"]=True

        phase="real-editor-page-two"
        edit_two(TITLE,False)
        frame("original-page-two","PageViewerActivity",editor,specs[1])
        checks["real_editor_page_two_painted_before_crop"]=True
        phase="real-inboard-crop"
        _,node=settle("PageViewerActivity",lambda r:p.one(p.one(r,"pageDock"),desc="Crop"))
        click(node)
        def crop(q):
            v=p.crop_frame(q)
            p.clickable(p.one(q,"btnCancelCrop",text="Cancel"))
            return v
        _,v=settle("PageViewerActivity",crop)
        tl,br=(p.box(p.one(v,desc=s)) for s in ("Top-left corner","Bottom-right corner"))
        x,y=center(tl); xx,yy=center(br)
        area=(x,y,xx,yy)
        need((xx-x)/(yy-y)>.70 and (xx-x)/(yy-y)<.78 and min(br[2]-br[0],br[3]-br[1])>=125
             and xx<=1080-round(30*DENSITY),"No mounted inboard crop case")
        z=(round(x+.82*(xx-x)),round(y+.66*(yy-y)))
        ctx.adb("shell","input","touchscreen","swipe",xx,yy,*z,720,check=True,timeout=12)
        atlas.invalidate_hierarchy()
        retained=authored.Paper(800,1080,(specs[1].marks[0],))
        def moved(q):
            n=crop(q)
            c=center(p.box(p.one(n,desc="Bottom-right corner")))
            need(p.box(p.one(n,desc="Top-left corner"))==tl and abs(c[0]-z[0])<=10 and abs(c[1]-z[1])<=10,
                 "Intended bottom-right grip did not move with opposite fixed")
            return n
        frame("frame-before-apply","PageViewerActivity",moved,retained,area)
        checks["real_bottom_right_then_apply_target"]=z
        phase="apply-and-pin-single-draft"
        q,_=settle("PageViewerActivity",moved)
        click(p.one(q,"btnApplyCrop",text="Apply crop"))
        settle("PageViewerActivity",editor)
        new=draft(ctx,original_id,original)
        w,h=jpeg_size(new)
        need(abs(w/ow-.82)<=.027 and abs(h/oh-.66)<=.027 and originals(ctx,original_id)==original
             and inventory(ctx)==ids,"Apply did not merely crop the intended draft slot")
        rendered_crop=authored.Paper(800*w/ow,1080*h/oh,(specs[1].marks[0],))
        checks["only_page_2_draft_jpeg"]={"dimensions":[w,h],"sha256":sha(new),"bytes":len(new)}

        phase="cold-reopen-same-draft"
        q,_=settle("PageViewerActivity",editor)
        click(p.one(q,"btnClose"))
        settle("DocumentViewerActivity",lambda r:document(r,TITLE,True))
        cold_shell()
        open_document(TITLE,True)
        need(inventory(ctx)==ids and originals(ctx,original_id)==original and draft(ctx,original_id,original)==new,
             "Cold Library and resumed draft identities did not match")
        edit_two(TITLE,True)
        frame("cold-draft-page-two","PageViewerActivity",editor,rendered_crop)
        checks["same_page_two_after_cold_reentry"]=True
        q,_=settle("PageViewerActivity",editor)
        click(p.one(q,"btnClose"))
        settle("DocumentViewerActivity",lambda r:document(r,TITLE,True))

        phase="real-save-copy-name-and-control"
        def save_copy(q):
            document(q,TITLE,True)
            return p.one(q,"btnDraftSave",text="Save copy")
        _,save=settle("DocumentViewerActivity",save_copy)
        click(save)
        def in_sheet(box,sheet,min_height):
            return sheet[0]<=box[0]<box[2]<=sheet[2] and sheet[1]<=box[1]<box[3]<=sheet[3] and box[3]-box[1]>=min_height

        def sheet_geometry(q):
            title=p.one(q,"swSheetTitle",optional=True)
            field=p.one(q,"swSheetInput",optional=True)
            save=p.one(q,"swSheetPrimary",optional=True)
            sheet=p.one(q,"swSheetRoot",optional=True)
            measures={"title_is_exact":title is not None and title.get("text")=="Save as new copy",
                      "input_present":field is not None,"prefill_is_exact":field is not None and field.get("text")==COPY,
                      "save_present":save is not None and save.get("text")=="Save",
                      "save_enabled":save is not None and save.get("enabled")=="true",
                      "save_clickable":save is not None and save.get("clickable")=="true"}
            def maybe(n):
                if n is None: return None
                try: return p.box(n)
                except AssertionError: return None
            field_box,save_box,sheet_box=(maybe(x) for x in (field,save,sheet))
            measures.update({"name_bounds_px":field_box,"save_bounds_px":save_box,"sheet_bounds_px":sheet_box})
            measures["controls_within_sheet"]=(all(x is not None for x in (field_box,save_box,sheet_box))
                 and in_sheet(field_box,sheet_box,math.floor(48*DENSITY))
                 and in_sheet(save_box,sheet_box,math.floor(56*DENSITY)) and field_box[3]<=save_box[1])
            history=checks.setdefault("last_name_sheet_measurements",[])
            history.append(measures)
            del history[:-5]
            return save,measures

        def window_keyboard():
            dump=ctx.adb("shell","dumpsys","window","displays",check=True,timeout=10)
            window=keyboard_window_state(dump)
            manager=ctx.adb("shell","dumpsys","input_method",check=True,timeout=10)
            v=set(re.findall(r"(?m)^[ \t]*mInputShown[ \t]*[:=][ \t]*(true|false)\b",manager))
            declared="visible" if v=={"true"} else "hidden" if v=={"false"} else "unknown"
            history=checks.setdefault("last_observed_ime_states",[])
            history.append({"window":window,"manager":declared})
            del history[:-6]
            return window if declared==window else "unknown"

        def known_name(q):
            _,s=sheet_geometry(q)
            need(s["title_is_exact"] and s["prefill_is_exact"],"The owned prefilled copy-name sheet is not positively identified")
            return p.one(q,"swSheetInput",text=COPY)

        settle("DocumentViewerActivity",known_name)
        phase="observe-copy-name-keyboard"
        keyboard="unknown"
        for _ in range(4):
            observed=window_keyboard()
            if observed!="unknown" and keyboard==observed: break
            keyboard=observed
            ctx.sleep(.35)
        else:
            keyboard="unknown"
        checks["copy_name_ime_before_any_hide"]=keyboard
        if keyboard=="visible":
            settle("DocumentViewerActivity",known_name)
            need(window_keyboard()=="visible","Keyboard state changed before the one Back")
            ctx.adb("shell","input","keyevent","KEYCODE_BACK",check=True,timeout=10)
            atlas.invalidate_hierarchy()
            checks["one_checked_keyboard_hide_sent"]=True
        elif keyboard!="hidden":
            raise AssertionError("No authenticated physical IME visibility; no Back or Save sent")

        def unobscured_save(q):
            save,s=sheet_geometry(q)
            need(all(s[k] for k in ("title_is_exact","prefill_is_exact","save_present","save_enabled",
                                      "save_clickable","controls_within_sheet")),"Exact full name/Save sheet not settled")
            need(window_keyboard()=="hidden","Physical IME window still visible or unresolved")
            return p.clickable(save)

        phase="verify-unobscured-prefilled-save"
        frame("save-copy-name","DocumentViewerActivity",unobscured_save)
        _,save=settle("DocumentViewerActivity",unobscured_save)
        need(window_keyboard()=="hidden","Keyboard visibility changed before the single Save action")
        click(save)
        phase="separate-saved-copy-in-library"
        frame("separate-library-copy","ShellActivityCyan",lambda r:library(r,COPY,True))
        after=inventory(ctx)
        need(set(after)=={TITLE,COPY} and after[TITLE]==original_id and after[COPY]!=original_id,
             "Not a distinct saved record and original")
        copy_id=after[COPY]

        phase="verify-original-and-exact-copy-pages"
        saved=originals(ctx,copy_id)
        need(originals(ctx,original_id)==original and saved["scan.pdf"]!=original["scan.pdf"]
             and [saved[n] for n in NAMES]==[original[NAMES[0]],(len(new),sha(new)),original[NAMES[2]]]
             and file_info(ctx,f"files/drafts/{original_id}/draft.txt",optional=True) is None,
             "Original or neighboring copy bytes changed, or draft not finalized")
        checks["original_pdf_and_all_original_jpgs_unchanged"]=True
        checks["copy_neighbors_byte_identical_and_crop_only_page_2"]=True
        checks["separate_saved_pdf"]={"sha256":saved["scan.pdf"][1],"bytes":saved["scan.pdf"][0]}

        phase="host-render-actual-committed-copy"
        committed=read_owned(ctx,f"files/documents/{copy_id}/scan.pdf",saved["scan.pdf"])
        pdf_proof(committed,[saved[n] for n in NAMES],(specs[0],rendered_crop,specs[2]),lane,p,_png_pixels)
        checks["committed_pdf_rendered_and_embeds_intended_order_1_2_3"]=True
        phase="open-distinct-committed-middle-page"
        open_document(COPY,False,True)
        edit_two(COPY,False)
        frame("copy-page-two","PageViewerActivity",editor,rendered_crop)
        checks["actual_committed_copy_reopened_to_its_cropped_second_page"]=True

        phase="verified-restricted-native-evidence"
        need(set(frames)==ASSETS and not atlas.CAPTURE_FAILURES and not atlas.ERRORS and atlas.collect_crashes()==0
             and all(n.get("app")=="Pixel Launcher" for n in atlas.ANRS) and sha(apk.read_bytes())==bind["apk_sha256"],
             "Unclean or incomplete exact trial")
        pending=lane/"pending"; pending.mkdir()
        hashes={}
        for pair in frames.values():
            for f in pair:
                data=f.read_bytes(); h=sha(data)
                need(f.name not in hashes,"Duplicate evidence member")
                with (pending/f.name).open("xb") as w:w.write(data)
                need(sha((pending/f.name).read_bytes())==h,"Raw evidence changed")
                hashes[f.name]=h
        with (pending/"manifest.json").open("x",encoding="utf-8") as out_manifest:
            json.dump({"status":"PASS","merge_evidence":False,"binding":bind,"helper_parent":HELPERS,
                       "run":int(e["GITHUB_RUN_ID"]),"attempt":int(e["GITHUB_RUN_ATTEMPT"]),
                       "profile":[*PROFILE,DENSITY],"authored_pdf_sha256":FIXTURE_SHA,"observations":checks,
                       "no_insert_share_replace_trash_or_external_save":True,"png_xml_sha256":hashes},
                      out_manifest,indent=2)
        pending.rename(lane/"verified")
        print("Real ordinary Crop Apply, cold page-2 draft and separate reopened three-page PDF passed",flush=True)
        return 0
    except Exception as ex:
        import traceback
        position=traceback.extract_tb(ex.__traceback__)
        known_names={"witness.py","atlas.py","compress_fixture_setup.py","b_fixtures.py","b_paper_probe.py","exercise.py"}
        health={}
        if ctx is not None and atlas is not None:
            health["launcher_dialogs_observed"]=sum(q.get("app")=="Pixel Launcher" for q in atlas.ANRS)
            try:
                raw=ctx.adb("shell","logcat","-d","-b","crash","-v","brief","-t","300",check=True,timeout=10)
                health["qa_package_marker_records"]=min(len(re.findall(r"\bProcess:\s*"+re.escape(PKG)+r"(?=,|:|\s|$)",raw)),50)
            except Exception: health["qa_package_marker_records"]=None
        d={"status":"HOLD","phase":phase,"error_class":type(ex).__name__,"proved_before_hold":checks,
           "known_transition_samples":stages,"device_diagnostic_counts":health,
           "test_locations":[[Path(t.filename).name,t.name,t.lineno] for t in position if Path(t.filename).name in known_names][-6:]}
        (diag/"bounded-stage.json").write_text(json.dumps(d,indent=2))
        print("EXACT ORDINARY CROP COPY HELD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())