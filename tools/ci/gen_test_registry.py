#!/usr/bin/env python3
"""Generate TEST_REGISTRY.md — the labelled registry of every test class (charter rule 4).

Regenerate (from the repo root, or anywhere — defaults are derived from this file):

    python tools/ci/gen_test_registry.py

Options: --root DIR (repo root, default: two levels above this script),
--out PATH (default: <root>/TEST_REGISTRY.md). Deterministic: sorted output,
LF newlines, UTF-8; re-running at the same commit produces a byte-identical file.

Reuse note: this script REUSES tools/ci/test_inventory.py (imported from this
directory) for the inventory itself — inventory() expands inherited @Test
methods (3,966 own + 284 inherited = 4,250 at the 355ab355 baseline) and maps
files -> inventory classes (747 classes), and scan_file()/package_of()/
CLASS_LINE are reused to rebuild the raw class map (abstract bases, own
methods, superclass) that variant-of detection needs. The scanner has no KDoc
API, so KDoc extraction (class comment, else file-top comment) is implemented
here on top of the same line rules. Atlas/corpus packages are excluded by
test_inventory.inventory(); they are scanned separately with the same
scan_file()/package_of() helpers so their rows can be registered out-of-floor.

Classification (R4_test-registry §0/§2.3, file-primary mapped to classes),
priority order: explicit KDoc `Kind:` header (PROBE = prospective spike /
prototype, distinct from PROBE-LEGACY) -> SUPPORT (0-test files) ->
PROBE-LEGACY (explicit §2.3 list) ->
VISUAL-GATE (Fit/Layout/Bounds/Render-named classes with geometry asserts,
minus the §2.3 false-visual overrides and ShellResumeLayoutTest, plus the
UiInvariants negative-control harness classes) -> REGRESSION (Fix/Regression/
Defect/Hardening names, *RedTest suffix, hardening1 package, ThreadProbe
guards (§2.3), KDoc RED-on-base / RED...on / phone-defect, plus the §2.3-named
V2RMoveBackSafetyTest) -> BEHAVIOR.

Known deltas vs the R4 audit (§2.1): class counts are exact by construction
(BEHAVIOR 587 / REGRESSION 110 / VISUAL-GATE 33 / PROBE-LEGACY 17). Method
totals for the generated VISUAL-GATE and REGRESSION sets differ from R4's
128/508 because R4 §2.3 enumerates only part of its visual/regression sets
(§2.3 uses ellipses); the generated sets are the fully enumerated rule+list
sets in this file, counted below at runtime. PROBE-LEGACY methods match R4
exactly (72). Screen/Area is a documented package+name heuristic (R4 §2.2's
manual mapping is ±3-5% by its own caution); Round is inferred from
package/class tokens unless the KDoc states the token.
"""
import argparse
import glob
import os
import re
import subprocess
import sys
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_inventory as ti  # noqa: E402

# ---------------------------------------------------------------------------
# Audited lists (R4 §2.3 / §4). Keyed by simple class name; every name here is
# unique in the 747-class inventory (verified at generation time by the
# counts printed to stdout; the only duplicate simple names in the tree are
# ManifestPrivacyTest and SwMotionTest, which appear in none of these lists).
# ---------------------------------------------------------------------------

# §2.3 PROBE-LEGACY (17 files): eval/report probes + round geometry probes.
PROBE_LEGACY = {
    "DetectQuadVideoEval", "L5OwnerEvalTest", "ScanEnhancePreviewEvalTest",
    "WordBudgetReportTest", "PerfHarnessTest", "DesignFix6RenderTest",
    "FormFx2PhoneEvidenceTest", "VaultSetupRenderTest", "W5eToolRenderTest",
    "CbTextSizeTest", "LaneKCardCanvasTest", "L1ControlBandLayoutTest",
    "L1SettingsTargetsAndSizesTest", "L3_03_StackedLabelTest",
    "L3_04_BatchChipWrapTest", "R1TypeAndRoleAuditTest",
    "V2t_T2_QuickTargetsTest",
}

