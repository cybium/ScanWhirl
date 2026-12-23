"""One fresh hosted Android Compress proof, exact previously passed synthetic QA APK."""
from pathlib import Path
import hashlib,json,os,re,struct,subprocess,sys,time
import xml.etree.ElementTree as ET

HERE=Path(__file__).resolve().parent
PRODUCT="e0b78369c1738f5f892c1608246e4084a67401c0"
REF="refs/heads/review/muse-compress-measured-r4"
COUNTS={"light":85,"dark":75,"hindi":76,"font200":77,"small24":77}
TITLE="atlas-qa-fixture-paper"
PKG="com.scanwhirl.app.test"
FIXTURE_SHA="5fbf741370c9e7d6f2338a18041fd3dfa6c1667fd903f771aa5e7750314ecc09"
STATE={"measured-fit-input","measured-miss-input","measured-fit-receipt"}
HELPERS={'b_fixtures.py': '457375a6c0ad09586b34da93e509d6f2e1420721b60f2dd5fa2970eb1684eabb', 'b_paper_probe.py': '1cab92bdc26fe8f6def727180b9f1263875a9c4b136f2b63b882c54eb73d5c47', 'b_tags_probe.py': '90f65e7c58a1b8f9bfd121f50acb43e5d18d0e48d6f9a4f2260c71e06a01d325', 'exact_input_geometry.py': '69b3885a405e9a1c7ac800c8be1cee39cad8fb32b7795b72cc50de8f5caf4f8f', 'compress_fixture.py': 'f2e296e62d5ea9afe084e726aa3d32ec9ef849c3e2c0f3bc2e314274694dca27', 'compress_fixture_setup.py': '218074a68c17bc2e7a702da1524ad20aef25624c2207400a76ca93e4a09436cf', 'compress_measured_probe.py': 'd109c886bb5ae1bb0d9aa9feac41044d0ffd02916377697aae47acb5ac3609d3'}
SAFE=re.compile(r"[a-f0-9]{64}")
ASSET=re.compile(r"\d{3}-([a-z0-9-]+)\.(png|xml)")

def need(ok,msg):
    if not ok: raise AssertionError(msg)

def sha(data):
    return hashlib.sha256(data).hexdigest()

def file_sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def member(d,n,cap):
    p=d/n
    need(p.is_file() and not p.is_symlink() and p.resolve(strict=True).parent==d
         and 0<p.stat().st_size<=cap,"Unsafe or incomplete evidence member")
    return p.read_bytes()

def exact_renderer():
    versions={"poppler-utils":"24.02.0-1ubuntu9.11","tesseract-ocr":"5.3.4-1build5",
              "tesseract-ocr-eng":"1:4.1.0-2"}
    for name,pinned in versions.items():
        pkg=subprocess.check_output(["dpkg-query","-W","-f="+chr(36)+"{Version}",name],
                                    timeout=12).decode().strip()
        need(pkg==pinned,"Unpinned proof prerequisite")
    model=Path("/usr/share/tesseract-ocr/5/tessdata/eng.traineddata")
    bins={name:str(Path("/usr/bin")/name) for name in ("pdfinfo","pdftoppm","tesseract")}
    return bins,{"packages":versions,
                 "binaries":{name:file_sha(Path(path)) for name,path in bins.items()},
                 "english_model":file_sha(model)}


def stage_one(ctx,job,fixture,pages):
    need(tuple(fixture.REMOTES)==("/sdcard/Download","/sdcard/Android/data/com.scanwhirl.app.test/files/m07_fixtures"),
         "Fixture route changed")
    data=pages.pdf_bytes(TITLE)
    need(len(data)==1876 and sha(data)==FIXTURE_SHA,"Unexpected synthetic import")
    f=job/(TITLE+".pdf")
    with f.open("xb") as dest:dest.write(data)
    for d in fixture.REMOTES:
        ctx.adb("shell","mkdir","-p",d,check=True,timeout=12)
        fixture.Fixtures._put(ctx,f,d)
    fixture.Fixtures.import_exact(ctx,TITLE)

