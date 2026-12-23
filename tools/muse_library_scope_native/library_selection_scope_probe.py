"""Scoped native witness. Source-only draft for the exact public QA APK."""
import hashlib
import os
from pathlib import Path
import re
import shlex
import sys
from types import ModuleType

PRODUCT = "0b2d13c67f92d3cef85c7d0f670671d6dbc7ffd1"
FINISH_SHA = "c731eacf604cd517386ca64b0f4add6e4217969a5327ceb8415f396c09998297"
V2_SHA = "90f65e7c58a1b8f9bfd121f50acb43e5d18d0e48d6f9a4f2260c71e06a01d325"
COUNTS = {"light": 85, "dark": 75, "hindi": 76, "font200": 77, "small24": 77}
TITLES = ("atlas-qa-fixture-paper", "atlas-qa-followup", "atlas-qa-reference")
TAG_ONLY, NAME_HIT, DECOY = TITLES
QUERY = "followup"
PKG = "com.scanwhirl.app.test"
TRASH_TITLE = "Move 1 document to Trash?"
CAPTURES = {"scope-name-match-before-tag", "scope-two-selected-filtered",
            "scope-one-selected-after-tag-removal", "scope-one-file-trash-confirmation",
            "scope-return-all-three-originals"}

# Read-only assertion in the exact ephemeral test package after the UI verifies all three
# named ordinary raster records. Refuse unknown stores, IDs, symlinks or file names.
FINGERPRINT = r"""
set -eu
case "$(pwd -P)" in
  /data/user/0/com.scanwhirl.app.test|/data/data/com.scanwhirl.app.test) ;;
  *) exit 30 ;;
esac
test "$(id -u)" -ge 10000
test -d files && test ! -L files || exit 30
test -d files/documents && test ! -L files/documents || exit 30
for bucket in files/trash files/digital_trash_v1 files/digital_documents_v1; do
  test ! -L "$bucket"
  if test -e "$bucket"; then
    test -d "$bucket"
    for item in "$bucket"/* "$bucket"/.[!.]* "$bucket"/..?*; do
      if test -e "$item" || test -L "$item"; then exit 31; fi
    done
  fi
done
set -- files/documents/* files/documents/.[!.]* files/documents/..?*
count=0
for doc do
  if test ! -e "$doc" && test ! -L "$doc"; then continue; fi
  test -d "$doc" && test ! -L "$doc" || exit 32
  id="${doc##*/}"
  case "$id" in ????????) ;; *) exit 32 ;; esac
  case "$id" in *[!0123456789abcdef]*) exit 32;; esac
  count=$((count + 1))
done
test "$count" -eq 3
a=0; b=0; c=0
for doc do
  if test ! -e "$doc"; then continue; fi
  for mark in locked.meta vault.flag pages.v1; do
    test ! -e "$doc/$mark" && test ! -L "$doc/$mark" || exit 33
  done
  test -f "$doc/meta.txt" && test ! -L "$doc/meta.txt" || exit 33
  test "$(wc -c < "$doc/meta.txt")" -le 65536
  IFS= read -r title < "$doc/meta.txt"
  case "$title" in
    atlas-qa-fixture-paper) test "$a" -eq 0; a=1 ;;
    atlas-qa-followup) test "$b" -eq 0; b=1 ;;
    atlas-qa-reference) test "$c" -eq 0; c=1 ;;
    *) exit 33 ;;
  esac
done
test "$a$b$c" = 111
for doc do
  if test ! -e "$doc"; then continue; fi
  IFS= read -r title < "$doc/meta.txt"
  case "$title" in atlas-qa-fixture-paper|atlas-qa-followup|atlas-qa-reference) ;; *) exit 34;; esac
  pdf="$doc/scan.pdf"
  test -f "$pdf" && test ! -L "$pdf" || exit 34
  size="$(wc -c < "$pdf" | tr -d '[:space:]')"
  test "$size" -ge 512 && test "$size" -le 4000000 || exit 34
  sum="$(sha256sum "$pdf")"
  printf '%s|%s|%s|%s\n' "$title" "${doc##*/}" "$size" "${sum%% *}"
done
printf '%s\n' FS_SCOPE_COMPLETE
"""


def need(ok, why):
    if not ok:
        raise AssertionError(why)


def load(path, digest, module):
    path = Path(path)
    need(path.is_file() and not path.is_symlink(), "Pinned helper missing")
    src = path.read_bytes().replace(b"\r\n", b"\n")
    need(hashlib.sha256(src).hexdigest() == digest, "Prior audited helper digest differs")
    mod = ModuleType(module)
    exec(compile(src, module, "exec"), mod.__dict__)
    return mod


