"""Native TestBuild only: both inboard Crop corners and Cancel on a staged fictional photo."""
import hashlib, json, math, os, re, subprocess, time
from pathlib import Path
from xml.etree import ElementTree as ET

from prepare import HERE, HELPERS, PRODUCT, FOCUSED, FOCUS_RUN, REF, need

PKG="com.scanwhirl.app.test"
PROFILE=(1080,2400)
D=2.625
ASSETS={"before","aperture","left-drag","right-drag","cancel-restored"}
HANDLE_NAMES=("Top-left corner","Top-right corner","Bottom-right corner","Bottom-left corner",
              "Top edge","Right edge","Bottom edge","Left edge")
SOURCE=((40,120,200),(200,90,60))


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def fixture_colour(accent,x,y):
    r,g,b=accent
    return ((r+40*int((x//40+y//40)%2==0))%256,(g+y//12)%256,(b+x//12)%256)

def center(b):
    return (b[0]+b[2])/2, (b[1]+b[3])/2

def gesture_edges(dump):
    """Read only visible Android-15 systemGestures frames, not navigation preferences."""
    pat=(r"\b(?:type|mType)=systemGestures[ \t]+(?:frame|mFrame)="
         r"\[(-?\d+),(-?\d+)\](?:\s*-\s*)?\[(-?\d+),(-?\d+)\]"
         r"[^\r\n]{0,150}?[ \t](?:visible|mVisible)=true\b")
    bounds={tuple(map(int,m)) for m in re.findall(pat,dump)}
    w,h=PROFILE
    left={r for l,t,r,b in bounds if l==0 and 0<r<=w/5 and t==0 and b==h}
    right={w-l for l,t,r,b in bounds if r==w and 0<w-l<=w/5 and t==0 and b==h}
    return [max(left),max(right)] if left and right else None

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "GITHUB_REPOSITORY":"cybium/ScanWhirl","GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,"LEG":"light"}.items())
         and re.fullmatch(r"emulator-\d+",e.get("ANDROID_SERIAL","")),"Exact disposable hosted route only")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"crop-gutter-native"
    out=lane/"raw"; out.mkdir()
    diag=lane/"diagnostics"; diag.mkdir()
    phase="host-and-apk"
    checks={}
    frames={}
    stages={}
    ctx=None
    atlas=None
    try:
        bind=json.loads((lane/"one-stock.json").read_text())
        apk=Path(e["APK"]).resolve(strict=True)
        root=lane/"product"
        need(bind["product"]==PRODUCT and bind["proof"]==e["GITHUB_SHA"] and bind["focused"]==FOCUSED and bind["focused_run"]==FOCUS_RUN and bind["helpers"]==HELPERS
             and apk==lane/"app-debug.apk" and sha(apk)==bind["apk_sha256"] and Path(e["OUT"]).resolve()==out
             and subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
             "Detached product and installed test binary must match")
        import sys
        sys.path[:0]=[str(root/"tools/e2e"),str(lane/"helpers"/"tools/muse_compress_measured")]
        import atlas,b_fixtures,b_paper_probe as p,b_tags_probe as guard
        import exercise as r4
        from journeys import scan_review
        from uitool import _png_pixels
        ctx=atlas.JourneyContext("muse-crop-gutter-native")
        guard.PRODUCT=PRODUCT; guard.APK_SHA256=bind["apk_sha256"]
        guard.APK_BYTES=bind["apk_bytes"]; guard.STOCK_RUN=bind["focused_run"]
        guard.verified_environment(ctx,b_fixtures.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(*PROFILE,D),"Wrong observed display")
        atlas.declare_core_states()

        def owner(act):
            return atlas.top_screen(ctx.current_window())==(PKG,act)

        def focused():
            dump=ctx.adb("shell","dumpsys","window","displays",check=True,timeout=10)
            lines=[x.strip() for x in dump.splitlines() if x.strip().startswith("mCurrentFocus=")]
            return atlas.top_screen(lines[0]) if len(lines)==1 else ("","")

        def scope(component):
            package,activity=component
            if package==PKG and activity in ("ScanReviewActivity","PageViewerActivity","ShellActivityCyan"):
                return activity
            return "other" if package else "unknown"

        def settle(act,f):
            end=time.monotonic()+32
            samples=stages.setdefault(phase,[])
            before=None
            while time.monotonic()<end:
                wanted=(PKG,act)
                # A fresh hierarchy can dismiss an actual framework wait dialog. Do not
                # touch the app until the subsequently observed top and focus agree twice.
                q=ctx.hierarchy(force=True)
                resumed=atlas.top_screen(ctx.current_window())
                focus=focused()
                eligible=q is not None and resumed==wanted and focus==wanted
                captured=None
                if eligible:
                    try:
                        captured=f(q)
                    except AssertionError:
                        pass
                last={"resumed":scope(resumed),"focused":scope(focus),"hierarchy":q is not None,
                      "owned_expected_node":captured is not None}
                samples.append(last)
                del samples[:-7]
                if captured is not None:
                    rect=captured.get("bounds")
                    key=(resumed,focus,rect)
                    if before==key: return q,captured
                    before=key
                else:
                    before=None
                ctx.sleep(.42)
            raise AssertionError("Owned focused activity and mounted control did not settle twice")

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
            rec=ctx.capture("muse-crop-gutter-native",slug,["Create","Photos","Review","Crop",slug])
            need(rec.get("capture_status")=="ok" and rec.get("secure") is False and owner("PageViewerActivity")
                 and focused()==(PKG,"PageViewerActivity")
                 and atlas.top_screen(rec.get("window"))==(PKG,"PageViewerActivity"),"No verified own focused nonsecure frame")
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
        def review_focus(r):
            p.one(r,"saveDock")
            return p.clickable(p.one(r,"focusImage",desc="Page 1 of 1. Opens full screen to zoom and crop."))
        q,n=settle("ScanReviewActivity",review_focus)
        x,y=(round(t) for t in center(p.box(n)))
        checks["requested_focus_tap_px"]=[x,y]
        ctx.adb("shell","input","tap",x,y,check=True,timeout=10)
        atlas.invalidate_hierarchy()
        checks["one_focus_tap_command_returned_success"]=True
        settle("PageViewerActivity",editor)
        checks["one_page_editor"]=True
        phase="same-native-checkerboard"
        before,raw=captures("before",editor)
        hits=[index for index,spec in enumerate(specs) if p.paper_matches(raw,p.box(before),spec)]
        need(len(hits)==1,"No unambiguous painted synthetic checkerboard")
        spec=specs[hits[0]]
        checks["fictional_colour_family"]=("blue","rust")[hits[0]]
        before_pixel_signature=p.fingerprint(raw,p.box(before),spec)
        phase="crop-aperture-and-handles"
        q,n=settle("PageViewerActivity",lambda r:p.one(p.one(r,"pageDock"),desc="Crop"))
        tap(q,n)
        node,image=captures("aperture",crop)
        region=p.box(node)
        frame=graph(node)
        left,top=center(frame[HANDLE_NAMES[0]])
        right,bottom=center(frame[HANDLE_NAMES[2]])
        area=(round(left),round(top),round(right),round(bottom))
        need(region[0]==0 and region[2]==PROFILE[0] and right-left>=280*D
             and abs((right-left)/(bottom-top)-4/3)<.012
             and p.paper_matches(image,area,spec),"No verified full-page staged aperture")
        minimum=math.ceil(48*D)-1
        for b in frame.values():
            need(region[0]<=b[0]<b[2]<=region[2] and region[1]<=b[1]<b[3]<=region[3]
                 and min(b[2]-b[0],b[3]-b[1])>=minimum,"A native handle is clipped")
        checks["handle_bounds_px"]=frame
        checks["painted_aperture_px"]=area
        d=ctx.adb("shell","dumpsys","window","displays",check=True,timeout=15)
        observed_edges=gesture_edges(d)
        checks["system_gesture_side_bands_px"]=observed_edges
        if observed_edges is not None:
            need(left>=observed_edges[0]+6*D and (PROFILE[0]-right)>=observed_edges[1]+6*D,
                 "Shown corner center does not clear observed gesture band")
        width,height=right-left,bottom-top

        def drag(handle,counter,z,start_frame,slug,previous_image,inside):
            a=tuple(round(v) for v in center(start_frame[handle]))
            need(24*D-1<=a[0]<=PROFILE[0]-24*D+1 and region[1]<a[1]<region[3]
                 and region[0]<z[0]<region[2] and region[1]<z[1]<region[3],"Not a real inboard corner start")
            memo={"from_px":a,"to_px":z,"handle":handle}
            checks[slug]=memo
            ctx.adb("shell","input","touchscreen","swipe",*a,*z,720,check=True,timeout=12)
            memo["touch_command_returned_success"]=True
            ctx.sleep(.4)
            if owner("PageViewerActivity"):
                q=ctx.hierarchy(force=True)
                memo["hierarchy_present_after_touch"]=q is not None
                got=p.one(q,"cropView",optional=True) if q is not None else None
                memo["crop_overlay_present_after_touch"]=got is not None
                if got is not None:
                    memo["immediate_bounds"]=graph(got)
            else:
                memo["page_viewer_still_resumed"]=False

            def moved(q):
                n=crop(q)
                actual=graph(n)
                x,y=center(actual[handle])
                need(p.box(n)==region and abs(x-z[0])<=10 and abs(y-z[1])<=10
                     and actual[counter]==start_frame[counter],"Moved corner did not settle with opposite fixed")
                return n
            n,raw=captures(slug,moved)
            need(p.paper_matches(raw,area,spec),"Wrong foreground paper after drag")
            need(sum(p.rgb_at(previous_image,*inside))-sum(p.rgb_at(raw,*inside))>80,
                 "Expected visible dimming did not happen")
            memo["moved_and_dimmed_with_opposite_fixed"]=True
            return n,raw,moved

        phase="real-left-corner-drag"
        one,jpeg,wait_left=drag(HANDLE_NAMES[0],HANDLE_NAMES[2],
            (round(left+.12*width),round(top+.10*height)),frame,"left-drag",image,
            (left+.06*width,top+.05*height))
        phase="real-right-corner-drag"
        two,final,moved=drag(HANDLE_NAMES[2],HANDLE_NAMES[0],
            (round(right-.11*width),round(bottom-.10*height)),graph(one),"right-drag",jpeg,
            (right-.06*width,bottom-.05*height))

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
        print("Real inboard Crop gestures on both sides and same sampled paper after Cancel",flush=True)
        return 0
    except Exception as ex:
        # Class plus the line of the bounded test that refused; no dynamic external text or pixels.
        import traceback
        traces=traceback.extract_tb(ex.__traceback__)
        health={}
        if ctx is not None and atlas is not None:
            health["launcher_dialogs_observed"]=sum(q.get("app")=="Pixel Launcher" for q in atlas.ANRS)
            health["app_dialogs_observed"]=sum(q.get("app") in ("ScanWhirl",PKG) for q in atlas.ANRS)
            quoted=re.escape(PKG)
            # Inspect only the disposable instance. Persist bounded counts, not raw logs.
            for kind,args,pattern in (
                    ("test_app_crash_buffer_records",("logcat","-d","-b","crash","-v","brief","-t","300"),
                     rf"\bProcess:\s*{quoted}(?=,|:|\s|$)"),
                    ("test_app_crash_event_records",("logcat","-d","-b","events","-v","brief","-t","600"),
                     rf"(?m)^.*\bam_crash\b[^\r\n]*{quoted}(?=,|:|\s|$)"),
                    ("test_app_anr_event_records",("logcat","-d","-b","events","-v","brief","-t","600"),
                     rf"(?m)^.*\bam_anr\b[^\r\n]*{quoted}(?=,|:|\s|$)"),
            ):
                try:
                    buf=ctx.adb("shell",*args,check=True,timeout=10)
                    health[kind]=min(len(re.findall(pattern,buf)),50)
                except Exception:
                    health[kind]=None
        sealed={"status":"HOLD","phase":phase,"error_class":type(ex).__name__,
                "test_locations":[[Path(t.filename).name,t.name,t.lineno] for t in traces if Path(t.filename).name
                    in {"witness.py","scan_review.py","atlas.py","b_paper_probe.py","exercise.py"}][-5:],
                "proved_before_hold":checks,"known_transition_samples":stages,"device_diagnostic_counts":health}
        (diag/"bounded-stage.json").write_text(json.dumps(sealed,indent=2))
        print("EXACT STAGED CROP HELD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())