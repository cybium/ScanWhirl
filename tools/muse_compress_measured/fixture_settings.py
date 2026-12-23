"""Exact previously passed disposable test-only PDF preparation from Library witness 51337938282."""
PKG="com.scanwhirl.app.test"

def need(ok,msg):
    if not ok: raise AssertionError(msg)

def isolate_fixture_output(ctx,atlas,controls):
    # Only a fresh disposable .test installation reaches this step. Indexing can
    # legitimately regenerate scan.pdf (ScanRepository.refreshPdfAfterIndex).
    # Disable that optional rebuild through its real setting before any PDF import.
    def exact_root(activity):
        need(atlas.top_screen(ctx.current_window())==(PKG,activity),"Unexpected current app surface")
        root=ctx.hierarchy(force=True)
        need(root is not None,"No app hierarchy")
        return root
    one=controls.one
    def go(r, node, region=None):
        controls.touch(node,region)
        need(ctx.tap_node(r,node),"Owned native control did not dispatch")
    def goto(rid, activity, *, desc=None):
        node=ctx.wait_for(rid=rid,desc=desc,timeout=12)
        need(node is not None,"Expected owned control is absent")
        root=exact_root(activity)
        go(root,one(root,id=rid,desc=desc))
    goto("swNavMe","ShellActivityCyan",desc="Me")
    goto("swMeSettings","ShellActivityCyan",desc="Settings, Look & language")
    need(ctx.wait_for(rid="rowLanguage",timeout=12) is not None,"Settings did not open")
    def turn_off(rid,label):
        for _ in range(9):
            r=exact_root("SettingsActivity")
            one(r,id="swHeaderTitle",text="Settings")
            page=[n for n in r.iter("node") if n.get("package")==PKG and n.get("class")=="android.widget.ScrollView"]
            need(len(page)==1,"Unexpected Settings viewport")
            region=page[0]
            matches=controls.visible(region,id=rid,desc=label)
            if len(matches)==1:
                node=matches[0]
                rect=controls.bounds(node)
                box=controls.bounds(region)
                if (rect and box and box[0]<=rect[0]<rect[2]<=box[2] and box[1]<rect[1]<rect[3]<box[3]):
                    need(node.get("checkable")==node.get("clickable")==node.get("enabled")=="true"
                         and node.get("checked") in ("true","false"),"Owned switch is not interactive")
                    if node.get("checked")=="false":
                        return  # An already-off external copy option needs no interaction.
                    go(r,node,region)
                    for _ in range(6):
                        now=exact_root("SettingsActivity")
                        if one(now,id=rid,desc=label).get("checked")=="false":
                            return
                        ctx.sleep(.2)
                    raise AssertionError("Switch did not show the required disabled state")
            need(len(matches)<=1,"Ambiguous Settings control")
            box=controls.bounds(region)
            need(box and box[3]-box[1]>600,"Missing whole Settings scroll surface")
            l,t,r,b=box
            x=l+(r-l)//2
            h=b-t
            a,c=t+int(.77*h),t+int(.40*h)
            ctx.adb("shell","input","swipe",x,a,x,c,450,check=True,timeout=10)
            ctx.sleep(.25)
        raise AssertionError("Required fixture setting not reachable")
    turn_off("switchAutoCopyToDocuments","Also save to Documents")
    turn_off("switchSearchablePdf","Searchable PDFs")
    goto("swHeaderBack","SettingsActivity",desc="Back")
    goto("swNavLibrary","ShellActivityCyan",desc="Library")
    need(ctx.wait_for(rid="swHomeSearch",timeout=12) is not None,"Did not return to exact Library")
