"""One fresh hosted Android Paper proof, exact previously passed synthetic QA APK."""
from pathlib import Path
import hashlib,json,os,re,struct,subprocess,sys
import xml.etree.ElementTree as ET

HERE=Path(__file__).resolve().parent
PRODUCT="0b2d13c67f92d3cef85c7d0f670671d6dbc7ffd1"
REF="refs/heads/review/muse-paper-committed-crop"
APK="22da0f494cc0dfdf29f8271e7705de0b59e9b5dd587ece375f4e2a710c458612"
COUNTS={"light":85,"dark":75,"hindi":76,"font200":77,"small24":77}
TITLE="atlas-qa-fixture-paper"
PKG="com.scanwhirl.app.test"
FIXTURE_SHA="91e3dae3c59176283aa88465ebbfe766cc7e94d899eb0363c19c9f406c66069a"
STATE={"intake-cancel-first-photo","intake-cancel-second-photo","b-cancel-restored-no-draft",
       "intake-confirm-both","b-exact-copy-and-original","b-before-manual-crop",
       "b-free-crop-registration","b-after-manual-crop",*(f"saved-paper-{i}" for i in range(1,6))}
HELPERS={
    "b_paper_probe.py":"1cab92bdc26fe8f6def727180b9f1263875a9c4b136f2b63b882c54eb73d5c47",
    "picker_visual.py":"30738501531d0075f4981d712dc0896c4f09b834e43e65986f6a39d61b2a1dfc",
    "generate_workshop.py":"225d4f0740bf6a3dbf5cfe98a06bc3a3c49150f7d85117ed2934456f122817c9",
    "b_fixtures.py":"457375a6c0ad09586b34da93e509d6f2e1420721b60f2dd5fa2970eb1684eabb",
    "b_tags_probe.py":"90f65e7c58a1b8f9bfd121f50acb43e5d18d0e48d6f9a4f2260c71e06a01d325",
    "paper_committed_crop_probe.py":"d9eabd5c58943bcb6ff1a3c6281c8aa01e2bee76bb89e13f24d3ab4d4dc5726b",
    "fixture_settings.py":"73973c7ff032e660b98a11f96683fcbd1d4b6c63d13e3cca3a79cf7ddf8d1496",
}
PICKERS={"wait-real-picker","before-B","before-C","before-confirm","after-confirm","other"}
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
    pkg=subprocess.check_output(["dpkg-query","-W","-f="+chr(36)+"{Version}","poppler-utils"],
                                timeout=12).decode().strip()
    need(pkg=="24.02.0-1ubuntu9.11","Unpinned renderer")
    return {"ubuntu_poppler_utils":pkg,**{
        tool:file_sha(Path("/usr/bin")/tool) for tool in ("pdfinfo","pdftoppm")}}

def stage_one(ctx,job,fixture):
    need(tuple(fixture.REMOTES)==("/sdcard/Download","/sdcard/Android/data/com.scanwhirl.app.test/files/m07_fixtures"),
         "Fixture route changed")
    data=fixture.pdf_bytes(TITLE)
    need(len(data)==1969 and sha(data)==FIXTURE_SHA,"Unexpected synthetic import")
    f=job/(TITLE+".pdf")
    with f.open("xb") as dest:dest.write(data)
    for d in fixture.REMOTES:
        ctx.adb("shell","mkdir","-p",d,check=True,timeout=12)
        fixture.Fixtures._put(ctx,f,d)
    fixture.Fixtures.import_exact(ctx,TITLE)

