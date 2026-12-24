"""Public proof only: reuse verified APK, not a Gradle build."""
import base64,hashlib,io,json,os,re,subprocess,zipfile
from pathlib import Path

REPO="cybium/ScanWhirl"
REF="refs/heads/review/muse-new-import-resume-stock-e0"
STOCK="e0b78369c1738f5f892c1608246e4084a67401c0"
RUN,ART=51384528882,17683678427
PREVIOUS="1cb5a46df6ee76f2ded44af86f54b2a43ad23637"
PREVIOUS_RUN=51471799031
ZIP_BYTES=32_717_557
ZIP_SHA="4287aaa509443eb60f01f3138c998ab14c822bc29c0a06a90b36952e87f161e6"
APK_SHA="63f2c1ad3a788131c7a50589f37ede9e1cde2a17628c5b3decc2c88577834e16"
APK_SIZE=58_982_132
HELPER_RUN=50765375164
HELPER="6bd9c121caafb4989357bf1889db157537481b36"
HELPER_SHA="52557ab3b740e7337c75f199e5a0becd4a42163fc63c44912780e0a79b70e373"
FILES={".github/workflows/muse-new-import-resume.yml",*{
    "tools/muse_resume_observe/"+p for p in ("prepare.py","hosted.sh","witness.py")}}
HOME=Path(__file__).resolve().parents[2]

def require(ok,reason):
    if not ok:raise AssertionError(reason)

def digest(data):return hashlib.sha256(data).hexdigest()

def call(*args):return subprocess.check_output(args,cwd=HOME,timeout=100)
def get(path):return call("gh","api",f"repos/{REPO}/{path}")
def api(path):return json.loads(get(path))

def main():
    e=os.environ
    require(all(e.get(k)==v for k,v in {
        "GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"Linux",
        "GITHUB_REPOSITORY":REPO,"GITHUB_EVENT_NAME":"push","GITHUB_REF":REF}.items()),
        "Only the authorized isolated GitHub task")
    proof=e["GITHUB_SHA"]
    require(re.fullmatch(r"[0-9a-f]{40}",proof) and not call("git","status","--porcelain")
        and call("git","rev-list","--parents","-n1","HEAD").decode().split()==[proof,PREVIOUS]
        and call("git","rev-list","--parents","-n1",PREVIOUS).decode().split()==[PREVIOUS,STOCK]
        and set(call("git","diff","--name-status","--no-renames",STOCK,proof).decode().splitlines())==
            {"A\t"+p for p in FILES}
        and set(call("git","diff","--name-status","--no-renames",PREVIOUS,proof).decode().splitlines())==
            {"M\t"+p for p in FILES},"Nonexact proof scope")
    prior=api(f"actions/runs/{PREVIOUS_RUN}")
    require(prior["head_sha"]==PREVIOUS and prior["status"]=="completed" and prior["conclusion"]=="failure",
            "Expected the existing exact held observation")
    runs=api("actions/runs?per_page=45")["workflow_runs"]
    require(not any(x["id"]!=int(e["GITHUB_RUN_ID"]) and x["status"]!="completed" for x in runs),
            "Another workflow is active")
    stock=api(f"actions/runs/{RUN}")
    require(stock["head_sha"]==STOCK and stock["conclusion"]=="success"
        and stock["head_branch"]=="ci/atlas-muse-passport-atlas-pace"
        and stock["path"].split("@")[0]==".github/workflows/atlas.yml"
        and stock["repository"]["full_name"]==stock["head_repository"]["full_name"]==REPO,
        "No authenticated stock run at exact SHA")
    exact=[x for x in api(f"actions/runs/{RUN}/artifacts")["artifacts"] if
           x["id"]==ART and x["name"]=="test-apk" and not x["expired"]
           and x["digest"]=="sha256:"+ZIP_SHA and x["size_in_bytes"]==ZIP_BYTES and x["workflow_run"]["id"]==RUN]
    require(len(exact)==1,"Exact stock APK artifact unavailable")
    data=get(f"actions/artifacts/{ART}/zip")
    require(len(data)==ZIP_BYTES and digest(data)==ZIP_SHA,"Wrong stock ZIP digest")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        require(sorted(z.namelist())==["apk-sha256.txt","app-debug.apk"] and
                z.getinfo("app-debug.apk").file_size==APK_SIZE and
                z.getinfo("apk-sha256.txt").file_size==108,
                "Unexpected stock APK envelope")
        require(z.read("apk-sha256.txt").decode("ascii").split()==
                [APK_SHA,"app/build/outputs/apk/debug/app-debug.apk"],"Official APK checksum record differs")
        apk=z.read("app-debug.apk")
    require(digest(apk)==APK_SHA,"Wrong APK digest")
    old=api(f"actions/runs/{HELPER_RUN}")
    require(old["head_sha"]==HELPER and old["conclusion"]=="success"
        and old["head_repository"]["full_name"]==REPO,"No authentic prior helper run")
    meta=api(f"contents/tools/muse_output_proof/muse_feature_actions.py?ref={HELPER}")
    require(meta["size"]==20973 and meta["encoding"]=="base64" and meta["type"]=="file","Unexpected helper")
    helper=base64.b64decode(meta["content"])
    require(len(helper)==20973 and digest(helper)==HELPER_SHA,"Helper changed")
    lane=Path(e["RUNNER_TEMP"]).resolve(strict=True)/"new-import-resume"
    lane.mkdir()
    for name,content in (("app-debug.apk",apk),("pinned_witness_helpers.py",helper)):
        with (lane/name).open("xb") as o:o.write(content)
    with (lane/"binding.json").open("x",encoding="utf-8") as o:
        json.dump({"proof":proof,"stock":STOCK,"stock_run":RUN,"stock_artifact":ART,
            "apk_sha256":APK_SHA,"apk_bytes":APK_SIZE,"helper_sha256":HELPER_SHA,
            "helper_run":HELPER_RUN},o)

if __name__=="__main__":
    main()
