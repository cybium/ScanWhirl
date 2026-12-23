"""Confirm exact source, serial-host status and two narrow prerequisite verdicts."""
import hashlib
import io
import json
import os
import re
import subprocess
import zipfile
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[1]
PRODUCT="87ae403a534a608d15ada1daa6ae239084916ee3"
HELPER="f0f716fe2cd4df71cd8cd983d9d4e54d1d74d291"
FOCUS=(51460156161,"ad0cd3e1fa023daa9c8d1f5f99cb440b3e19f594","ci/muse-outcome-controls-t")
LAYOUT=(51461280030,"b72636923e9ba01d4c7b876efb0cc2a59ddead22","ci/muse-outcome-layout-t")
VERDICTS={
    51460156161:(17716008232,"b457bdceb9aa377cd63c168afc6377b420aea4e16e3090dbd767a23e029b3232",112,"adc9db25656a7a0a698a7c950bb072012e9a18e54d2c08be60aaf41b17b68918"),
    51461280030:(17716098805,"b6134ab1e53d126283393abfc9a9a897e2249d81ebd5a7e7a3c4bd0dfac139ea",
                 25,"bc000c314e7b406fa6c4b72b8b3b6f1c704f3d3d1abea0e97982ceaa7a299729"),
}
REF="refs/heads/review/muse-outcome-controls-observe"
REPO="cybium/ScanWhirl"
FILES={".github/workflows/muse-outcome-controls-native.yml", *{
    "tools/muse_outcome_controls_native/"+n for n in ("hosted.sh","prepare.py","witness.py","predicates.py")}}

def need(ok,msg):
    if not ok:raise AssertionError(msg)

def call(*args):
    return subprocess.check_output(args,cwd=ROOT,timeout=75)

def api(path):
    return json.loads(call("gh","api",f"repos/{REPO}/actions/{path}"))

def seed_worktree(lane,name,sha):
    leaf=lane/name
    call("git","worktree","add","--detach",str(leaf),sha)
    need(call("git","-C",str(leaf),"rev-parse","HEAD").decode().strip()==sha and
         not call("git","-C",str(leaf),"status","--porcelain"),"Inexact detached checkout")

def admit(record):
    rid,sha,branch=record
    data=api(f"runs/{rid}")
    need(data["head_sha"]==sha and data["head_branch"]==branch and data["run_attempt"]==1
         and data["repository"]["full_name"]==data["head_repository"]["full_name"]==REPO
         and data["path"].split("@")[0]==".github/workflows/gate.yml"
         and data["status"]=="completed" and data["conclusion"]=="success","Prerequisite targeted check is not green and exact")
    tests=api(f"runs/{rid}/attempts/1/jobs?per_page=25")["jobs"]
    verdict=[j for j in tests if j["name"]=="verdict" and j["head_sha"]==sha and j["conclusion"]=="success"]
    need(len(verdict)==1,"Not an accepted targeted verdict")
    call("git","fetch","--no-tags","--depth=2","origin","refs/heads/"+branch)
    need(call("git","rev-parse","FETCH_HEAD").decode().strip()==sha
         and call("git","rev-list","--parents","-n1",sha).decode().split()==[sha,PRODUCT]
         and call("git","diff","--name-status",PRODUCT,sha).decode().splitlines()==["A\t.ci/test-filter.txt"],
         "Focused proof is not a selector-only direct child")
    artifact,digest,expected,selector=VERDICTS[rid]
    need(hashlib.sha256(call("git","show",sha+":.ci/test-filter.txt")).hexdigest()==selector,
         "Targeted suite selector changed")
    meta=api(f"artifacts/{artifact}")
    data=call("gh","api",f"repos/{REPO}/actions/artifacts/{artifact}/zip")
    need(meta["workflow_run"]["id"]==rid and meta["name"]=="gate-result"
         and not meta["expired"] and meta["size_in_bytes"]==len(data)
         and len(data)<=1_000_000 and meta["digest"]=="sha256:"+digest
         and hashlib.sha256(data).hexdigest()==digest,"Authenticated exact Gate artifact missing")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        footer=[i for i in z.infolist() if i.filename.rsplit("/",1)[-1]=="gate-result.txt"]
        need(len(footer)==1 and footer[0].file_size<=100_000,"No unique official Gate footer")
        text=z.read(footer[0]).decode("UTF-8")
        need(f"TARGETED PASS tests={expected} failures=0 skipped=0 lint=[skipped]" in text.splitlines(),
             "Official exact targeted count missing")
    return {"run":rid,"sha":sha,"job":verdict[0]["id"],"verdict_artifact":artifact,
            "targeted_tests":expected}

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "RUNNER_OS":"Linux","GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF}.items()),
         "Hosted named proof only")
    proof=e["GITHUB_SHA"]
    need(re.fullmatch(r"[a-f0-9]{40}",proof) and
         call("git","rev-list","--parents","-n1","HEAD").decode().split()==[proof,PRODUCT] and
         not call("git","status","--porcelain") and
         set(call("git","diff","--name-status","--no-renames",PRODUCT,proof).decode().splitlines())==
           {"A\t"+p for p in FILES},"Proof changes are not isolated")
    running=api("runs?per_page=45")["workflow_runs"]
    need(not any(j["id"]!=int(e["GITHUB_RUN_ID"]) and j["status"]!="completed" for j in running),
         "Another workflow is active")
    prerequisites=[admit(x) for x in (FOCUS,LAYOUT)]
    call("git","fetch","--no-tags","--depth=1","origin","refs/heads/review/muse-compress-measured-r4")
    need(call("git","rev-parse","FETCH_HEAD").decode().strip()==HELPER,"Reviewed helper head changed")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"outcome-controls-native"
    lane.mkdir()
    for name,sha in (("product",PRODUCT),("helpers",HELPER)):seed_worktree(lane,name,sha)
    with (lane/"ready.json").open("x",encoding="utf-8") as f:
        json.dump({"product":PRODUCT,"proof":proof,"helper":HELPER,"targeted":prerequisites,
                   "merge_evidence":False},f)

if __name__=="__main__":
    main()