# §2.3 false-visual overrides (BEHAVIOR): name tokens mislead here.
FALSE_VISUAL = {
    "CompressTargetParseTest", "CompressTargetMemoryTest",
    "CompressTargetNamingTest", "CompressTargetStreamingTest",
    "CompressSheetTargetEnTest", "CompressSheetTargetHiTest",
    "FitInsideTest", "OcrLayoutTest", "PhotoAutoCropFrameFitTest",
    "ClipboardPrivacyTest", "PdfPageRendererReuseTest",
    "ExportAuthorizationMatrixTest",
    # Spot-read additions of the same kind: PdfImportRenderTest renders PDF
    # pages for import paging (util package; R4 §2.2 has 0 util visuals), and
    # ShellResumeLayoutTest is a lifecycle-restore behaviour test (KDoc "D2:
    # the shell must fill the window again after a recreate...") whose
    # "Layout" token comes only from its layout() helper.
    "PdfImportRenderTest", "ShellResumeLayoutTest",
}

# §4A eval/report probes -> DROP-CANDIDATE->tools (Phase 1).
DROP_A = {
    "DetectQuadVideoEval", "L5OwnerEvalTest", "ScanEnhancePreviewEvalTest",
    "WordBudgetReportTest",
}

# §4B evidence-only renders -> MERGE into the RenderMatrix fleet (Phase 1).
MERGE_B = {
    "Polish1HindiToolsRenderTest", "Polish1PagesRenderTest",
    "Polish1ProHeaderRenderTest", "DesignFix6RenderTest",
    "W5dSettingsRenderTest", "W5dBackupRenderTest", "VaultSetupRenderTest",
    "W5eToolRenderTest", "FormFx2PhoneEvidenceTest",
}

# §4C round-package geometry probes -> MERGE into screen visual-gates (Phase 1).
MERGE_C = {
    "CbTextSizeTest", "LaneKCardCanvasTest", "L1ControlBandLayoutTest",
    "L1SettingsTargetsAndSizesTest", "L3_03_StackedLabelTest",
    "L3_04_BatchChipWrapTest", "R1TypeAndRoleAuditTest",
    "V2t_T2_QuickTargetsTest",
}

# §4D orphans/dupes (Phase 1).
MERGE_D_ORPHAN = "MERGE→owner classes"
MERGE_D = {"W8IntegrationAssertionsTest": MERGE_D_ORPHAN,
           "V2RProToolsExpansionTest": "MERGE→ProToolsExpandTest"}
# §3.3/§4D Pro-price 5-way split -> one price-state class (Phase 1).
MERGE_D_PRICE = {
    "ProPriceTest", "ProPriceFallbackTest", "ProPriceUnavailableTest",
    "S2ProScreenOwnedPriceTest", "P2ProBillingSignalsTest",
}

# §4E vault setup rework chain -> one vault-setup regression class (Phase 3,
# Med-High security risk; scenario-diff first, keep legacy-PIN migration).
MERGE_E = {
    "FixVault2Test", "FixVault2ReworkTest", "FixVault2FinalTest",
    "FixCopyTest",
}

# §4F hub width/font geometry variants of these bases -> MERGE (Phase 2).
HUB_BASES = {
    "T1RecentToolsBase", "T2ToolsGridBase", "ToolsHubB3Base",
    "ToolsHubColumnsBase", "W7CreateBase", "W7ToolsStateBase",
    "DocumentWorkspaceBase", "LibraryFirstScreenBase",
    "LibraryFirstScreen640Base", "HomeLargeFontBase",
}
HUB_VARIANT_RE = re.compile(r"Narrow|Small24|Font200|320|360|411|412|640|LargeFont")

# §4G Phase5ScreensTest redistribution (Phase 2, opening phase of §4 Phase2-3).
MERGE_G = {"Phase5ScreensTest"}

# §2.3-named regression example not caught by the name/KDoc rules above.
REGRESSION_OVERRIDES = {"V2RMoveBackSafetyTest"}

