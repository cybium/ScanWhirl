"""One guarded modern Android emulator, reused exact APK, only ordinary fictional evidence."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys

HERE=Path(__file__).resolve().parent
BASE=HERE.parents[1]


def need(ok,label):
    if not ok:
        raise AssertionError(label)


def sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()


def main():
    env=os.environ
    need(env.get("RUNNER_ENVIRONMENT")=="github-hosted" and env.get("GITHUB_ACTIONS")=="true"
         and env.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl" and
         env.get("GITHUB_REF")=="refs/heads/review/muse-screen-clarity-b-native"
         and env.get("GITHUB_EVENT_NAME")=="push" and
         re.fullmatch(r"emulator-\d+",env.get("ANDROID_SERIAL","")),"Hosted review scope only")
    job=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"muse-b"
    binding=json.loads((job/"one-stock.json").read_text())
    output=Path(env["OUT"]).resolve()
    need(output==job/"raw" and not output.exists() and env["GITHUB_SHA"]==binding["proof"],
         "Wrong scope or nonempty capture directory")
    output.mkdir()
    product=Path(env["MUSE_B_PRODUCT_TREE"]).resolve(strict=True)
    need(product==job/"product","Unexpected source snapshot")
    sys.path.insert(0,str(product/"tools/e2e"))
    import atlas
    from b_fixtures import Fixtures, TITLES
    from b_paper_probe import walk_paper
    from b_tags_probe import walk_tags_and_vault

    ctx=atlas.JourneyContext("muse-b-native")
    ctx.adb("logcat","-c",check=True,timeout=15)
    atlas.device_size_and_density()
    need((atlas.WIDTH,atlas.HEIGHT,atlas.DENSITY)==(1080,2400,2.625),"Expected stock modern emulator")
    atlas.declare_core_states()
    phase="real-light-header"
    try:
        atlas.ensure_light_theme()
        need(atlas.STATE_RESULTS.get("leg-light",{}).get("status")=="captured",
             "No actual light startup")
        phase="stage only owned fictional inputs and import via UI"
        source=job/"fictional-photos"; adapter=Fixtures(source)
        adapter.stage(ctx,job)
        for title in TITLES[1:] + TITLES[:1]:
            print("Importing named fictional record:",title,flush=True)
            adapter.import_exact(ctx,title)
        phase="Tags and Vault Info"
        tag=walk_tags_and_vault(ctx,fixture_names=TITLES,evidence_dir=output)
        print("Verified exact tag persistence and informational modal",flush=True)
        phase="Paper cancellation, ordered copy, and one manual crop"
        paper=walk_paper(ctx,fixture=adapter)
        print("Verified ordered paper copy and physical Crop registration",flush=True)
        phase="verify action outputs and absence of app crashes"
        need(tag["product_sha"]==paper["product_sha"]==binding["product"] and
             tag["apk_sha256"]==paper["apk_sha256"]==binding["apk_sha256"] and
             paper["merge_evidence"] is False and paper["crop_is_unsaved_draft"] is True and
             paper["manual_crop_slot"]==2 and paper["saved_named_copy_five_painted_pages"] is True and
             paper["cancelled_batch_kept_three_painted_pages"] is True and
             paper["unchanged_rendered_neighbors"]==[1,3],"Action result binding")
        need(set(tag["evidence"])=={"b-tags-two-selected","b-tags-persisted-search",
               "b-tags-persisted-checked","b-vault-info-note"},"All Library witness states required")
        files=dict(paper["raw_png_xml_sha256"])
        for slug in ("intake-cancel-first-photo", "intake-cancel-second-photo",
                     "b-cancel-restored-no-draft", "intake-confirm-both",
                     "b-exact-copy-and-original", "b-before-manual-crop",
                     "b-free-crop-registration", "b-after-manual-crop"):
            found = [re.fullmatch(r"\d{3}-"+slug+r"\.(png|xml)", n) for n in files]
            need(sorted(m.group(1) for m in found if m)==["png","xml"],
                 "Missing required physical Paper capture pair: "+slug)
        for witness in tag["evidence"].values():
            for e in ("png","xml"):
                need(witness[e] not in files,"Conflicting specimen")
                files[witness[e]]=witness[e+"_sha256"]
        need(bool(files) and len(files)<=50,"Bounded positive native evidence")
        apk=Path(env["APK"])
        need(sha(apk)==binding["apk_sha256"] and not atlas.CAPTURE_FAILURES and
             not any(a.get("app")!="Pixel Launcher" for a in atlas.ANRS),
             "APK changed, capture failed, or non-launcher ANR")
        need(atlas.collect_crashes()==0 and not atlas.ERRORS,"Native execution reported errors")
        for name,s in files.items():
            need(re.fullmatch(r"\d{3}-[a-z0-9-]+\.(png|xml)",name) and
                 re.fullmatch(r"[0-9a-f]{64}",s),"Invalid capture manifest entry")
            f=output/name
            need(not f.is_symlink() and f.resolve().parent==output and f.stat().st_size<=3_000_000 and
                 sha(f)==s,"Exact positive capture changed before collection")
        dst=job/"verified"
        dst.mkdir()
        for name in files:
            shutil.copyfile(output/name,dst/name)
        (dst/"action-proof.json").write_text(json.dumps({"scope":"isolated English API 35 emulator",
            "dp_width":411.4,"merge_evidence":False, "status":"PASS","binding":binding,
            "run":int(env["GITHUB_RUN_ID"]), "attempt":int(env["GITHUB_RUN_ATTEMPT"]),
            "Tags":tag,"Paper":paper,"hashes":files},indent=2,ensure_ascii=True))
        print("MUSE B NATIVE PASS; not stock or release",flush=True)
    except Exception:
        print("First direct proof failure in phase:",phase,flush=True)
        raise


if __name__=="__main__":
    main()
