"""One exact QA APK, one hosted English portrait emulator, two independently gated fictional witnesses."""
from pathlib import Path
import hashlib, json, os, re, shutil, sys

HERE=Path(__file__).resolve().parent
PROFILE_COUNTS={"light":85,"dark":75,"hindi":76,"font200":77,"small24":77}
REF="refs/heads/review/muse-screen-clarity-finish-native"
PRODUCT="4c69dc662dfbd1e3c549b7ed84def7aa76940ac8"
TEST_PKG="com.scanwhirl.app.test"


def need(ok,label):
    if not ok:
        raise AssertionError(label)

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def save_json(dest, data):
    assert not dest.exists()
    raw=json.dumps(data,indent=2,ensure_ascii=True).encode("ascii")
    assert len(raw)<=180000
    dest.write_bytes(raw)

def checked_pass(lane,result,binding):
    need(result["product_sha"]==binding["product"] and result["apk_sha256"]==binding["apk_sha256"]
         and result["merge_evidence"] is False,"Exact action evidence binding")
    if lane=="Tags":
        from finish_tags_probe import CAPTURES
        need(result["status"]=="PASS" and set(result["evidence"])==CAPTURES
             and result["stock_run"]==binding["stock"],"Missing exact Tags pass or eight real observation states")
        out={}
        for w in result["evidence"].values():
            for ext in ("png","xml"):
                name=w[ext]
                need(re.fullmatch(r"\d{3}-[a-z0-9-]+\."+ext,name) and name not in out,"Invalid duplicate Tags capture name")
                out[name]=w[ext+"_sha256"]
        return out
    need(lane=="Paper" and result["crop_is_unsaved_draft"] is True and result["manual_crop_slot"]==2
         and result["saved_named_copy_five_painted_pages"] is True and result["cancelled_batch_kept_three_painted_pages"] is True
         and result["unchanged_rendered_neighbors"]==[1,3],"Missing positive Paper outcomes")
    out=dict(result["raw_png_xml_sha256"])
    for slug in ("intake-cancel-first-photo","intake-cancel-second-photo","b-cancel-restored-no-draft",
                 "intake-confirm-both","b-exact-copy-and-original","b-before-manual-crop",
                 "b-free-crop-registration","b-after-manual-crop"):
        matches=[re.fullmatch(r"\d{3}-"+slug+r"\.(png|xml)", name) for name in out]
        need(sorted(m.group(1) for m in matches if m)==["png","xml"],"Missing exact required Paper pair")
    return out

def stage_pdfs(ctx, job, module):
    # Source is entirely generated locally in this fresh disposable emulator lane.
    # Real Import/Keep clicks are still required; the host does not write to the app's library.
    for directory in module.REMOTES:
        ctx.adb("shell","mkdir","-p",directory,check=True,timeout=12)
    for title in module.TITLES:
        f=job/(title+".pdf")
        need(not f.exists(),"Unexpected pre-existing fixture")
        f.write_bytes(module.pdf_bytes(title))
        for directory in module.REMOTES:
            module.Fixtures._put(ctx,f,directory)