def library_theme_sample(atlas, root, resumed, focused):
    """Positive, native app-owned Library state, never missing-toggle inference."""
    owner=(PKG,"ShellActivityCyan")
    if root is None or atlas.top_screen(resumed)!=owner or atlas.top_screen(focused)!=owner:
        return None
    items=list(root.iter("node"))
    if any(n.get("resource-id")==PKG+":id/swSheetRoot" or
           n.get("package") in {"com.android.permissioncontroller","com.google.android.permissioncontroller"}
           for n in items):
        return None
    def at(rid=None,desc=None):
        matches=[n for n in items if n.get("package")==PKG and
                 (rid is None or n.get("resource-id")==PKG+":id/"+rid) and
                 (desc is None or n.get("content-desc")==desc)]
        if len(matches)!=1:return None
        node=matches[0]; box=atlas.parse_bounds(node.get("bounds"))
        if (not box or node.get("clickable")!=node.get("enabled") or node.get("enabled")!="true"
                or not (0<=box[0]<box[2]<=1080 and 0<=box[1]<box[3]<=2400)
                or min(box[2]-box[0],box[3]-box[1])<126):
            return None
        return node,tuple(box)
    home=at(rid="swHomeSearch"); nav=at(rid="swNavLibrary")
    to_light=at(desc="Switch to light theme"); to_dark=at(desc="Switch to dark theme")
    actions=[n for n in items if n.get("package")==PKG and n.get("content-desc") in
             ("Switch to light theme","Switch to dark theme")]
    if not home or not nav or len(actions)!=1 or bool(to_light)==bool(to_dark):return None
    mode,action=("Dark",to_light) if to_light else ("Light",to_dark)
    if action[1][3]>home[1][1] or home[1][3]>nav[1][1]:return None
    return (mode,action[1],home[1],nav[1]),action[0]


def settled_library(ctx,atlas,expected=None,timeout=21):
    until=time.monotonic()+timeout
    previous=None
    while time.monotonic()<until:
        first=ctx.current_window()
        root=ctx.hierarchy(force=True)
        windows=ctx.adb("shell","dumpsys","window","displays",timeout=10,check=True)
        focused=[line.strip() for line in windows.splitlines() if line.strip().startswith("mCurrentFocus=")]
        current=ctx.current_window()
        sample=(library_theme_sample(atlas,root,current,focused[0])
                if len(focused)==1 and atlas.top_screen(first)==atlas.top_screen(current) else None)
        if sample is None or (expected is not None and sample[0][0]!=expected):
            previous=None
        elif sample[0]==previous:
            return root,sample[0][0],sample[1]
        else:
            previous=sample[0]
        ctx.sleep(.35)
    raise AssertionError("Ordinary Library and theme action did not settle")


