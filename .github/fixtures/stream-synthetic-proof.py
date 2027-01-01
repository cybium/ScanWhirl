"""Continuously collect synthetic receipts from one pinned Actions run, without re-downloading them.
Completeness requires a completed first attempt and matching archives. Does not approve a failed job or gallery.
"""
from pathlib import Path, PurePosixPath
import argparse, hashlib, io, json, os, re, shutil, stat, subprocess, tempfile, time, zipfile
def require(x,s):
    if not x: raise RuntimeError(s)
def api(p):
    for i in range(3):
        try: return subprocess.check_output(["gh","api","repos/cybium/ScanWhirl/"+p],timeout=110)
        except (subprocess.CalledProcessError,subprocess.TimeoutExpired):
            if i==2: raise
            time.sleep(5*(i+1))
def atomic(p,obj):
    q=p.with_suffix(".tmp"); q.write_text(json.dumps(obj,indent=2)+"\n",encoding="utf-8"); os.replace(q,p)
def capture(a,dest,receipt):
    name=a["name"]
    require(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_-]*',name) and not (dest/name).exists(),'invalid/existing artifact: '+name)
    require(a['workflow_run']['id']==receipt['run'] and not a['expired'],'wrong source run or expired')
    blob=api('actions/artifacts/'+str(a['id'])+'/zip')
    digest='sha256:'+hashlib.sha256(blob).hexdigest()
    require(digest==a['digest'] and len(blob)==a['size_in_bytes'],'archive identity or length mismatch')
    require(shutil.disk_usage(dest).free>max(len(blob)*5,512*1024**2),'not enough space')
    stage=Path(tempfile.mkdtemp(dir=dest,prefix='.unverified-'))
    with zipfile.ZipFile(io.BytesIO(blob)) as z:
        require(sum(e.file_size for e in z.infolist()) < 512*1024**2 and z.testzip() is None,'CRC/size invalid')
        for e in z.infolist():
            rel=PurePosixPath(e.filename)
            require(not rel.is_absolute() and ".." not in rel.parts and not any(x in e.filename for x in (":","\\","\x00")) and not stat.S_ISLNK(e.external_attr>>16),'unsafe archive')
            p=stage.joinpath(*rel.parts)
            if e.is_dir(): p.mkdir(parents=True,exist_ok=True)
            else:
                p.parent.mkdir(parents=True,exist_ok=True)
                with z.open(e) as src,p.open('xb') as f: shutil.copyfileobj(src,f)
    records=list(stage.rglob('CANDIDATE.txt'));valid=False
    if len(records)==1:
        x=dict(l.split('=',1) for l in records[0].read_text().splitlines() if '=' in l)
        valid=all(x.get(k)==str(v) for k,v in receipt.items())
    # Some failed preflight jobs have no valid checkout. Retain but never bless these.
    stage.rename(dest/name)
    return dict(name=name,id=a['id'],size=len(blob),digest=digest,identity_verified=valid)
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("run",type=int);p.add_argument("app");p.add_argument("harness");p.add_argument("out",type=Path);a=p.parse_args()
    require(a.run>0 and all(re.fullmatch('[0-9a-f]{40}',s) for s in [a.app,a.harness]),'bad pin')
    receipt=dict(run=a.run,attempt=1,app=a.app,harness=a.harness)
    dest=a.out.resolve()/a.app/f'run-{a.run}-a1';dest.mkdir(parents=True,exist_ok=False)
    require(shutil.disk_usage(dest).free>1024**3,'insufficient disk')
    print('Collecting',str(dest),flush=True);items={};deadline=time.monotonic()+7200
    while time.monotonic()<deadline:
        run=json.loads(api(f'actions/runs/{a.run}'))
        require(run['head_sha']==a.harness and run['run_attempt']==1 and run['id']==a.run,'run pin/attempt changed')
        apiart=json.loads(api(f'actions/runs/{a.run}/artifacts?per_page=100'));arts=apiart['artifacts']
        require(len(arts)==apiart['total_count'] and len(arts)<=100,'incomplete inventory')
        for artifact in sorted(arts,key=lambda x:x['name']):
            name=artifact['name']
            if name not in items:
                items[name]=capture(artifact,dest,receipt)
                print('COMMITTED',name,items[name]['id'],items[name]['size'],items[name]['identity_verified'],flush=True)
                atomic(dest/'partial-receipts.json',dict(**receipt,artifacts=list(items.values()),status='incomplete'))
            else: require(items[name]['id']==artifact['id'] and items[name]['digest']==artifact['digest'],'changed artifact identity')
        if run['status']=='completed':
            require(items and len(arts)==len(items),'missing final inventory')
            if run['conclusion']=='success': require(all(x['identity_verified'] for x in items.values()),'green run missing exact identity')
            report=dict(**receipt,conclusion=run['conclusion'],url=run['html_url'],artifacts=list(items.values()))
            atomic(dest/'validation-receipts.json',report)
            print('COMPLETE',run['conclusion'],len(items),str(dest),flush=True);return
        time.sleep(28)
    raise TimeoutError('no final run in two hours; partial receipts kept')
if __name__=="__main__": main()