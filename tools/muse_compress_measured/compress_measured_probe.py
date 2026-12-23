"""Source-only draft. No local device usage; exact hosted synthetic Compress route only."""
import hashlib
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import time
from xml.etree import ElementTree as ET

PRODUCT = "e0b78369c1738f5f892c1608246e4084a67401c0"
PKG = "com.scanwhirl.app.test"
SOURCE = "atlas-qa-fixture-paper"
FIT = "atlas-qa-size-fit"
MISS = "atlas-qa-size-miss"
TITLES = (SOURCE, FIT, MISS)
COUNTS = {"light": 85, "dark": 75, "hindi": 76, "font200": 77, "small24": 77}
BOX = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
HEX = re.compile(r"[a-f0-9]{64}")
HINT = "Custom size, e.g. 500 KB"


def need(ok):
    if not ok:
        raise AssertionError("bounded owned Compress predicate not met")


def hash_bytes(data):
    return hashlib.sha256(data).hexdigest()


def adb(ctx, *args):
    return ctx.adb(*args, timeout=20, check=True)


def guard(ctx, atlas, binding, helper, evidence):
    e = os.environ
    need(sys.platform == "linux" and all(e.get(k) == v for k, v in {
        "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Linux", "GITHUB_ACTIONS": "true",
        "GITHUB_EVENT_NAME": "push", "GITHUB_REPOSITORY": "cybium/ScanWhirl", "LEG": "light",
    }.items()))
    need(binding["product"] == PRODUCT and binding["stock_profile_counts"] == COUNTS
         and 0 < binding["full_gate"] < binding["stock_run"] and binding["stock_attempt"] > 0
         and HEX.fullmatch(binding["apk_archive_sha256"]) and HEX.fullmatch(binding["apk_sha256"])
         and re.fullmatch(r"[a-f0-9]{40}", e.get("GITHUB_SHA", ""))
         and e["GITHUB_SHA"] == binding["proof_sha"] and e.get("GITHUB_REF") == binding["review_ref"]
         and re.fullmatch(r"refs/heads/review/muse-compress-measured-[a-z0-9-]+", binding["review_ref"]))
    need(binding["fixture_source_bytes"]==1876
         and binding["fixture_source_sha256"]=="5fbf741370c9e7d6f2338a18041fd3dfa6c1667fd903f771aa5e7750314ecc09"
         and binding["fixture_native_import_passed"] is True)
    temp = Path(e["RUNNER_TEMP"]).resolve(strict=True)
    apk = Path(ctx.apk_path)
    need(not apk.is_symlink() and apk.resolve().is_relative_to(temp)
         and apk.stat().st_size == binding["apk_bytes"] and 54_000_000 < binding["apk_bytes"] < 65_000_000
         and evidence.is_dir() and not evidence.is_symlink() and evidence.is_relative_to(temp))
    with apk.open("rb") as fp:
        need(hashlib.file_digest(fp, "sha256").hexdigest() == binding["apk_sha256"])
    need(hash_bytes(Path(helper.__file__).read_bytes())=="69b3885a405e9a1c7ac800c8be1cee39cad8fb32b7795b72cc50de8f5caf4f8f"
         and hash_bytes(Path(atlas.__file__).read_bytes())=="21bb6c652498f4c1cfa1f72c46704c086eacbf4c979c739d3aaae362f046c7e7")
    serial = e.get("ANDROID_SERIAL", "")
    need(re.fullmatch(r"emulator-\d+", serial)
         and [q.split() for q in adb(ctx, "devices").splitlines()
              if q.strip() and not q.startswith("List of devices")] == [[serial, "device"]]
         and adb(ctx, "shell", "getprop", "ro.kernel.qemu").strip() == "1"
         and adb(ctx, "shell", "getprop", "ro.build.version.sdk").strip() == "35"
         and re.findall(r"(?m)^(?:Physical|Override) size:\s+(\S+)", adb(ctx,"shell","wm","size"))[-1:] == ["1080x2400"]
         and re.findall(r"(?m)^(?:Physical|Override) density:\s+(\S+)", adb(ctx,"shell","wm","density"))[-1:] == ["420"]
         and adb(ctx,"shell","settings","get","system","font_scale").strip() in ("1","1.0")
         and adb(ctx,"shell","pm","list","packages","com.scanwhirl.app").splitlines() == ["package:"+PKG])
    installed = adb(ctx,"shell","pm","path",PKG).splitlines()
    need(len(installed)==1 and re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~=+-]+/base\.apk",installed[0])
         and f"/{PKG}-" in installed[0])
    data = ctx.adb("exec-out","cat",installed[0][8:],timeout=25,binary=True,check=True)
    need(len(data)==binding["apk_bytes"] and hash_bytes(data)==binding["apk_sha256"]
         and helper.PKG==PKG and helper.D==2.625)
    return temp