NEGATIVE_CONTROLS = {"UiInvariantsControlTest", "KitUiInvariantsControlTest"}

# Screen/Area overrides whose screen is not named by package or class token.
SETTINGS_AREA_EXTRA = {"MeRowFitTest", "CzTextSizePrefsTest"}  # Me / text-size prefs screens
VAULT_AREA_EXTRA = {"FixCopyTest"}  # vault recovery-code clipboard (§3.2 chain)

AREA_PHASE = {  # KEEP-row phase by area (brief rule; everything else = 1)
    "shell": 2, "settings": 2, "viewer": 3, "stamp": 4, "ocr": 5,
}

ROUND_PACKAGES = {  # last package segment -> lane token (functional packages -> None)
    "v2v": "V2V", "v2r": "V2R", "v2l": "V2L", "v2c": "V2C", "v2t": "V2T",
    "sh2": "SH2", "wc": "WC", "w5e": "W5E", "cz": "CZ",
    "hardening1": "hardening1", "designfix6": "DesignFix6", "fx1": "FX1",
    "fontcap": "fontcap", "icons": "icons", "perf": "perf",
    "form1": "form1", "eval": "eval", "atlas": "atlas", "corpus": "corpus",
}

RED_ON_RE = re.compile(r"\bred\b[^.]{0,40}?\bon\b", re.IGNORECASE)
SENTINEL_RE = re.compile(r"[A-Z][A-Z0-9_]*EVAL_ON|owner evaluation")
GEO_METHOD_RE = re.compile(r"fit|clipp|bound|ellips|wrap|\bdp\b|height|width", re.IGNORECASE)
INTERACT_METHOD_RE = re.compile(r"click|tap|open|navigat|press|scroll|perform", re.IGNORECASE)


def rel_fwd(path, root):
    return os.path.relpath(path, root).replace(os.sep, "/")


def read_lines(path, cache):
    if path not in cache:
        with open(path, encoding="utf-8-sig", errors="replace") as fh:
            cache[path] = fh.read().splitlines()
    return cache[path]


def file_top_kdoc(lines):
    text = "\n".join(lines)
    m = re.search(r"/\*\*(.*?)\*/", text, re.DOTALL)
    return " ".join(m.group(1).split()) if m else ""


def class_kdoc(lines, simple):
    """KDoc block immediately above `class <simple>` (skipping annotations)."""
    idx = None
    for i, line in enumerate(lines):
        m = ti.CLASS_LINE.match(line)
        if m and m.group("name") == simple:
            idx = i
            break
    if idx is None:
        return ""
    buf = []
    j = idx - 1
    while j >= 0:
        stripped = lines[j].strip()
        if stripped == "" or stripped.startswith("@"):
            if buf:
                break
            j -= 1
            continue
        if stripped.startswith("*") or stripped.startswith("/*") or stripped.startswith("//"):
            buf.append(lines[j].lstrip().lstrip("*").lstrip("/").strip())
            j -= 1
            continue
        break
    buf.reverse()
    return " ".join(buf)


def camel_tokens(simple):
    return re.findall(r"[A-Z]+(?![a-z])|[A-Z][a-z0-9]*|[0-9]+", simple)


def class_prefix_token(simple):
    """Leading lane token in a class name (W5d, Sec1, Polish1, FixVault2...)."""
    m = re.match(r"^((?:[A-Z][a-z]*?)+?\d+[a-z]?)", simple)
    if not m:
        return None
    token = m.group(1)
    if len(token) > 10 or token == simple.removesuffix("Test").removesuffix("Eval"):
        # Long leading words with a late digit (DocumentWorkspaceEn320...) are
        # screen names, not lane tokens.
        if len(token) > 10:
            return None
    return token


