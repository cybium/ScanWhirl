"""Observe the stock APK's real fresh-process Resume. Never asserts stock is fixed."""
import importlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import struct
import sys
import time
from xml.etree import ElementTree as ET

from prepare import APK_SHA, APK_SIZE, ART, HELPER_SHA, HOME, REF, REPO, RUN, STOCK, digest, require

APP="com.scanwhirl.app.test"
SHELL=(APP,"ShellActivityCyan")
REVIEW=(APP,"ScanReviewActivity")
EDIT=(APP,"PageViewerActivity")
PICKER=("com.google.android.providers.media.module","PhotoPickerGetContentActivity")
W,H,DPI=1080,2400,420
STATES={"new-review-page-one","new-review-page-two","edited-page-two-before-exit",
        "real-resume-offer","first-review-after-relaunch","same-two-pages-after-probe"}
FIXTURES={
    "stock-blue":("atlas-photo-1.png",(40,120,200),10956,"b6fd25e8e1037824dfdd48395ae5a7b4e4738aeba28de2f42302da1c67e54eec"),
    "stock-rust":("atlas-photo-2.png",(200,90,60),10861,"e332c35a05a4b1d6ecc892dd562e0cba2a283e663dc5d6c6b639633cc2a83093"),
}
BOX=re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")

def bounds(n):
    m=BOX.fullmatch(n.get("bounds",""))
    require(m is not None,"Unknown bounds")
    x,t,r,b=map(int,m.groups())
    require(0<=x<r<=W and 0<=t<b<=H,"Bounds outside the portrait input surface")
    return x,t,r,b

def same_node(q,package,rid,text=None):
    ns=[n for n in q.iter("node") if n.get("package")==package
        and n.get("resource-id")==package+":id/"+rid and (text is None or n.get("text")==text)]
    require(len(ns)==1,"missing-or-duplicate:"+rid)
    return ns[0]

def whole(n,dp=48):
    x,t,r,b=bounds(n)
    require(n.get("enabled")==n.get("clickable")=="true" and min(r-x,b-t)>=int(dp*2.625),"incomplete-action")
    return n

