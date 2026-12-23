"""Disposable Compress-only setup. Turn off two known policies through their real UI."""
import math
import os
import re
import shlex
import time

PKG="com.scanwhirl.app.test"
SHELL="ShellActivityCyan"
SETTINGS="SettingsActivity"
ALL={"fixture-me","fixture-settings","fixture-auto-copy-off","fixture-searchable-off",
     "fixture-library-return","fixture-prefs-confirmed"}
RECT=re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def need(ok,label):
    if not ok:
        raise AssertionError(label)


def select(root,rid,desc=None):
    return [n for n in root.iter("node") if n.get("package")==PKG
            and n.get("resource-id")==PKG+":id/"+rid and (desc is None or n.get("content-desc")==desc)]


def one(nodes):
    need(len(nodes)==1,"missing/ambiguous native control")
    return nodes[0]


def rect(n):
    m=RECT.fullmatch(n.get("bounds",""))
    need(m is not None,"missing native geometry")
    return tuple(map(int,m.groups()))


def isolate(ctx,atlas,stage):
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
         and os.environ.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl" and atlas.PKG==PKG
         and atlas.API=="35" and atlas.LEG=="light" and atlas.DENSITY==2.625,"not isolated")
    w,h=atlas.WIDTH,atlas.HEIGHT
    need((w,h)==(1080,2400),"wrong fixture profile")
    minimum=math.floor(48*atlas.DENSITY)

    def phase(name):
        need(name in ALL,"uncategorized setup phase")
        stage(name)

    def wait(activity,predicate):
        until=time.monotonic()+19
        last=None
        while time.monotonic()<until:
            if atlas.top_screen(ctx.current_window())==(PKG,activity):
                root=ctx.hierarchy(force=True)
                if root is not None:
                    try:
                        return root,predicate(root)
                    except AssertionError as ex:
                        last=ex
            time.sleep(.25)
        raise AssertionError("owned native setup control did not settle") from last

    def unoccluded(n,region=None):
        l,t,r,b=rect(n)
        need(n.get("package")==PKG and n.get("clickable")==n.get("enabled")=="true"
             and 0<=l<r<=w and 0<=t<b<=h and min(r-l,b-t)>=minimum,
             "not whole or inactive")
        if region is not None:
            a,c,d,e=rect(region)
            need(a<=l<r<=d and c<t<b<e,"outside the app scroll viewport")
        return n

    def click(root,n,region=None):
        need(ctx.tap_node(root,unoccluded(n,region)),"click did not dispatch")

    def go(rid,activity,desc=None):
        r,n=wait(activity,lambda q:unoccluded(one(select(q,rid,desc))))
        click(r,n)

    def viewport(r):
        header=one(select(r,"swHeaderTitle"))
        need(header.get("text")=="Settings","unexpected screen")
        body=one([n for n in r.iter("node") if n.get("package")==PKG
                  and n.get("class")=="android.widget.ScrollView" and n.get("scrollable")=="true"])
        l,t,right,b=rect(body)
        need(0<=l<right<=w and 0<=t<b<=h and b-t>=600,"unsafe scroll geometry")
        return body

    def turn_off(rid,desc):
        def exposed(r):
            region=viewport(r)
            matches=select(region,rid,desc)
            need(len(matches)<=1,"ambiguous setting")
            return region,matches

        for round_no in range(10):
            r,(region,matches)=wait(SETTINGS,exposed)
            if matches:
                n=matches[0]
                try:
                    unoccluded(n,region)
                except AssertionError:
                    pass
                else:
                    need(n.get("checkable")=="true" and n.get("checked") in ("true","false"),
                         "not an owned interactive switch")
                    if n.get("checked")=="false":
                        return
                    # Exactly one actual switch toggle. Wait for the effect; never toggle blindly.
                    click(r,n,region)
                    def off(q):
                        reg=viewport(q)
                        switched=unoccluded(one(select(reg,rid,desc)),reg)
                        need(switched.get("checkable")=="true" and switched.get("checked")=="false",
                             "opt-out not acknowledged")
                        return switched
                    wait(SETTINGS,off)
                    return
            need(round_no<9,"whole setting outside bounded traversal")
            a,c,d,e=rect(region); height=e-c
            ctx.adb("shell","input","swipe",(a+d)//2,c+int(height*.76),(a+d)//2,c+int(height*.41),440,
                    check=True,timeout=10)
            time.sleep(.32)
        raise AssertionError("unreached owned switch")

    phase("fixture-me")
    go("swNavMe",SHELL,"Me")
    phase("fixture-settings")
    go("swMeSettings",SHELL,"Settings, Look & language")
    wait(SETTINGS,viewport)
    phase("fixture-auto-copy-off")
    turn_off("switchAutoCopyToDocuments","Also save to Documents")
    phase("fixture-searchable-off")
    turn_off("switchSearchablePdf","Searchable PDFs")
    phase("fixture-library-return")
    go("swHeaderBack",SETTINGS,"Back")
    go("swNavLibrary",SHELL,"Library")
    wait(SHELL,lambda r:one(select(r,"swHomeSearch")))
    phase("fixture-prefs-confirmed")
    # Debug own-UID read only, only sealed known keys. Never dump preference XML or
    # modify settings outside the real controls. App default auto-save is false.
    script = r"""
set -eu
case "$(pwd -P)" in
    /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;;
    *) exit 31;;
esac
test "$(id -u)" -ge 10000
test -d shared_prefs && test ! -L shared_prefs
f=shared_prefs/scanwhirl_prefs.xml
test -f "$f" && test ! -L "$f" && test "$(wc -c < "$f")" -le 262144
auto="$(grep -F 'name="auto_copy_to_documents"' "$f" || :)"
searchable="$(grep -F 'name="make_searchable"' "$f" || :)"
off() { printf '%s' "$1" | grep -Eq '^ *<boolean name="'"$2"'" value="false" */> *$'; }
test -z "$auto" || { test "$(printf '%s\n' "$auto" | wc -l)" -eq 1 && off "$auto" auto_copy_to_documents; }
test "$(printf '%s\n' "$searchable" | wc -l)" -eq 1 && off "$searchable" make_searchable
printf '%s\n' KNOWN_FIXTURE_EXPORTS_OFF
"""
    deadline=time.monotonic()+6
    while time.monotonic()<deadline:
        receipt=ctx.adb("shell","run-as",PKG,"sh","-c",shlex.quote(script),check=False,timeout=8)
        if receipt=="KNOWN_FIXTURE_EXPORTS_OFF":
            return
        time.sleep(.25)
    raise AssertionError("two opt-outs did not persist")