def build_raw(root, files):
    """Raw class map mirroring test_inventory.inventory() (own tests/base)."""
    raw = {}
    for path in files:
        pkg = ti.package_of(path)
        if any(pkg == p or pkg.startswith(p + ".") for p in ti.EXCLUDED_PACKAGES):
            continue
        for owner, methods, abstract, sup in ti.scan_file(path):
            fqcn = (pkg + "." + owner) if pkg else owner
            entry = raw.setdefault(fqcn, {"methods": set(), "abstract": False,
                                           "super_simple": None, "pkg": pkg, "file": path})
            entry["methods"] |= set(methods)
            entry["abstract"] = entry["abstract"] or abstract
            if sup:
                entry["super_simple"] = sup
    by_simple = {}
    for fqcn in sorted(raw):
        by_simple.setdefault(fqcn.split(".")[-1], []).append(fqcn)

    def resolve(sup_simple, pkg):
        cands = by_simple.get(sup_simple, [])
        same_pkg = [c for c in cands if raw[c]["pkg"] == pkg]
        if same_pkg:
            return same_pkg[0]
        return cands[0] if cands else None

    # Expanded tests (own + inherited), same 8-level propagation as ti.
    expanded = {fqcn: set(e["methods"]) for fqcn, e in raw.items()}
    supers = {}
    for fqcn, e in raw.items():
        supers[fqcn] = resolve(e["super_simple"], e["pkg"]) if e["super_simple"] else None
    for _ in range(8):
        changed = False
        for fqcn, sup in supers.items():
            if sup and sup in expanded:
                inherited = expanded[sup] - expanded[fqcn]
                if inherited:
                    expanded[fqcn] |= inherited
                    changed = True
        if not changed:
            break
    return raw, supers, expanded


def classify_kind(simple, fqcn, pkg, kdoc):
    # Explicit KDoc header wins (charter rule 4 labelling): a class may declare
    # `Kind: PROBE | Screen: ... | Round: ...` — PROBE (prospective spike /
    # prototype) is distinct from PROBE-LEGACY below.
    m = re.search(r"Kind:\s*([A-Z][A-Z-]*)", kdoc or "")
    if m:
        mapped = {"PROBE": "PROBE", "BEHAVIOR": "BEHAVIOR",
                  "REGRESSION": "REGRESSION", "VISUAL-GATE": "VISUAL-GATE",
                  "VISUAL": "VISUAL-GATE"}.get(m.group(1).upper())
        if mapped:
            return mapped
    if simple in PROBE_LEGACY:
        return "PROBE-LEGACY"
    false_visual = simple in FALSE_VISUAL or simple.startswith("CompressTarget")
    if not false_visual:
        if "InvariantsControl" in simple:
            return "VISUAL-GATE"
        if any(tok in simple for tok in ("Fit", "Layout", "Bounds", "Render")) \
                and simple != "ShellResumeLayoutTest":
            return "VISUAL-GATE"
    low = kdoc.lower()
    if (any(tok in simple for tok in ("Fix", "Regression", "Defect", "Hardening"))
            or simple.endswith("RedTest")
            or "ThreadProbe" in simple
            or simple in REGRESSION_OVERRIDES
            or pkg.rsplit(".", 1)[-1] == "hardening1"
            or "phone defect" in low
            or RED_ON_RE.search(kdoc)):
        return "REGRESSION"
    return "BEHAVIOR"


def screen_area(simple, pkg):
    last = pkg.rsplit(".", 1)[-1] if pkg else ""
    if pkg.startswith("com.scanwhirl.app.atlas"):
        return "atlas"
    if pkg.startswith("com.scanwhirl.app.corpus"):
        return "corpus"
    if pkg.startswith("com.scanwhirl.app.eval"):
        return "eval"
    if last == "hardening1":
        return "security"
    if last == "pagegrid":
        return "pagegrid"
    if last == "form1":
        return "form"
    if last == "stamp":
        return "stamp"
    if "Backup" in simple or pkg.endswith("store.backup") or pkg.endswith("ui.backup"):
        return "backup"
    if "Vault" in simple or simple in VAULT_AREA_EXTRA \
            or pkg.endswith("store.vault") or pkg.endswith("ui.vault"):
        return "vault"
    if "Pro" in camel_tokens(simple):
        return "pro"
    if "Settings" in simple or simple in SETTINGS_AREA_EXTRA:
        return "settings"
    if pkg.endswith("ui.kit") or pkg.endswith("ui.render"):
        return "render/visual"
    if pkg == "com.scanwhirl.app.tools" or ".ui.tools" in pkg or pkg.endswith("ui.protect") \
            or pkg.endswith("ui.qr"):
        return "tools"
    if last == "util":
        return "util"
    if pkg.startswith("com.scanwhirl.app.store"):
        return "store"
    if pkg.endswith("ui.shell") or pkg.endswith("ui.home") or pkg.endswith("ui.a11y"):
        return "shell"
    if pkg == "com.scanwhirl.app.ui":
        return "viewer"
    return "misc-rounds"


