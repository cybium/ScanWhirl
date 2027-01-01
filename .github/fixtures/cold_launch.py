#!/usr/bin/env python3
"""Optional cold-process launch probe. GitHub Actions' disposable Android emulator only.
Does not clear storage or inspect files; caller must explicitly establish synthetic state."""
import argparse, csv, json, math, os, pathlib, re, subprocess, sys, time

def adb(*args, check=True):
    run = subprocess.run(["adb", *args], text=True, capture_output=True,
                         timeout=40, check=check)
    return run.stdout.strip(), run.returncode

def required(condition, message):
    if not condition:
        raise RuntimeError(message)

p = argparse.ArgumentParser()
p.add_argument("--app-sha", required=True)
p.add_argument("--state", choices=["empty", "synthetic8"], required=True)
p.add_argument("--out", type=pathlib.Path, required=True)
p.add_argument("--runs", type=int, default=5)
p.add_argument("--confirm", required=True, choices=["scanwhirl-synthetic-only"])
a = p.parse_args()
required(os.environ.get("GITHUB_ACTIONS") == "true", "GitHub-hosted disposable emulator only")
required(re.fullmatch("[0-9a-f]{40}", a.app_sha), "Exact application SHA required")
required(3 <= a.runs <= 8, "Choose 3..8 process-cold repetitions")
serial, _ = adb("get-serialno")
required(serial.startswith("emulator-"), "Not an explicit emulator serial")
qemu, _ = adb("-s", serial, "shell", "getprop", "ro.kernel.qemu")
required(qemu == "1", "Not a QEMU emulator")
pkg = "com.scanwhirl.app"
component = pkg + "/.ui.shell.ShellActivityCyan"
def ds(*cmd, check=True): return adb("-s", serial, "shell", *cmd, check=check)[0]
package = ds("dumpsys", "package", pkg)
required(re.search(r"\bDEBUGGABLE\b", package) is not None, "Debug APK required")
a.out.mkdir(parents=True, exist_ok=False)  # Never overwrite another run.
meta = dict(app_sha=a.app_sha, state=a.state, api=ds("getprop","ro.build.version.sdk"),
            fingerprint=ds("getprop","ro.build.fingerprint"),
            abi=ds("getprop","ro.product.cpu.abi"),
            wm_size=ds("wm","size"), wm_density=ds("wm","density"),
            font_scale=ds("settings","get","system","font_scale"),
            locale=ds("getprop","persist.sys.locale"),
            process_cold="force-stop; OS/filesystem and emulator caches NOT reset",
            launch_metric="Android am start -W TotalTime, not fully drawn/thumbnail-ready",
            host_job=os.environ.get("GITHUB_JOB",""), host_run=os.environ.get("GITHUB_RUN_ID",""))
(a.out/"metadata.json").write_text(json.dumps(meta, indent=2))
fields=["state","sample","kind","status","launch_state","total_ms","wait_ms","this_ms","host_roundtrip_ms"]
rows=[]
failed=0
with (a.out/"cold.csv").open("w", newline="") as f:
    writer=csv.DictWriter(f, fieldnames=fields); writer.writeheader()
    # For empty state the caller may establish freshly cleared app storage. It is never
    # grouped with subsequent trials: on-device setup/cache after first boot can differ.
    for i in range(a.runs+1):
        ds("am","force-stop",pkg)
        time.sleep(.5)
        pid=ds("pidof",pkg,check=False)
        required(not pid, "Process survived force-stop; refusing a false cold sample")
        t0=time.perf_counter_ns()
        output, rc=adb("-s",serial,"shell","am","start","-W","-a","android.intent.action.MAIN",
                       "-c","android.intent.category.LAUNCHER","-n",component,check=False)
        host_ms=(time.perf_counter_ns()-t0)/1e6
        (a.out/("launch-%02d.txt"%i)).write_text(output+"\n")
        report=dict(re.findall(r"^([A-Za-z]+):\s*(.*?)\s*$",output,re.M))
        total=report.get("TotalTime",""); launch_state=report.get("LaunchState","")
        status="ok" if rc==0 and report.get("Status")=="ok" and total.isdigit() and (not launch_state or launch_state=="COLD") else "FAILED"
        row=dict(state=a.state,sample=i,kind="first_after_setup" if i==0 else "process_cold_warm_system",
                 status=status,launch_state=launch_state,total_ms=total,wait_ms=report.get("WaitTime",""),
                 this_ms=report.get("ThisTime",""),host_roundtrip_ms=round(host_ms,3))
        writer.writerow(row); f.flush(); rows.append(row)
        failed += status!="ok"
        # Same settle for every sample; warm file cache deliberately preserved.
        time.sleep(.75)
valid=sorted(int(r["total_ms"]) for r in rows if r["sample"]>0 and r["status"]=="ok")
def nearest(q): return valid[max(0,math.ceil(q*len(valid))-1)] if valid else None
summary=dict(attempted_repeat=a.runs,observed_repeat=len(valid),failed=failed,first_sample=rows[0],
             p50_ms_nearest_rank=nearest(.5),p90_ms_nearest_rank=nearest(.9),
             max_ms=valid[-1] if valid else None,raw="cold.csv",
             note="Small n; p90 ~= max; compare same state/API/resolution/host, not old API28 vs API36.")
(a.out/"summary.json").write_text(json.dumps(summary,indent=2))
print(json.dumps(summary))
sys.exit(1 if failed else 0)
