#!/usr/bin/env python3
"""Independent inventory of the tests that MUST run, built from the test sources.

The sharded gate cannot trust the shard jobs about coverage: a shard that quietly runs nothing, or
that drops one class, would still merge into a plausible-looking XML set. This module reads
app/src/test itself (the same tree the compiler sees) and produces, per test class, the list of
@Test methods that class will execute, including methods inherited from a base class
(`class DocumentWorkspaceEn320Test : DocumentWorkspaceBase()` runs the base's @Test methods).
tools/ci/shard_verdict.py then requires:

  * every inventoried class has exactly one result, in exactly one shard;
  * no result class outside the inventory (a class that ran but is not inventoried is a coverage
    change nobody reviewed);
  * each class ran at least as many test cases as it declares @Test methods.

What counts as a test class: a non-abstract class/object with at least one @Test method (own or
inherited), in a package that app/build.gradle.kts does not exclude (atlas renders, corpus
fixtures). Methods annotated @Ignore are not expected to run.

Scanner limits (deliberately documented, all of them fail closed rather than open):
  * a class header split over lines with constructor parameters and `) : Base()` on a later line is
    not parsed for its superclass, so a class whose ONLY @Test methods are inherited could be
    missing from the inventory -> the verdict then reports "result but not in the inventory" (FAIL);
  * `@Ignore` separated from its method by another member can count an ignored method as expected ->
    the verdict then reports "ran fewer cases than declared" (FAIL); `@Test @Ignore` on one line is
    honoured;
  * `object`, `interface` and `sealed class` with @Test are treated as concrete (FAIL if they do not
    run);
  * superclass resolution by simple name can bind a same-named base in another package (FAIL);
  * a class whose @Test methods are ALL @Ignore'd produces no XML and is invisible to the inventory
    (the map/floor checks still apply to the rest of the suite).
The current tree is exact: 683 classes / 3890 methods at 226dae6e, matching the gate artifact, with
every per-class XML count >= its declared methods.

The scanner is deliberately a line-oriented reader of Kotlin sources rather than a brace/quote
parser: Kotlin string templates contain nested quotes and braces (`"${a.map { "$it" }}"`), and a
naive lexer desynchronises on them. All test classes in this repo are declared at column 0 and all
@Test methods are indented, which the line rules below use.

Usage:
  python tools/ci/test_inventory.py                      # summary of the inventory
  python tools/ci/test_inventory.py --write inv.txt      # fqcn<TAB>method_count<TAB>method,method
  python tools/ci/test_inventory.py --compare <xml-dir>  # diff against a test-results directory
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

EXCLUDED_PACKAGES = ("com.scanwhirl.app.atlas", "com.scanwhirl.app.corpus")

CLASS_LINE = re.compile(
    r"^(?P<mods>(?:(?:public|internal|private|protected|abstract|open|final|data|sealed|enum"
    r"|annotation|inner|value|expect|actual|static|strictfp)\s+)*)"
    r"(?P<kind>class|interface|object)\s+(?P<name>[A-Za-z_]\w*)"
)
TEST_LINE = re.compile(r"^\s*@Test\b")
IGNORE_LINE = re.compile(r"^\s*@Ignore\b")
KT_FUN = re.compile(r"^\s*fun\s+(?:<[^>]*>\s*)?(`[^`]+`|[A-Za-z_]\w*)")
JAVA_FUN = re.compile(r"^\s*(?:(?:public|protected|private|static|final|synchronized)\s+)*"
                      r"void\s+([A-Za-z_]\w*)\s*\(")
PKG_LINE = re.compile(r"^\s*package\s+([\w.]+)")
KT_SUPER = re.compile(r":\s*([A-Za-z_][\w.]*)\s*[({]")
JAVA_SUPER = re.compile(r"\bextends\s+([A-Za-z_][\w.]*)")


def scan_file(path):
    """[(class_name, [own @Test methods], abstract, superclass_simple)] for one Kotlin/Java file."""
    rows = []
    current = None          # the last class declared at column 0
    pending_test = False    # saw @Test, waiting for the fun/void that owns it
    pending_ignore = False
    with open(path, encoding="utf-8-sig", errors="replace") as fh:
        lines = fh.readlines()
    for raw in lines:
        line = raw.rstrip("\n")
        if not line.strip():
            continue
        m = CLASS_LINE.match(line)
        if m:
            header = line
            current = {"name": m.group("name"),
                       "abstract": "abstract" in m.group("mods").split(),
                       "super": None, "methods": []}
            sup = KT_SUPER.search(header) or JAVA_SUPER.search(header)
            if sup:
                current["super"] = sup.group(1).split(".")[-1]
            rows.append(current)
            pending_test = pending_ignore = False
            continue
        if current is not None and current["super"] is None and re.search(r"^\s*[:{]", line):
            # multi-line header: `)` / `: Base(...)` on the line after the class name
            sup = KT_SUPER.search(line) or JAVA_SUPER.search(line)
            if sup:
                current["super"] = sup.group(1).split(".")[-1]
        if TEST_LINE.match(line):
            pending_test = True
            if IGNORE_LINE.match(line) or "@Ignore" in line:
                pending_ignore = True
            # `@Test fun x() ...` or `@Test(timeout = 1_000) fun x() ...` on one line.
            rest = line[line.index("@Test") + 5:]
            rest = re.sub(r"^\s*(?:\([^)]*\))?", "", rest)
            fm = KT_FUN.match(rest) or JAVA_FUN.match(rest)
            if fm and current is not None and not pending_ignore:
                current["methods"].append(fm.group(1).strip("`"))
                pending_test = pending_ignore = False
            continue
        if IGNORE_LINE.match(line):
            pending_ignore = True
            continue
        if pending_test:
            fm = KT_FUN.match(line) or JAVA_FUN.match(line)
            if fm:
                if current is not None and not pending_ignore:
                    current["methods"].append(fm.group(1).strip("`"))
                pending_test = pending_ignore = False
            elif not line.lstrip().startswith("@"):
                pending_test = pending_ignore = False   # something else: not a test method
    return [(r["name"], r["methods"], r["abstract"], r["super"]) for r in rows]


def package_of(path):
    with open(path, encoding="utf-8-sig", errors="replace") as fh:
        for raw in fh:
            m = PKG_LINE.match(raw)
            if m:
                return m.group(1)
    return ""


def inventory(root):
    """({fqcn: [method...]}, {fqcn: file}) of tests that must run."""
    files = (glob.glob(os.path.join(root, "app", "src", "test", "**", "*.kt"), recursive=True)
             + glob.glob(os.path.join(root, "app", "src", "test", "**", "*.java"), recursive=True))
    raw, where = {}, {}
    for path in sorted(files):
        pkg = package_of(path)
        for owner, methods, abstract, sup in scan_file(path):
            fqcn = (pkg + "." + owner) if pkg else owner
            if any(fqcn == p or fqcn.startswith(p + ".") for p in EXCLUDED_PACKAGES):
                continue
            entry = raw.setdefault(fqcn, {"methods": set(), "abstract": False, "super": None})
            entry["methods"] |= set(methods)
            entry["abstract"] = entry["abstract"] or abstract
            if sup:
                entry["super"] = (pkg + "." + sup) if pkg else sup
            where.setdefault(fqcn, path)

    # Inherited tests: propagate @Test methods up to 8 levels (the repo uses Base -> En/Hi variants).
    by_simple = {}
    for fqcn in raw:
        by_simple.setdefault(fqcn.split(".")[-1], fqcn)
    for _ in range(8):
        changed = False
        for fqcn, e in raw.items():
            sup = e["super"]
            if not sup:
                continue
            target = raw.get(sup) or raw.get(by_simple.get(sup.split(".")[-1], ""))
            if target is None:
                continue
            inherited = target["methods"] - e["methods"]
            if inherited:
                e["methods"] |= inherited
                changed = True
        if not changed:
            break

    found = {}
    for fqcn, e in raw.items():
        if e["abstract"] or not e["methods"]:
            continue
        found[fqcn] = sorted(e["methods"])
    return found, where


def read_xml_classes(xml_dir):
    out = {}
    for f in glob.glob(os.path.join(xml_dir, "**", "TEST-*.xml"), recursive=True):
        root = ET.parse(f).getroot()
        name = (root.get("name") or "").split("$")[0]
        out.setdefault(name, []).append((int(root.get("tests", 0) or 0),
                                         int(root.get("skipped", 0) or 0)))
    return out


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--root", default=".")
    ap.add_argument("--write", metavar="PATH")
    ap.add_argument("--compare", metavar="XML_DIR")
    args = ap.parse_args(argv)

    inv, where = inventory(args.root)
    methods = sum(len(v) for v in inv.values())
    print("inventory: %d classes, %d @Test methods" % (len(inv), methods))
    if args.write:
        with open(args.write, "w", encoding="utf-8", newline="\n") as fh:
            for fqcn in sorted(inv):
                fh.write("%s\t%d\t%s\n" % (fqcn, len(inv[fqcn]), ",".join(inv[fqcn])))
        print("wrote %s" % args.write)
    if args.compare:
        xmls = read_xml_classes(args.compare)
        missing = sorted(set(inv) - set(xmls))
        extra = sorted(set(xmls) - set(inv))
        print("results: %d classes, %d test cases"
              % (len(xmls), sum(t for v in xmls.values() for t, _ in v)))
        print("in inventory but produced no result:", len(missing))
        for n in missing:
            print("   - %s (%s)" % (n, os.path.relpath(where.get(n, "?"), args.root)))
        print("result but not in inventory:", len(extra))
        for n in extra:
            print("   + %s" % n)
        short = []
        for fqcn, ms in inv.items():
            if fqcn in xmls:
                ran = sum(t for t, _ in xmls[fqcn])
                if ran < len(ms):
                    short.append((fqcn, len(ms), ran))
        print("classes that ran fewer cases than they declare:", len(short))
        for fqcn, want, got in sorted(short):
            print("   ! %s declares %d @Test, XML has %d" % (fqcn, want, got))
        return 0 if not missing and not extra and not short else 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
