#!/usr/bin/env python3
"""Bounded UI crawl of ScanWhirl on an emulator.

Maps every reachable screen/sheet one tap at a time:
- a state is the text/desc hierarchy signature (colors do not affect it, so a
  theme recompose is the same state),
- every clickable node is a candidate unless its label matches the deny list,
- after each candidate the crawler backs out until the parent signature returns,
- evidence: one screenshot per unique state, plus states.tsv (index, activity,
  title, signature, path taken).

Usage: python crawl.py --out DIR [--max-states 250] [--minutes 45]
"""
import argparse, hashlib, os, re, subprocess, sys, time, xml.etree.ElementTree as ET

ADB = "adb"
PKG = "com.scanwhirl.app"
LAUNCH = f"{PKG}/.ui.shell.ShellActivity"

DENY = [
    "delete", "discard", "remove", "clear", "move", "rename", "save", "share",
    "send", "export", "pay", "buy", "purchase", "subscribe", "upgrade", "get pro",
    "restore", "reset", "uninstall", "allow", "rate", "feedback", "privacy",
    "terms", "sign out", "logout", "trash", "done", "compress", "watermark",
    "signature teal", "midnight ink", "graphite mono", "paper sepia", "forest",
    "gold leaf", "rose desk", "arctic", "amoled black", "auto",
    "scan a document", "import photos or a pdf", "import photos",
    "light", "dark", "same as phone", "open", "create backup", "restore backup",
]


def adb(*args, timeout=90):
    return subprocess.run([ADB, *args], capture_output=True, text=True,
                          timeout=timeout, encoding="utf-8", errors="replace")


def dump():
    for _ in range(4):
        r = adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        if "dumped" in (r.stdout + r.stderr):
            x = adb("exec-out", "cat", "/sdcard/ui.xml")
            try:
                return ET.fromstring(x.stdout)
            except ET.ParseError:
                pass
        time.sleep(0.6)
    return None


def package_of(root):
    for n in root.iter("node"):
        p = n.get("package")
        if p:
            return p
    return ""


def signature(root):
    parts = []
    for n in root.iter("node"):
        t, d, c = n.get("text") or "", n.get("content-desc") or "", n.get("class") or ""
        if t or d:
            parts.append(f"{c}|{t}|{d}")
    return hashlib.sha1("\n".join(parts).encode("utf-8", "replace")).hexdigest()[:16], parts


def center(n):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 - x1 < 8 or y2 - y1 < 8:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


def label(n):
    return (n.get("text") or n.get("content-desc") or "").strip()


def press(x, y, ms=120):
    adb("shell", "input", "touchscreen", "swipe", str(x), str(y), str(x), str(y), str(ms))


def back():
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.8)


def relaunch():
    adb("shell", "am", "force-stop", PKG)
    time.sleep(0.5)
    adb("shell", "am", "start", "-n", LAUNCH)
    time.sleep(3.0)


def shot(out, idx, root):
    adb("shell", "screencap", "-p", "/sdcard/s.png")
    adb("pull", "/sdcard/s.png", os.path.join(out, f"{idx:03d}.png"))
    # keep the hierarchy next to the image: it is the textual evidence
    ET.ElementTree(root).write(os.path.join(out, f"{idx:03d}.xml"), encoding="utf-8")


def title(parts):
    for p in parts:
        t = p.split("|")[1]
        if t:
            return t[:60]
    return "(untitled)"


def allowed(n):
    lab = label(n).lower()
    if not lab:
        return n.get("clickable") == "true"  # icon-only buttons: allow unless bounded below
    return not any(d in lab for d in DENY)