def main():
    env=os.environ
    need(sys.platform=="linux" and env.get("RUNNER_ENVIRONMENT")=="github-hosted"
         and env.get("GITHUB_ACTIONS")=="true" and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME")=="push" and env.get("GITHUB_REF")==REF and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),"Not exact hosted Paper")
    item=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"paper-committed-crop-proof"
    binding=json.loads(member(item,"one-stock.json",20000))
    root=Path(env["MUSE_B_PRODUCT_TREE"]).resolve(strict=True)
    out=Path(env["OUT"]).resolve()
    apk=Path(env["APK"]).resolve(strict=True)
    need(binding["product"]==PRODUCT and binding["proof"]==env["GITHUB_SHA"] and binding["stock"]==51326058854
         and binding["gate"]==51324295142 and binding["apk_sha256"]==APK and binding["apk_bytes"]==58982132
         and apk==item/"app-debug.apk" and file_sha(apk)==APK and root==item/"product"
         and out==item/"raw" and not out.exists(),"Wrong original binary and source")
    need(subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=10).decode().strip()==PRODUCT,
         "Not the detached exact app source")
    out.mkdir()
    diag=item/"diagnostics"; diag.mkdir()
    phase="verify-host-and-app"
    try:
        need(all(sha(member(HERE,n,230_000))==digest for n,digest in HELPERS.items()),"Review helpers changed")
        renderer=exact_renderer()
        sys.path.insert(0,str(root/"tools/e2e"))
        import atlas
        import b_tags_probe as fixture_guard
        import b_fixtures as fixture
        import picker_visual as media
        from fixture_settings import isolate_fixture_output
        from paper_committed_crop_probe import walk
        ctx=atlas.JourneyContext("paper-committed-crop")
        fixture_guard.PRODUCT=PRODUCT; fixture_guard.APK_BYTES=binding["apk_bytes"]
        fixture_guard.APK_SHA256=APK; fixture_guard.STOCK_RUN=binding["stock"]
        fixture_guard.verified_environment(ctx,fixture.TITLES)
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Unexpected display")
        atlas.declare_core_states()
        need(atlas.ensure_light_theme() is not False and atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured",
             "No actual app-owned Light startup")
        phase="isolate-fixture-output"
        isolate_fixture_output(ctx,atlas,fixture_guard)
        phase="real-single-pdf-import"
        stage_one(ctx,item,fixture)
        loaded=sys.modules.pop("b_paper_probe",None)
        need(loaded is not None and Path(loaded.__file__).resolve(strict=True)==HERE/"b_paper_probe.py",
             "Unexpected helper wiring")
        phase="seed-only-canonical-b-and-c"
        photos=item/"fictional-photos"
        subprocess.run([sys.executable,"-B",str(HERE/"generate_workshop.py"),"--out",str(photos)],
                       check=True,timeout=45,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
        photo_inputs=tuple(photos/n for n in ("02-B-edges.png","03-C-record.png"))
        media.stage_photo_pair(ctx,photo_inputs)
        exact={"product_sha":PRODUCT,"proof_sha":binding["proof"],"stock_counts":COUNTS,
               "stock_run":binding["stock"],"gate_run":binding["gate"],"apk_bytes":binding["apk_bytes"],"apk_sha256":APK}
        def picker_failure(report):
            need(set(report)=={"stage","allowlisted_picker_resumed","allowlisted_picker_focused"}
                 and report["stage"] in PICKERS
                 and all(type(report[k]) is bool for k in ("allowlisted_picker_resumed","allowlisted_picker_focused")),
                 "Unexpected picker diagnostics")
            # If a prior attempt proved an ambiguous OS picker it cannot silently resume anyway.
            with (diag/"picker-owner-stage.json").open("xb") as p:
                p.write(json.dumps(report,ensure_ascii=True).encode()+b"\n")
        paper_phase={"open-and-pin-original","cancel-real-photo-intake","insert-two-verified-photos",
                     "apply-manual-free-crop","save-one-copy-after-crop",
                     "render-five-committed-pdf-pages","reopen-saved-copy-and-five-pages"}
        def report_stage(next_phase):
            nonlocal phase
            need(next_phase in paper_phase,"Unexpected Paper phase")
            phase=next_phase
        phase="actual-cancel-insert-crop-and-save"
        result=walk(ctx,binding=exact,photo_inputs=photo_inputs,fixture_sha256=FIXTURE_SHA,
                    report_failure=picker_failure,report_stage=report_stage,sources={"legacy":HERE/"b_paper_probe.py",
                    "visual":HERE/"picker_visual.py","fixtures":HERE/"b_fixtures.py"})
        phase="verify-entire-same-apk-paper-proof"
        need(file_sha(apk)==APK and atlas.collect_crashes()==0 and not atlas.CAPTURE_FAILURES and not atlas.ERRORS
             and all(x.get("app")=="Pixel Launcher" for x in atlas.ANRS),"Failed native evidence or changed binary")
        need(result["product_sha"]==PRODUCT and result["apk_sha256"]==APK and result["merge_evidence"] is False
             and result["saved_copy_once_after_manual_crop"] is True and result["page_order"]==["A1","B-cropped","C","A2","A3"]
             and result["committed_copy_bytes"]>512 and len(result["original_page_sha256"])==3
             and all(SAFE.fullmatch(h) for h in [result["original_pdf_sha256"],result["committed_copy_pdf_sha256"],*result["original_page_sha256"]]),
             "Missing positive original and copy identity")
        rendered=result["committed_pdf_page_receipts"]
        need([q["index"] for q in rendered]==[1,2,3,4,5]
             and len({q["render_fingerprint"] for q in rendered})==5,
             "No distinct committed render proof per page")
        accepted={}; pairs=set()
        for name,digest in result["raw_png_xml_sha256"].items():
            m=ASSET.fullmatch(name)
            need(m and m[1] in STATE and (m[1],m[2]) not in pairs and SAFE.fullmatch(digest),
                 "Unexpected native evidence member")
            pairs.add((m[1],m[2]))
            data=member(out,name,3_000_000)
            need(sha(data)==digest,"Raw capture bytes changed")
            if m[2]=="png":
                need(data[:8]==b"\x89PNG\r\n\x1a\n" and data[12:16]==b"IHDR"
                     and struct.unpack(">II",data[16:24])==(1080,2400),"Capture not exact 1080x2400 PNG")
            else:
                tree=ET.fromstring(data)
                need(tree.tag=="hierarchy" and tree.get("rotation")=="0" and
                     any(n.get("package")==PKG for n in tree.iter("node")),"Not an app-owned native hierarchy")
            accepted[name]=data
        need(pairs=={(s,t) for s in STATE for t in ("png","xml")},"Incomplete Paper raw pairs")
        pending=item/"verified-before-publish"; final=item/"verified"
        need(not pending.exists() and not final.exists(),"Unexpected artifact directory")
        pending.mkdir()
        for n,data in accepted.items():
            with (pending/n).open("xb") as dest:dest.write(data)
            need(file_sha(pending/n)==result["raw_png_xml_sha256"][n],"Copy bytes changed")
        manifest={"status":"PASS","merge_evidence":False,"binding":binding,
                  "run":int(env["GITHUB_RUN_ID"]),"attempt":int(env["GITHUB_RUN_ATTEMPT"]),
                  "ordinary_fixture":TITLE,"fixture_pdf_sha256":FIXTURE_SHA,
                  "rendering_tool":renderer,"receipt":result}
        with (pending/"manifest.json").open("xb") as dest:
            dest.write(json.dumps(manifest,indent=2,ensure_ascii=True).encode()+b"\n")
        pending.rename(final)
        print("EXACT PAPER COMMITTED CROP WITNESS PASS; five ordered fictional pages",flush=True)
        return 0
    except Exception as ex:
        with (diag/"bounded-stage.json").open("xb") as f:
            f.write(json.dumps({"status":"HOLD","phase":phase,"error_class":type(ex).__name__},
                               ensure_ascii=True).encode()+b"\n")
        print("EXACT PAPER WITNESS HELD",phase,type(ex).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
