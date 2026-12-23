"""Pin the previously accepted B stock run and extract one test APK; no emulator access."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
REPO = "cybium/ScanWhirl"
REF = "refs/heads/review/muse-passport-pace-held-native"
FILES = {
    ".github/workflows/muse-passport-pace-held-native.yml",
    *{"tools/muse_passport_native/"+p for p in [
        "stock-pins.json","prepare.py","exercise.py","run_hosted.sh",
        "passport_probe.py","exact_input_geometry.py","test_legacy_ime.py",
    ]},
}


def need(ok, msg):
    if not ok:
        raise AssertionError(msg)


def run(*args, sec=45):
    return subprocess.check_output(args,cwd=ROOT,timeout=sec)


def meta(path):
    return json.loads(run("gh","api",f"repos/{REPO}/actions/{path}"))


def sha(b):
    return hashlib.sha256(b).hexdigest()


def main():
    env=os.environ
    expected={"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"Linux",
              "GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF}
    need(all(env.get(k)==v for k,v in expected.items()),"Unsupported GitHub review lane")
    p=json.loads((HERE/"stock-pins.json").read_text())
    product=p["product_sha"]; proof=env.get("GITHUB_SHA","")
    need(type(p["stock_run"]) is int and p["stock_run"]>51380955463 and p["gate_run"]==51380955463
         and p["stock_attempt"]==p["gate_attempt"]==1,"Frozen exact Passport raw report pins required")
    need(p["official_profiles"]==[{"profile":n,"required":c} for n,c in
         (("light",85),("dark",75),("hindi",76),("font200",77),("small24",77))],"Wrong five-profile scope")
    need(product=="e0b78369c1738f5f892c1608246e4084a67401c0","Wrong Passport product")
    need(re.fullmatch(r"[0-9a-f]{40}",proof) and re.fullmatch(r"[0-9a-f]{40}",product) and
         run("git","rev-list","--parents","-n1","HEAD").decode().split()==[proof,product],
         "Only one proof-source child of the exact product is allowed")
    changed=set(run("git","diff","--name-status","--no-renames",product,"HEAD").decode().splitlines())
    need(changed=={"A\t"+name for name in FILES}, "Wrapper must only add exact proof sources")
    need(not run("git","status","--porcelain"),"Proof checkout changed")
    for key in ("gate","stock"):
        record=meta(f"runs/{p[key+'_run']}")
        need(record["head_sha"]==product and record["run_attempt"]==p[key+"_attempt"] and
             record["head_repository"]["full_name"]==REPO and record["repository"]["full_name"]==REPO and
             record["status"]=="completed" and record["conclusion"]=="success" and
             record["path"].split("@")[0]==f".github/workflows/{'atlas' if key=='stock' else key}.yml",
             "Official full workflow status or product changed: "+key)
    jobs=meta(f"runs/{p['stock_run']}/attempts/{p['stock_attempt']}/jobs?per_page=25")["jobs"]
    need(len(jobs)==6 and all(j["status"]=="completed" and j["conclusion"]=="success" and
         j["head_sha"]==product for j in jobs), "Expected exact successful five-leg stock plus build")
    for item in p["official_profiles"]:
        need(any(j["name"].startswith(f"atlas ({item['profile']},") for j in jobs),
             "Official profile not exercised: "+item["profile"])
    verdict=meta(f"jobs/{p['gate_job_id']}")
    lint=meta(f"jobs/{p['lint_job_id']}")
    apk_job=next(j for j in jobs if j["id"]==p["apk_job_id"])
    need(all(j["run_id"]==p["gate_run"] and j["run_attempt"]==p["gate_attempt"] and
         j["head_sha"]==product and j["conclusion"]=="success"
         for j in (verdict,lint)) and verdict["name"]=="verdict" and
         any(s["name"]=="Lint" and s["conclusion"]=="success" for s in lint["steps"])
         and apk_job["name"]=="build","Missing exact Gate/Lint/build attestation")
    # Local stock evidence already rehashed all five reports. Check the pinned official
    # artifact identity and download only the exact APK; no rebuilt or reused device APK.
    apk_id=p["apk_artifact_id"]
    a=meta(f"artifacts/{apk_id}")
    need(a["workflow_run"]["id"]==p["stock_run"] and a["workflow_run"]["head_sha"]==product and
         a["name"]=="test-apk" and not a["expired"] and
         a["digest"]=="sha256:"+p["apk_archive_sha256"],"Wrong exact stock-test archive")
    active=meta("runs?per_page=45")["workflow_runs"]
    need(not any(j["id"]!=int(env["GITHUB_RUN_ID"]) and j["status"] in
            {"requested","queued","waiting","pending","in_progress"}
            for j in active),"Another hosted workflow is still active")
    data=run("gh","api",f"repos/{REPO}/actions/artifacts/{apk_id}/zip",sec=140)
    need(0<len(data)<50000000 and sha(data)==p["apk_archive_sha256"],"Exact APK archive checksum mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        need(sorted(z.namelist())==["apk-sha256.txt","app-debug.apk"],"Unexpected official APK archive contents")
        need(z.read("apk-sha256.txt").decode("ascii").split()==[p["apk_sha256"],"app/build/outputs/apk/debug/app-debug.apk"],"Wrong stock APK companion checksum")
        named=[x for x in z.infolist() if x.filename=="app-debug.apk"]
        need(len(named)==1 and named[0].file_size==p["apk_bytes"],"Exact APK artifact member")
        apk=z.read(named[0])
    need(sha(apk)==p["apk_sha256"],"Exact APK SHA-256 changed")
    out=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"passport-native-proof"
    out.mkdir(exist_ok=False)
    (out/"app-debug.apk").write_bytes(apk)
    (out/"one-stock.json").write_text(json.dumps({"product":product,"proof":proof,"stock":p["stock_run"],
                                        "full_gate":p["gate_run"],"stock_run":p["stock_run"],
                    "stock_counts":[q["required"] for q in p["official_profiles"]],
                    "apk_sha256":p["apk_sha256"],"apk_bytes":len(apk)}))
    print("Authoritative stock/SHA/APK verified; no product rebuild",flush=True)


if __name__=="__main__":
    main()