def validate(pins):
    env = os.environ
    need(sys.platform == "linux" and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_ACTIONS") == "true" and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME") == "push" and env.get("LEG") == "light",
         "Require one disposable hosted English Light leg")
    need(pins["product_sha"] == PRODUCT and pins["stock_state_counts"] == COUNTS,
         "Require exact product and five official passing legs")
    need(type(pins["stock_run"]) is int and type(pins["full_gate_run"]) is int
         and 0 < pins["full_gate_run"] < pins["stock_run"]
         and type(pins["apk_bytes"]) is int and 54_000_000 < pins["apk_bytes"] < 65_000_000
         and re.fullmatch(r"[0-9a-f]{64}", pins["apk_sha256"]), "Missing stock pins")
    need(re.fullmatch(r"refs/heads/review/muse-library-selection-scope-[a-z0-9-]+", pins["review_ref"])
         and re.fullmatch(r"[0-9a-f]{40}", pins["wrapper_sha"])
         and (env.get("GITHUB_REF"), env.get("GITHUB_SHA")) == (pins["review_ref"], pins["wrapper_sha"]),
         "Wrong isolated witness review dispatch")
    need(tuple(pins["fictional_titles"]) == TITLES and pins["test_package"] == PKG
         and pins["fixture_seed_contract"] == "canonical-v2-real-import-raster", "Missing seed pins")


def fingerprints(ctx):
    raw = ctx.adb("shell", "run-as", PKG, "sh", "-c", shlex.quote(FINGERPRINT),
                  timeout=15, check=True)
    lines = raw.splitlines()
    need(len(lines) == 4 and lines[-1] == "FS_SCOPE_COMPLETE", "Scoped fingerprint not accepted")
    out = {}
    for line in lines[:-1]:
        match = re.fullmatch(r"([a-z-]{8,35})\|([0-9a-f]{8})\|(\d{3,7})\|([0-9a-f]{64})", line)
        need(match is not None and match[1] in TITLES and match[1] not in out,
             "Unexpected bounded fingerprint")
        out[match[1]] = (match[2], int(match[3]), match[4])
    need(set(out) == set(TITLES) and len({r[0] for r in out.values()}) == 3
         and len({r[2] for r in out.values()}) == 3, "Expected three distinct stored fixture PDFs")
    return out