INVENTORY = r"""
set -eu
case "$(pwd -P)" in /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;; *) exit 30;; esac
test "$(id -u)" -ge 10000
test -d files && test ! -L files && test -d files/documents && test ! -L files/documents
test -d shared_prefs && test ! -L shared_prefs
p=shared_prefs/scanwhirl_prefs.xml
test -f "$p" && test ! -L "$p" && test "$(wc -c < "$p")" -le 262144
flag="$(grep -F 'name="auto_copy_to_documents"' "$p" || :)"
test -z "$flag" || printf '%s\n' "$flag" | grep -Ex '[[:space:]]*<boolean name="auto_copy_to_documents" value="false" ?/>[[:space:]]*' >/dev/null
for d in files/digital_documents_v1 files/trash files/digital_trash_v1; do
  test ! -L "$d"
  if test -e "$d"; then
    test -d "$d"
    for x in "$d"/* "$d"/.[!.]* "$d"/..?*; do
      test ! -e "$x" && test ! -L "$x" || exit 31
    done
  fi
done
for d in files/documents/* files/documents/.[!.]* files/documents/..?*; do
  if test ! -e "$d" && test ! -L "$d"; then continue; fi
  test -d "$d" && test ! -L "$d"
  id="$(basename "$d")"
  case "$id" in ????????) ;; *) exit 32;; esac
  case "$id" in *[!0123456789abcdef]*) exit 32;; esac
  for f in vault.flag locked.meta pages.v1; do test ! -e "$d/$f" && test ! -L "$d/$f"; done
  test -f "$d/meta.txt" && test ! -L "$d/meta.txt" && test "$(wc -c < "$d/meta.txt")" -le 65536
  IFS= read -r name < "$d/meta.txt"
  case "$name" in atlas-qa-fixture-paper|atlas-qa-size-fit|atlas-qa-size-miss) ;; *) exit 33;; esac
  f="$d/scan.pdf"
  test -f "$f" && test ! -L "$f"
  n="$(wc -c < "$f" | tr -d '[:space:]')"
  test "$n" -ge 512 && test "$n" -le 4000000
  h="$(sha256sum "$f" | cut -d' ' -f1)"
  printf '%s|%s|%s|%s\n' "$name" "$id" "$n" "$h"
done
printf 'COMPRESS_SCOPE_OFF\n'
"""


def inventory(ctx):
    rows = adb(ctx,"shell","run-as",PKG,"sh","-c",shlex.quote(INVENTORY)).splitlines()
    need(2 <= len(rows) <= 4 and rows[-1] == "COMPRESS_SCOPE_OFF")
    found = {}
    for row in rows[:-1]:
        m = re.fullmatch(r"([a-z-]+)\|([a-f0-9]{8})\|([1-9][0-9]{2,6})\|([a-f0-9]{64})", row)
        need(m and m[1] in TITLES and m[1] not in found and 512<=int(m[3])<=4_000_000)
        found[m[1]] = (m[2],int(m[3]),m[4])
    need(SOURCE in found and len({q[0] for q in found.values()})==len(found))
    return found


def owned_pdf(ctx, key, expected):
    need(key in TITLES and key in expected and inventory(ctx)==expected)
    folder, n, digest = expected[key]
    need(re.fullmatch(r"[a-f0-9]{8}",folder))
    data = ctx.adb("exec-out","run-as",PKG,"cat","files/documents/"+folder+"/scan.pdf",
                   timeout=20,binary=True,check=True)
    need(len(data)==n and hash_bytes(data)==digest and data.startswith(b"%PDF-"))
    return data


