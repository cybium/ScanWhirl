"""Exact hosted modern Crop witness. No Insert, picker photos, Save copy, or Share."""
import hashlib, json, math, os, re, shlex, struct, subprocess, sys, time
from pathlib import Path
from xml.etree import ElementTree as ET

from prepare import HERE, HELPERS, PRODUCT, REF, need

TITLE = "atlas-qa-fixture-paper"
PKG = "com.scanwhirl.app.test"
D = 2.625
ASSET = re.compile(r"[0-9]{3}-[a-z0-9-]+\.(png|xml)")
HANDLES = ("Top-left corner","Top-right corner","Bottom-right corner","Bottom-left corner",
           "Top edge","Right edge","Bottom edge","Left edge")
EXPECTED = {"open-decoded-edge","moved-before-cancel","canceled-original-page",
            "applied-to-page-two","reopened-page-two-draft"}

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def jpeg_size(jpg):
    need(jpg[:2]==b"\xff\xd8" and jpg[-2:]==b"\xff\xd9","Not the owned complete JPEG")
    i=2
    while i+4<len(jpg):
        need(jpg[i]==255,"Malformed owned JPEG segment")
        mark=jpg[i+1]
        size=int.from_bytes(jpg[i+2:i+4],"big")
        need(2<=size<=len(jpg)-i-2,"JPEG segment escaped input")
        if mark in (0xC0,0xC1,0xC2):
            h,w=struct.unpack(">HH",jpg[i+5:i+9])
            need(min(w,h)>=100 and max(w,h)<=6500,"Unexpected raster dimensions")
            return w,h
        need(mark not in (0xD9,0xDA),"Could not read raster dimensions")
        i+=2+size
    raise AssertionError("No owned JPEG raster dimensions")

def app_file(ctx, name, *, optional=False, cap=5_000_000):
    need(re.fullmatch(r"files/(documents/[a-f0-9]{8}/page_00[012]\.jpg|drafts/[a-f0-9]{8}/(?:draft\.txt|r_0\.jpg))",name),
         "Outside the named fictional upload/draft")
    args=["set -eu",
          'case "$(pwd -P)" in /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;; *) exit 29;; esac',
          'test "$(id -u)" -ge 10000',
          *[f"test ! -L {'/'.join(name.split('/')[:i])}" for i in range(1,len(name.split('/'))+1)]]
    if optional:
        args.append(f"if test ! -e {name}; then printf 'NO_FIXTURE_DRAFT'; exit 0; fi")
    args.extend([f"test -f {name}",f'test "$(wc -c < {name})" -le {cap}',f"cat {name}"])
    data=ctx.adb("exec-out","run-as",PKG,"sh","-c",shlex.quote("; ".join(args)),
                 timeout=20,binary=True,check=True)
    if optional and data==b"NO_FIXTURE_DRAFT":
        return None
    need(0<len(data)<=cap,"Owned synthetic file unavailable")
    return data

def base_pages(ctx,folder):
    return tuple(app_file(ctx,f"files/documents/{folder}/page_{i:03}.jpg") for i in range(3))

