#!/usr/bin/env python3
"""Bounded UI crawl of ScanWhirl on an emulator (v2).

Maps every reachable screen/sheet one tap at a time:
- a state is the text/desc hierarchy signature (colors do not affect it),
- exploration is depth-first over a path of taps and scrolls,
- each state is explored at three scroll positions, so rows below the fold
  (Settings, the Tools grid, long sheets) are reachable too,
- a deny list refuses destructive taps; system windows are backed out of,
- after every candidate the crawler returns to the parent signature (back
  presses, with a relaunch+replay fallback),
- evidence: one screenshot + XML per unique state, states.tsv, crawl.log.

Usage: python crawl.py --out DIR [--max-states 300] [--minutes 60]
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
    "passcode", "create vault", "repeat passcode",
]

LOG = []


def log(line):
    print(line, flush=True)
    LOG.append(line)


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
    time.sleep(0.7)


def swipe_up():
    adb("shell", "input", "swipe", "540", "1800", "540", "1000", "300")
    time.sleep(1.0)


def relaunch():
    adb("shell", "am", "force-stop", PKG)
    time.sleep(0.4)
    adb("shell", "am", "start", "-n", LAUNCH)
    time.sleep(2.8)


def replay(path):
    for step in path:
        if step[0] == "tap":
            press(step[1], step[2])
        else:
            swipe_up()
        time.sleep(1.2)

def reach(path, sig):
    relaunch()
    replay(path)
    root = dump()
    return root is not None and signature(root)[0] == sig


def restore(path, sig):
    # a sheet closes on one Back; press once before paying for a dump
    back()
    for _ in range(4):
        root = dump()
        if root is not None and signature(root)[0] == sig:
            return True
        back()
    return reach(path, sig)


def shot(out, idx, root, activity_note=""):
    adb("shell", "screencap", "-p", "/sdcard/s.png")
    adb("pull", "/sdcard/s.png", os.path.join(out, f"{idx:03d}.png"))
    ET.ElementTree(root).write(os.path.join(out, f"{idx:03d}.xml"), encoding="utf-8")


def make_pdf(path):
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


def seed_document():
    local = os.path.join(os.path.dirname(os.path.abspath(__file__)), "crawl-seed.pdf")
    make_pdf(local)
    adb("push", local, "/sdcard/Download/muse-test.pdf")
    os.unlink(local)
    relaunch()
    root = dump()
    if root is None:
        return False
    if any("muse-test" in (n.get("text") or "") for n in root.iter("node")):
        log("seed: a document already exists")
        return True
    ok = tap_text("Import photos or a PDF")
    time.sleep(2)
    ok = tap_text("PDF file") and ok
    time.sleep(3)
    tap_text("Show roots")
    time.sleep(1.5)
    tap_text("Downloads")
    time.sleep(1.5)
    ok = tap_text("muse-test.pdf") and ok
    time.sleep(4)
    log(f"seed: imported={ok}")
    return ok


def allowed(n):
    lab = label(n).lower()
    if not lab:
        return True
    return not any(d in lab for d in DENY)


def candidates(root):
    out, seen = [], set()
    for n in root.iter("node"):
        if n.get("clickable") != "true":
            continue
        c = center(n)
        if not c or not allowed(n):
            continue
        lab = label(n) or f"@{c[0]},{c[1]}"
        if lab in seen:
            continue
        seen.add(lab)
        out.append((c, lab))
    out.sort(key=lambda t: 0 if not t[1].startswith("@") else 1)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--max-states", type=int, default=300)
    ap.add_argument("--minutes", type=int, default=60)
    ap.add_argument("--start", default="", help="tab label to open before state 0 (Tools, Vault, Me)")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    deadline = time.time() + args.minutes * 60

    seed_document()
    relaunch()
    seed_path = []
    if args.start:
        # keep this seed in its own tab: the other tabs are other seeds' work
        for other in ("Library", "Tools", "Vault", "Me"):
            if other != args.start:
                DENY.append(other.lower())
        # the shell remembers the selected tab across relaunch; only record a
        # seed tap when the relaunch did not already restore the wanted tab
        before = dump()
        if before is not None:
            for n in before.iter("node"):
                if (n.get("text") or n.get("content-desc") or "").strip() == args.start:
                    c = center(n)
                    if c:
                        press(*c)
                        after = dump()
                        if after is not None and signature(after)[0] != signature(before)[0]:
                            seed_path = [("tap", c[0], c[1])]
                        break
        time.sleep(1.5)
    root = dump()
    if root is None:
        sys.exit("no UI dump - is the device up?")
    sig, parts = signature(root)
    visited = {sig: 0}
    stack = [(sig, seed_path)]
    rows = [(0, sig, 0, seed_path, parts[0] if parts else "")]
    index = 1
    shot(args.out, 0, root)
    log(f"state 0: {rows[0][4]}")

    while stack and len(visited) < args.max_states and time.time() < deadline:
        sig, path = stack.pop()
        if not reach(path, sig):
            log(f"skip state {visited[sig]}: not reachable by replay")
            continue
        title = next((p.split("|")[1] for p in signature(dump())[1] if p.split("|")[1]), "")
        log(f"explore state {visited[sig]} ({title}) depth={len(path)}")
        scroll_path = []
        for _scroll in range(3):
            root = dump()
            if root is None:
                break
            cur_sig = signature(root)[0]
            for (c, lab) in candidates(root)[:20]:
                if time.time() > deadline:
                    break
                press(*c)
                time.sleep(1.2)
                r2 = dump()
                if r2 is None:
                    restore(path + scroll_path, cur_sig)
                    continue
                if package_of(r2) != PKG:
                    log(f"  tap {lab!r}: left the app -> back")
                    back()
                    restore(path + scroll_path, cur_sig)
                    continue
                s2, _ = signature(r2)
                if s2 not in visited:
                    visited[s2] = index
                    shot(args.out, index, r2)
                    t2 = next((p.split("|")[1] for p in signature(r2)[1] if p.split("|")[1]), "")
                    rows.append((index, s2, len(path) + 1, path + scroll_path + [("tap", c[0], c[1])], t2))
                    stack.append((s2, path + scroll_path + [("tap", c[0], c[1])]))
                    log(f"  tap {lab!r}: NEW state {index} ({t2})")
                    index += 1
                else:
                    log(f"  tap {lab!r}: seen {visited[s2]}")
                restore(path + scroll_path, cur_sig)
            swipe_up()
            scroll_path.append(("swipe",))
    with open(os.path.join(args.out, "states.tsv"), "w", encoding="utf-8") as fh:
        fh.write("idx\tsig\tdepth\ttitle\tpath\n")
        for (i, s, d, p, t) in rows:
            fh.write(f"{i}\t{s}\t{d}\t{t}\t{p}\n")
    with open(os.path.join(args.out, "crawl.log"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(LOG) + "\n")
    print(f"unique states: {len(visited)}")


if __name__ == "__main__":
    main()
