"""Exact hosted synthetic outcome-control witness. No local Android entry."""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import time
from xml.etree import ElementTree as ET

from prepare import REF, PRODUCT, HELPER, need
import predicates as p

PKG=p.APP
SHELL=(PKG,"ShellActivityCyan")
SETUP=(PKG,"ToolSetupActivity")
RESULT=(PKG,"ToolResultActivity")
BUILDER=(PKG,"MergePdfActivity")
READER=(PKG,"PdfViewerActivity")
PICKER=("com.google.android.documentsui","PickActivity")
COMPRESS_STATES={"fits-share","miss-adjust","same-source","same-cap","same-miss-return"}
MERGE_STATES={"one-merge-file","merge-initial","merge-reversed","same-file-preview","merge-restored"}
STATES=COMPRESS_STATES|MERGE_STATES|{"miss-observed"}

STOCK_PDFS={
    "atlas-qa-fixture.pdf":(1405,"bd42ce28a7633ab9dd2dd7ed5f92e877b7895f5ebef040e0871cc5db082effad"),
    "atlas-merge-second.pdf":(998,"b00a982636261fca192206306348a021dd28dfe5de5a7ab296553736b58ef07b"),
}

def sha(data):return hashlib.sha256(data).hexdigest()

def main():
    e=os.environ
    need(sys.platform=="linux" and all(e.get(k)==v for k,v in {
        "GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"Linux",
        "GITHUB_REPOSITORY":"cybium/ScanWhirl","GITHUB_EVENT_NAME":"push","GITHUB_REF":REF,
        "LEG":"light","API_LEVEL":"35"}.items()),"Hosted scope only")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"outcome-controls-native"
    product=lane/"product"
    helpers=lane/"helpers/tools/muse_compress_measured"
    raw=lane/"raw"; raw.mkdir()
    diag=lane/"diagnostics"; diag.mkdir()
    phase="bind-runner"
    checks={}
    entries={}
    pins=None
    def select_frames(states):
        pattern=r"\d{3}-([a-z0-9-]+)\.(png|xml)"
        rows={n:fp for n,fp in entries.items() if re.fullmatch(pattern,n).group(1) in states}
        need({re.fullmatch(pattern,n).groups() for n in rows}==
             {(slug,ext) for slug in states for ext in ("xml","png")},"Evidence family incomplete")
        return rows

    def emit(target,status,rows,report,summary):
        target.mkdir()
        for name,fp in rows.items():
            d=r4.member(raw,name,4_000_000)
            need(sha(d)==fp,"Changed native frame")
            with (target/name).open("xb") as out:out.write(d)
        with (target/"manifest.json").open("x",encoding="utf-8") as out:
            json.dump({"status":status,"binding":pins,"run":int(e["GITHUB_RUN_ID"]),
                       "attempt":int(e["GITHUB_RUN_ATTEMPT"]),"profile":[1080,2400,2.625],
                       "merge_evidence":False,"checks":report,"sha256":rows,"scope":summary},out,indent=2)

    def clean():
        return sha(apk.read_bytes())==pins["apk_sha256"] and atlas.collect_crashes()==0 \
              and not atlas.CAPTURE_FAILURES and not atlas.ERRORS \
              and all(n.get("app")=="Pixel Launcher" for n in atlas.ANRS)

    try:
        pins=json.loads((lane/"one-stock.json").read_text())
        apk=Path(e["APK"]).resolve(strict=True)
        need(pins["product"]==PRODUCT and pins["proof"]==e["GITHUB_SHA"] and pins["helper"]==HELPER
             and apk==lane/"app-debug.apk" and apk.stat().st_size==pins["apk_bytes"]
             and sha(apk.read_bytes())==pins["apk_sha256"]
             and Path(e["OUT"]).resolve()==raw,"Wrong exact binary/environment")
        for folder,ref in ((product,PRODUCT),(lane/"helpers",HELPER)):
            need(subprocess.check_output(["git","-C",str(folder),"rev-parse","HEAD"],timeout=12).decode().strip()==ref
                 and not subprocess.check_output(["git","-C",str(folder),"status","--porcelain"],timeout=12),
                 "Inexact app or helper checkout")
        sys.path[:0]=[str(product/"tools/e2e"),str(helpers)]
        import atlas
        import b_fixtures as fixture
        import b_tags_probe as binding
        import compress_fixture as pages
        import compress_measured_probe as c
        import exact_input_geometry as geometry
        import exercise as r4
        import make_pdf
        from compress_fixture_setup import isolate
        from journeys import merge_reader
        ctx=atlas.JourneyContext("outcome-controls")
        binding.PRODUCT=PRODUCT
        binding.STOCK_RUN=pins["targeted"][0]["run"]
        binding.APK_BYTES=pins["apk_bytes"]
        binding.APK_SHA256=pins["apk_sha256"]
        binding.verified_environment(ctx,fixture.TITLES)
        need(ctx.adb("shell","pm","list","packages","com.scanwhirl.app",timeout=10,check=True).splitlines()==
             ["package:"+PKG],"Unexpected other installed ScanWhirl")
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Wrong display")
        atlas.declare_core_states()
        ctx.adb("shell","logcat","-c",check=True,timeout=15)

        def owned(owner):
            if atlas.top_screen(ctx.current_window())!=owner:return False
            raw_focus=ctx.adb("shell","dumpsys","window","displays",check=True,timeout=12)
            active=[s.strip() for s in raw_focus.splitlines() if s.strip().startswith("mCurrentFocus=")]
            return len(active)==1 and atlas.top_screen(active[0])==owner

        def wait(owner,select,seconds=24):
            deadline=time.monotonic()+seconds
            last="no-settled-owned-window"
            while time.monotonic()<deadline:
                if owned(owner):
                    r=ctx.hierarchy(force=True)
                    if r is not None and owned(owner):
                        try:return r,select(r)
                        except AssertionError as ex:
                            msg=str(ex)
                            last=msg if re.fullmatch(r"[a-zA-Z0-9:_ -]{1,85}",msg) else "bounded-predicate"
                ctx.sleep(.25)
            raise AssertionError(last)

        def touch(owner,r,n):
            need(owned(owner) and ctx.tap_node(r,n),"Action not positively dispatched")

        def frame(owner,slug,select):
            wait(owner,select)
            rec=ctx.capture("outcome-controls",slug,["Verified fictional operation",slug],
                            "Actual Android evidence with exact scope")
            need(rec.get("capture_status")=="ok" and rec.get("secure") is False and
                 atlas.top_screen(rec.get("window"))==owner and owned(owner),"Unsafe or mismatched native frame")
            for ext in ("xml","png"):
                name=rec.get(ext,"")
                need(re.fullmatch(r"\d{3}-"+re.escape(slug)+r"\."+ext,name) and name not in entries,"Unrecognized capture")
                f=raw/name
                data=r4.member(raw,name,4_000_000)
                if ext=="xml":
                    tree=ET.fromstring(data)
                    need(tree.tag=="hierarchy" and tree.get("rotation")=="0","Nonportrait evidence")
                    select(tree)
                else:
                    need(data.startswith(b"\x89PNG\r\n\x1a\n") and data[12:16]==b"IHDR" and
                         struct.unpack("!II",data[16:24])==(1080,2400),"Not the exact full Android frame")
                entries[f.name]=sha(data)

        def owned_receipt_authority(source_id, output_id):
            # Do not retrieve receipt contents, ids, raw identities or token bytes into logs or artifacts.
            need(all(re.fullmatch(r"[a-f0-9]{8}",i) for i in (source_id,output_id)),
                 "wrong-synthetic-receipt-ids")
            commands=[
                "set -eu","f=files/v2t_last_result.receipt","test -f \"$f\"","test ! -L \"$f\"",
                "test \"$(stat -c %u \"$f\")\" = \"$(id -u)\"",
                "test \"$(wc -c < \"$f\")\" -le 4096",
                "grep -qx scanwhirl-v2t-result-v1 \"$f\"","grep -qx toolId=compress \"$f\"",
                "grep -qx targetBytes=1 \"$f\"", "grep -qx docIds="+output_id+' "$f"',
                "grep -qx receiptSourceId="+source_id+' "$f"',
                "test \"$(grep -c '^outputIdentity=' \"$f\")\" = 1",
                "if grep -q '^outputIdentity=D2:' \"$f\"; then echo d2; "
                "elif grep -q '^outputIdentity=C:' \"$f\"; then echo cheap; "
                "elif grep -qx 'outputIdentity=' \"$f\"; then echo absent; else echo other; fi",
            ]
            x=ctx.adb("shell","run-as",PKG,"sh","-c",shlex.quote("\n".join(commands)),check=True,timeout=12)
            need(x in {"d2","cheap","absent","other"},"unexpected-receipt-kind")
            return x

        def package_alias(docid):
            need(re.fullmatch(r"[a-f0-9]{8}",docid),"wrong-synthetic-receipt-id")
            dump=ctx.adb("shell","dumpsys","package",PKG,check=True,timeout=12)
            candidates=set(re.findall(r"(?m)^\s*dataDir=(/data/(?:data|user/0)/"+re.escape(PKG)+r")\s*$",dump))
            if len(candidates)!=1:return "unknown-application-data-dir"
            doc=next(iter(candidates))+"/files/documents/"+docid
            v=ctx.adb("shell","run-as",PKG,"readlink","-f",doc,check=True,timeout=12)
            allowed={f"/data/{root}/{PKG}/files/documents/{docid}" for root in ("data","user/0")}
            need(v in allowed,"unknown-canonical-owned-path")
            return "same-spelling" if doc==v else "verified-system-alias"

        phase="library-light"
        need(ctx.launch(),"Cannot reach own Library")
        tree,mode,action=r4.settled_library(ctx,atlas)
        if mode=="Dark":
            touch(SHELL,tree,action)
            r4.settled_library(ctx,atlas,expected="Light")
        atlas.capture("shell","theme-light",["Library","Theme: light"],
                      "Light through the normal header action",state="leg-light",
                      state_min_mean=atlas.LIGHT_MIN_MEAN)
        need(atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured","No actual Light profile")
        phase="isolate-original"
        isolate(ctx,atlas,lambda label:None)
        r4.stage_one(ctx,lane,fixture,pages)
        renderer,_=r4.exact_renderer()
        before=c.inventory(ctx)
        source=before[c.SOURCE]
        need(set(before)=={c.SOURCE} and c.inspect_pdf(c.owned_pdf(ctx,c.SOURCE,before),lane,renderer)==[1,2,3],
             "Wrong original fictional PDF")
        kb=source[1]*9//10_000
        need(20<=kb<=999,"Unexpected source size")
        for name,entered,cap,key in ((c.FIT,f"{kb} KB",kb*1000,"fit"),(c.MISS,"1 B",1,"miss")):
            phase=key+"-owned-form"
            c.open_setup(ctx,atlas,geometry)
            wait(SETUP,lambda q:p.setup_source(q,c.SOURCE))
            c.input_size_or_name(ctx,atlas,geometry,"toolSetupName",name,True)
            r,custom=wait(SETUP,lambda q:c.touch(c.one(q,"toolIntentCustomSize","Custom size"),
                                                  c.one(q,"toolSetupScroll")))
            touch(SETUP,r,custom)
            c.input_size_or_name(ctx,atlas,geometry,"toolSetupTarget",entered)
            def go(q):
                p.setup_cap(q,entered)
                field=c.touch(c.one(q,"toolSetupTarget",entered),c.one(q,"toolSetupScroll"))
                target=c.touch(c.one(q,"toolSetupRun","Continue"),height=147)
                need(c.rect(field)[3]<=c.rect(target)[1],"Cap overlaps the footer")
                return target
            r,target=wait(SETUP,go)
            need(geometry.ime(ctx)["state"]=="hidden","IME not positively hidden")
            touch(SETUP,r,target)
            wait(RESULT,lambda q:c.one(q,"rsTitle","Compress"),seconds=65)
            phase=key+"-bytes-and-receipt"
            stored=c.inventory(ctx)
            need(set(stored)==set(before)|{name} and all(stored[k]==v for k,v in before.items()),
                 "Unexpected app-owned copy set")
            _,size,fp=stored[name]
            need(size<source[1] and (size<=cap if key=="fit" else size>cap),"Wrong exact cap verdict")
            need(c.inspect_pdf(c.owned_pdf(ctx,name,stored),lane,renderer)==[1,2,3],"Wrong actual output identity")
            checks[key]={"cap_bytes":cap,"size_bytes":size,"output_sha256":fp,"raster_order":[1,2,3]}
            def receipt(q):return c.receipt(q,name,entered,key,source[1],size)
            back_predicate=receipt
            if key=="fit":
                def fit(q):
                    receipt(q)
                    share=p.whole(p.one(q,"toolResultShare"),147,p.one(q,"rsBottomBar"))
                    p.flags(share,"true")
                    need(share.get("text")=="Share" and not p.nodes(q,"rsAdjustLimit"),
                         "Fit no longer presents Share as primary")
                    return share
                frame(RESULT,"fits-share",fit)
            else:
                def miss(q):
                    receipt(q)
                    return p.miss_controls(q)
                def observed(q):
                    c.one(q,"rsTitle","Compress")
                    filed=p.one(q,"toolResultName").get("text","")
                    need(filed==name or filed.endswith(" "+name),"missing-exact-lexical-fixture-name")
                    return p.whole(p.one(q,"rsBack"))
                frame(RESULT,"miss-observed",observed)
                checks["observed_miss"]={}
                for k,read in (("receipt_authority",lambda:owned_receipt_authority(source[0],stored[name][0])),
                               ("owned_doc_alias",lambda:package_alias(stored[name][0]))):
                    try:checks["observed_miss"][k]=read()
                    except Exception as ex:checks["observed_miss"][k]="unavailable-"+type(ex).__name__
                try:
                    frame(RESULT,"miss-adjust",miss)
                    phase="actual-adjust-opens-copy-free-recovery"
                    r,adjust=wait(RESULT,miss)
                    touch(RESULT,r,adjust)
                    frame(SETUP,"same-source",lambda q:p.setup_source(q,c.SOURCE))
                    need(geometry.ime(ctx)["state"]=="hidden","Unexpected IME when opening setup")
                    def full_setup(q):
                        return p.whole(p.setup_cap(q,"1 B"),126,p.one(q,"toolSetupScroll"))
                    try:wait(SETUP,full_setup,seconds=4)
                    except AssertionError:
                        _,region=wait(SETUP,lambda q:p.one(q,"toolSetupScroll"))
                        b=p.bounds(region)
                        x=(b[0]+b[2])//2
                        y1=b[3]-50
                        y2=max(b[1]+60,y1-480)
                        need(y1-y2>=180 and owned(SETUP),"Cannot safely reveal the existing field")
                        ctx.adb("shell","input","swipe",str(x),str(y1),str(x),str(y2),"380",check=True,timeout=10)
                        atlas.invalidate_hierarchy()
                    frame(SETUP,"same-cap",full_setup)
                    need(c.inventory(ctx)==stored,"Recovery wrote a new app-owned PDF")
                    r,back=wait(SETUP,lambda q:p.whole(p.one(q,"swHeaderBack")))
                    touch(SETUP,r,back)
                    frame(RESULT,"same-miss-return",miss)
                    need(c.inventory(ctx)==stored,"Back changed the app-owned PDF set")
                    checks["adjust_reopened_same_original_and_exact_1_B_then_returned_without_owned_copy"]=True
                except AssertionError as ex:
                    msg=str(ex)
                    checks["adjust_hold"]=msg if re.fullmatch(r"[a-zA-Z0-9:_ -]{1,85}",msg) else "bounded-predicate"
                    if owned(SETUP):
                        r,n=wait(SETUP,lambda q:p.whole(p.one(q,"swHeaderBack")))
                        touch(SETUP,r,n)
                    wait(RESULT,observed)
                    need(c.inventory(ctx)==stored,"Held recovery changed the owned PDF set")
                    back_predicate=observed
            r,back=wait(RESULT,back_predicate);touch(RESULT,r,back)
            wait(SHELL,lambda q:p.one(q,"swNavTools"))
            before=stored

        phase="verified-fictional-Merge-inputs"
        inputs={
            "atlas-qa-fixture.pdf":make_pdf.build([[
                "atlas-qa-fixture / fictional page %d"%i,
                "Self-authored ScanWhirl atlas fixture, no real content"] for i in range(1,4)]),
            "atlas-merge-second.pdf":make_pdf.build([[
                "Atlas merge fixture B / page 1","Self-authored fictional second PDF"],
                ["Atlas merge fixture B / page 2","Second fictional page, no real content"]])
        }
        # All paths are exact disposable fixture names. No library or picker is bulk-touched.
        need({name:(len(data),sha(data)) for name,data in inputs.items()}==STOCK_PDFS,
             "Authentic stock fictional bytes changed")
        remotes={name:"/sdcard/Download/"+name for name in inputs}
        for name,data in inputs.items():
            need(data.startswith(b"%PDF-") and len(data)<4000,"Not a bounded synthetic stock input")
            staged=lane/name
            with staged.open("xb") as out:out.write(data)
            ctx.adb("shell","ls","-d","/sdcard/Download",check=True,timeout=10)
            need(ctx.adb("shell","test","!","-e",remotes[name],check=True,timeout=10).strip()=="",
                 "Refusing to overwrite even a named fixture")
            ctx.adb("push",str(staged),remotes[name],check=True,timeout=25)
            ctx.adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                    "-d","file://"+remotes[name],check=True,timeout=12)
        def external_inputs():
            actual={}
            for name,to in remotes.items():
                line=ctx.adb("shell","sha256sum",to,check=True,timeout=12).strip().split()
                need(line==[sha(inputs[name]),to],"External input changed")
                actual[name]=line[0]
            return actual
        checks["merge_input_sha256"]=external_inputs()

        def picker_node(q,*,label=None,desc=None,rid=None):
            found=[n for n in q.iter("node") if n.get("package")==PICKER[0] and n.get("enabled")=="true"
                   and (label is None or n.get("text")==label) and (desc is None or n.get("content-desc")==desc)
                   and (rid is None or n.get("resource-id")==rid)]
            need(len(found)==1,"Unknown or ambiguous owned chooser target")
            p.bounds(found[0])
            return found[0]

        def pick(name):
            exact=lambda q:picker_node(q,label=name,rid="android:id/title")
            def downloads(q):
                drawer=picker_node(q,rid=PICKER[0]+":id/drawer_layout")
                matches=[]
                parents={child:parent for parent in drawer.iter() for child in parent}
                for node in drawer.iter("node"):
                    if node.get("package")!=PICKER[0] or node.get("text")!="Downloads":continue
                    row=parents.get(node)
                    while row is not None and row is not drawer:
                        rid=row.get("resource-id","").rsplit("/",1)[-1]
                        if rid=="roots_list":
                            matches.append(node)
                            break
                        row=parents.get(row)
                need(len(matches)==1,"Unknown Downloads drawer target")
                return matches[0]
            try:r,n=wait(PICKER,exact,seconds=5)
            except AssertionError:
                r,n=wait(PICKER,lambda q:picker_node(q,desc="Show roots"),seconds=10)
                touch(PICKER,r,n)
                r,n=wait(PICKER,downloads,seconds=12)
                touch(PICKER,r,n)
                r,n=wait(PICKER,exact,seconds=18)
            touch(PICKER,r,n)
            try:wait(BUILDER,lambda q:p.one(q,"mergeList"),seconds=5)
            except AssertionError:
                def approve_one(q):
                    file=exact(q)
                    parents={child:parent for parent in q.iter() for child in parent}
                    selected=False
                    while file is not None and file.get("package")==PICKER[0]:
                        if file.get("resource-id","").rsplit("/",1)[-1] in ("dir_list","container_directory"):
                            break
                        if file.get("selected")=="true" or file.get("checked")=="true":
                            selected=True
                            break
                        file=parents.get(file)
                    need(selected,"No visible evidence the expected file alone was picked")
                    picker_node(q,label="1 selected")
                    n=picker_node(q,label="Open",rid=PICKER[0]+":id/action_menu_open")
                    need(n.get("clickable")=="true","No exact confirmation action")
                    return p.whole(n)
                r,n=wait(PICKER,approve_one,seconds=8)
                touch(PICKER,r,n)
                wait(BUILDER,lambda q:p.one(q,"mergeList"))

        phase="real-Merge-file-chooser"
        merge_reader._open_merge_builder(ctx)
        a,b=inputs
        pick(a)
        frame(BUILDER,"one-merge-file",lambda q:p.merge_state(q,[a]))
        r,target=wait(BUILDER,lambda q:p.whole(p.one(q,"btnAddPdf")))
        touch(BUILDER,r,target)
        pick(b)
        phase="actual-Merge-reverse-restore"
        default=lambda q:p.merge_state(q,[a,b])
        reversed_=lambda q:p.merge_state(q,[b,a])
        frame(BUILDER,"merge-initial",default)
        r,moves=wait(BUILDER,default)
        touch(BUILDER,r,moves[(a,"later")])
        frame(BUILDER,"merge-reversed",reversed_)
        def moved_preview(q):
            reversed_(q)
            return p.merge_preview(q,b)
        r,n=wait(BUILDER,moved_preview);touch(BUILDER,r,n)
        def preview(q):
            p.one(q,"pdfPager")
            c.one(q,"swHeaderTitle","PDF")
            return c.one(q,"pdfPageIndicator","1 / 2")
        frame(READER,"same-file-preview",preview)
        r,back=wait(READER,lambda q:p.whole(p.one(q,"swHeaderBack")));touch(READER,r,back)
        r,moves=wait(BUILDER,reversed_)
        touch(BUILDER,r,moves[(a,"earlier")])
        frame(BUILDER,"merge-restored",default)
        need(external_inputs()==checks["merge_input_sha256"] and c.inventory(ctx)==before,
             "Inputs or owned copies changed during order-only check")
        checks["merge_single_disabled_both_reverse_preview_restore_no_commit"]=True

        phase="restricted-evidence"
        need(clean(),"App or evidence not clean")
        if "adjust_hold" in checks:
            raise AssertionError("adjust-held-merge-independently-verified")
        pending=lane/"pending"
        emit(pending,"PASS",select_frames(STATES),checks,"Compress and Merge order only")
        pending.rename(lane/"verified")
        print("Native measured cap recovery plus true Merge order actions passed",flush=True)
        return 0
    except Exception as ex:
        import traceback
        pos=traceback.extract_tb(ex.__traceback__)
        with (diag/"bounded-stage.json").open("x",encoding="utf-8") as out:
            json.dump({"status":"HOLD","phase":phase,"class":type(ex).__name__,"proved":checks,
                       "locations":[[Path(p.filename).name,p.name,p.lineno] for p in pos][-6:]},out,indent=2)
        finished="adjust_reopened_same_original_and_exact_1_B_then_returned_without_owned_copy"
        if checks.get(finished) is True:
            try:
                if clean():
                    partial=lane/"pending-compress-only"
                    emit(partial,"COMPRESS PASS; MERGE UNVERIFIED",select_frames(COMPRESS_STATES),
                         {k:checks[k] for k in ("fit","miss",finished)},"Compress only; combined run did not pass")
                    partial.rename(diag/"verified-compress-only")
            except Exception:
                print("Partial evidence unavailable",flush=True)
        if any("-miss-observed" in name for name in entries):
            try:
                if clean():
                    pending=lane/"pending-observed-receipt"
                    anchors={"miss-observed"}
                    if checks.get("merge_single_disabled_both_reverse_preview_restore_no_commit"):
                        anchors|=MERGE_STATES
                    emit(pending,"OBSERVATION; NOT A COMBINED PASS",select_frames(anchors),checks,
                         "Owned fictional receipt observation and any independently completed Merge")
                    pending.rename(diag/"observed")
            except Exception:
                print("Owned receipt observation not clean",flush=True)
        print("Exact outcome controls HOLD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