def round_label(simple, pkg, kdoc):
    """Lane token; '(inferred)' appended unless the KDoc itself states it."""
    # An explicit `Round:` field in the KDoc header wins (charter rule 4:
    # the class labels itself, e.g. `Kind: VISUAL-GATE | ... | Round: Muse-P1-RESOLVER`).
    explicit = re.search(r"Round:\s*([A-Za-z0-9][A-Za-z0-9.\-]{1,29})", kdoc or "")
    if explicit and not re.fullmatch(r"[0-9a-fA-F]{7,}", explicit.group(1)):
        return explicit.group(1)
    pkg_token = None
    parts = pkg.split(".") if pkg else []
    if "ux130" in parts:
        sub = parts[parts.index("ux130") + 1] if parts.index("ux130") + 1 < len(parts) else ""
        pkg_token = "ux130-" + sub.upper() if sub else "ux130"
    elif pkg == "com.scanwhirl.app.pdf.engine":
        pkg_token = "pdf.engine"
    elif last := (parts[-1] if parts else ""):
        pkg_token = ROUND_PACKAGES.get(last)
    cls_token = class_prefix_token(simple)
    if pkg_token and pkg_token not in ("form1", "eval"):
        token = pkg_token
    else:
        token = cls_token or pkg_token
    if not token:
        # No lane token in package or class name: take the first lane-like
        # token the KDoc itself states (e.g. FixCopyTest "S1: ..."), stated
        # rather than inferred. Git-SHA-like strings are rejected.
        for m in re.finditer(r"(?<![A-Za-z0-9])([A-Z][A-Za-z0-9]*?\d+[a-z]?(?:-[A-Z0-9]+)?)(?![A-Za-z0-9])",
                             kdoc[:300]):
            cand = m.group(1)
            # Reject git SHAs and known non-lane tokens (crypto algorithm
            # PBKDF2/RC4, dimen TYPE12, build versions V035/V111).
            if cand in ("PBKDF2", "RC4", "TYPE12") or re.fullmatch(r"V\d{3,}", cand):
                continue
            if 2 <= len(cand) <= 10 and not re.fullmatch(r"[0-9a-fA-F]{7,}", cand):
                return cand
        return "—"
    core = token.split("-", 1)[-1] if token.startswith("ux130-") else token
    stated = re.search(r"(?<![A-Za-z0-9])" + re.escape(core) + r"(?![0-9])", kdoc) \
        or re.search(re.escape(token), kdoc)
    return token if stated else token + " (inferred)"