def inspect_pdf(data, temp, binaries):
    # Actual raster OCR, never PDF OCR-layer extraction. Data is allowlisted fiction.
    # Temp directory contains only this byte-verified PDF and three derived raster pages.
    env = dict(os.environ, LC_ALL="C", OMP_THREAD_LIMIT="1")
    def command(*args):
        proc = subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                              timeout=30,check=False,env=env)
        need(proc.returncode==0 and len(proc.stdout)<60_000)
        return proc.stdout.decode("utf-8")
    with tempfile.TemporaryDirectory(dir=temp,prefix="owned-fictional-pdf-") as out:
        root=Path(out)
        pdf=root/"ordinary.pdf"
        pdf.write_bytes(data)
        info=command(binaries["pdfinfo"],str(pdf))
        need(re.findall(r"(?m)^Pages:\s+(\d+)\s*$",info)==["3"])
        command(binaries["pdftoppm"],"-f","1","-l","3","-r","144","-png",str(pdf),str(root/"page"))
        rasters=sorted(root.glob("page-*.png"))
        need(len(rasters)==3)
        for i,p in enumerate(rasters,1):
            need(re.fullmatch(r"page-0*"+str(i)+r"\.png",p.name)
                 and not p.is_symlink() and 0<p.stat().st_size<6_000_000)
            text=command(binaries["tesseract"],str(p),"stdout","-l","eng","--psm","6")
            clean=re.sub(r"[^a-z0-9]+"," ",text.lower()).strip()
            need(re.findall(r"\bfictional page\s+([0-9]+)\b",clean)==[str(i)]
                 and "atlas qa fixture paper fictional page" in clean
                 and "workshop 17" in clean and "no real content" in clean)
    return [1,2,3]


def nodes(root,rid=None,text=None):
    return [n for n in root.iter("node") if n.get("package")==PKG
            and (rid is None or n.get("resource-id")==PKG+":id/"+rid)
            and (text is None or " ".join(n.get("text","").split())==text)]


def one(root,rid=None,text=None):
    matched=nodes(root,rid,text)
    need(len(matched)==1)
    return matched[0]


def rect(n):
    m=BOX.fullmatch(n.get("bounds",""))
    need(m is not None)
    return tuple(map(int,m.groups()))


def touch(n,outer=None,height=126):
    x,y,r,b=rect(n)
    v=(0,0,1080,2400) if outer is None else rect(outer)
    need(n.get("enabled")==n.get("clickable")=="true" and r-x>=126 and b-y>=height
         and v[0]<=x<r<=v[2] and v[1]<=y<b<=v[3])
    return n


def ancestor(root,n):
    parents={c:p for p in root.iter() for c in p}
    while n is not None and n.get("package")==PKG:
        if n.get("clickable")=="true":
            return touch(n)
        n=parents.get(n)
    raise AssertionError("no owned full action")


def wait(atlas,ctx,activity,check,seconds=25):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        if atlas.top_screen(ctx.current_window())==(PKG,activity):
            root=ctx.hierarchy(force=True)
            if root is not None:
                try:
                    return root,check(root)
                except AssertionError:
                    pass
        time.sleep(.25)
    raise AssertionError("bounded owned activity or viewport not reached")


def tap(ctx,root,n):
    need(ctx.tap_node(root,n))


def input_size_or_name(ctx,atlas,helper,rid,entered,replace=False):
    def field(root,focused=False,exact=False):
        one(root,"swHeaderTitle","Compress")
        n=touch(one(root,rid),one(root,"toolSetupScroll"))
        need(n.get("class")=="android.widget.EditText")
        if exact:
            need(" ".join(n.get("text","").split())==entered)
        if focused:
            ime=helper.ime(ctx)
            need(n.get("focused")=="true" and ime["state"]=="visible" and rect(n)[3]<=ime["visible_top_px"])
        return n
    root,n=wait(atlas,ctx,"ToolSetupActivity",field)
    if n.get("focused")!="true":
        tap(ctx,root,n)
    wait(atlas,ctx,"ToolSetupActivity",lambda r:field(r,focused=True))
    if replace:
        _,initial=wait(atlas,ctx,"ToolSetupActivity",lambda r:field(r,focused=True))
        need(initial.get("text") == SOURCE + " - compressed")
        adb(ctx,"shell","input","keycombination","113","29")
    need(re.fullmatch(r"[a-z0-9 -]+",entered.lower()) and len(entered)<=36)
    adb(ctx,"shell","input","text",entered.replace(" ","%s"))
    wait(atlas,ctx,"ToolSetupActivity",lambda r:field(r,focused=True,exact=True))
    ctx.close_ime()
    wait(atlas,ctx,"ToolSetupActivity",lambda _:need(helper.ime(ctx)["state"]=="hidden"))


