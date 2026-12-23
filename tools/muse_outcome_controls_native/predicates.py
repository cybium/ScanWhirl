"""Read-only predicates for a future hosted witness. Never performs UI input."""
from xml.etree import ElementTree as ET
import re

APP="com.scanwhirl.app.test"
W,H=1080,2400
BOX=re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")

def need(test,reason):
    if not test:
        raise AssertionError(reason)

def nodes(root,rid):
    return [n for n in root.iter("node") if n.get("package")==APP and n.get("resource-id")==f"{APP}:id/{rid}"]

def one(root,rid):
    seen=nodes(root,rid)
    need(len(seen)==1,"duplicate-or-missing:"+rid)
    return seen[0]

def bounds(n):
    b=BOX.fullmatch(n.get("bounds",""))
    need(b is not None,"missing-bounds")
    x,y,r,d=map(int,b.groups())
    need(0<=x<r<=W and 0<=y<d<=H,"bounds-not-in-the-screen")
    return x,y,r,d

def whole(n,min_height=126,parent=None):
    x,y,r,b=bounds(n)
    need(r-x>=126 and b-y>=min_height,"too-small-action")
    if parent is not None:
        l,t,pr,pb=bounds(parent)
        need(l<=x and r<=pr and t<=y and b<=pb,"action-not-in-own-viewport")
    return n

def flags(n,value):
    need(n.get("enabled")==n.get("clickable")==n.get("focusable")==value,"wrong-action-state")

def merge_state(root,names):
    """After positive resumed+focused MergePdfActivity only."""
    area=one(root,"mergeList")
    name_nodes=nodes(area,"pdfName")
    need([n.get("text") for n in name_nodes]==list(names),"wrong-exact-input-order")
    parents={child:parent for parent in area.iter() for child in parent}
    valid={}
    for pos,name_node in enumerate(name_nodes):
        row=parents[name_node]
        while row is not area and not nodes(row,"ux130_l3_merge_move_earlier"):
            row=parents[row]
        need(row is not area and nodes(row,"pdfName")==[name_node],"could-not-bind-move-to-its-own-row")
        position=f"File {pos+1} of {len(names)}"
        need(one(row,"ux130_l3_merge_position").get("text")==position,"wrong-current-position")
        for key,label,can in (
            ("earlier","Move earlier",pos>0),("later","Move later",pos<len(names)-1),
        ):
            action=one(row,"ux130_l3_merge_move_"+key)
            whole(action,parent=row)
            need(action.get("content-desc")==f"{label}, {position}","wrong-move-description")
            flags(action,"true" if can else "false")
            if can:
                valid[(names[pos],key)]=action
        flags(whole(one(row,"btnPreview"),parent=row),"true")
    b=one(root,"btnMerge")
    need(b.get("enabled")==("true" if len(names)>1 else "false"),"wrong-merge-primary-state")
    return valid

def merge_preview(root, exact_name):
    area=one(root,"mergeList")
    matched=[n for n in nodes(area,"pdfName") if n.get("text")==exact_name]
    need(len(matched)==1,"ambiguous-preview-row-name")
    parents={child:parent for parent in area.iter() for child in parent}
    row=parents[matched[0]]
    while row is not area and not nodes(row,"btnPreview"):
        row=parents[row]
    need(row is not area and nodes(row,"pdfName")==matched,"unbound-preview-row")
    preview=whole(one(row,"btnPreview"),parent=row)
    flags(preview,"true")
    return whole(preview,parent=area)

def miss_controls(root):
    """After positive owned Compress miss receipt and physical IME not in view."""
    bar=one(root,"rsBottomBar")
    adjust=whole(one(bar,"rsAdjustLimit"),147,bar)
    flags(adjust,"true")
    need(adjust.get("text")=="Adjust limit","wrong-recovery-label")
    rail=one(bar,"swStripScroll")
    share=whole(one(rail,"toolResultShare"),126,rail)
    flags(share,"true")
    need(share.get("content-desc")=="Share copy"
         and one(share,"swStripLabel").get("text")=="Share copy","wrong-share-role")
    need(bounds(adjust)[3]<=bounds(share)[1],"primary-and-secondary-overlap")
    return adjust

def setup_source(root,exact_name):
    need(one(root,"swHeaderTitle").get("text")=="Compress","wrong-compress-setup")
    source=one(root,"toolSetupSource")
    name=one(source,"toolSetupDocName")
    need(name.get("text")==exact_name,"wrong-compress-source")
    bounds(name)
    return name

def setup_cap(root,exact_cap):
    need(one(root,"swHeaderTitle").get("text")=="Compress","wrong-compress-setup")
    target=one(root,"toolSetupTarget")
    need(target.get("class")=="android.widget.EditText"
         and target.get("enabled")=="true" and target.get("text")==exact_cap,"wrong-editable-limit")
    need(one(root,"toolSetupRun").get("text")=="Continue","missing-explicit-next-step")
    return target