def make_probe(finish, v2, ctx, evidence):
    # Reuse audited actual editor, focus, keyboard close, Add, metadata, and raw-capture
    # helpers. Rebind only the synthetic token on the private module, not v2's env guard.
    finish.REMOVED = QUERY
    prior = finish.build_probe(v2, ctx, evidence)
    one, visible, touch = v2.one, v2.visible, v2.touch

    class Scope(type(prior)):
        def selection(self, root, wanted, *, marked=(), listing=None):
            if listing is None:
                return super().selection(root, wanted, marked=marked)
            need(not visible(root, id="swSheetRoot"), "Selection covered by a sheet")
            names = tuple(listing)
            need(wanted and set(wanted) <= set(names), "Unexpected scope")
            docs = self.docs(root, names, marked=marked)
            one(root, id="swSelCount", text=f"{len(wanted)} selected")
            touch(one(root, id="swSelDone", text="Finish selection"))
            more = one(root, id="cbSelMore", desc="More")
            touch(more)
            for name in names:
                card, _ = self.ordinary(root, name)
                checked = name in wanted
                need(card.get("class") == "android.widget.CheckBox" and card.get("checkable") == "true"
                     and card.get("checked") == str(checked).lower()
                     and not visible(card, id="swDocMore"), "Wrong bound selection role or ID")
                need(len(visible(card, id="swDocSelected")) == int(checked), "Wrong selection badge")
            trash = one(root, desc="Trash", cls="android.widget.Button")
            links = v2.parents(root)
            need(links.get(trash) is not None and links.get(trash) is links.get(more)
                 and v2.bounds(trash)[2] <= v2.bounds(more)[0], "Wrong selection dock Trash")
            touch(more, links[more])
            return {"selected": sorted(wanted), "visible": docs, "trash": touch(trash, links[trash])}

        def filtered_select(self, check):
            root, _ = self.wait(check, "two exact real query hits")
            card, _ = self.ordinary(root, TAG_ONLY)
            a, b, c, d = touch(card)
            x, y = (a+c)//2, (b+d)//2
            self.ctx.adb("shell", "input", "swipe", x, y, x, y, 900, timeout=12, check=True)
            root, _ = self.wait(lambda r: self.selection(r, {TAG_ONLY}, marked=self.selected,
                                listing=TITLES[:2]), "tag-only record checked")
            self.tap(root, self.ordinary(root, NAME_HIT)[0])

        def confirm(self, root):
            sheet = self.sheet(root, TRASH_TITLE)
            cancel = one(sheet, id="swSheetSecondary", text="Cancel")
            primary = one(sheet, id="swSheetPrimary", text="Move to Trash")
            return {"title": TRASH_TITLE, "cancel": touch(cancel, sheet),
                    "confirmation_target_never_tapped": touch(primary, sheet)}

        def run(self):
            self.phase = "verify synthetic inventory and original bytes"
            _, info = self.blank_query()
            self.base = {name: item["facts"] for name, item in info.items()}
            before = fingerprints(self.ctx)
            pre = self.find_query(QUERY, (NAME_HIT,), ())
            self.shot("scope-name-match-before-tag", ["Library", "Name match"], pre)
            self.clear(pre)

            self.phase = "one tag on precisely two ordinary files"
            selected, _ = self.select_two()
            self.add_once(selected, QUERY)
            self.finish_selection()
            both_query = self.find_query(QUERY, TITLES[:2], self.selected)
            self.filtered_select(both_query)
            both = lambda r: self.selection(r, self.selected, marked=self.selected, listing=TITLES[:2])
            self.shot("scope-two-selected-filtered", ["Library", "Search", "Two selected"], both)

            self.phase = "remove checked tag and reconcile exact selection"
            root, _ = self.wait(both, self.phase)
            root, _ = self.open_editor(root, {QUERY: True})
            items = one(self.sheet(root, "Tags"), id="swSheetItems")
            checked = one(items, desc=QUERY, cls="android.widget.CheckBox")
            need(checked.get("checked") == "true", "Only remove the exact checked tag")
            self.tap(root, checked, region=items)
            self.applied = ()
            remaining = lambda r: self.selection(r, {NAME_HIT}, listing=(NAME_HIT,))
            # No manual dismiss: the obsolete selection-bound tag sheet must close on scope change.
            self.shot("scope-one-selected-after-tag-removal",
                      ["Tags", "Remove", "One visible selected"], remaining)

            self.phase = "actual one-file Trash confirmation canceled"
            root, _ = self.wait(remaining, self.phase)
            self.tap(root, one(root, desc="Trash", cls="android.widget.Button"))
            self.shot("scope-one-file-trash-confirmation", ["Selection", "Trash", "Cancel"], self.confirm)
            root, _ = self.wait(self.confirm, "before explicit Cancel")
            sheet = self.sheet(root, TRASH_TITLE)
            self.tap(root, one(sheet, id="swSheetSecondary", text="Cancel"), region=sheet)
            root, _ = self.wait(remaining, "same selected name match after Cancel")
            self.tap(root, one(root, id="swSelDone", text="Finish selection"))

            self.phase = "clear retained query and verify original PDFs and empty Trash"
            def retained(r):
                self.docs(r, (NAME_HIT,))
                one(r, id="swHomeSearch", text=QUERY, cls="android.widget.EditText")
                one(r, id="uxL1SearchStatus", text="1 result · Searching in All documents")
                touch(one(r, id="swHomeClear", desc="Clear search"))
                need(not visible(r, id="swSelCount") and not visible(r, id="swSheetRoot"),
                     "Selection mode or modal remained after Finish")
                return {"query": QUERY, "name_match": NAME_HIT}
            self.clear(retained)
            self.shot("scope-return-all-three-originals", ["Finish selection", "Clear search", "Library"],
                      lambda r: self.library(r))
            after = fingerprints(self.ctx)
            need(before == after, "Stored test document IDs, byte lengths, or PDF hashes differ")
            need(set(self.evidence) == CAPTURES, "Missing raw pairs")
            return {t: {"bytes": item[1], "sha256": item[2]} for t, item in before.items()}, self.evidence

    return Scope()


def walk_library_selection_scope(ctx, *, pins, finish_source, v2_source, evidence_dir):
    """Separately guarded caller first binds exact Git/artifact/fixture identity."""
    validate(pins)
    tmp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    evidence = Path(evidence_dir).resolve(strict=True)
    need(evidence.is_dir() and tmp in evidence.parents, "Expected disposable raw evidence directory")
    finish = load(finish_source, FINISH_SHA, "library_scope_pinned_finish")
    v2 = load(v2_source, V2_SHA, "library_scope_pinned_v2")
    need(finish.TITLES == TITLES and v2.PKG == PKG, "Known helper ABI or fixture set changed")
    v2.PRODUCT, v2.APK_BYTES = PRODUCT, pins["apk_bytes"]
    v2.APK_SHA256, v2.STOCK_RUN = pins["apk_sha256"], pins["stock_run"]
    v2.AREA = "library-selection-scope"
    v2.verified_environment(ctx, TITLES)
    probe = make_probe(finish, v2, ctx, evidence)
    try:
        originals, raw = probe.run()
    except Exception:
        raise AssertionError("Library witness not accepted: " + probe.phase) from None
    return {"status": "PASS", "product_sha": PRODUCT, "proof_sha": pins["wrapper_sha"],
            "stock_run": pins["stock_run"], "apk_sha256": pins["apk_sha256"],
            "native_profile": "light/en-US/api35/411.43dp", "merge_evidence": False,
            "no_trash_before_after": True, "no_trash_confirmation_or_share_dispatched": True,
            "original_pdf_before_after": originals, "captures": raw}