def main():
    e=os.environ
    require(sys.platform=="linux" and all(e.get(k)==v for k,v in {
        "GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"Linux",
        "GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,
        "LEG":"light","API_LEVEL":"35"}.items()) and re.fullmatch(r"emulator-\d+",e.get("ANDROID_SERIAL","")),
        "Not the exact isolated hosted scope")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"new-import-resume"
    raw=lane/"raw";raw.mkdir()
    held=lane/"held";held.mkdir()
    phase="binding"
    observations={}
    frames={}
    try:
        pins=json.loads((lane/"binding.json").read_text("utf-8"))
        apk=Path(e["APK"]).resolve(strict=True)
        helper=lane/"pinned_witness_helpers.py"
        require(pins.get("stock")==STOCK and pins.get("stock_run")==RUN and pins.get("stock_artifact")==ART
                and pins.get("proof")==e["GITHUB_SHA"] and pins.get("apk_sha256")==APK_SHA
                and apk==lane/"app-debug.apk" and Path(e["OUT"]).resolve()==raw
                and apk.stat().st_size==APK_SIZE and digest(apk.read_bytes())==APK_SHA
                and helper.stat().st_size==20973 and digest(helper.read_bytes())==HELPER_SHA,
                "Wrong exact proof resources")
        sys.path[:0]=[str(HOME/"tools/e2e"),str(lane)]
        import atlas
        p=importlib.import_module("pinned_witness_helpers")
        ctx=atlas.JourneyContext("new-import-resume")
        require(ctx.adb("shell","getprop","ro.kernel.qemu",check=True)=="1"
                and ctx.adb("shell","getprop","ro.build.version.sdk",check=True)=="35",
                "Not exact disposable API 35")
        atlas.device_size_and_density()
        require((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(W,H,2.625),"Wrong modern portrait profile")
        require(ctx.adb("shell","pm","list","packages",APP,check=True)=="package:"+APP,"Unexpected package")
        paths=ctx.adb("shell","pm","path",APP,check=True,timeout=10).splitlines()
        require(len(paths)==1 and re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~=+-]+/base\.apk",paths[0])
                and ("/"+APP+"-") in paths[0],"Not exact installed test package")
        require(digest(ctx.adb("exec-out","cat",paths[0][8:],binary=True,check=True,timeout=35))==APK_SHA,
                "Installed package differs")
        ctx.adb("shell","logcat","-c",check=True,timeout=10)

        boot_facts={}
        restart_facts={}
        bootstrap_open=True

        def owner_class(pair):
            if pair==SHELL:return "app-library"
            if pair==REVIEW:return "app-review"
            if pair==EDIT:return "app-editor"
            if pair==PICKER:return "exact-photo-picker"
            if pair[0]==APP:return "app-other"
            if pair[0] in ("com.google.android.apps.nexuslauncher","com.android.launcher3"):return "launcher"
            if pair[0] in ("android","com.android.systemui","com.google.android.permissioncontroller"):return "system"
            return "unknown" if pair==("", "") else "unrelated"

        def owned(owner):
            try:
                data=ctx.adb("shell","dumpsys","activity","activities",timeout=14,check=True)
                resumes=[i for i in data.splitlines() if any(k in i for k in
                         ("mResumedActivity","topResumedActivity","ResumedActivity:"))]
                resumed=atlas.top_screen(resumes[0]) if resumes else ("","")
                resumed_probe="read"
            except Exception:
                resumes=[];resumed=("","");resumed_probe="unavailable"
            try:
                w=ctx.adb("shell","dumpsys","window","displays",timeout=12,check=True)
                raw_focus=[i.strip() for i in w.splitlines() if i.strip().startswith("mCurrentFocus=")]
                focus=[atlas.top_screen(i) for i in raw_focus if not i.endswith("=null")]
                focused_app=[owner_class(atlas.top_screen(i)) for i in w.splitlines()
                             if i.strip().startswith("mFocusedApp=")][:3]
                window_probe="read"
            except Exception:
                raw_focus=[];focus=[];focused_app=[];window_probe="unavailable"
            accepted=(resumed==owner and window_probe=="read" and focus==[owner])
            stage=(boot_facts if phase=="settled-light" else
                   restart_facts if phase in ("actual-fresh-process-and-resume","first-return-before-any-page-tap") else None)
            if stage is not None:
                events=stage.setdefault("owner_samples",[])
                item={"wanted":owner_class(owner),"first_resumed":owner_class(resumed),
                      "observed_shell_resumed":any(atlas.top_screen(i)==SHELL for i in resumes),
                      "resumed_lines":min(4,len(resumes)),
                      "focus":[owner_class(v) for v in focus[:3]],
                      "focus_lines":min(4,len(raw_focus)),"focused_app":focused_app,
                      "window_probe":window_probe,"resumed_probe":resumed_probe,"exact_owner":accepted}
                stage["sample_count"]=min(999,stage.get("sample_count",0)+1)
                if not events or item!=events[-1]:
                    events.append(item)
                    del events[:-8]
            return accepted

        def wait(owner,predicate,seconds=25,*,stock_bootstrap=False):
            require(not stock_bootstrap or (bootstrap_open and phase=="settled-light" and owner==SHELL),
                    "Stock bootstrap is forbidden once fixture work begins")
            finish=time.monotonic()+seconds
            reason="owned-window-not-settled"
            while time.monotonic()<finish:
                # The proven stock flow polls hierarchy from the first launch. This runs its OS
                # readiness handlers even when a system window currently owns focus. It does
                # not dismiss any app sheet; only exact-owned real controls can be accepted.
                if stock_bootstrap:
                    q=ctx.hierarchy(force=True)
                    elements=set(n.get("resource-id") for n in q.iter("node") if n.get("package")==APP) if q is not None else set()
                    boot_facts["hierarchy"]={"available":q is not None,
                        "app_library":APP+":id/swNavLibrary" in elements,
                        "app_search":APP+":id/swHomeSearch" in elements,
                        "owned_modal":APP+":id/swSheetRoot" in elements,
                        "stock_launcher_anr_seen":any(item.get("app")=="Pixel Launcher" for item in atlas.ANRS)}
                else:
                    q=ctx.hierarchy(force=True) if owned(owner) else None
                if q is not None and owned(owner):
                    try:return q,predicate(q)
                    except AssertionError as ex:
                        note=str(ex)
                        reason=note if re.fullmatch(r"[A-Za-z0-9:_ -]{1,120}",note) else "bounded-predicate-held"
                ctx.sleep(.25)
            raise AssertionError(reason)

        def tap(owner,q,n,dp=48):
            require(owned(owner) and ctx.tap_node(q,whole(n,dp)),"No actual safely bound target")

        def capture_candidate(owner,slug,predicate):
            wait(owner,predicate)
            r=ctx.capture("new-import-resume",slug,["Fictional Android proof",slug],
                          "User action sequence; no PDF submitted or saved")
            require(r["capture_status"]=="ok" and not r["secure"] and
                    atlas.top_screen(r["window"])==owner and owned(owner) and r["screen_size"]==[W,H],
                    "No exact unmodified native capture")
            files={}
            for ext in ("png","xml"):
                name=r[ext]
                require(re.fullmatch(r"\d{3}-"+re.escape(slug)+r"\."+ext,name),"Unknown capture member")
                path=raw/name
                require(path.is_file() and not path.is_symlink() and 0<path.stat().st_size<=4_000_000,"Unsafe evidence file")
                files[ext]=path
            q=ET.parse(files["xml"]).getroot()
            require(q.get("rotation")=="0","Not settled portrait")
            v=predicate(q)
            data=files["png"].read_bytes()
            require(data[:8]==b"\x89PNG\r\n\x1a\n" and struct.unpack("!II",data[16:24])==(W,H),"Wrong raw frame")
            return q,v,files

        def keep(owner,slug,predicate,painted=None):
            why=None
            for i in range(3):
                q,v,files=capture_candidate(owner,slug,predicate)
                try:
                    if painted is not None:painted(v,files["png"])
                except AssertionError as ex:
                    why=ex;ctx.sleep(.6);continue
                for ext,f in files.items():frames[f.name]=digest(f.read_bytes())
                return q,v,files["png"]
            raise AssertionError("Selected staged image did not settle") from why

        def paper(path,rect):
            return p.pixels(p.load_png(path,"light"),p.fit(rect,4/3))

        def own_disk(script):
            require(len(script)<2500,"Unbounded private QA query")
            return ctx.adb("shell","run-as",APP,"sh","-c",shlex.quote(script),check=True,timeout=15)

        EMPTY='''set -eu
for root in files/documents files/digital_documents_v1; do
  for d in "$root"/*; do test ! -e "$d"; done
done
'''
        def no_library_copy():
            require(own_disk(EMPTY+'echo no-committed-library-entry\n')=="no-committed-library-entry",
                    "Nonempty committed Library")

        def draft(expected_filter=None):
            script=EMPTY+'''set -- files/pending_scans/pending_*
test "$#" = 1
d="$1"
test -d "$d"
test ! -L "$d"
test "$(stat -c %u "$d")" = "$(id -u)"
set -- "$d"/*.jpg
test "$#" = 2
test "$1" = "$d/page_001.jpg"
test "$2" = "$d/page_002.jpg"
for p in "$@"; do
  test -f "$p"; test ! -L "$p"; test "$(stat -c %u "$p")" = "$(id -u)"
  sha256sum "$p" | cut -d ' ' -f1
done
'''
            if expected_filter:
                script+='''s="$d/review_state.json"; f="$d/filters.txt"
test -f "$s"; test ! -L "$s"; test "$(wc -c < "$s")" -le 4096
test -f "$f"; test ! -L "$f"; test "$(wc -c < "$f")" -le 256
grep -qx 'page_002.jpg=grey' "$f"
test "$(grep -c '^page_002.jpg=' "$f")" = 1
echo state-and-grey
'''
            result=own_disk(script).splitlines()
            require(len(result)==(3 if expected_filter else 2)
                    and all(re.fullmatch(r"[a-f0-9]{64}",f) for f in result[:2])
                    and result[0]!=result[1]
                    and (not expected_filter or result[-1]=="state-and-grey"),"Wrong owned ordered staging snapshot")
            return result[:2]

        def launch_shell_exact(stage):
            launched=ctx.adb("shell","am","start","-W","-f","0x10008000","-n",atlas.SHELL,
                             check=True,timeout=40)
            tokens=re.findall(r"(?m)^Status:\s*(ok|timeout)\s*$",launched)
            stage["am_start_status"]=tokens[0] if len(tokens)==1 else "unreported"
            try:
                stage["app_process_present_on_launch"]=bool(re.fullmatch(r"\d{1,7}",
                    ctx.adb("shell","pidof",APP,timeout=10)))
            except Exception:
                stage["app_process_present_on_launch"]="unavailable"
            atlas.invalidate_hierarchy()

        phase="settled-light"
        observations["startup_owner"]=boot_facts
        no_library_copy()
        # The stock force-stop before its first Library launch is safe only here:
        # the test profile is fresh and both durable and legacy pending roots are empty.
        require(own_disk(EMPTY+'''for d in files/pending_scans/pending_* cache/pending_*; do test ! -e "$d"; done
echo empty-drafts
''')=="empty-drafts",
                "Unexpected preexisting draft; do not start test")
        ctx.adb("shell","am","force-stop",APP,check=True,timeout=15)
        launch_shell_exact(boot_facts)
        def theme(q):
            p.item(q,"swHomeSearch")
            p.item(q,"swNavLibrary")
            require(p.item(q,"swSheetRoot",optional=True) is None,"Unexpected startup sheet")
            n=[i for i in p.nodes(q) if (i.get("content-desc") or "").lower()
                in ("switch to dark theme","switch to light theme")]
            require(len(n)==1,"No unique owned theme switch")
            return whole(n[0])
        q,n=wait(SHELL,theme,seconds=40,stock_bootstrap=True)
        if n.get("content-desc").lower()=="switch to light theme":
            tap(SHELL,q,n)
        def ready(q):
            n=theme(q)
            require(n.get("content-desc").lower()=="switch to dark theme","Light did not settle")
            return n
        for i in range(4):
            wait(SHELL,ready,seconds=25,stock_bootstrap=True)
            r=ctx.capture("startup","exact-light-"+str(i),["Fictional Library startup"])
            if (r["capture_status"]=="ok" and not r["secure"] and owned(SHELL) and
                    (r["screenshot"].get("mean") or 0)>=atlas.LIGHT_MIN_MEAN):
                break
            ctx.sleep(.75)
        else:raise AssertionError("Light startup did not settle at stock 128 threshold")
        observations["stock_light_threshold"]=atlas.LIGHT_MIN_MEAN
        bootstrap_open=False

        phase="exact-external-fixtures"
        ctx.adb("shell","mkdir","-p","/sdcard/Pictures",check=True,timeout=12)
        for expected,(name,accent,size,fp) in FIXTURES.items():
            f=lane/name
            require(not f.exists(),"Fixture already exists")
            data=atlas.write_fictional_png(f,640,480,accent)
            require(len(data)==size and digest(data)==fp,"Stock synthetic photo bytes changed")
            rem="/sdcard/Pictures/"+name
            require(ctx.adb("shell","test","!","-e",rem,check=True,timeout=10)=="","Refuse overwriting fixture")
            ctx.adb("push",str(f),rem,check=True,timeout=20)
            require(ctx.adb("shell","sha256sum",rem,check=True,timeout=10).split()==[fp,rem],"Photo bytes changed on emulator")
            ctx.adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d",
                    "file://"+rem,check=True,timeout=12)
        observations["fixture_input_png_hashes"]={k:v[-1] for k,v in FIXTURES.items()}

        phase="owned-two-photo-picker"
        q,n=wait(SHELL,lambda q:whole(p.item(q,"swNavScan")))
        tap(SHELL,q,n)
        q,n=wait(SHELL,lambda q:whole(p.item(q,"swCreatePhotos")))
        tap(SHELL,q,n)

        def tiles(q):
            tree=same_node(q,PICKER[0],"picker_tab_recyclerview")
            candidates=[]
            for n in tree.iter("node"):
                if n.get("package")!=PICKER[0] or n.get("clickable")!="true":continue
                thumbs=[b for b in n.iter("node") if b.get("resource-id")==PICKER[0]+":id/icon_thumbnail"]
                if len(thumbs)==1 and n.get("selected") in ("true","false"):
                    candidates.append((whole(n),bounds(thumbs[0])))
            require(len(candidates)==2,"Need exactly two real picker photo tiles")
            return candidates
        q,found=wait(PICKER,tiles,seconds=25)
        probe=ctx.capture("picker-private","two-fixtures-before-selection",["Fictional picker; private selector probe"])
        require(probe["capture_status"]=="ok" and not probe["secure"] and owned(PICKER)
                and atlas.top_screen(probe["window"])==PICKER,"No authentic picker pixels")
        q=ET.parse(raw/probe["xml"]).getroot()
        r=p.load_png(raw/probe["png"],"light")
        positions={p.family(p.pixels(r,b)):bounds(n) for n,b in tiles(q)}
        require(set(positions)==set(FIXTURES),"Did not see both actual stock finder images")
        for family in ("stock-blue","stock-rust"):
            target=positions[family]
            def unpicked(q):
                nodes=[n for n,_ in tiles(q) if bounds(n)==target and n.get("selected")=="false"]
                require(len(nodes)==1,"Ambiguous picker fixture selection")
                return nodes[0]
            q,n=wait(PICKER,unpicked)
            tap(PICKER,q,n)
            def selected(q):
                items=[a for a,_ in tiles(q) if bounds(a)==target and a.get("selected")=="true"]
                require(len(items)==1,"Picker toggle did not settle")
                return items[0]
            wait(PICKER,selected)
        def add(q):
            require(all(n.get("selected")=="true" for n,_ in tiles(q)),"Expected both photo selections")
            bar=same_node(q,PICKER[0],"picker_bottom_bar")
            return whole(same_node(bar,PICKER[0],"button_add","Add (2)"))
        q,n=wait(PICKER,add)
        tap(PICKER,q,n)

        phase="new-review-page-identities"
        def rr(page,state="Not saved yet"):
            return lambda q:p.review_frame(q,page,state)
        q,first,img=keep(REVIEW,"new-review-page-one",rr(1),lambda v,f:p.family(paper(f,v[1])))
        name=first[0]
        require(re.fullmatch(r"Document \d{1,6}",name),"Unexpected fixture document name")
        A=p.family(paper(img,first[1]))
        initial=draft()
        tap(REVIEW,q,p.item(q,"btnNextPage"))
        def distinct(v,f):
            require(p.family(paper(f,v[1]))!=A,"Second original is not a distinct fixture")
        q,second,img=keep(REVIEW,"new-review-page-two",rr(2),distinct)
        B=p.family(paper(img,second[1]))
        require(A!=B and second[0]==name and draft()==initial,"Wrong two-page fixture or reordered on navigation")
        observations["actual_initial_order"]=[A,B]

        phase="settled-page-two-edit"
        tap(REVIEW,q,p.item(q,"focusImage"))
        q,(page,action,close)=wait(EDIT,p.editor_frame)
        tap(EDIT,q,action)
        def grey_choice(q):
            require(p.item(q,"swSheetTitle").get("text")=="Page 2 filter","Wrong owned page filter")
            return whole(p.selection(q))
        q,n=wait(EDIT,grey_choice)
        tap(EDIT,q,n)
        q,(_,compare,apply)=wait(EDIT,lambda q:p.comparison_frame(q,"Grey"))
        tap(EDIT,q,apply,56)
        q,(_,_,close)=wait(EDIT,p.editor_frame)
        tap(EDIT,q,close)
        def grey_painted(v,f):
            require(p.grey(paper(f,v[1])),"Page 2 not visibly Grey")
        q,edited,img=keep(REVIEW,"edited-page-two-before-exit",rr(2,"Edited \u00b7 not saved"),grey_painted)
        before_grey=paper(img,edited[1])
        require(edited[0]==name and p.grey(before_grey),"Page 2 not visibly Grey and unsaved")
        staged=draft(True)
        require(staged==initial,"Filter changed original staged JPEG bytes")

        phase="actual-fresh-process-and-resume"
        observations["cold_resume_owner"]=restart_facts
        def pid():
            out=ctx.adb("shell","pidof",APP,timeout=10)
            require(not out or re.fullmatch(r"\d{1,7}",out),"Ambiguous process")
            return out
        old=pid()
        require(bool(old) and owned(REVIEW),"No verified old process")
        ctx.adb("shell","input","keyevent","KEYCODE_HOME",check=True,timeout=12)
        until=time.monotonic()+12
        while owned(REVIEW) and time.monotonic()<until:ctx.sleep(.25)
        require(not owned(REVIEW) and draft(True)==staged,"Not backgrounded or staging changed")
        ctx.adb("shell","am","force-stop",APP,check=True,timeout=15)
        until=time.monotonic()+10
        while pid() and time.monotonic()<until:ctx.sleep(.25)
        require(not pid(),"Process did not stop")
        # No bootstrap and no generic atlas.launch after a draft exists:
        # its app-sheet secondary action can discard the very state being measured.
        launch_shell_exact(restart_facts)
        def offer(q):
            sheet=p.item(q,"swSheetRoot")
            require(p.item(sheet,"swSheetTitle").get("text")=="Resume unsaved scan?" and
                    p.item(sheet,"swSheetMessage").get("text")==
                    "You have 2 unsaved page(s) from last time. Resume, or delete them?","Wrong real Resume offer")
            return whole(p.item(sheet,"swSheetPrimary"),56)
        q,n,_=keep(SHELL,"real-resume-offer",offer)
        require(n.get("text")=="Resume" and pid() not in ("",old),"No positively new process or Resume")
        tap(SHELL,q,n,56)
        observations["actual_resume_tap_after_fresh_pid"]=True

        phase="first-return-before-any-page-tap"
        def returned(q):
            s=p.item(q,"reviewStatus").get("text","")
            m=re.fullmatch(r"Page ([12]) of 2 \u00b7 (Not saved yet|Edited \u00b7 not saved)",s)
            require(m is not None,"Unknown first resumed page or status")
            page=int(m[1]); x=p.review_frame(q,page,m[2])
            require(x[0]==name,"Wrong returned fictional title")
            return page,m[2],x[1]
        def same_paper(v,f):
            page,status,rect=v
            pixels=paper(f,rect)
            if page==1:
                require(p.family(pixels)==A,"Resumed page 1 is not the same original")
            else:
                require(p.grey(pixels) and
                    all(abs(a-b)<=3 for first,last in zip(before_grey,pixels) for a,b in zip(first,last)),
                    "Resumed page 2 was not the same settled Grey pattern")
        q,(page,state,focus),img=keep(REVIEW,"first-review-after-relaunch",returned,same_paper)
        require(draft(True)==staged,"Cold Resume changed draft bytes/order/Grey record")
        observations.update({"first_page_after_real_resume":page,"first_status_after_real_resume":state,
                             "focus_page_two_preserved":page==2})
        def paired(q):
            v=returned(q)
            require(v[0]==3-page,"Other staged page not reached")
            return v
        tap(REVIEW,q,p.item(q,"btnNextPage" if page==1 else "btnPrevPage"))
        keep(REVIEW,"same-two-pages-after-probe",paired,same_paper)
        no_library_copy()
        require(draft(True)==staged,"Verification edited or republished the draft")
        observations.update({"settled_grey_persisted_with_same_samples":True,
                             "unchanged_jpeg_order_sha256":staged,"no_committed_library_copy":True})
        phase="frozen-limited-observation"
        require(atlas.collect_crashes()==0 and not atlas.CAPTURE_FAILURES and not atlas.ERRORS
                and all(x.get("app")=="Pixel Launcher" for x in atlas.ANRS),"App crash or bad captures")
        require({(re.fullmatch(r"\d{3}-([a-z0-9-]+)\.(png|xml)",n).group(1),n.rsplit(".",1)[1]) for n in frames}
                =={(slug,x) for slug in STATES for x in ("xml","png")},"Wrong bounded capture set")
        target=lane/"pending-output";target.mkdir()
        for n,fp in frames.items():
            require(digest((raw/n).read_bytes())==fp,"Capture changed")
            shutil.copyfile(raw/n,target/n)
        with (target/"manifest.json").open("x",encoding="utf-8") as f:
            json.dump({"status":"OBSERVED", "stock_source":STOCK,"binding":pins,
                       "run":int(e["GITHUB_RUN_ID"]),"attempt":int(e["GITHUB_RUN_ATTEMPT"]),
                       "profile":[W,H,2.625],"release_evidence":False,"observations":observations,
                       "sha256":frames},f,indent=2)
        target.rename(lane/"observed")
        print("Fresh Resume observed; returned page",page,"(not a fix verdict)",flush=True)
        return 0
    except Exception as ex:
        import traceback
        message=str(ex)
        with (held/"bounded-stage.json").open("x",encoding="utf-8") as f:
            json.dump({"status":"HOLD","phase":phase,"class":type(ex).__name__,"observations":observations,
                       "reason":message if re.fullmatch(r"[A-Za-z0-9:_ -]{1,120}",message) else "bounded-private",
                       "lines":[fr.lineno for fr in traceback.extract_tb(ex.__traceback__)][-5:]},f)
        print("Resume observation HOLD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