def main():
    env=os.environ
    need(sys.platform=="linux" and env.get("RUNNER_ENVIRONMENT")=="github-hosted"
         and env.get("GITHUB_ACTIONS")=="true" and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME")=="push" and env.get("GITHUB_REF")==REF and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),"Not exact hosted Compress")
    item=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"compress-measured-proof"
    binding=json.loads(member(item,"one-stock.json",20000))
    pin=json.loads(member(HERE,"stock-pins.json",20000))
    APK=pin["apk_sha256"]
    need(SAFE.fullmatch(APK) and pin["product_sha"]==PRODUCT and pin["gate_run"]==51380955463
         and type(pin["stock_run"]) is int and pin["stock_run"]>pin["gate_run"],"Wrong R2 stock pin")
    root=Path(env["MUSE_B_PRODUCT_TREE"]).resolve(strict=True)
    out=Path(env["OUT"]).resolve()
    apk=Path(env["APK"]).resolve(strict=True)
    need(binding["product"]==PRODUCT and binding["proof"]==env["GITHUB_SHA"] and binding["stock"]==pin["stock_run"]
         and binding["gate"]==51380955463 and binding["apk_sha256"]==APK and binding["apk_bytes"]==pin["apk_bytes"]
         and apk==item/"app-debug.apk" and file_sha(apk)==APK and root==item/"product"
         and out==item/"raw" and not out.exists(),"Wrong original binary and source")
    need(subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
         "Not the detached exact app source")
    out.mkdir()
    diag=item/"diagnostics"; diag.mkdir()
    phase="verify-host-and-app"
    try:
        need(all(sha(member(HERE,n,230_000))==digest for n,digest in HELPERS.items()),"Review helpers changed")
        phase="pin-host-renderer"
        binaries,host=exact_renderer()
        sys.path.insert(0,str(root/"tools/e2e"))
        import atlas
        import b_tags_probe as fixture_guard
        import b_fixtures as fixture
        import exact_input_geometry as geometry
        import compress_fixture as pages
        from compress_fixture_setup import isolate,ALL as SETUP_PHASES
        from compress_measured_probe import walk
        ctx=atlas.JourneyContext("muse-compress-measured")
        fixture_guard.PRODUCT=PRODUCT; fixture_guard.APK_BYTES=binding["apk_bytes"]
        fixture_guard.APK_SHA256=APK; fixture_guard.STOCK_RUN=binding["stock"]
        phase="bind-hosted-emulator-apk"
        fixture_guard.verified_environment(ctx,fixture.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Unexpected display")
        atlas.declare_core_states()
        phase="launch-own-library"
        need(ctx.launch(),"Real Library startup failed")
        root,mode,action=settled_library(ctx,atlas)
        if mode=="Dark":
            phase="settle-explicit-light"
            need(ctx.tap_node(root,action),"Owned Light action was not dispatched")
            settled_library(ctx,atlas,expected="Light")
        phase="verify-light-frame"
        atlas.capture("shell","theme-light",["Library","Theme: light"],
                      "Light theme reached through the normal header action",state="leg-light",
                      state_min_mean=atlas.LIGHT_MIN_MEAN)
        need(atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured",
             "No actual app-owned Light startup")
        phase="isolate-fixture-output"
        def setup_phase(label):
            nonlocal phase
            need(label in SETUP_PHASES,"Unreviewed fixture setup stage")
            phase=label
        isolate(ctx,atlas,setup_phase)
        phase="real-single-pdf-import"
        stage_one(ctx,item,fixture,pages)
        measured={"product":PRODUCT,"proof_sha":binding["proof"],"review_ref":REF,"stock_profile_counts":COUNTS,
                  "full_gate":binding["gate"],"stock_run":binding["stock"],"stock_attempt":pin["stock_attempt"],
                  "apk_archive_sha256":pin["apk_archive_sha256"],"apk_sha256":APK,"apk_bytes":binding["apk_bytes"],
                  "fixture_source_bytes":1876,"fixture_source_sha256":FIXTURE_SHA,"fixture_native_import_passed":True}
        phase="measured-action"
        result=walk(ctx,atlas=atlas,binding=measured,geometry_helper=geometry,binaries=binaries,evidence_dir=out)
        phase="verify-compress-evidence"
        need(file_sha(apk)==APK and atlas.collect_crashes()==0 and not atlas.CAPTURE_FAILURES and not atlas.ERRORS
             and all(x.get("app")=="Pixel Launcher" for x in atlas.ANRS),"Failed native evidence or changed binary")
        fit,miss=(result["outcomes"][k] for k in ("fit","miss"))
        absent=miss.get("no_publication") is True
        need(result.get("status")=="PASS" and result["product"]==PRODUCT and result["proof_sha"]==binding["proof"]
             and result["apk_sha256"]==APK and result["stock_run"]==binding["stock"] and result["merge_evidence"] is False
             and result["source_unchanged"] is True and result["auto_copy_off_checked"] is True
             and result["no_save_undo_or_share_dispatched"] is True and SAFE.fullmatch(result["source_pdf_sha256"])
             and fit["byte_limit"]==result["source_pdf_bytes"]*9//10_000*1000
             and 0<fit["measured_bytes"]<=fit["byte_limit"]<result["source_pdf_bytes"]
             and miss["byte_limit"]==1 and miss["entered"]=="1 B"
             and (absent or 1<miss["measured_bytes"]<result["source_pdf_bytes"]),"Inconsistent byte outcome")
        for hit in (fit,) if absent else (fit,miss):
            need(hit["rendered_readable_pages_in_order"]==[1,2,3] and SAFE.fullmatch(hit["output_sha256"]),
                 "No three real readable ordered renderings")
        accepted={}; pairs=set()
        names=STATE|{"measured-refused-receipt" if absent else "measured-miss-receipt"}
        for name,digest in result["sha256"].items():
            m=ASSET.fullmatch(name)
            need(m and m[1] in names and (m[1],m[2]) not in pairs and SAFE.fullmatch(digest),
                 "Unexpected native evidence member")
            pairs.add((m[1],m[2]))
            data=member(out,name,4_000_000)
            need(sha(data)==digest,"Raw capture bytes changed")
            if m[2]=="png":
                need(data[:8]==b"\x89PNG\r\n\x1a\n" and data[12:16]==b"IHDR"
                     and struct.unpack(">II",data[16:24])==(1080,2400),"Capture not exact 1080x2400 PNG")
            else:
                tree=ET.fromstring(data)
                need(tree.tag=="hierarchy" and tree.get("rotation")=="0" and
                     any(n.get("package")==PKG for n in tree.iter("node")),"Not an app-owned native hierarchy")
            accepted[name]=data
        need(pairs=={(s,t) for s in names for t in ("png","xml")},"Incomplete Compress raw pairs")
        pending=item/"verified-before-publish"; final=item/"verified"
        need(not pending.exists() and not final.exists(),"Unexpected artifact directory")
        pending.mkdir()
        for n,data in accepted.items():
            with (pending/n).open("xb") as dest:dest.write(data)
            need(file_sha(pending/n)==result["sha256"][n],"Copy bytes changed")
        manifest={"status":"PASS","merge_evidence":False,"binding":binding,
                  "run":int(env["GITHUB_RUN_ID"]),"attempt":int(env["GITHUB_RUN_ATTEMPT"]),
                  "ordinary_fixture":TITLE,"fixture_pdf_sha256":FIXTURE_SHA,
                  "rendering_tools":host,"receipt":result}
        with (pending/"manifest.json").open("xb") as dest:
            dest.write(json.dumps(manifest,indent=2,ensure_ascii=True).encode()+b"\n")
        pending.rename(final)
        print("EXACT COMPRESS WITNESS PASS; actual measured caps and readable ordered fictional pages",flush=True)
        return 0
    except Exception as ex:
        expected={"host_and_apk","one_readable_original","unchanged_original_and_capture_set"}
        expected|={k+"_"+s for k in ("fit","miss") for s in (
            "open_tools_and_source","name_entry","real_custom_entry_above_ime",
            "submit_and_settle","actual_bytes_and_readability","truthful_visible_receipt")}
        cause=str(ex).removeprefix("measured-compress-held:")
        if phase=="measured-action" and str(ex).startswith("measured-compress-held:") and cause in expected:
            phase=cause
        with (diag/"bounded-stage.json").open("xb") as f:
            f.write(json.dumps({"status":"HOLD","phase":phase,"error_class":type(ex).__name__},
                               ensure_ascii=True).encode()+b"\n")
        print("EXACT COMPRESS WITNESS HELD",phase,type(ex).__name__,flush=True)
        return 4


if __name__=="__main__":
    raise SystemExit(main())
