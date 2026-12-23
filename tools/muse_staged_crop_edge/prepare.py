"""Bind one unchanged verified public ScanWhirl APK for a narrowly scoped native witness."""
import io, json, os, re, subprocess, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PRODUCT = "e0b78369c1738f5f892c1608246e4084a67401c0"
HELPERS = "f0f716fe2cd4df71cd8cd983d9d4e54d1d74d291"
REPO = "cybium/ScanWhirl"
REF = "refs/heads/review/muse-staged-crop-edge"
ADDITIONS = {".github/workflows/muse-staged-crop-edge.yml",
             "tools/muse_staged_crop_edge/prepare.py","tools/muse_staged_crop_edge/run_hosted.sh",
             "tools/muse_staged_crop_edge/witness.py"}

def need(cond, message):
    if not cond:
        raise AssertionError(message)

def run(*args, timeout=40):
    return subprocess.check_output(args, cwd=ROOT, timeout=timeout)

def meta(path):
    return json.loads(run("gh","api",f"repos/{REPO}/actions/{path}"))

def main():
    from hashlib import sha256
    env = os.environ
    need(all(env.get(k)==v for k,v in {
        "GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"Linux",
        "GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF}.items()),
        "Hosted isolated review only")
    proof=env["GITHUB_SHA"]
    need(re.fullmatch(r"[0-9a-f]{40}",proof) and
         run("git","rev-list","--parents","-n1","HEAD").decode().split()==[proof,HELPERS] and
         run("git","rev-parse","HEAD~2").decode().strip()==PRODUCT, "Wrong proof ancestry")
    need(set(run("git","diff","--name-status","--no-renames",HELPERS,proof).decode().splitlines())
         == {"A\t"+name for name in ADDITIONS} and not run("git","status","--porcelain"),
         "Only exact standalone proof additions allowed")
    pin=json.loads((ROOT/"tools/muse_compress_measured/stock-pins.json").read_text())
    need(pin["product_sha"]==PRODUCT and pin["stock_run"]==51384528882
         and pin["gate_run"]==51380955463 and pin["apk_artifact_id"]==17683678427
         and pin["apk_sha256"]=="63f2c1ad3a788131c7a50589f37ede9e1cde2a17628c5b3decc2c88577834e16"
         and pin["apk_bytes"]==58982132,"Wrong stock TestBuild pin")
    for key,file in (("stock","atlas"),("gate","gate")):
        q=meta(f"runs/{pin[key+'_run']}")
        need(q["head_sha"]==PRODUCT and q["repository"]["full_name"]==REPO
             and q["head_repository"]["full_name"]==REPO and q["path"].split("@")[0]==f".github/workflows/{file}.yml"
             and q["run_attempt"]==pin[key+"_attempt"] and q["status"]=="completed" and q["conclusion"]=="success",
             "Not an authenticated successful stock workflow")
    jobs=meta(f"runs/{pin['stock_run']}/attempts/{pin['stock_attempt']}/jobs?per_page=25")["jobs"]
    need(len(jobs)==6 and all(q["head_sha"]==PRODUCT and q["conclusion"]=="success" for q in jobs)
         and all(any(q["name"].startswith(f"atlas ({profile},") for q in jobs)
                 for profile in ("light","dark","hindi","font200","small24")),"Missing exact stock profile")
    active=meta("runs?per_page=45")["workflow_runs"]
    need(not any(q["id"]!=int(env["GITHUB_RUN_ID"]) and q["status"] in
                 {"requested","queued","waiting","pending","in_progress"} for q in active),"Another hosted workflow is active")
    art=meta(f"artifacts/{pin['apk_artifact_id']}")
    need(art["name"]=="test-apk" and not art["expired"] and art["workflow_run"]["id"]==pin["stock_run"]
         and art["workflow_run"]["head_sha"]==PRODUCT and
         art["digest"]=="sha256:"+pin["apk_archive_sha256"],"Wrong authorized archive")
    archive=run("gh","api",f"repos/{REPO}/actions/artifacts/{pin['apk_artifact_id']}/zip",timeout=140)
    need(0<len(archive)<50_000_000 and sha256(archive).hexdigest()==pin["apk_archive_sha256"],"Wrong archive digest")
    with zipfile.ZipFile(io.BytesIO(archive)) as z:
        need(sorted(z.namelist())==["apk-sha256.txt","app-debug.apk"]
             and z.getinfo("app-debug.apk").file_size==pin["apk_bytes"]
             and z.read("apk-sha256.txt").decode("ascii").split()==[
                 pin["apk_sha256"],"app/build/outputs/apk/debug/app-debug.apk"],"Unexpected archive members")
        apk=z.read("app-debug.apk")
    need(sha256(apk).hexdigest()==pin["apk_sha256"],"Wrong APK digest")
    out=Path(env["RUNNER_TEMP"]).resolve(strict=True)/"staged-crop-edge-proof"
    out.mkdir(exist_ok=False)
    (out/"app-debug.apk").write_bytes(apk)
    (out/"one-stock.json").write_text(json.dumps({"product":PRODUCT,"proof":proof,"stock":pin["stock_run"],
             "gate":pin["gate_run"],"apk_sha256":pin["apk_sha256"],"apk_bytes":len(apk)}))
    print("Exact Crop TestBuild APK admitted; no rebuild",flush=True)

if __name__=="__main__":
    main()