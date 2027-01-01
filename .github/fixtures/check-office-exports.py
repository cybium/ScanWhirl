"""Check the public synthetic two-page ExportProof fixture, not arbitrary user documents.

Always verifies every internal OPC relationship independently of the Android exporter.
--readers additionally requires python-docx and openpyxl on the inspecting workstation.
This probes file semantics, not OCR recognition, page rendering, or PowerPoint app UX.
"""
import argparse
from io import BytesIO
from pathlib import Path
import posixpath
from xml.etree import ElementTree as ET
from zipfile import ZipFile

EXPECT = [
    ["Field notes: caf\u00e9 & <cedar>", "0042"],
    ["\u0928\u092e\u0942\u0928\u093e: \"River\" > 'Stone'", "42"],
]

def require(condition, message):
    if not condition:
        raise ValueError(message)

def validate_package(blob):
    with ZipFile(BytesIO(blob)) as z:
        names = z.namelist()
        require(len(names) == len(set(names)), "duplicate OPC entry")
        require(z.testzip() is None, "CRC failure")
        docs = {n: ET.fromstring(z.read(n)) for n in names if n.endswith((".xml", ".rels"))}
        require("[Content_Types].xml" in docs and "_rels/.rels" in docs, "not an OPC package")
        for name, node in docs.items():
            if not name.endswith(".rels"):
                continue
            ids = set()
            for rel in node:
                ident, target = rel.get("Id"), rel.get("Target", "")
                require(ident and ident not in ids, f"{name}: missing/duplicate relationship id")
                ids.add(ident)
                # Synthetic files do not refer to external services. Never dereference a target.
                require(rel.get("TargetMode", "Internal") == "Internal", f"{name}: unexpected external reference")
                base = posixpath.dirname(posixpath.dirname(name))
                dest = target.lstrip("/") if target.startswith("/") else posixpath.normpath(posixpath.join(base, target))
                require(dest in names, f"{name}: missing internal part {dest}")
        return docs

def ppt_graph(docs):
    # Known native incompatibilities for this synthetic two-slide deck, not a general
    # PowerPoint interoperability proof or a claim about all ISO-conforming packages.
    def unique_part(source, role):
        relname=posixpath.join(posixpath.dirname(source), "_rels", posixpath.basename(source)+".rels")
        edges=[r for r in docs[relname] if r.get("Type","").endswith("/"+role)]
        require(len(edges)==1, f"{source}: expected one {role} relationship")
        target=edges[0].get("Target","")
        return target.lstrip("/") if target.startswith("/") else posixpath.normpath(posixpath.join(posixpath.dirname(source),target))
    for index in (1,2):
        slide=f"ppt/slides/slide{index}.xml"
        layout=unique_part(slide,"slideLayout")
        slide_master=unique_part(layout,"slideMaster")
        page_theme=unique_part(slide_master,"theme")
        notes_slide=unique_part(slide,"notesSlide")
        notes_master=unique_part(notes_slide,"notesMaster")
        notes_theme=unique_part(notes_master,"theme")
        require(page_theme!=notes_theme, "notes and slide masters share a theme part")
        overrides={c.get("PartName"):c.get("ContentType","") for c in docs["[Content_Types].xml"] if c.tag.endswith("Override")}
        for part in (page_theme,notes_theme):
            require(part in docs and overrides.get("/"+part,"").endswith(".theme+xml"),"missing declared native theme part")
    return True

def ppt_negative_controls(blob):
    # Both broken graphs still have entirely resolvable OPC edges. These controls
    # demonstrate why a simple zip/XML/relationship check cannot establish compatibility.
    for mode,expected in [("omit_layout","expected one slideLayout"),("reuse_theme","share a theme part")]:
        target="ppt/slides/_rels/slide1.xml.rels" if mode=="omit_layout" else "ppt/notesMasters/_rels/notesMaster1.xml.rels"
        changed=BytesIO()
        with ZipFile(BytesIO(blob)) as inp,ZipFile(changed,"w") as out:
            for entry in inp.infolist():
                b=inp.read(entry)
                if entry.filename==target:
                    root=ET.fromstring(b)
                    if mode=="omit_layout":
                        for e in list(root):
                            if e.get("Type","").endswith("/slideLayout"): root.remove(e)
                    else:
                        master=ET.fromstring(inp.read("ppt/slideMasters/_rels/slideMaster1.xml.rels"))
                        src=next(e for e in master if e.get("Type","").endswith("/theme"))
                        next(e for e in root if e.get("Type","").endswith("/theme")).set("Target",src.get("Target"))
                    b=ET.tostring(root,encoding="utf-8",xml_declaration=True)
                out.writestr(entry.filename,b,compress_type=entry.compress_type)
        secondary=validate_package(changed.getvalue())
        try: ppt_graph(secondary)
        except ValueError as e: require(expected in str(e),f"unexpected {mode} diagnostic: {e}")
        else: raise AssertionError(f"known-bad graph accepted: {mode}")
        print(f"PASS PPT control {mode}: generic OPC passes, specific native-compatibility graph check rejects")

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("fixture_dir", type=Path)
    p.add_argument("--readers", action="store_true", help="also open using python-docx and openpyxl")
    args = p.parse_args()
    for ext in ("docx", "xlsx", "pptx"):
        path = args.fixture_dir / ("sample." + ext)
        blob = path.read_bytes()
        docs = validate_package(blob)
        if ext == "pptx":
            ppt_graph(docs)
            ppt_negative_controls(blob)
            slides = docs["ppt/presentation.xml"].findall(".//{*}sldId")
            require(len(slides) == 2, "slide count")
            for i, expected in enumerate(EXPECT, 1):
                notes = docs[f"ppt/notesSlides/notesSlide{i}.xml"]
                require([n.text for n in notes.findall(".//{*}t")] == expected, f"slide {i}: wrong notes")
        print(f"PASS {path.name}: internal package relationships; {len(blob)} bytes")
    # Self-test the checker itself against a damaged *in-memory copy*, not the preserved artifact.
    word = (args.fixture_dir / "sample.docx").read_bytes()
    changed = BytesIO()
    with ZipFile(BytesIO(word)) as inp, ZipFile(changed, "w") as out:
        for entry in inp.infolist():
            if entry.filename != "word/document.xml":
                out.writestr(entry.filename, inp.read(entry), compress_type=entry.compress_type)
    try:
        validate_package(changed.getvalue())
    except ValueError as exc:
        require("missing internal part word/document.xml" in str(exc), "unexpected corruption diagnostic")
    else:
        raise AssertionError("broken package passed")
    print("PASS known-bad relationship rejected; original untouched")
    if args.readers:
        from docx import Document
        from openpyxl import load_workbook
        doc = Document(args.fixture_dir / "sample.docx")
        require([p.text for p in doc.paragraphs if p.text] == EXPECT[0] + EXPECT[1], "DOCX reader text")
        require(len(doc.inline_shapes) == 2, "DOCX reader pictures")
        workbook = load_workbook(args.fixture_dir / "sample.xlsx", read_only=True, data_only=True)
        try:
            require(workbook.sheetnames == ["Page 1", "Page 2"], "XLSX reader sheet order")
            for i, s in enumerate(workbook):
                cells = [(c.value, c.data_type) for row in s for c in row]
                require(cells == [(EXPECT[i][0], "s"), (42, "n") if i else ("0042", "s")], "XLSX reader values/types")
        finally:
            workbook.close()
        print("PASS python-docx and openpyxl fixture semantics; PowerPoint not rendered")

if __name__ == "__main__":
    main()