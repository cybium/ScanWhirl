"""Admit the exact focused-tested product and immutable public evidence helpers."""
import json,os,re,subprocess
from hashlib import sha256
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[1]
PRODUCT="9338b99fa32a7a53449bbffd9f4d617e36a2863b"
HELPERS="f1fea119add2e9cf5b0c3ffbc84bb1024f066ec1"
FOCUSED="aa7fac624707270dd6f238f907c2ba3a21129c48"
FOCUS_RUN=51421233531
REF="refs/heads/review/muse-ordinary-crop-copy-name-native"
NAME_PRIOR="2acd019c964557584c169482d2f9219a638d788c"
NAME_RUN=51434139701
PRIOR="56fc1897fb8bc09eec8c8fce42936b2d89712b46"
HAND_PARENT="6399cba6a4b14e3c24fbca40ec5779262abf5ed2"
PRIOR_RUN=51424615174
REPO="cybium/ScanWhirl"
FILES={".github/workflows/muse-ordinary-crop-copy-native.yml","tools/muse_ordinary_crop_copy/prepare.py",
       "tools/muse_ordinary_crop_copy/hosted.sh","tools/muse_ordinary_crop_copy/witness.py"}

def need(cond,reason):
    if not cond:
        raise AssertionError(reason)

def call(*args):
    return subprocess.check_output(args,cwd=ROOT,timeout=75)

def api(path):
    return json.loads(call("gh","api",f"repos/{REPO}/actions/{path}"))

def main():
    e=os.environ
    need(all(e.get(k)==v for k,v in {"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
         "RUNNER_OS":"Linux","GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF}.items()),
         "Hosted isolated proof branch only")
    proof=e["GITHUB_SHA"]
    need(re.fullmatch(r"[a-f0-9]{40}",proof) and
         call("git","rev-list","--parents","-n1","HEAD").decode().split()==[proof,NAME_PRIOR] and
         call("git","rev-list","--parents","-n1",NAME_PRIOR).decode().split()==[NAME_PRIOR,PRIOR] and
         call("git","rev-list","--parents","-n1",PRIOR).decode().split()==[PRIOR,HAND_PARENT] and
         call("git","rev-list","--parents","-n1",HAND_PARENT).decode().split()==[HAND_PARENT,PRODUCT] and
         not call("git","status","--porcelain") and
         set(call("git","diff","--name-status","--no-renames",NAME_PRIOR,proof).decode().splitlines())==
         {"M\t"+f for f in FILES},"Unexpected product or proof sources")
    name_prior=api(f"runs/{NAME_RUN}")
    need(name_prior["head_sha"]==NAME_PRIOR and name_prior["head_repository"]["full_name"]==REPO
         and name_prior["repository"]["full_name"]==REPO and name_prior["status"]=="completed"
         and name_prior["conclusion"]=="failure" and name_prior["run_attempt"]==1
         and name_prior["path"].split("@")[0]==".github/workflows/muse-ordinary-crop-copy-native.yml",
         "No exact prior naming-stage hold")
    diag=api("artifacts/17705338435")
    need(diag["workflow_run"]["id"]==NAME_RUN and diag["workflow_run"]["head_sha"]==NAME_PRIOR
         and diag["name"]=="ordinary-crop-copy-diagnostics-1"
         and diag["digest"]=="sha256:b3b1d8d6c2ae399c93b879000dead02f27e3fd40caec50bd94c4d81b24ecc2cd",
         "Prior exact hold artifact not recognized")
    previous=api(f"runs/{PRIOR_RUN}")
    need(previous["head_sha"]==PRIOR and previous["head_repository"]["full_name"]==REPO
         and previous["repository"]["full_name"]==REPO and previous["status"]=="completed"
         and previous["conclusion"]=="success" and previous["run_attempt"]==1 and
         previous["path"].split("@")[0]==".github/workflows/muse-page-crop-gutter-native.yml",
         "Native Crop aperture/Cancel baseline not verified first")
    focus=api(f"runs/{FOCUS_RUN}")
    need(focus["head_sha"]==FOCUSED and focus["head_repository"]["full_name"]==REPO
         and focus["repository"]["full_name"]==REPO and focus["head_branch"]=="ci/muse-page-crop-gutter-t"
         and focus["path"].split("@")[0]==".github/workflows/gate.yml" and focus["status"]=="completed"
         and focus["conclusion"]=="success" and focus["run_attempt"]==1,"Exact targeted Crop test must pass first")
    jobs=api(f"runs/{FOCUS_RUN}/attempts/1/jobs?per_page=25")["jobs"]
    verdict=[j for j in jobs if j["name"]=="verdict" and j["head_sha"]==FOCUSED and j["conclusion"]=="success"]
    need(len(verdict)==1,"No official targeted verdict")
    active=api("runs?per_page=45")["workflow_runs"]
    need(not any(j["id"]!=int(e["GITHUB_RUN_ID"]) and j["status"] in
         {"requested","queued","pending","waiting","in_progress"} for j in active),"Another workflow is active")
    call("git","fetch","--no-tags","--depth=2","origin","refs/heads/ci/muse-page-crop-gutter-t")
    need(call("git","rev-parse","FETCH_HEAD").decode().strip()==FOCUSED and
         call("git","rev-list","--parents","-n1",FOCUSED).decode().split()==[FOCUSED,PRODUCT] and
         call("git","diff","--name-status",PRODUCT,FOCUSED).decode().splitlines()==["A\t.ci/test-filter.txt"]
         and sha256(call("git","show",f"{FOCUSED}:.ci/test-filter.txt")).hexdigest()==
             "16f72d6d2419a523f8a6d0de2a67135bbe87323643296747b4467ebfbd78596a","Focused proof ancestry or scope changed")
    call("git","fetch","--no-tags","--depth=1","origin","refs/heads/review/muse-staged-crop-edge")
    need(call("git","rev-parse","FETCH_HEAD").decode().strip()==HELPERS,"Stage helper ref changed")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"ordinary-crop-copy-native"
    lane.mkdir()
    for leaf,sha in (("product",PRODUCT),("helpers",HELPERS)):
        call("git","worktree","add","--detach",str(lane/leaf),sha)
        need(call("git","-C",str(lane/leaf),"rev-parse","HEAD").decode().strip()==sha
             and not call("git","-C",str(lane/leaf),"status","--porcelain"),"Inexact detached source")
    (lane/"ready.json").write_text(json.dumps({"product":PRODUCT,"proof":proof,"helpers":HELPERS,
        "focused":FOCUSED,"focused_run":FOCUS_RUN,"targeted_verdict_job":verdict[0]["id"]}))
    print("Exact product and helper bytes admitted after the targeted gate; not a full Gate or Atlas",flush=True)

if __name__=="__main__":
    main()