def open_setup(ctx,atlas,helper):
    r,n=wait(atlas,ctx,"ShellActivityCyan",lambda r:touch(one(r,"swNavTools")))
    tap(ctx,r,n)
    r,search=wait(atlas,ctx,"ShellActivityCyan",lambda r:touch(one(r,"swToolsSearch")))
    if " ".join(search.get("text","").split())!="compress":
        tap(ctx,r,search)
        _,f=wait(atlas,ctx,"ShellActivityCyan",lambda r:one(r,"swToolsSearch"))
        need(f.get("focused")=="true")
        # Refuse stale, unexpected queries rather than changing arbitrary content.
        need(f.get("text","") in ("","Search"))
        adb(ctx,"shell","input","text","compress")
        wait(atlas,ctx,"ShellActivityCyan",lambda r:one(r,"swToolsSearch","compress"))
    if helper.ime(ctx)["state"]=="visible":
        ctx.close_ime()
    need(helper.ime(ctx)["state"]=="hidden")
    def tool(r):
        one(r,"swToolsSearch","compress")
        return ancestor(r,one(r,"swToolLabel","Compress"))
    r,n=wait(atlas,ctx,"ShellActivityCyan",tool);tap(ctx,r,n)
    def source(r):
        one(r,"swHeaderTitle","Compress")
        return ancestor(r,one(one(r,"toolSetupSource"),"toolSetupDocName",SOURCE))
    r,n=wait(atlas,ctx,"ToolSetupActivity",source);tap(ctx,r,n)


def size_text(n):
    if n>=1_000_000:
        units=(n+50_000)//100_000
        return f"{units//10}.{units%10} MB"
    return f"{(n+500)//1000} KB" if n>=1000 else f"{n} B"


def receipt(r,name,display,kind,source_size,output_size):
    if kind=="refused":
        one(r,"rsTitle","Could not make it smaller")
        one(r,"toolResultName","No smaller copy made. Original kept.")
        need(not nodes(r,"toolResultShare") and not nodes(r,"rsChip"))
    else:
        one(r,"rsTitle","Compress")
        one(r,"toolResultName","In your Library · original kept "+name)
        one(r,"toolResultSummary",size_text(source_size)+" → "+size_text(output_size))
        chip=" ".join(one(r,"rsChip").get("text","").split())
        if kind=="fit":
            need(chip in ("Under "+display,"At "+display))
            one(r,None,"PDF ready")
        else:
            need(chip=="Above "+display)
            one(r,None,"Size limit not reached")
            need(not nodes(r,None,"PDF ready"))
        need(not any("Saved to Documents" in x.get("text","") for x in nodes(r,"rsMoreLocation")))
    return touch(one(r,"rsBack"))


def capture(ctx,atlas,out,slug,kind,check,files):
    # Atlas's Compress tool contract is for its setup only. For the result use
    # its normal protected-window classifier, plus an exact positive own-screen
    # contract and the same truthful-receipt check on the archived hierarchy.
    contracts={"setup":("ToolSetupActivity","compress"),
               "receipt":("ToolResultActivity",None)}
    need(kind in contracts)
    activity,tool_id=contracts[kind]
    owner=(PKG,activity)
    need(atlas.top_screen(ctx.current_window())==owner)
    rec=ctx.capture("compress",slug,["Tools","Compress","Measured target"],tool_id=tool_id)
    need(rec.get("capture_status")=="ok" and rec.get("secure") is False
         and atlas.top_screen(rec.get("window"))==owner
         and atlas.top_screen(ctx.current_window())==owner)
    pending={}
    for ext in ("png","xml"):
        name=rec.get(ext,"")
        need(re.fullmatch(r"\d{3}-"+re.escape(slug)+r"\."+ext,name) and name not in files)
        p=out/name
        need(p.is_file() and not p.is_symlink() and p.resolve().parent==out and 0<p.stat().st_size<4_000_000)
        b=p.read_bytes()
        if ext=="xml":
            check(ET.fromstring(b))
        else:
            need(b.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
                 and int.from_bytes(b[16:20],"big")==1080 and int.from_bytes(b[20:24],"big")==2400)
        pending[name]=hash_bytes(b)
    files.update(pending)


