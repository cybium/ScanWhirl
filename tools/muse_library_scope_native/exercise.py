"""Run one actual synthetic Library selection witness from an exact already-built QA APK."""
import hashlib,json,os,re,sys,struct
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

HERE=Path(__file__).resolve().parent
PRODUCT="0b2d13c67f92d3cef85c7d0f670671d6dbc7ffd1"
REF="refs/heads/review/muse-library-selection-scope-r5-native"
PKG="com.scanwhirl.app.test"
BIND={
    "b_fixtures.py":"457375a6c0ad09586b34da93e509d6f2e1420721b60f2dd5fa2970eb1684eabb",
    "b_paper_probe.py":"10f6b3a7a06bbd75bec05c695a0b43ae0b165c5dc7fa0a5a03719adad72d1637",
    "b_tags_probe.py":"90f65e7c58a1b8f9bfd121f50acb43e5d18d0e48d6f9a4f2260c71e06a01d325",
    "finish_tags_probe.py":"c731eacf604cd517386ca64b0f4add6e4217969a5327ceb8415f396c09998297",
    "library_selection_scope_probe.py":"4446e3b712f75965afd0697506ca8123bb5124e86d34390ee65b19b085bd5e1f",
}
SEEDS={
    "atlas-qa-fixture-paper": (1969,"91e3dae3c59176283aa88465ebbfe766cc7e94d899eb0363c19c9f406c66069a"),
    "atlas-qa-followup": (1954,"41e789838c6eec5a102158303a5399d94b2f91c7abae72213cb0506275de1198"),
    "atlas-qa-reference": (1957,"6c959ae2540e3c9b23368fa4a92e2c7398b85fc4cb3288f7aed7271389a7d228"),
}
TITLES=tuple(SEEDS)
REMOTES=("/sdcard/Download","/sdcard/Android/data/com.scanwhirl.app.test/files/m07_fixtures")

def need(ok,msg):
    if not ok: raise AssertionError(msg)

def sha(data):
    return hashlib.sha256(data).hexdigest()

def file_sha(path):
    with path.open("rb") as fp:
        return hashlib.file_digest(fp,"sha256").hexdigest()

def member(folder,name,cap):
    p=folder/name
    need(p.is_file() and not p.is_symlink() and p.resolve(strict=True).parent==folder
         and 0<p.stat().st_size<=cap,"Unexpected address or extent")
    return p.read_bytes()

def isolate_fixture_output(ctx,atlas,controls):
    # Only a fresh disposable .test installation reaches this step. Indexing can
    # legitimately regenerate scan.pdf (ScanRepository.refreshPdfAfterIndex).
    # Disable that optional rebuild through its real setting before any PDF import.
    def exact_root(activity):
        need(atlas.top_screen(ctx.current_window())==(PKG,activity),"Unexpected current app surface")
        root=ctx.hierarchy(force=True)
        need(root is not None,"No app hierarchy")
        return root
    one=controls.one
    def go(r, node, region=None):
        controls.touch(node,region)
        need(ctx.tap_node(r,node),"Owned native control did not dispatch")
    def goto(rid, activity, *, desc=None):
        node=ctx.wait_for(rid=rid,desc=desc,timeout=12)
        need(node is not None,"Expected owned control is absent")
        root=exact_root(activity)
        go(root,one(root,id=rid,desc=desc))
    goto("swNavMe","ShellActivityCyan",desc="Me")
    goto("swMeSettings","ShellActivityCyan",desc="Settings, Look & language")
    need(ctx.wait_for(rid="rowLanguage",timeout=12) is not None,"Settings did not open")
    def turn_off(rid,label):
        for _ in range(9):
            r=exact_root("SettingsActivity")
            one(r,id="swHeaderTitle",text="Settings")
            page=[n for n in r.iter("node") if n.get("package")==PKG and n.get("class")=="android.widget.ScrollView"]
            need(len(page)==1,"Unexpected Settings viewport")
            region=page[0]
            matches=controls.visible(region,id=rid,desc=label)
            if len(matches)==1:
                node=matches[0]
                rect=controls.bounds(node)
                box=controls.bounds(region)
                if (rect and box and box[0]<=rect[0]<rect[2]<=box[2] and box[1]<rect[1]<rect[3]<box[3]):
                    need(node.get("checkable")==node.get("clickable")==node.get("enabled")=="true"
                         and node.get("checked") in ("true","false"),"Owned switch is not interactive")
                    if node.get("checked")=="false":
                        return  # An already-off external copy option needs no interaction.
                    go(r,node,region)
                    for _ in range(6):
                        now=exact_root("SettingsActivity")
                        if one(now,id=rid,desc=label).get("checked")=="false":
                            return
                        ctx.sleep(.2)
                    raise AssertionError("Switch did not show the required disabled state")
            need(len(matches)<=1,"Ambiguous Settings control")
            box=controls.bounds(region)
            need(box and box[3]-box[1]>600,"Missing whole Settings scroll surface")
            l,t,r,b=box
            x=l+(r-l)//2
            h=b-t
            a,c=t+int(.77*h),t+int(.40*h)
            ctx.adb("shell","input","swipe",x,a,x,c,450,check=True,timeout=10)
            ctx.sleep(.25)
        raise AssertionError("Required fixture setting not reachable")
    turn_off("switchAutoCopyToDocuments","Also save to Documents")
    turn_off("switchSearchablePdf","Searchable PDFs")
    goto("swHeaderBack","SettingsActivity",desc="Back")
    goto("swNavLibrary","ShellActivityCyan",desc="Library")
    need(ctx.wait_for(rid="swHomeSearch",timeout=12) is not None,"Did not return to exact Library")

