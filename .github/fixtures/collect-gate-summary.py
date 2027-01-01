"""Convert the online job histories for exactly one pinned run into a share-safe test index.
Reads only this public project. Saves status, concrete test/build/fixture markers and step failure;
omits base64 screenshot chunks and unrestricted logs. An individual witness is not whole-app coverage.
"""
from pathlib import Path
import argparse,base64,csv,json,re,subprocess,tempfile,sys
sys.stdout.reconfigure(errors="backslashreplace")
def get(p):
    return subprocess.check_output(["gh","api","--allow-escape-sequences","repos/cybium/ScanWhirl/"+p],timeout=120)
P=argparse.ArgumentParser();P.add_argument('run',type=int);P.add_argument('app');P.add_argument('harness');P.add_argument('out',type=Path);a=P.parse_args()
if not (a.run>0 and all(re.fullmatch('[0-9a-f]{40}',s) for s in [a.app,a.harness])):raise SystemExit('invalid identity')
run=json.loads(get(f'actions/runs/{a.run}'))
if not (run['head_sha']==a.harness and run['status']=='completed' and run['run_attempt']==1):raise SystemExit('run not done on first pinned attempt')
workflow_path=run['path'].split('@',1)[0]
if not re.fullmatch(r'\.github/workflows/[A-Za-z0-9_-]+\.yml',workflow_path):raise SystemExit('unrecognized workflow path')
wf=json.loads(get('contents/'+workflow_path+'?ref='+a.harness))
source=base64.b64decode(wf['content']).decode('utf8')
pins=re.findall(r'(?m)^\s*(?:CANDIDATE_SHA|APP_SHA):\s+(?:&[A-Za-z_][A-Za-z0-9_]*\s+)?([0-9a-f]{40})\s*$',source)
if pins!=[a.app]:raise SystemExit('workflow source does not pin requested application')
jobs_meta=json.loads(get(f'actions/runs/{a.run}/attempts/1/jobs?per_page=100'))
jobs=jobs_meta['jobs'];assert len(jobs)==jobs_meta['total_count'] and all(j['run_id']==a.run for j in jobs)
dest=a.out/a.app/f'run-{a.run}-a1';dest.mkdir(parents=True,exist_ok=True)
out=dest/'gate-summary.json'
if out.exists():raise SystemExit('summary already exists; do not overwrite')
result=dict(app=a.app,harness=a.harness,run=a.run,attempt=1,run_conclusion=run['conclusion'],jobs=[])
# Only runtime observations and tightly bounded known errors. Never mirror arbitrary logs.
marker=re.compile(r'^(?:TEST_TOTALS\b|BUNDLE_OK\b|NO_PLAY_BILLING\b|LINT(?:_BLOCK)?\b|FREQUENT\b|DIAGNOSTIC_200_NAV_CASES\b|Focused cases:|Selected test classes:|WITNESS_CASE\b|REQUIRED_CLASS\b|FAIL(?:ED_CASE)?:?\s|UPGRADE_OK\b|SOURCE_UNCHANGED\b|WORD_INTAKE_GALLERY_OK\b|API28_WORD|API36_WORD|OK \(\d+ tests?\)|BUILD (?:SUCCESSFUL|FAILED)\b|e: file:///home/runner/work/(?:ScanWhirl|Scanwhirl)/)')
for j in jobs:
    row=dict(name=j['name'],id=j['id'],url=j['html_url'],status=j['status'],conclusion=j['conclusion'],failed_steps=[s['name'] for s in j.get('steps',[]) if s['conclusion'] in ['failure','timed_out','cancelled']],evidence=[])
    if j['conclusion'] not in ['skipped','cancelled']:
        lines=get(f"actions/jobs/{j['id']}/logs").decode('utf-8-sig',errors='replace').splitlines()
        for raw in lines:
            m=re.match(r'^\d{4}-\d\d-\d\dT[0-9:.]+Z\s(.*)$',raw)
            if not m:continue
            line=re.sub(r'\x1b\[[0-9;]*m','',m.group(1)).strip()
            line=''.join(c for c in line if c.isprintable())
            if marker.match(line) and not any(x in line for x in ['##[','SHOT ','cat /',"' if", 'print(', 'tee ']):
                row['evidence'].append(line[:500])
            elif j['conclusion']=='failure' and (line.startswith('##[error]') or 'Received status code 429 from server:' in line) and len(row['evidence'])<60:
                row['evidence'].append(line[:500])
    result['jobs'].append(row)
with out.open('x',encoding='utf-8') as f: json.dump(result,f,indent=2,ensure_ascii=False)
print('Wrote',out)
for r in result['jobs']:
    print(r['id'],r['name'],r['conclusion'],','.join(r['failed_steps']))
    for line in r['evidence']:
        if line.startswith(('TEST_TOTALS','Focused cases:','BUNDLE_OK','LINT ','FAIL:','FAILED_CASE')):print(' ',line)