def make_pdf(path):
    """A two-page PDF so document-dependent screens exist on a fresh install."""
    pages = ["ScanWhirl crawl - page one.", "Page two - the quick brown fox."]
    objs = {1: b"<< /Type /Catalog /Pages 2 0 R >>"}
    kids = " ".join(f"{3+i} 0 R" for i in range(len(pages)))
    objs[2] = f"<< /Type /Pages /Kids [{kids}] /Count {len(pages)} >>".encode()
    font_id = 3 + 2 * len(pages)
    for i, text in enumerate(pages):
        pid, cid = 3 + 2 * i, 4 + 2 * i
        stream = f"BT /F1 24 Tf 72 760 Td ({text}) Tj ET".encode()
        objs[pid] = (f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents {cid} 0 R "
                     f"/Resources << /Font << /F1 {font_id} 0 R >> >> >>").encode()
        objs[cid] = b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream"
    objs[font_id] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
    out = bytearray(b"%PDF-1.4\n")
    offsets = {}
    n = max(objs) + 1
    for i in range(1, n):
        offsets[i] = len(out)
        out += f"{i} 0 obj\n".encode() + objs[i] + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {n}\n".encode() + b"0000000000 65535 f \n"
    for i in range(1, n):
        out += f"{offsets[i]:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {n} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    with open(path, "wb") as fh:
        fh.write(out)
    return path


def seed_document():
    """One import through the SAF picker so document-dependent screens exist."""
    local = os.path.join(os.path.dirname(os.path.abspath(__file__)), "crawl-seed.pdf")
    make_pdf(local)
    adb("push", local, "/sdcard/Download/muse-test.pdf")
    os.unlink(local)
    root = dump()
    if not root:
        return False
    if any("muse-test" in (n.get("text") or "") for n in root.iter("node")):
        return True
    tap_text("Import photos or a PDF")
    time.sleep(2)
    tap_text("PDF file")
    time.sleep(3)
    tap_text("Show roots")
    time.sleep(1.5)
    tap_text("Downloads")
    time.sleep(1.5)
    tap_text("muse-test.pdf")
    time.sleep(4)
    return True


def tap_text(t):
    root = dump()
    if not root:
        return False
    for n in root.iter("node"):
        if (n.get("text") or n.get("content-desc") or "").strip() == t:
            c = center(n)
            if c:
                press(*c)
                return True
    return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--max-states", type=int, default=250)
    ap.add_argument("--minutes", type=int, default=45)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    deadline = time.time() + args.minutes * 60

    seed_document()
    relaunch()

    root = dump()
    if root is None:
        sys.exit("no UI dump - is the device up?")
    sig, parts = signature(root)
    queue = [(sig, [], 0)]  # signature, path, depth
    visited = {}
    index = 0
    rows = []
    while queue and len(visited) < args.max_states and time.time() < deadline:
        sig, path, depth = queue.pop(0)
        if sig in visited:
            continue
        if index > 0:
            # navigate to this state from a fresh launch by replaying the path
            relaunch()
            for (x, y) in path:
                press(x, y)
                time.sleep(1.5)
        root = dump()
        if root is None:
            continue
        if package_of(root) != PKG:
            back()
            continue
        cur_sig, parts = signature(root)
        if cur_sig != sig:
            # the replay did not land exactly; record it under its real signature
            sig = cur_sig
            if sig in visited:
                continue
        visited[sig] = index
        shot(args.out, index, root)
        rows.append((index, sig, depth, path, title(parts)))
        index += 1
        candidates = []
        seen_labels = set()
        for n in root.iter("node"):
            if n.get("clickable") != "true":
                continue
            c = center(n)
            if not c or not allowed(n):
                continue
            lab = label(n) or f"@{c[0]},{c[1]}"
            if lab in seen_labels:
                continue
            seen_labels.add(lab)
            candidates.append((c, lab))
        for (c, lab) in candidates[:14]:
            press(*c)
            time.sleep(1.8)
            r2 = dump()
            if r2 is None:
                back()
                continue
            if package_of(r2) != PKG:
                back()
                time.sleep(0.5)
                continue
            s2, _ = signature(r2)
            if s2 not in visited and s2 not in [q[0] for q in queue]:
                queue.append((s2, path + [c], depth + 1))
            # back out until the parent signature returns (max 4)
            for _ in range(4):
                r3 = dump()
                if r3 is not None and signature(r3)[0] == sig:
                    break
                back()
                time.sleep(0.6)
    with open(os.path.join(args.out, "states.tsv"), "w", encoding="utf-8") as fh:
        fh.write("idx\tsig\tdepth\ttitle\tpath\n")
        for (i, s, d, p, t) in rows:
            fh.write(f"{i}\t{s}\t{d}\t{t}\t{p}\n")
    print(f"unique states: {len(visited)}")


if __name__ == "__main__":
    main()
