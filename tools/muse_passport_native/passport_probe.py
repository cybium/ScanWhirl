"""Opt-in hosted witness. No photos, camera, storage changes or file exports."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import struct
import sys
import time
from xml.etree import ElementTree as ET

APK_PARENT="e0b78369c1738f5f892c1608246e4084a67401c0"
PKG="com.scanwhirl.app.test"
SHELL="ShellActivityCyan"
FORM="FormReadyActivity"
PHASES=("verify","create-control","create-bound","create-dpi","create-return",
        "search-control","search-bound","search-dpi","search-return",
        "form-control","form-bound","form-dpi","proof") + tuple(
            f"{route}-{step}" for route in ("search","form") for step in
            ("nav","field","clear","focus","query","ime","owned-result","capture","before-tap"))
PROFILES={"light":(35,1080,2400,2.625,85),
          "hindi":(35,1080,2400,2.625,76),
          "small24":(24,640,1136,2.0,77)}
WORDS={"light":("Passport","Passport photo","Form photo"),
       "hindi":("पासपोर्ट","पासपोर्ट फ़ोटो","फ़ॉर्म फ़ोटो"),
       "small24":("Passport","Passport photo","Form photo")}
HEX=re.compile(r"[0-9a-f]{64}")
DISPLAY=re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
SLUGS={"create-passport-command","create-passport-bound","create-passport-dpi",
       "search-passport-command","search-passport-bound","search-passport-dpi",
       "generic-form-bound","generic-form-dpi"}


def need(ok,label):
    if not ok:
        raise AssertionError(label)


def token(n,key):
    return " ".join(n.get(key,"").split())


def owned(root,rid=None):
    exact=None if rid is None else PKG+":id/"+rid
    return (n for n in root.iter("node") if n.get("package")==PKG
            and (exact is None or exact==n.get("resource-id")))


def one(matches):
    nodes=list(matches)
    need(len(nodes)==1,"unexpected target count")
    return nodes[0]


def rect(node):
    r=DISPLAY.fullmatch(node.get("bounds",""))
    need(r is not None,"malformed target")
    return tuple(map(int,r.groups()))


def selected(node):
    return node.get("selected")=="true" or node.get("checked")=="true"


def legacy_ime(raw):
    """Parse Android 7 InputMethodManagerService visibility without guessing.

    Android 7.0 imeWindowStatusToString() uses Active and Visible flags, or an
    empty value when neither is set. Some images output the mask as a number.
    An absent, malformed, or conflicting signal is not a hidden keyboard.
    """
    shown=re.findall(r"\bmInputShown\s*[:=]\s*(true|false)\b",raw)
    windows=re.findall(r"(?m)^[ \t]*mImeWindowVis[ \t]*[:=][ \t]*([^\r\n]*)",raw)
    if not shown:return "unknown","missing-shown"
    if not windows:return "unknown","missing-window"
    symbolic={"":False,"Active":False,"Visible":True,"Active|Visible":True}
    flags=[]
    kinds=set()
    for value in map(str.strip,windows):
        if value in symbolic:
            flags.append(symbolic[value]); kinds.add("symbolic")
        elif re.fullmatch(r"(?:0x[0-9A-Fa-f]+|[0-9]+)",value):
            number=int(value,16 if value.startswith("0x") else 10)
            if not 0<=number<=7:return "unknown","malformed-window"
            flags.append(bool(number&2)); kinds.add("numeric")
        else:
            return "unknown","malformed-window"
    votes=set(flags+[v=="true" for v in shown])
    if len(votes)!=1:return "unknown","conflicting"
    return ("visible" if votes.pop() else "hidden"), (kinds.pop() if len(kinds)==1 else "mixed")


class Probe:
    def __init__(self,ctx,atlas,modern_ime,pin,out,which):
        self.ctx=ctx
        self.atlas=atlas
        self.modern_ime=modern_ime
        self.pin=pin
        self.out=Path(out).resolve(strict=True)
        self.which=which
        self.api,self.w,self.h,self.d,self.stock_count=PROFILES[which]
        self.min_dp=math.floor(48*self.d)
        self.words=WORDS[which]
        self.phase="verify"
        self.ime_observation={"state":"not-sampled","signal":"not-sampled"}
        self.files={}
        self.rows={}

    def verify(self):
        e=os.environ
        need(sys.platform=="linux" and e.get("RUNNER_ENVIRONMENT")=="github-hosted"
             and e.get("RUNNER_OS")=="Linux" and e.get("GITHUB_ACTIONS")=="true"
             and e.get("GITHUB_REPOSITORY")=="cybium/ScanWhirl" and e.get("GITHUB_EVENT_NAME")=="push"
             and e.get("GITHUB_REF")=="refs/heads/review/muse-passport-pace-held-native"
             and e.get("LEG")==self.which and e.get("API_LEVEL")==str(self.api),"wrong execution boundary")
        q=self.pin
        need(q["product"]==APK_PARENT and q["proof"]==e.get("GITHUB_SHA")
             and q["full_gate"]==51380955463 and q["stock_counts"]==[85,75,76,77,77]
             and q["stock_run"]>q["full_gate"] and HEX.fullmatch(q["apk_sha256"]),"unbound proof")
        apk=Path(self.ctx.apk_path).resolve(strict=True)
        tmp=Path(e["RUNNER_TEMP"]).resolve(strict=True)
        need(self.out.is_relative_to(tmp) and apk.is_relative_to(tmp)
             and apk.stat().st_size==q["apk_bytes"] and not self.out.is_symlink()
             and self.atlas.PKG==PKG,"unsafe path")
        with apk.open("rb") as f:
            need(hashlib.file_digest(f,"sha256").hexdigest()==q["apk_sha256"],"wrong apk")
        s=e.get("ANDROID_SERIAL","")
        need(re.fullmatch(r"emulator-\d+",s) is not None,"missing emulator")
        adb=self.ctx.adb
        devices=[q.split() for q in adb("devices",check=True,timeout=10).splitlines()
                 if q.strip() and not q.startswith("List of devices")]
        need(devices==[[s,"device"]] and adb("shell","getprop","ro.kernel.qemu",check=True,timeout=10)=="1"
             and adb("shell","getprop","ro.build.version.sdk",check=True,timeout=10)==str(self.api),"wrong Android profile")
        need(adb("shell","pm","list","packages","com.scanwhirl.app",check=True,timeout=10).splitlines()==["package:"+PKG],
             "not the disposable test app")
        need((self.atlas.WIDTH,self.atlas.HEIGHT,self.atlas.DENSITY)==(self.w,self.h,self.d),"wrong display")

    def click(self,root,n):
        self.target(n)
        need(self.ctx.tap_node(root,n),"click not dispatched")

    def target(self,n):
        x,y,r,b=rect(n)
        need(n.get("package")==PKG and n.get("clickable")==n.get("enabled")=="true"
             and 0<=x<r<=self.w and 0<=y<b<=self.h and min(r-x,b-y)>=self.min_dp,
             "inactive or partial target")
        return n

    def wait(self,activity,choose):
        until=time.monotonic()+19
        last=None
        while time.monotonic()<until:
            if self.atlas.top_screen(self.ctx.current_window())==(PKG,activity):
                root=self.ctx.hierarchy(force=True)
                if root is not None:
                    try:
                        return root,choose(root)
                    except AssertionError as ex:
                        last=ex
            self.ctx.sleep(.22)
        raise AssertionError("settled app action not verified") from last

    def snap(self,slug,activity,choose):
        need(slug in SLUGS,"unexpected capture")
        self.wait(activity,choose)
        rec=self.ctx.capture("passport-proof",slug,["Passport",self.which,slug])
        need(rec.get("capture_status")=="ok" and rec.get("secure") is False,"bad capture")
        need(self.atlas.top_screen(self.ctx.current_window())==(PKG,activity),"app left capture")
        for suffix in ("png","xml"):
            n=rec.get(suffix,"")
            need(re.fullmatch(r"\d{3}-"+re.escape(slug)+r"\."+suffix,n) and n not in self.files,"unbound capture")
            p=self.out/n
            need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<3_000_000,"missing capture")
            data=p.read_bytes()
            if suffix=="xml":
                choose(ET.fromstring(data))
            else:
                # Small24 stock raw PNG is 768x1280 while hierarchy coordinates are 640x1136.
                expected={(self.w,self.h)} if self.api==35 else {(640,1136),(768,1280)}
                need(data[:8]==b"\x89PNG\r\n\x1a\n" and data[12:16]==b"IHDR"
                     and struct.unpack(">II",data[16:24]) in expected,"wrong raw display")
            self.files[n]=hashlib.sha256(data).hexdigest()

    def settled_dimensions(self,r,passport):
        title=self.words[1 if passport else 2]
        want=("413","531") if passport else ("200","230")
        nodes=[one(owned(r,k)) for k in ("formReadyTitle","formReadyWidth","formReadyHeight")]
        need(tuple(token(n,"text") for n in nodes)==(title,*want),"wrong bound preset")
        need(token(nodes[0],"content-desc")==title,"spoken heading disagrees")
        for n in nodes:
            x,y,right,b=rect(n)
            need(0<=x<right<=self.w and 0<=y<b<=self.h,"offscreen preset facts")
        return title

    def dpi_target(self,r,passport,check_full=True):
        digits="300" if passport else "200"
        target=one(owned(r,"formReadyDpi"+digits))
        need(token(target,"text")==digits and selected(target),"wrong selected DPI")
        # If an alternate DPI is exposed, it cannot also claim selection.
        need(not any(selected(n) for d in ("100","200","300") if d!=digits
                     for n in owned(r,"formReadyDpi"+d)),"ambiguous DPI")
        if check_full:
            view=one(n for n in owned(r) if n.get("class")=="android.widget.ScrollView")
            siblings=[self.target(one(owned(view,"formReadyDpi"+d))) for d in ("100","200","300")]
            a,t,z,b=rect(view)
            boxes=[rect(x) for x in siblings]
            need(any(x is target for x in siblings) and len({(y,d) for _,y,_,d in boxes})==1
                 and all(a<=x<c<=z and t<y<d<b for x,y,c,d in boxes),
                 "DPI row is clipped")
        return target

    def dpi_witness(self,slug,passport):
        r,_=self.wait(FORM,lambda r:self.settled_dimensions(r,passport))
        for i in range(5):
            try:
                self.dpi_target(r,passport)
            except AssertionError:
                need(self.api==24 and i<4,"DPI not whole in the expected profile")
                view=one(n for n in owned(r) if n.get("class")=="android.widget.ScrollView"
                         and n.get("scrollable")=="true")
                x,y,right,b=rect(view)
                need(0<=x<right<=self.w and y>=self.min_dp and b<=self.h
                     and b-y>=4*self.min_dp,"unsafe ScrollView")
                self.ctx.adb("shell","input","swipe",(x+right)//2,y+(b-y)*4//5,
                             (x+right)//2,y+(b-y)*2//5,440,check=True,timeout=10)
                self.ctx.sleep(.35)
                r,_=self.wait(FORM,lambda r:one(owned(r,"formReadyTitle")))
            else:
                self.snap(slug,FORM,lambda r:self.dpi_target(r,passport))
                return i
        raise AssertionError("selected DPI not proven")

    def create(self):
        self.phase="create-control"
        need(self.ctx.open_create_sheet(),"Create sheet did not open")
        def choose(root):
            n=one(owned(root,"swCreatePassport"))
            need(token(n,"content-desc")==self.words[0],"wrong Create destination")
            return self.target(n)
        self.snap("create-passport-command",SHELL,choose)
        root,n=self.wait(SHELL,choose)
        self.click(root,n)
        self.phase="create-bound"
        self.snap("create-passport-bound",FORM,lambda r:self.settled_dimensions(r,True))
        self.phase="create-dpi"
        self.rows["create"]={"dimensions_px":[413,531],"selected_dpi":300,
                             "dpi_scrolls":self.dpi_witness("create-passport-dpi",True)}
        self.phase="create-return"
        self.ctx.back()
        self.wait(SHELL,lambda r:one(owned(r,"swNavTools")))

    def row(self,root,query,passport):
        need(token(one(owned(root,"swToolsSearch")),"text")==query,"wrong search query")
        name=self.words[1 if passport else 2]
        # Search rows are real one-stop Buttons. Prefer that exact accessible name.
        hits=[n for n in owned(root) if n.get("clickable")=="true"
              and (token(n,"content-desc")==name or token(n,"text")==name)]
        if not hits:
            label=one(n for n in owned(root,"swToolLabel") if token(n,"text")==name)
            parents={c:par for par in root.iter("node") for c in par}
            while label is not None and label.get("package")==PKG:
                if label.get("clickable")=="true":
                    hits=[label]
                    break
                label=parents.get(label)
        return self.target(one(hits))

    def ime_state(self):
        if self.api>=35:
            state=self.modern_ime(self.ctx)["state"]
            need(state in ("hidden","visible","unknown"),"unexpected modern IME signal")
            signal="modern"
        else:
            state,signal=legacy_ime(self.ctx.adb("shell","dumpsys","input_method",check=True,timeout=10))
        self.ime_observation={"state":state,"signal":signal}
        return state

    def settle_hidden_ime(self):
        until=time.monotonic()+12
        confirmation=0
        closed=False
        while time.monotonic()<until:
            state=self.ime_state()
            if state=="hidden":
                confirmation+=1
                if confirmation==2:
                    return
            else:
                confirmation=0
                if state=="visible" and not closed:
                    need(self.atlas.top_screen(self.ctx.current_window())==(PKG,SHELL),"wrong keyboard owner")
                    self.ctx.back()
                    closed=True
            time.sleep(.25)
        raise AssertionError("IME never proved hidden")

    def tools(self,passport):
        key="search" if passport else "form"
        self.phase=key+"-nav"
        self.ime_observation={"state":"not-sampled","signal":"not-sampled"}
        # Entering Tools through the dock clears its query by the live app contract.
        r,n=self.wait(SHELL,lambda r:one(owned(r,"swNavTools")))
        self.click(r,n)
        self.phase=key+"-field"
        r,field=self.wait(SHELL,lambda r:one(owned(r,"swToolsSearch")))
        current=token(field,"text")
        if current not in ("","Search","खोजें"):
            self.phase=key+"-clear"
            r,clear=self.wait(SHELL,lambda r:one(owned(r,"swToolsClear")))
            self.click(r,clear)
            r,field=self.wait(SHELL,lambda r:one(n for n in owned(r,"swToolsSearch") if token(n,"text") in ("","Search","खोजें")))
        # Use the same 'passport' query in the Hindi device leg, not a claim that
        # hardware events are a Hindi IME. Kotlin tests cover both Hindi aliases.
        query="passport" if passport else "form"
        self.phase=key+"-focus"
        self.click(r,field)
        self.wait(SHELL,lambda r:one(n for n in owned(r,"swToolsSearch") if n.get("focused")=="true"))
        self.phase=key+"-query"
        self.ctx.adb("shell","input","text",query,check=True,timeout=10)
        self.wait(SHELL,lambda r:one(n for n in owned(r,"swToolsSearch") if token(n,"text")==query))
        self.phase=key+"-ime"
        self.settle_hidden_ime()
        self.phase=key+"-owned-result"
        r,n=self.wait(SHELL,lambda r:self.row(r,query,passport))
        if passport:
            self.phase=key+"-capture"
            self.snap("search-passport-command",SHELL,lambda r:self.row(r,query,True))
            r,n=self.wait(SHELL,lambda r:self.row(r,query,True))
        self.phase=key+"-before-tap"
        need(self.ime_state()=="hidden","keyboard returned over the search action")
        self.click(r,n)
        self.phase=key+"-bound"
        prefix="search-passport" if passport else "generic-form"
        self.snap(prefix+"-bound",FORM,lambda r:self.settled_dimensions(r,passport))
        self.phase=key+"-dpi"
        self.rows[key]={"dimensions_px":[413,531] if passport else [200,230],
                        "selected_dpi":300 if passport else 200,
                        "dpi_scrolls":self.dpi_witness(prefix+"-dpi",passport),"actual_query":query}
        if passport:
            self.phase="search-return"
            self.ctx.back()
            self.wait(SHELL,lambda r:one(owned(r,"swNavTools")))
        # Generic Form photo ends here. No preset or Choose photo is tapped.

    def run(self):
        ready=set(PROFILES)
        need(self.which in ready,"unknown leg")
        self.verify()
        self.create()
        self.tools(True)
        self.tools(False)
        self.phase="proof"
        need(set(self.rows)=={"create","search","form"} and len(self.files)==2*len(SLUGS),"incomplete proof")
        return {"status":"PASS","product":APK_PARENT,"proof":self.pin["proof"],
                "apk_sha256":self.pin["apk_sha256"],"stock_run":self.pin["stock_run"],
                "profile":self.which,"api":self.api,"dp":self.w/self.d,
                "actions":self.rows,"sha256":self.files,"merge_evidence":False,
                "photo_camera_or_save_activated":False}


def walk(ctx,atlas,modern_ime,pin,out,which,diagnostic):
    probe=Probe(ctx,atlas,modern_ime,pin,out,which)
    try:
        return probe.run()
    except Exception as exc:
        need(probe.phase in PHASES,"unexpected stage")
        diagnostic({"status":"HOLD","phase":probe.phase,"error_class":type(exc).__name__,
                    "ime":probe.ime_observation})
        raise
