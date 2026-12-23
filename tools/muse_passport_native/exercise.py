"""Run only the exact synthetic Passport selection witness on the official APK."""
from pathlib import Path
import hashlib,json,os,re,subprocess,sys
HERE=Path(__file__).resolve().parent
PRODUCT="e0b78369c1738f5f892c1608246e4084a67401c0"
REF="refs/heads/review/muse-passport-atlas-pace-native"
HASHES={
 "passport_probe.py":"6f88b7392d72ee7680e8a74e245b313209acf291ceb7b10a1ec99402c23687bb",
 "exact_input_geometry.py":"69b3885a405e9a1c7ac800c8be1cee39cad8fb32b7795b72cc50de8f5caf4f8f",
}
SMALL=("small24",24,640,1136,2.0)
MODERN={(leg,35,1080,2400,2.625) for leg in ("hindi","light")}

def need(ok,msg):
    if not ok: raise AssertionError(msg)

def digest(file):
    with file.open("rb") as f: return hashlib.file_digest(f,"sha256").hexdigest()

def safe(file,root,maximum):
    need(file.is_file() and not file.is_symlink() and file.resolve(strict=True).parent==root
         and 0<file.stat().st_size<=maximum,"unsafe or missing artifact")
    return file.read_bytes()

def main():
    e=os.environ
    need(sys.platform=="linux" and e.get("RUNNER_ENVIRONMENT")=="github-hosted" and e.get("RUNNER_OS")=="Linux"
         and e.get("GITHUB_ACTIONS")=="true" and e.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl"
         and e.get("GITHUB_EVENT_NAME")=="push" and e.get("GITHUB_REF")==REF
         and re.fullmatch(r"emulator-\d+",e.get("ANDROID_SERIAL","")),"wrong hosted boundary")
    tmp=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"passport-native-proof"
    root=Path(e["MUSE_PASSPORT_PRODUCT_TREE"]).resolve(strict=True)
    apk=Path(e["APK"]).resolve(strict=True)
    out=Path(e["OUT"]).resolve()
    need(root==tmp/"product" and apk==tmp/"app-debug.apk" and out==tmp/"raw" and not out.exists(),"wrong proof tree")
    pin=json.loads(safe(tmp/"one-stock.json",tmp,10000))
    need(pin["product"]==PRODUCT and pin["proof"]==e["GITHUB_SHA"] and type(pin["stock_run"]) is int and pin["stock_run"]>51380955463
         and pin["full_gate"]==51380955463 and pin["stock_counts"]==[85,75,76,77,77]
         and apk.stat().st_size==pin["apk_bytes"] and digest(apk)==pin["apk_sha256"],"wrong exact binding")
    need(subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],timeout=15).decode().strip()==PRODUCT,
         "wrong official source")
    out.mkdir()
    failed=tmp/"diagnostics"; failed.mkdir()
    phase="verify-and-start"
    detail={}
    leg=e["LEG"]
    try:
        need(all(digest(HERE/n)==h for n,h in HASHES.items()),"proof sources changed")
        sys.path.insert(0,str(root/"tools/e2e"))
        import atlas
        from passport_probe import walk
        from exact_input_geometry import ime
        atlas.device_size_and_density()
        profile=(leg,int(e["API_LEVEL"]),atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)
        need(profile==SMALL or profile in MODERN,"wrong native profile")
        atlas.declare_core_states()
        ctx=atlas.JourneyContext("muse-passport-atlas-pace-native")
        ctx.adb("logcat","-c",check=True,timeout=15)
        need(ctx.launch(),"exact app failed to launch")
        if leg=="light":
            atlas.ensure_light_theme()
            need(atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured","actual Light not verified")
        elif leg=="hindi":
            atlas.ensure_hindi_locale()
            need(atlas.hindi_active(ctx.hierarchy(force=True)),"actual Hindi not verified")
        def report(row):
            detail.update(row)
        phase="direct-preset-proof"
        result=walk(ctx,atlas,ime,pin,out,leg,report)
        phase="verify-and-publish"
        need(digest(apk)==pin["apk_sha256"] and atlas.collect_crashes()==0 and not atlas.CAPTURE_FAILURES and not atlas.ERRORS
             and all(x.get("app")=="Pixel Launcher" for x in atlas.ANRS),"unreviewed app crash or evidence error")
        need(result["status"]=="PASS" and result["product"]==PRODUCT and result["proof"]==pin["proof"]
             and result["apk_sha256"]==pin["apk_sha256"] and result["stock_run"]==pin["stock_run"]
             and result["profile"]==leg and result["merge_evidence"] is False
             and result["photo_camera_or_save_activated"] is False,"wrong witness identity")
        actions=result["actions"]
        need(set(actions)=={"create","search","form"} and actions["search"]["actual_query"]=="passport"
             and actions["form"]["actual_query"]=="form","missing actual distinct entry paths")
        for k,dim,dpi in (("create",[413,531],300),("search",[413,531],300),("form",[200,230],200)):
            need(actions[k]["dimensions_px"]==dim and actions[k]["selected_dpi"]==dpi,"incorrect observed preset")
        names=result["sha256"]
        need(len(names)==16,"wrong evidence pair count")
        data={}
        for n,h in names.items():
            need(re.fullmatch(r"\d{3}-[a-z0-9-]+\.(png|xml)",n) and re.fullmatch("[a-f0-9]{64}",h),"unexpected evidence name")
            raw=safe(out/n,out,3_000_000)
            need(hashlib.sha256(raw).hexdigest()==h,"raw evidence changed")
            data[n]=raw
        pending=tmp/"verified-pending"; final=tmp/"verified"
        pending.mkdir()
        for n,raw in data.items():
            with (pending/n).open("xb") as f:f.write(raw)
        manifest={"run":int(e["GITHUB_RUN_ID"]),"attempt":int(e["GITHUB_RUN_ATTEMPT"]),
                  "binding":pin,"receipt":result}
        with (pending/"manifest.json").open("xb") as f:
            f.write(json.dumps(manifest,indent=2,ensure_ascii=True).encode()+b"\n")
        pending.rename(final)
        print("PASSPORT NATIVE PROOF PASS",leg,flush=True)
        return 0
    except Exception as exc:
        limited={"status":"HOLD","phase":detail.get("phase",phase),"error_class":type(exc).__name__,"leg":leg}
        with (failed/"bounded-stage.json").open("xb") as f:
            f.write(json.dumps(limited,ensure_ascii=True).encode()+b"\n")
        print("PASSPORT NATIVE PROOF HOLD",leg,limited["phase"],type(exc).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