def walk(ctx,*,atlas,binding,geometry_helper,binaries,evidence_dir):
    """One real import and exact runner/environment bindings supplied by outer wrapper."""
    phase="host_and_apk"
    try:
        out=Path(evidence_dir).resolve(strict=True)
        temp=guard(ctx,atlas,binding,geometry_helper,out)
        for k in ("pdfinfo","pdftoppm","tesseract"):
            p=Path(binaries[k])
            need(p.is_absolute() and p.is_file() and p.resolve().is_relative_to(Path("/usr/bin")))
        phase="one_readable_original"
        wait(atlas,ctx,"ShellActivityCyan",lambda r:one(r,"swDocName",SOURCE))
        before=inventory(ctx)
        need(set(before)=={SOURCE})
        original=before[SOURCE]
        inspect_pdf(owned_pdf(ctx,SOURCE,before),temp,binaries)
        # Preregister one attempt at 90% of real source (whole decimal KB); never iteratively
        # retry or record a fit if this fixture/cap fails. 1 B is independently impossible.
        kb=original[1]*9//10_000
        need(20<=kb<=999)
        files={}
        results={}
        for title,entered,cap,key in ((FIT,f"{kb} KB",kb*1000,"fit"),(MISS,"1 B",1,"miss")):
            phase=key+"_open_tools_and_source"
            open_setup(ctx,atlas,geometry_helper)
            phase=key+"_name_entry"
            input_size_or_name(ctx,atlas,geometry_helper,"toolSetupName",title,True)
            r,custom=wait(atlas,ctx,"ToolSetupActivity",lambda r:touch(
                one(r,"toolIntentCustomSize","Custom size"),one(r,"toolSetupScroll")))
            tap(ctx,r,custom)
            phase=key+"_real_custom_entry_above_ime"
            input_size_or_name(ctx,atlas,geometry_helper,"toolSetupTarget",entered)
            def live(r):
                one(r,"swHeaderTitle","Compress")
                field=touch(one(r,"toolSetupTarget",entered),one(r,"toolSetupScroll"))
                need(field.get("class")=="android.widget.EditText")
                go=touch(one(r,"toolSetupRun","Continue"),height=147)
                need(rect(field)[3]<=rect(go)[1])
                return go
            phase=key+"_submit_and_settle"
            wait(atlas,ctx,"ToolSetupActivity",live)
            capture(ctx,atlas,out,"measured-"+key+"-input","setup",live,files)
            need(geometry_helper.ime(ctx)["state"]=="hidden")
            r,go=wait(atlas,ctx,"ToolSetupActivity",live);tap(ctx,r,go)
            wait(atlas,ctx,"ToolResultActivity",lambda r:one(r,"rsTitle"),seconds=70)
            phase=key+"_actual_bytes_and_readability"
            current=inventory(ctx)
            need(all(current.get(k)==v for k,v in before.items()))
            status=key
            if title in current:
                need(set(current)==set(before)|{title})
                _,n,digest=current[title]
                need(n<original[1] and (n<=cap if key=="fit" else n>cap))
                order=inspect_pdf(owned_pdf(ctx,title,current),temp,binaries)
                results[key]={"entered":entered,"byte_limit":cap,"measured_bytes":n,
                              "output_sha256":digest,"rendered_readable_pages_in_order":order}
            else:
                need(key=="miss" and current==before)
                status="refused"
                results[key]={"entered":entered,"byte_limit":cap,"no_publication":True}
            phase=key+"_truthful_visible_receipt"
            current_size=current[title][1] if title in current else None
            verify=lambda r:receipt(r,title,entered,status,original[1],current_size)
            wait(atlas,ctx,"ToolResultActivity",verify)
            phase=key+"_capture_truthful_receipt"
            capture(ctx,atlas,out,"measured-"+status+"-receipt","receipt",verify,files)
            phase=key+"_return_from_receipt"
            r,back=wait(atlas,ctx,"ToolResultActivity",verify);tap(ctx,r,back)
            wait(atlas,ctx,"ShellActivityCyan",lambda r:one(r,"swNavTools"))
            before=current
        phase="unchanged_original_and_capture_set"
        need(inventory(ctx)==before and before[SOURCE]==original and len(files)==8)
        return {"status":"PASS","product":PRODUCT,"proof_sha":binding["proof_sha"],
                "stock_run":binding["stock_run"],"apk_sha256":binding["apk_sha256"],
                "source_pdf_sha256":original[2],"source_pdf_bytes":original[1],
                "source_unchanged":True,"auto_copy_off_checked":True,
                "no_save_undo_or_share_dispatched":True,"merge_evidence":False,
                "outcomes":results,"sha256":files}
    except Exception:
        raise AssertionError("measured-compress-held:"+phase) from None