def main():
    env=os.environ
    need(env.get("RUNNER_ENVIRONMENT")=="github-hosted" and env.get("GITHUB_ACTIONS")=="true"
         and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl" and env.get("GITHUB_REF")==REF
         and env.get("GITHUB_EVENT_NAME")=="push" and env.get("LEG")=="light"
         and re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),"Hosted modern QA witness only")
    job=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"muse-b"
    binding=json.loads((job/"one-stock.json").read_text())
    output=Path(env["OUT"]).resolve()
    need(output==job/"raw" and not output.exists() and env["GITHUB_SHA"]==binding["proof"]
         and binding["stock"]==50968283125 and binding["gate"]==50966932157 and binding["product"]==PRODUCT,
         "Wrong official or proof binding")
    output.mkdir()
    product=Path(env["MUSE_B_PRODUCT_TREE"]).resolve(strict=True)
    need(product==job/"product","Unexpected product tree")
    diag=job/"diagnostics"; diag.mkdir()
    tag_diag=diag/"tags"; tag_diag.mkdir()
    phase="startup"
    complete={}; failed={}; files={}
    try:
        sys.path.insert(0,str(product/"tools/e2e"))
        import atlas
        import b_fixtures
        from b_paper_probe import guard, walk_paper
        from finish_tags_probe import walk_finish_tags
        import picker_visual
        ctx=atlas.JourneyContext("muse-finish-native")
        ctx.adb("logcat","-c",check=True,timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Expected stock API35/411.4 proxy")
        atlas.declare_core_states()
        need(atlas.ensure_light_theme() is not False and atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured","No actual Light startup")
        guard(ctx)
        phase="import-three-fictional-pdfs"
        stage_pdfs(ctx,job,b_fixtures)
        for title in b_fixtures.TITLES[1:]+b_fixtures.TITLES[:1]:
            b_fixtures.Fixtures.import_exact(ctx,title)
        need(not atlas.CAPTURE_FAILURES,"Native stock startup/fixture capture failed")
        pins={"product_sha":binding["product"],"stock_state_counts":PROFILE_COUNTS,"stock_run":binding["stock"],
              "apk_bytes":binding["apk_bytes"],"apk_sha256":binding["apk_sha256"],"review_ref":REF,"wrapper_sha":env["GITHUB_SHA"]}
        def tags():
            return walk_finish_tags(ctx,pins=pins,v2_source=HERE/"b_tags_probe.py",evidence_dir=output,diagnostic_dir=tag_diag)
        def paper():
            # Leave any modal or incomplete Tags view without writing app data. The exact
            # ordinary imported records remain and the real Paper route reopens by name.
            ctx.adb("shell","am","force-stop",TEST_PKG,check=True,timeout=15)
            class MediaFixture(b_fixtures.Fixtures):
                def pick_two(self,ctx,names):
                    def failure(payload):
                        save_json(diag/"paper-picker-sanitized.json",payload)
                    picker_visual.picks(ctx,names,self.photo_inputs,failure=failure)
            fixture=MediaFixture(job/"fictional-photos")
            picker_visual.stage_photo_pair(ctx,fixture.photo_inputs)
            return walk_paper(ctx,fixture=fixture)
        for lane,operation in (("Tags",tags),("Paper",paper)):
            phase=lane
            try:
                before=len(atlas.CAPTURE_FAILURES)
                result=operation()
                need(len(atlas.CAPTURE_FAILURES)==before,"A lane had a capture failure")
                out=checked_pass(lane,result,binding)
                need(not (set(out)&set(files)),"Conflicting raw names across independently verified lanes")
                files.update(out); complete[lane]=result
                print("EXACT DIRECT LANE PASS",lane,flush=True)
            except Exception as error:
                failed[lane]=type(error).__name__
                print("EXACT DIRECT LANE HELD",lane,failed[lane],flush=True)
        phase="publish-only-complete-ordinary-lanes"
        need(sha(Path(env["APK"]))==binding["apk_sha256"] and atlas.collect_crashes()==0 and not atlas.ERRORS and
             not any(e.get("app")!="Pixel Launcher" for e in atlas.ANRS),"Changed APK or unexpected native errors")
        if complete:
            need(0<len(files)<=64,"Native artifacts exceeded agreed bounds")
            for name,digest in files.items():
                need(re.fullmatch(r"\d{3}-[a-z0-9-]+\.(png|xml)",name) and re.fullmatch(r"[0-9a-f]{64}",digest),"Malformed raw capture reference")
                f=output/name
                need(not f.is_symlink() and f.resolve().parent==output and f.stat().st_size<=3_000_000 and sha(f)==digest,
                     "Reviewed raw artifact rehash refused")
            pending=job/"verified-before-publish"
            dst=job/"verified"
            need(not pending.exists() and not dst.exists(),"Unexpected verified publication path")
            pending.mkdir()
            for name,digest in files.items():
                f=pending/name
                shutil.copyfile(output/name,f)
                need(sha(f)==digest,"Copied evidence changed before atomic publication")
            save_json(pending/"action-proof.json",{"scope":"isolated English API35/411.4dp emulator","status":"PASS" if not failed else "PARTIAL",
                "merge_evidence":False,"binding":binding,"run":int(env["GITHUB_RUN_ID"]),"attempt":int(env["GITHUB_RUN_ATTEMPT"]),
                "verified_lanes":complete,"held_lanes":failed,"hashes":files})
            pending.rename(dst)
        if failed:
            save_json(diag/"review-lane-index.json",{"status":"PARTIAL" if complete else "FAIL","phase":phase,
                "verified_lanes":sorted(complete),"held_lanes":failed,"binding":binding})
            return 3
        print("EXACT SAME-APK NATIVE PASS; supplemental only",flush=True)
        return 0
    except Exception as error:
        f=diag/"review-lane-index.json"
        if not f.exists():
            save_json(f,{"status":"FAIL","phase":phase,"error_class":type(error).__name__,"binding":binding})
        # Never dump the full exception detail, full XML or any failed window.
        print("EXACT NATIVE RUN STOP",phase,type(error).__name__,flush=True)
        return 4

if __name__=="__main__":
    raise SystemExit(main())
