"""One test-only native Crop drag and Cancel using the exact stock staged-photo route."""
import hashlib, json, math, os, re, subprocess, time
from pathlib import Path
from xml.etree import ElementTree as ET

from prepare import HERE, HELPERS, PRODUCT, REF, need

PKG="com.scanwhirl.app.test"
PROFILE=(1080,2400)
D=2.625
ASSETS={"before","full-width","corner-moved","cancel-restored"}
HANDLE_NAMES=("Top-left corner","Top-right corner","Bottom-right corner","Bottom-left corner",
              "Top edge","Right edge","Bottom edge","Left edge")
SOURCE=((40,120,200),(200,90,60))
CHECKPOINTS=("stock-launch","stock-fixtures","stock-one-photo-review","open-real-staged-editor",
             "same-native-checkerboard","crop-ready-and-width-fill","real-inboard-corner-drag",
             "cancel-back-to-same-paper","verified-raw-evidence")

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def fixture_colour(accent,x,y):
    r,g,b=accent
    return ((r+40*int((x//40+y//40)%2==0))%256,(g+y//12)%256,(b+x//12)%256)

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "GITHUB_REPOSITORY":"cybium/ScanWhirl","GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,"LEG":"light"}.items())
         and re.fullmatch(r"emulator-\d+",e.get("ANDROID_SERIAL","")),"Exact disposable hosted route only")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"staged-crop-edge-proof"
    out=lane/"raw"; out.mkdir()
    diag=lane/"diagnostics"; diag.mkdir()
    phase="host-and-apk"
    checks={}
    frames={}
    ctx=None
    try:
        bind=json.loads((lane/"one-stock.json").read_text())
        apk=Path(e["APK"]).resolve(strict=True)
        root=lane/"product"
        need(bind["product"]==PRODUCT and bind["proof"]==e["GITHUB_SHA"] and bind["stock"]==51384528882
             and apk==lane/"app-debug.apk" and sha(apk)==bind["apk_sha256"] and Path(e["OUT"]).resolve()==out
             and subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
             "Detached product and installed test binary must match")
        import sys
        sys.path[:0]=[str(root/"tools/e2e"),str(HERE.parent/"muse_compress_measured")]
        import atlas,b_fixtures,b_paper_probe as p,b_tags_probe as guard
        import exercise as r4
        from journeys import scan_review
        from uitool import _png_pixels
        ctx=atlas.JourneyContext("muse-staged-crop-edge")
        guard.PRODUCT=PRODUCT; guard.APK_SHA256=bind["apk_sha256"]
        guard.APK_BYTES=bind["apk_bytes"]; guard.STOCK_RUN=bind["stock"]
        guard.verified_environment(ctx,b_fixtures.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(*PROFILE,D),"Wrong observed display")
        atlas.declare_core_states()

        def owner(act):
            return atlas.top_screen(ctx.current_window())==(PKG,act)

        def settle(act,f):
            end=time.monotonic()+16
            while time.monotonic()<end:
                if owner(act):
                    q=ctx.hierarchy(force=True)
                    if q is not None:
                        try: return q,f(q)
                        except AssertionError: pass
                ctx.sleep(.28)
            raise AssertionError("Owned visible node did not settle")

        def tap(q,n):
            need(ctx.tap_node(q,p.clickable(n)),"Actual complete target not tapped")

        def editor(q):
            p.one(q,"pageDock")
            need(p.one(q,"cropOverlay",optional=True) is None,"Crop still overlays editor")
            return p.one(q,"pageImage",desc="Page 1 of 1")

        def crop(q):
            host=p.crop_frame(q)
            p.clickable(p.one(q,"btnCancelCrop",text="Cancel"))
            need(p.one(q,"pageDock",optional=True) is None,"Underlying editor dock is exposed")
            return host

        def captures(slug,check):
            _,before=settle("PageViewerActivity",check)
            ctx.sleep(.6)
            rec=ctx.capture("muse-staged-crop-edge",slug,["Create","Photos","Review","Crop",slug])
            need(rec.get("capture_status")=="ok" and rec.get("secure") is False and owner("PageViewerActivity")
                 and atlas.top_screen(rec.get("window"))==(PKG,"PageViewerActivity"),"No verified own nonsecure frame")
            pair={}
            for ext in ("png","xml"):
                name=rec.get(ext,"")
                need(re.fullmatch(r"\d{3}-"+slug+r"\."+ext,name),"Unexpected raw name")
                f=out/name
                need(f.is_file() and not f.is_symlink() and f.resolve().parent==out and
                     0<f.stat().st_size<4_000_000,"Raw artifact escaped allowed placement")
                pair[ext]=f
            q=ET.parse(pair["xml"]).getroot()
            need(q.tag=="hierarchy" and q.get("rotation")=="0","No portrait native XML")
            n=check(q)
            need(p.box(n)==p.box(before),"Viewport changed around frame")
            rgb=_png_pixels(pair["png"])
            need(rgb[:2]==PROFILE,"Nonexact native raster profile")
            frames[slug]=tuple(pair.values())
            return n,rgb

        positions=((180,140),(220,180),(300,220),(340,260),(420,300),(460,340))
        specs=[p.Paper(640,480,tuple((x,y,fixture_colour(a,x,y)) for x,y in positions)) for a in SOURCE]
        def graph(n):
            return {desc:p.box(p.one(n,desc=desc)) for desc in HANDLE_NAMES}

        phase="stock-launch"
        need(ctx.launch(),"Stock Library not launched")
        q,mode,action=r4.settled_library(ctx,atlas)
        if mode=="Dark":
            tap(q,action); r4.settled_library(ctx,atlas,expected="Light")
        phase="stock-fixtures"
        need(atlas.seed(),"Stock synthetic fixtures unavailable")
        phase="stock-one-photo-review"
        scan_review._open_review(ctx)
        q,n=settle("ScanReviewActivity",lambda r:p.one(r,"focusImage"))
        p.one(q,"saveDock")
        checks["real_stock_one_photo_review"]=True
        phase="open-real-staged-editor"
        tap(q,n)
        settle("PageViewerActivity",editor)
        checks["one_page_editor"]=True
        phase="same-native-checkerboard"
        before,raw=captures("before",editor)
        hits=[index for index,spec in enumerate(specs) if p.paper_matches(raw,p.box(before),spec)]
        need(len(hits)==1,"No unambiguous painted synthetic checkerboard")
        spec=specs[hits[0]]
        checks["fictional_colour_family"]=("blue","rust")[hits[0]]
        before_pixel_signature=p.fingerprint(raw,p.box(before),spec)
        phase="crop-ready-and-width-fill"
        q,n=settle("PageViewerActivity",lambda r:p.one(p.one(r,"pageDock"),desc="Crop"))
        tap(q,n)
        node,image=captures("full-width",crop)
        region=p.box(node)
        x,y,s=p.fit(region,spec)
        frame=graph(node)
        l,t,r,b=frame[HANDLE_NAMES[0]]
        need(p.paper_matches(image,region,spec) and abs(x-region[0])<.1 and
             abs(spec.width*s-(region[2]-region[0]))<.1 and l==region[0] and 40<=r-l<126
             and 124<=b-t<=127 and abs((t+b)/2-y)<2.5,"Not the real full-width edge case")
        checks["edge_target_visible_px"]=[r-l,b-t]
        phase="real-inboard-corner-drag"
        a=(round(x+21*D),round(y+3*D))
        z=(round(x+spec.width*s*.12),round(y+spec.height*s*.10))
        need(l<=a[0]<r and t<=a[1]<b and math.hypot(a[0]-x,a[1]-y)<24*D
             and region[0]<=z[0]<region[2] and region[1]<=z[1]<region[3],"Not the actual inboard corner hit zone")
        checks["requested_touch_start_end_px"]=[a,z]
        ctx.adb("shell","input","touchscreen","swipe",*a,*z,720,check=True,timeout=12)
        checks["touch_command_returned_success"]=True
        ctx.sleep(.45)
        if owner("PageViewerActivity"):
            q=ctx.hierarchy(force=True)
            checks["after_touch_owned_crop_overlay"]=q is not None and p.one(q,"cropView",optional=True) is not None
            if checks["after_touch_owned_crop_overlay"]:
                now=graph(p.one(q,"cropView"))
                checks["after_touch_top_left_and_bottom_right_px"]=[now[HANDLE_NAMES[0]],now[HANDLE_NAMES[2]]]
        else:
            checks["after_touch_owned_page_viewer"]=False

        def moved(q):
            n=crop(q); current=graph(n)
            a,b,c,d=current[HANDLE_NAMES[0]]
            need(p.box(n)==region and abs((a+c)/2-z[0])<=10 and abs((b+d)/2-z[1])<=10
                 and current[HANDLE_NAMES[2]]==frame[HANDLE_NAMES[2]],"No motion of intended corner with BR fixed")
            return n

        new,actual=captures("corner-moved",moved)
        need(p.paper_matches(actual,p.box(new),spec),"Wrong rendered paper inside the revised aperture")
        # A point far from the original frame border and before the new TL must dim visibly.
        control=(x+spec.width*s*.06,y+spec.height*s*.05)
        original_colour=p.rgb_at(image,*control)
        clipped_colour=p.rgb_at(actual,*control)
        need(sum(original_colour)-sum(clipped_colour)>80,"No observed dimming of the trimmed region")
        checks["corner_moved_fixed_opposite_and_native_dimming"]=True

        phase="cancel-back-to-same-paper"
        q,_=settle("PageViewerActivity",moved)
        tap(q,p.one(q,"btnCancelCrop",text="Cancel"))
        back,raster=captures("cancel-restored",editor)
        need(p.box(back)==p.box(before) and p.paper_matches(raster,p.box(back),spec)
             and p.fingerprint(raster,p.box(back),spec)==before_pixel_signature,
             "Cancel did not restore the same sampled native paper")
        checks["cancel_same_viewport_and_painted_samples"]=True

        phase="verified-raw-evidence"
        need(set(frames)==ASSETS and not atlas.CAPTURE_FAILURES and not atlas.ERRORS and atlas.collect_crashes()==0
             and all(n.get("app")=="Pixel Launcher" for n in atlas.ANRS) and sha(apk)==bind["apk_sha256"],
             "Unclean or incomplete exact trial")
        pend=lane/"pending"; pend.mkdir()
        hashes={}
        for pair in frames.values():
            for f in pair:
                content=f.read_bytes(); h=hashlib.sha256(content).hexdigest()
                need(f.name not in hashes,"Duplicate evidence")
                with (pend/f.name).open("xb") as w: w.write(content)
                need(sha(pend/f.name)==h,"Raw image content changed")
                hashes[f.name]=h
        with (pend/"manifest.json").open("x",encoding="utf-8") as w:
            json.dump({"status":"PASS","merge_evidence":False,"binding":bind,"helper_parent":HELPERS,
                       "run":int(e["GITHUB_RUN_ID"]),"attempt":int(e["GITHUB_RUN_ATTEMPT"]),
                       "profile":[*PROFILE,D],"observations":checks,"no_apply_save_or_persist_claim":True,
                       "png_xml_sha256":hashes},w,indent=2)
        pend.rename(lane/"verified")
        print("Real staged Crop edge gesture and exact same sampled paper after Cancel",flush=True)
        return 0
    except Exception as ex:
        # Class plus the line of the bounded test that refused; no dynamic external text or pixels.
        import traceback
        traces=traceback.extract_tb(ex.__traceback__)
        sealed={"status":"HOLD","phase":phase,"error_class":type(ex).__name__,
                "test_locations":[[Path(t.filename).name,t.name,t.lineno] for t in traces if Path(t.filename).name
                    in {"witness.py","scan_review.py","atlas.py","b_paper_probe.py","exercise.py"}][-5:],
                "proved_before_hold":checks}
        (diag/"bounded-stage.json").write_text(json.dumps(sealed,indent=2))
        print("EXACT STAGED CROP HELD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())