def check_draft(ctx,folder,base):
    d=f"files/drafts/{folder}"
    text=app_file(ctx,f"{d}/draft.txt",cap=100_000).decode("utf-8").splitlines()
    need(text[0]=="scanwhirl-draft-v1" and f"base={folder}" in text and "changes=1" in text,
         "Not a single durable edit over the named base")
    rows=[q[2:].split("\t") for q in text if q.startswith("p=")]
    need(len(rows)==3 and all(len(r)==5 for r in rows),"Wrong durable draft page count")
    for i,(row,jpg) in enumerate(zip(rows,base)):
        need(row[:3]==[f"page_{i:03}.jpg",hashlib.sha256(jpg).hexdigest(),"r_0.jpg" if i==1 else "-"],
             "The draft changed a neighbor or did not keep source order")
    return app_file(ctx,f"{d}/r_0.jpg")

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "GITHUB_REPOSITORY":"cybium/ScanWhirl","GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,"LEG":"light"}.items())
         and re.fullmatch(r"emulator-[0-9]+",e.get("ANDROID_SERIAL","")),"Not exact hosted Crop")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"crop-edge-proof"
    root=lane/"product"
    out=lane/"raw"
    ready=lane/"verified"
    diag=lane/"diagnostics"
    out.mkdir(); diag.mkdir()
    phase="host-and-apk"
    results={}
    captures={}
    try:
        bind=json.loads((lane/"one-stock.json").read_text())
        apk=Path(e["APK"]).resolve(strict=True)
        need(bind["product"]==PRODUCT and bind["proof"]==e["GITHUB_SHA"] and bind["stock"]==51384528882
             and apk==lane/"app-debug.apk" and digest(apk)==bind["apk_sha256"]
             and Path(e["OUT"]).resolve()==out and
             subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
             "Detached product or binary mismatch")
        sys.path[:0]=[str(root/"tools/e2e"),str(HERE.parent/"muse_compress_measured")]
        # The previous proof helpers are immutable at the checked proof parent.
        import atlas, b_fixtures as fixture, b_paper_probe as paper
        import b_tags_probe as env_guard, compress_measured_probe as previous
        import exercise as r4, compress_fixture as pages
        from compress_fixture_setup import isolate
        from uitool import _png_pixels

        ctx=atlas.JourneyContext("muse-crop-edge")
        env_guard.PRODUCT=PRODUCT; env_guard.APK_SHA256=bind["apk_sha256"]
        env_guard.APK_BYTES=bind["apk_bytes"]; env_guard.STOCK_RUN=bind["stock"]
        env_guard.verified_environment(ctx,fixture.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,D),"Wrong actual Crop profile")
        atlas.declare_core_states()

        def wait(act, check):
            owner=(PKG,act)
            end=time.monotonic()+21
            while time.monotonic()<end:
                if atlas.top_screen(ctx.current_window())==owner:
                    q=ctx.hierarchy(force=True)
                    if q is not None:
                        try:
                            return q,check(q)
                        except AssertionError:
                            pass
                ctx.sleep(.25)
            raise AssertionError(f"Expected bounded owned {act} view")

        def tap(root,node):
            need(ctx.tap_node(root,paper.clickable(node)),"Owned 48dp target not activated")

        def document(r,draft):
            paper.one(r,"docName",text=TITLE)
            need(any(n.get("text","").startswith("3 pages") for n in paper.owned(r,"pageCount")),
                 "Named ordinary document is not populated")
            action=paper.one(r,"btnDraftSave",optional=True)
            need(bool(action is not None)==draft,"Unexpected draft state")
            return paper.one(r,"pageList")

        def open_existing(draft):
            q,n=wait("ShellActivityCyan",lambda r:paper.ancestor(r,paper.one(r,"swDocName",text=TITLE)))
            tap(q,n)
            wait("DocumentViewerActivity",lambda r:document(r,draft))

        def open_slot_two(draft):
            q,n=wait("DocumentViewerActivity",lambda r:paper.one(document(r,draft),desc="Page 2 of 3"))
            tap(q,n)
            wait("PageViewerActivity",lambda r:paper.editor_frame(r,2,3))

        def crop_view(r):
            c=paper.crop_frame(r)
            need(paper.one(r,"pageDock",optional=True) is None,"Crop and editor docks overlap")
            paper.clickable(paper.one(r,"btnCancelCrop",text="Cancel"))
            return c

        def open_crop():
            q,n=wait("PageViewerActivity",lambda r:paper.one(paper.one(r,"pageDock"),desc="Crop"))
            tap(q,n)
            return wait("PageViewerActivity",crop_view)

        def frame(slug,check,spec,alternatives=()):
            owner=(PKG,"PageViewerActivity")
            _,before=wait(owner[1],check)
            ctx.sleep(.65)
            rec=ctx.capture("muse-crop-edge",slug,["Library","Edit page 2","Crop",slug])
            need(rec.get("capture_status")=="ok" and rec.get("secure") is False
                 and atlas.top_screen(rec.get("window"))==owner and atlas.top_screen(ctx.current_window())==owner,
                 "No own nonsecure native capture")
            pair={}
            for ext in ("png","xml"):
                name=rec.get(ext,"")
                need(ASSET.fullmatch(name) and name.endswith("-"+slug+"."+ext),"Unbound evidence path")
                p=out/name
                need(p.is_file() and not p.is_symlink() and p.resolve().parent==out
                     and 0<p.stat().st_size<4_000_000,"Unsafe or incomplete evidence")
                pair[ext]=p
            ui=ET.parse(pair["xml"]).getroot()
            need(ui.tag=="hierarchy" and ui.get("rotation")=="0","Not normal native hierarchy")
            actual=check(ui)
            b=paper.box(actual)
            need(paper.box(before)==b,"Controlled preview moved during capture")
            rgba=_png_pixels(pair["png"])
            need(rgba[:2]==(1080,2400) and paper.paper_matches(rgba,b,spec,12)
                 and not any(paper.paper_matches(rgba,b,other,12) for other in alternatives),"Wrong actual painted paper")
            captures[slug]=tuple(pair.values())
            return actual,rgba

        def boxes(n):
            return {label:paper.box(paper.one(n,desc=label)) for label in HANDLES}

        def geometries(n, spec):
            b=paper.box(n); x,y,s=paper.fit(b,spec)
            need(x==b[0] and abs((b[2]-b[0])-spec.width*s)<.1,"Not genuine width-filling paper")
            v=boxes(n); l,t,r,bt=v[HANDLES[0]]
            need(l==b[0] and 48<=r-l<126 and 124<=bt-t<=127 and abs((t+bt)/2-y)<2.5
                 and v[HANDLES[2]][2]==b[2],"Not the witnessed native clipped edge geometry")
            return b,(x,y,s),v

        def drag(n,spec,v):
            b,g,previous_boxes=geometries(n,spec)
            need(v==previous_boxes,"Unexpected Free frame before drag")
            x,y,s=g
            a=(round(x+21*D),round(y+3*D))
            z=(round(x+spec.width*s*.10),round(y+spec.height*s*.16))
            l,t,r,bt=v[HANDLES[0]]
            # Single actual inboard touch, not a slop claim across the missing half or a keyboard nudge.
            need(l<=a[0]<r and t<=a[1]<bt and math.hypot(a[0]-x,a[1]-y)<24*D
                 and b[0]<=z[0]<b[2] and b[1]<=z[1]<b[3],"Coordinates violate the recorded target")
            ctx.adb("shell","input","touchscreen","swipe",*a,*z,720,check=True,timeout=12)
            ctx.sleep(.4)
            def moved(q):
                c=crop_view(q)
                w=boxes(c)
                l,t,r,bt=w[HANDLES[0]]
                need(paper.box(c)==b and abs((l+r)/2-z[0])<=10 and abs((t+bt)/2-z[1])<=10
                     and w[HANDLES[2]]==v[HANDLES[2]],"Touch did not move just the intended corner")
                return c
            wait("PageViewerActivity",moved)
            return a,z,moved

        phase="launch-and-isolate"
        need(ctx.launch(),"Ordinary Library could not start")
        q,mode,action=r4.settled_library(ctx,atlas)
        if mode=="Dark":
            tap(q,action)
            r4.settled_library(ctx,atlas,expected="Light")
        def scope_step(label):
            nonlocal phase
            phase=label
        isolate(ctx,atlas,scope_step)
        phase="import-and-pin-exact-fiction"
        r4.stage_one(ctx,lane,fixture,pages)
        original=previous.inventory(ctx)
        need(set(original)=={TITLE},"Unexpected Library")
        folder,pdf_bytes,pdf_sha=original[TITLE]
        base=base_pages(ctx,folder)
        base_size=jpeg_size(base[1])
        specs=tuple(pages.PAGES)
        spec=specs[1]
        need(abs(base_size[0]/base_size[1]-spec.width/spec.height)<.007 and len(set(base))==3,
             "Synthetic source aspect or unique ordering changed")
        manifest_path=f"files/drafts/{folder}/draft.txt"
        need(app_file(ctx,manifest_path,optional=True,cap=100_000) is None,"Import already has a draft")
        def editor(r): return paper.editor_frame(r,2,3)
        phase="open-page-two"
        open_existing(False); open_slot_two(False)
        results["opened_three_page_owned_fixture"]=True
        phase="open-decoded-edge"
        _,c=open_crop()
        live,rgba=frame("open-decoded-edge",crop_view,spec,(specs[0],specs[2]))
        b,g,v=geometries(live,spec)
        need(boxes(c)==v,"Crop geometry unsettled")
        results["route_and_full_width_raster"]=True
        results["top_left_virtual_visible_px"]=[v[HANDLES[0]][2]-v[HANDLES[0]][0],v[HANDLES[0]][3]-v[HANDLES[0]][1]]
        phase="first-real-edge-drag"
        start,stop,moved=drag(live,spec,v)
        frame("moved-before-cancel",moved,spec,(specs[0],specs[2]))
        results["single_inboard_touch_moved_top_left_fixed_bottom_right"]={"start_px":start,"end_px":stop}
        phase="cancel-original-unchanged"
        q,_=wait("PageViewerActivity",moved)
        tap(q,paper.one(q,"btnCancelCrop",text="Cancel"))
        frame("canceled-original-page",editor,spec,(specs[0],specs[2]))
        need(previous.inventory(ctx)==original and base_pages(ctx,folder)==base
             and app_file(ctx,manifest_path,optional=True,cap=100_000) is None,"Cancel changed original or created draft")
        results["cancel_left_original_pdf_all_page_files_and_no_draft"]=True
        phase="second-real-edge-drag"
        q,c=open_crop()
        b,g,u=geometries(c,spec)
        need(u==v,"Reopened Crop did not reset to original frame")
        _,_,moved=drag(c,spec,v)
        phase="apply-one-page"
        q,_=wait("PageViewerActivity",moved)
        tap(q,paper.one(q,"btnApplyCrop",text="Apply crop"))
        wait("PageViewerActivity",editor)
        replacement=check_draft(ctx,folder,base)
        w,h=jpeg_size(replacement); ow,oh=base_size
        need(abs(w/ow-.90)<=.025 and abs(h/oh-.84)<=.025 and replacement!=base[1],"Wrong saved crop geometry")
        crop_spec=paper.Paper(720,907,tuple((x-80,y-173,rgb) for x,y,rgb in spec.marks))
        frame("applied-to-page-two",editor,crop_spec)
        results["apply_written_draft_jpeg_px"]=[w,h]
        phase="reopen-same-durable-draft"
        q,_=wait("PageViewerActivity",editor)
        # The existing independent witness verifies the editor's mounted Back by ID.
        tap(q,paper.one(q,"btnClose"))
        wait("DocumentViewerActivity",lambda r:document(r,True))
        # Ordinary draft Back offers save/discard/keep editing, not a return that
        # keeps a draft. Reopen from an actual cold test-app launch without touching
        # those choices to witness on-disk recovery instead of an in-memory view.
        ctx.adb("shell","am","force-stop",PKG,timeout=25,check=True)
        ctx.adb("shell","am","start","-W","-f","0x10008000","-n",atlas.SHELL,timeout=35,check=True)
        open_existing(True); open_slot_two(True)
        frame("reopened-page-two-draft",editor,crop_spec)
        need(check_draft(ctx,folder,base)==replacement and previous.inventory(ctx)==original
             and base_pages(ctx,folder)==base,"Reopened draft or committed original changed")
        results["same_page_two_draft_after_reopen_original_pdf_and_all_three_images_unchanged"]=True

        phase="accept-five-raw-pairs"
        need(not atlas.CAPTURE_FAILURES and not atlas.ERRORS and atlas.collect_crashes()==0 and
             all(n.get("app")=="Pixel Launcher" for n in atlas.ANRS)
             and digest(apk)==bind["apk_sha256"] and set(captures)==EXPECTED,
             "Unclean capture or incomplete exact test")
        staging=lane/"pending"; staging.mkdir()
        hashes={}
        for pair in captures.values():
            for f in pair:
                content=f.read_bytes(); h=hashlib.sha256(content).hexdigest()
                need(f.name not in hashes,"Duplicate evidence name")
                with (staging/f.name).open("xb") as w: w.write(content)
                need(digest(staging/f.name)==h,"Not unchanged capture")
                hashes[f.name]=h
        with (staging/"manifest.json").open("x",encoding="utf-8") as dest:
            json.dump({"status":"PASS","merge_evidence":False,"binding":bind,"helper_parent":HELPERS,
                       "run":int(e["GITHUB_RUN_ID"]),"attempt":int(e["GITHUB_RUN_ATTEMPT"]),"actual_profile":[1080,2400,D],
                       "source_pdf":{"bytes":pdf_bytes,"sha256":pdf_sha},"results":results,
                       "no_insert_save_copy_or_share":True,"png_xml_sha256":hashes},dest,indent=2)
        staging.rename(ready)
        print("Real edge drag, Cancel and same-page durable draft passed; no PDF copy created",flush=True)
        return 0
    except Exception as ex:
        safe_notes={"status":"HOLD","phase":phase,"error_class":type(ex).__name__,"proved_before_hold":results}
        (diag/"bounded-stage.json").write_text(json.dumps(safe_notes,indent=2))
        print(f"EXACT CROP WITNESS HELD {phase} {type(ex).__name__}",flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())