def verdict_and_phase(simple, kind, area, direct_base_simple):
    """Verdict per R4 §4 A–H only; everything else KEEP at its area phase.

    §4F keys on the direct superclass name (hub bases), not on the
    Variant-of column: W7CreateBase carries no @Test of its own, so its
    subclasses show Variant-of '—' yet are still §4F hub variants.
    """
    if simple in DROP_A:
        return "DROP-CANDIDATE→tools", 1, "§4A eval/report probe — move to tools/owner-QA scripts; flag-gated/no-op in CI so gate coverage is unchanged"
    if simple in MERGE_B:
        return "MERGE→RenderMatrix fleet", 1, "§4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified"
    if simple in MERGE_C:
        return "MERGE→screen visual-gates", 1, "§4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates"
    if simple in MERGE_D:
        return MERGE_D[simple], 1, "§4D orphan/dupe — merge, keep every named scenario"
    if simple in MERGE_D_PRICE:
        return "MERGE→one price-state class", 1, "§4D Pro-price split — merge into one price-state class, keep PRC-001 matrix"
    if simple in MERGE_E:
        return "MERGE→one vault-setup regression class", 3, "§4E vault rework chain — scenario-diff first (H1–H4/MUST-FIX/clipboard); Med–High security risk; keep legacy-PIN migration"
    if direct_base_simple in HUB_BASES and HUB_VARIANT_RE.search(simple):
        return "MERGE→RenderMatrix variants", 2, "§4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses"
    if simple in MERGE_G:
        return "MERGE→owner screen classes", 2, "§4G dumping-ground sweep — redistribute each assert to its owner screen class (Phases 2–3); delete shell only when empty"
    if simple.startswith("CompressCp1") and (simple.endswith("RedTest") or "Honesty" in simple):
        return "MERGE→review", 2, "§4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour"
    return "KEEP", AREA_PHASE.get(area, 1), ""


def notes_for(simple, kind, gate, verdict_note, variant_of, methods, sentinel):
    notes = []
    if verdict_note:
        notes.append(verdict_note)
    if simple in NEGATIVE_CONTROLS:
        notes.append("negative control — keep; proves the harness can fail (§2.3)")
    if kind in ("VISUAL-GATE", "PROBE-LEGACY") and ("Vault" in simple or "Backup" in simple):
        notes.append("FLAG_SECURE screen — atlas cannot capture it; keep rendered evidence (§4B/§7.4)")
    if sentinel:
        notes.append("owner-flag sentinel: " + sentinel)
    if kind == "BEHAVIOR" and methods:
        geo = sum(1 for m in methods if GEO_METHOD_RE.search(m))
        interact = sum(1 for m in methods if INTERACT_METHOD_RE.search(m))
        if geo and interact:
            notes.append("mixed class — secondary geometry tags (§2.2 caution)")
    if simple.startswith("DocumentWorkspace"):
        notes.append("DocumentWorkspaceBase mixes interaction+geometry (§2.2)")
    if variant_of != "—" and not (verdict_note or "").startswith("§4F"):
        m = re.search(r"(En|Hi)(320|360|411|412|640)?|Narrow|Small24|Font200|LargeFont", simple)
        if m:
            notes.append("variant: " + m.group(0))
    return "; ".join(notes)


def git_short_sha(root):
    try:
        out = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=root,
                               capture_output=True, text=True, timeout=10)
        sha = out.stdout.strip()
        return sha if out.returncode == 0 and sha else None
    except Exception:
        return None


