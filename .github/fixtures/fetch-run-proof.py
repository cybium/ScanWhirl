"""Fetch the CI evidence for one ScanWhirl candidate run without mixing commits or attempts.

Requires authenticated gh, an existing output parent, and a completed Actions run.
Usage: python fetch-run-proof.py RUN APP_SHA HARNESS_SHA OUTPUT_ROOT
Never treats a failed job's screenshots or a successful download as validation.
"""
from pathlib import Path, PurePosixPath
import argparse
import hashlib
import io
import json
import re
import shutil
import stat
import subprocess
import tempfile
import zipfile

REPO = "cybium/ScanWhirl"

def api(path):
    return subprocess.check_output(["gh","api",f"repos/{REPO}/{path}"])

def require(ok, why):
    if not ok:
        raise ValueError(why)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("run", type=int)
    p.add_argument("app")
    p.add_argument("harness")
    p.add_argument("out", type=Path)
    a = p.parse_args()
    require(a.run > 0 and all(re.fullmatch("[0-9a-f]{40}",x) for x in (a.app,a.harness)), "invalid input")
    run = json.loads(api(f"actions/runs/{a.run}"))
    require(run["head_sha"] == a.harness and run["status"] == "completed", "run not completed at expected harness")
    meta = json.loads(api(f"actions/runs/{a.run}/artifacts?per_page=100"))
    artifacts = meta["artifacts"]
    require(0 < len(artifacts) == meta["total_count"] <= 100, "no artifacts or incomplete API page")
    attempt = run["run_attempt"]
    # Unique non-overwriting destination; keep both successful and failed runs as decision evidence.
    parent = a.out.resolve() / a.app
    parent.mkdir(parents=True,exist_ok=True)
    dest = parent / f"run-{a.run}-a{attempt}"
    require(not dest.exists(),"already downloaded; verify existing evidence instead of overwriting")
    total = sum(x["size_in_bytes"] for x in artifacts)
    require(shutil.disk_usage(parent).free > max(512*1024**2, 4*total), "not enough local space")
    stage = Path(tempfile.mkdtemp(dir=parent,prefix=f".partial-{a.run}-"))
    results = []
    for artifact in artifacts:
        name = artifact["name"]
        require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*",name) and not (stage/name).exists(), "artifact name collision")
        require(not artifact["expired"] and artifact["workflow_run"]["id"] == a.run, "expired or wrong run")
        blob=api(f"actions/artifacts/{artifact['id']}/zip")
        digest="sha256:"+hashlib.sha256(blob).hexdigest()
        require(digest==artifact["digest"] and len(blob)==artifact["size_in_bytes"],f"archive digest or size mismatch: {name}")
        target=stage/name
        target.mkdir()
        with zipfile.ZipFile(io.BytesIO(blob)) as z:
            require(sum(e.file_size for e in z.infolist())<512*1024**2,"unexpected expanded size")
            require(z.testzip() is None,"CRC failure")
            for e in z.infolist():
                rel=PurePosixPath(e.filename)
                require(not rel.is_absolute() and ".." not in rel.parts and not any(c in e.filename for c in (":","\\","\x00")), "unsafe member")
                require(not stat.S_ISLNK(e.external_attr>>16),"unexpected link")
                path=target.joinpath(*rel.parts)
                if e.is_dir():
                    path.mkdir(parents=True,exist_ok=True)
                else:
                    path.parent.mkdir(parents=True,exist_ok=True)
                    with z.open(e) as src,path.open("xb") as dst: shutil.copyfileobj(src,dst)
        records = list(target.rglob("CANDIDATE.txt"))
        valid=False
        if len(records)==1:
            receipt=dict(l.split("=",1) for l in records[0].read_text().splitlines() if "=" in l)
            valid=all(receipt.get(k)==v for k,v in dict(app=a.app,harness=a.harness,run=str(a.run),attempt=str(attempt)).items())
        if run["conclusion"]=="success":
            require(valid,"green run missing exact checkout receipt: "+name)
        results.append(dict(name=name,id=artifact["id"],size=len(blob),digest=digest,identity_verified=valid))
        print(name,artifact["id"],"receipt="+str(valid),flush=True)
    report=dict(run=a.run,attempt=attempt,app=a.app,harness=a.harness,conclusion=run["conclusion"],url=run["html_url"],artifacts=results)
    (stage/"validation-receipts.json").write_text(json.dumps(report,indent=2)+"\n",encoding="utf-8")
    stage.rename(dest)
    print("Downloaded, not visually approved:",dest)

if __name__=="__main__":
    main()