def stage_pdfs(ctx,job,fixtures):
    need(tuple(fixtures.REMOTES)==REMOTES and tuple(fixtures.TITLES)==TITLES,
         "Expected exact three canonical synthetic PDFs")
    for directory in REMOTES:
        ctx.adb("shell","mkdir","-p",directory,check=True,timeout=12)
    evidence={}
    for title in TITLES:
        f=job/(title+".pdf")
        generated=fixtures.pdf_bytes(title)
        need(generated.startswith(b"%PDF-1.4") and (len(generated),sha(generated))==SEEDS[title],
             "Unexpected deterministic fixture")
        with f.open("xb") as dst:dst.write(generated)
        evidence[title]={"sha256":sha(generated),"bytes":len(generated)}
        for directory in REMOTES:fixtures.Fixtures._put(ctx,f,directory)
    for title in TITLES[1:]+TITLES[:1]:
        fixtures.Fixtures.import_exact(ctx,title)
    return evidence

def main():
    env=os.environ
    need(sys.platform=="linux" and env.get("RUNNER_ENVIRONMENT")=="github-hosted" and env.get("RUNNER_OS")=="Linux"
         and env.get("GITHUB_ACTIONS")=="true" and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME")=="push" and env.get("GITHUB_REF")==REF and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),
         "Not the approved single hosted Android QA profile")
    job=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"library-selection-scope-proof"
    binding=json.loads(member(job,"one-stock.json",12_000))
    root=Path(env["MUSE_B_PRODUCT_TREE"]).resolve(strict=True)
    output=Path(env["OUT"]).resolve()
    apk=Path(env["APK"]).resolve(strict=True)
    need(root==job/"product" and output==job/"raw" and not output.exists()
         and apk==job/"app-debug.apk" and not apk.is_symlink()
         and apk.stat().st_size==binding["apk_bytes"] and file_sha(apk)==binding["apk_sha256"]
         and binding["proof"]==env["GITHUB_SHA"] and binding["product"]==PRODUCT
         and subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=8).decode().strip()==PRODUCT,
         "Not the exact prepared APK and detached checkout")
    output.mkdir()
    diagnostics=job/"diagnostics"
    diagnostics.mkdir()
    phase="verify_exact_en_profile"
    try:
        need(all(sha(member(HERE,n,200_000))==digest for n,digest in BIND.items()),
             "Pinned wrapper dependency differs")
        sys.path.insert(0,str(root/"tools/e2e"))
        import atlas
        from library_selection_scope_probe import CAPTURES,COUNTS
        from library_selection_scope_probe import walk_library_selection_scope
        import b_fixtures
        import b_tags_probe
        ctx=atlas.JourneyContext("library-selection-scope")
        b_tags_probe.PRODUCT=PRODUCT
        b_tags_probe.APK_BYTES=binding["apk_bytes"]
        b_tags_probe.APK_SHA256=binding["apk_sha256"]
        b_tags_probe.STOCK_RUN=binding["stock"]
        b_tags_probe.verified_environment(ctx,TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Unexpected native display geometry")
        atlas.declare_core_states()
        need(atlas.ensure_light_theme() is not False and atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured",
             "Expected real Light startup")
        phase="isolate_fixture_pdf_writes"
        isolate_fixture_output(ctx,atlas,b_tags_probe)
        phase="import_only_three_fictional_pdfs"
        seed=stage_pdfs(ctx,job,b_fixtures)
        phase="selection_and_cancel"
        pins={"product_sha":PRODUCT,"stock_state_counts":COUNTS,
              "stock_run":binding["stock"],"full_gate_run":binding["gate"],
              "apk_bytes":binding["apk_bytes"],"apk_sha256":binding["apk_sha256"],
              "review_ref":REF,"wrapper_sha":binding["proof"],
              "fictional_titles":TITLES,"test_package":PKG,
              "fixture_seed_contract":"canonical-v2-real-import-raster"}
        result=walk_library_selection_scope(ctx,pins=pins,
                     finish_source=HERE/"finish_tags_probe.py",v2_source=HERE/"b_tags_probe.py",
                     evidence_dir=output)
        phase="verify_only_complete_same_apk_outcome"
        need(atlas.collect_crashes()==0 and not atlas.ERRORS and not atlas.CAPTURE_FAILURES
             and all(x.get("app")=="Pixel Launcher" for x in atlas.ANRS)
             and file_sha(apk)==binding["apk_sha256"],"App exception, failed capture, or changed APK")
        need(result["status"]=="PASS" and result["merge_evidence"] is False and result["product_sha"]==PRODUCT
             and result["proof_sha"]==binding["proof"] and result["apk_sha256"]==binding["apk_sha256"]
             and result["stock_run"]==binding["stock"] and result["no_trash_before_after"] is True
             and result["no_trash_confirmation_or_share_dispatched"] is True
             and set(result["original_pdf_before_after"])==set(TITLES) and set(result["captures"])==CAPTURES,
             "Missing exact checked outcome")
        files={}
        hashes={}
        for slug,receipt in result["captures"].items():
            for ext in ("png","xml"):
                name=receipt[ext]
                need(re.fullmatch(r"\d{3}-"+re.escape(slug)+r"\."+ext,name) and name not in files,
                     "Unexpected or duplicate ordinary capture name")
                data=member(output,name,3_000_000)
                digest=sha(data)
                need(receipt[ext+"_sha256"]==digest,"Unchanged raw captures required")
                if ext=="png":
                    need(data[:8]==b"\x89PNG\r\n\x1a\n" and data[12:16]==b"IHDR"
                         and struct.unpack(">II",data[16:24])==(1080,2400),"Unexpected native PNG")
                else:
                    tree=ET.fromstring(data)
                    need(tree.tag=="hierarchy" and tree.get("rotation")=="0"
                         and any(n.get("package")==PKG for n in tree.iter("node")),"Not an ordinary app hierarchy")
                files[name]=data
                hashes[name]=digest
        need(len(files)==10,"Require five complete PNG/XML pairs")
        pending=job/"verified-before-publish"
        final=job/"verified"
        need(not pending.exists() and not final.exists(),"Unexpected publication folder")
        pending.mkdir()
        for name,data in files.items():
            with (pending/name).open("xb") as sink:sink.write(data)
            need(file_sha(pending/name)==hashes[name],"Capture changed before publication")
        manifest={"status":"PASS","merge_evidence":False,"run":int(env["GITHUB_RUN_ID"]),
                  "attempt":int(env["GITHUB_RUN_ATTEMPT"]),"binding":binding,
                  "ids_scope":"fictional_test_only","fixture_sources":seed,
                  "no_trash_confirmation_or_share_dispatched":True,
                  "no_trash_before_after":True,"original_pdf_before_after":result["original_pdf_before_after"],
                  "sha256":hashes,"stock_state_counts":COUNTS}
        with (pending/"manifest.json").open("xb") as m:
            m.write(json.dumps(manifest,indent=2,ensure_ascii=True).encode()+b"\n")
        pending.rename(final)
        print("EXACT LIBRARY SELECTION WITNESS PASS; no Trash move or external Share",flush=True)
        return 0
    except Exception as exc:
        steps={"verify synthetic inventory and original bytes",
               "one tag on precisely two ordinary files",
               "remove checked tag and reconcile exact selection",
               "actual one-file Trash confirmation canceled",
               "clear retained query and verify original PDFs and empty Trash"}
        prefix="Library witness not accepted: "
        exact_step=str(exc).removeprefix(prefix) if type(exc) is AssertionError and str(exc).startswith(prefix) else None
        if phase=="selection_and_cancel" and exact_step in steps:
            phase=exact_step
        # Keep only an owned allowlisted phase and exception class. Failures never publish frames.
        with (diagnostics/"bounded-stage.json").open("xb") as sink:
            sink.write(json.dumps({"status":"FAIL","phase":phase,"error_class":type(exc).__name__},
                                  ensure_ascii=True).encode()+b"\n")
        print("EXACT LIBRARY SELECTION WITNESS HELD",phase,type(exc).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