def main(argv=None):
    ap = argparse.ArgumentParser(description="Generate TEST_REGISTRY.md (see module docstring).")
    ap.add_argument("--root", default=os.path.abspath(
        os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")))
    ap.add_argument("--out", default=None)
    args = ap.parse_args(argv)
    root = os.path.abspath(args.root)
    out_path = args.out or os.path.join(root, "TEST_REGISTRY.md")

    inv, where = ti.inventory(root)
    files = sorted(glob.glob(os.path.join(root, "app", "src", "test", "**", "*.kt"), recursive=True)
                   + glob.glob(os.path.join(root, "app", "src", "test", "**", "*.java"), recursive=True))
    raw, supers, expanded = build_raw(root, files)
    line_cache = {}
    rows = []

    def kdoc_for(fqcn, path):
        # File-primary (R4 §0): a class's own KDoc plus its file-top KDoc.
        # (A later class in a multi-class file may carry only a section
        # comment, e.g. the W7 classes in W7CreateToolsTest.kt, while the
        # file-top comment carries the RED-on-base statement for all of them.)
        simple = fqcn.split(".")[-1]
        lines = read_lines(path, line_cache)
        return (class_kdoc(lines, simple) + " " + file_top_kdoc(lines)).strip()

    # --- inventory classes (the 747) ---
    for fqcn in sorted(inv):
        simple = fqcn.split(".")[-1]
        pkg = fqcn.rsplit(".", 1)[0] if "." in fqcn else ""
        path = where[fqcn]
        kdoc = kdoc_for(fqcn, path)
        kind = classify_kind(simple, fqcn, pkg, kdoc)
        area = screen_area(simple, pkg)
        sup = supers.get(fqcn)
        variant_of = sup if (sup and expanded.get(sup)) else "—"
        direct_base_simple = sup.split(".")[-1] if sup else None
        sentinel_m = SENTINEL_RE.search(kdoc)
        gate = "owner-flag" if (pkg.startswith("com.scanwhirl.app.eval") or sentinel_m) else "unit"
        verdict, phase, vnote = verdict_and_phase(simple, kind, area, direct_base_simple)
        rnd = round_label(simple, pkg, kdoc)
        notes = notes_for(simple, kind, gate, vnote, variant_of, inv[fqcn],
                          sentinel_m.group(0) if sentinel_m else "")
        rows.append([fqcn, rel_fwd(path, root), kind, area, rnd, variant_of,
                     gate, verdict, str(phase), notes])

    # --- zero-test support files (28) + atlas/corpus files (2) ---
    inv_files = {os.path.normpath(where[f]) for f in inv}
    for path in files:
        if os.path.normpath(path) in inv_files:
            continue
        pkg = ti.package_of(path)
        scanned = ti.scan_file(path)
        stem = os.path.splitext(os.path.basename(path))[0]
        is_atlas = pkg.startswith("com.scanwhirl.app.atlas")
        is_corpus = pkg.startswith("com.scanwhirl.app.corpus")
        if scanned:
            simple = scanned[0][0]
            fqcn = (pkg + "." + simple) if pkg else simple
            sole_class = True
        else:
            simple = stem
            fqcn = (pkg + "." + stem) if pkg else stem
            sole_class = False
        lines = read_lines(path, line_cache)
        kdoc = ((class_kdoc(lines, simple) + " " + file_top_kdoc(lines)).strip()
                if sole_class else file_top_kdoc(lines))
        area = screen_area(simple, pkg) if not (is_atlas or is_corpus) else ("atlas" if is_atlas else "corpus")
        if is_atlas or is_corpus:
            kind = "VISUAL-GATE" if is_atlas else "BEHAVIOR"
            gate = "atlas" if is_atlas else "corpus"
            verdict, phase = "KEEP", AREA_PHASE.get(area, 1)
            vnote = "out-of-floor evidence — excluded in app/build.gradle.kts unless -Pscanwhirl.atlas/corpus=true; 1 @Test"
        else:
            kind = "SUPPORT"
            gate = "unit"
            verdict, phase = "KEEP", AREA_PHASE.get(area, 1)
            vnote = "zero-test support/harness file (not in 747)"
            if not sole_class:
                vnote += "; top-level functions only (no column-0 class)"
            elif "Eval" in simple:
                vnote += "; eval harness"
        sentinel_m = SENTINEL_RE.search(kdoc)
        if not (is_atlas or is_corpus) and sentinel_m and "Eval" in simple:
            vnote += "; owner-flag sentinel: " + sentinel_m.group(0)
        rows.append([fqcn, rel_fwd(path, root), kind, area,
                     round_label(simple, pkg, kdoc), "—", gate, verdict,
                     str(phase), vnote])

    rows.sort(key=lambda r: r[0])

    # --- counts (inventory classes only for kind/method totals) ---
    inv_kind_classes = Counter()
    inv_kind_methods = Counter()
    for fqcn, methods in inv.items():
        # recompute kind from the emitted row (single source of truth)
        kind = next(r[2] for r in rows if r[0] == fqcn)
        inv_kind_classes[kind] += 1
        inv_kind_methods[kind] += len(methods)
    total_rows = len(rows)
    support_rows = sum(1 for r in rows if r[2] == "SUPPORT")
    atlas_corpus_rows = sum(1 for r in rows if r[6] in ("atlas", "corpus"))
    verdict_counts = Counter(r[7].split("→")[0] for r in rows)
    area_counts = Counter(r[3] for r in rows)
    sha = git_short_sha(root)
    commit_note = ("`%s`" % sha) if sha else "unknown (git unavailable)"

    out_lines = []
    out_lines.append("# TEST_REGISTRY.md — labelled test registry (generated)")
    out_lines.append("")
    out_lines.append("Purpose: the single source of truth labelling every test class for "
                     "ScanWhirl 1.4 Muse (charter rule 4 / IDEAS G6; scheme per R4 §6). "
                     "One row per inventory class from `tools/ci/test_inventory.py`, plus rows "
                     "for the zero-test support files and the out-of-floor atlas/corpus files. "
                     "Coverage of behaviour must not shrink silently: MERGE/DROP-CANDIDATE "
                     "verdicts below are candidates only (R4 §4), gated by phase.")
    out_lines.append("")
    out_lines.append("Regenerate (do not edit by hand): `python tools/ci/gen_test_registry.py` "
                     "from the repo root (deterministic — a re-run at the same commit is "
                     "byte-identical). Floor at generation commit %s: **%d classes / %d @Test** "
                     "(the scanner expands inherited tests: own + inherited re-executions). "
                     "Regeneration after test changes updates every count below from the sources."
                     % (commit_note, len(inv), sum(len(v) for v in inv.values())))
    out_lines.append("")
    out_lines.append("Counts summary (inventory classes only; methods = expanded @Test):")
    out_lines.append("")
    out_lines.append("| Kind | Classes | @Test (expanded) |")
    out_lines.append("|---|---:|---:|")
    for kind in ("BEHAVIOR", "REGRESSION", "VISUAL-GATE", "PROBE-LEGACY", "PROBE"):
        out_lines.append("| %s | %d | %d |" % (kind, inv_kind_classes.get(kind, 0),
                                               inv_kind_methods.get(kind, 0)))
    out_lines.append("| **Total (floor)** | **%d** | **%d** |" % (
        sum(inv_kind_classes.values()), sum(inv_kind_methods.values())))
    out_lines.append("")
    out_lines.append("Rows in table: %d inventory + %d SUPPORT + %d atlas/corpus = **%d rows**. "
                     "Verdicts: %s. Classification is heuristic per R4 §0/§7.1 (mixed classes "
                     "carry secondary tags in Notes; Screen/Area and Round are documented "
                     "heuristics — Round is `(inferred)` unless the KDoc states the token; "
                     "KEEP phase: shell/settings=2, viewer=3, stamp=4, ocr=5, else 1)." % (
                         len(inv), support_rows, atlas_corpus_rows, total_rows,
                         ", ".join("%s %d" % (k, verdict_counts[k]) for k in sorted(verdict_counts))))
    out_lines.append("")
    out_lines.append("Areas (all rows): " + ", ".join(
        "%s %d" % (a, area_counts[a]) for a in sorted(area_counts)) + ".")
    out_lines.append("")
    out_lines.append("| FQCN | File | Kind | Screen/Area | Round | Variant-of | Gate | Verdict | Phase | Notes |")
    out_lines.append("|---|---|---|---|---|---|---|---|---|---|")
    for r in rows:
        cells = [c.replace("|", "/") for c in r]
        out_lines.append("| " + " | ".join(cells) + " |")
    out_lines.append("")

    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(out_lines))

    print("inventory: %d classes, %d @Test methods" % (len(inv), sum(len(v) for v in inv.values())))
    for kind in ("BEHAVIOR", "REGRESSION", "VISUAL-GATE", "PROBE-LEGACY", "PROBE"):
        print("  %-12s %3d classes, %4d methods" % (kind, inv_kind_classes.get(kind, 0),
                                                     inv_kind_methods.get(kind, 0)))
    print("rows: %d total (%d inventory + %d support + %d atlas/corpus)" % (
        total_rows, len(inv), support_rows, atlas_corpus_rows))
    print("verdicts:", ", ".join("%s=%d" % (k, verdict_counts[k]) for k in sorted(verdict_counts)))
    print("wrote %s" % out_path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
