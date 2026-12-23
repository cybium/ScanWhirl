"""Offline tests for the atlas' pure UI-quality helpers; no adb/device is used."""
import os
import struct
import tempfile
import types
import unittest
from unittest.mock import Mock, call, patch
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

import atlas


def node(bounds="[0,0][100,100]", **attrs):
    return ET.Element("node", {"bounds": bounds, **attrs})


class J5SearchInputTest(unittest.TestCase):
    def hierarchy(self, query, *labels):
        root = ET.Element("hierarchy")
        root.append(node(**{"resource-id": "pkg:id/swToolsSearch", "text": query}))
        for label in labels:
            root.append(node(**{"resource-id": "pkg:id/swToolLabel", "text": label}))
        return root

    def context(self, *roots):
        ctx = Mock()
        ctx.find.side_effect = atlas.find
        ctx.hierarchy.side_effect = roots
        ctx.tap.return_value = True
        ctx.tap_node.return_value = True
        return ctx

    def test_j5_retries_verified_query_and_opens_only_the_localized_named_tile(self):
        from journeys import j5_organize
        bad = self.hierarchy("कॉर्डर", "Reorder")
        correct = self.hierarchy("reorder", "Merge", "क्रम बदलें")
        ctx = self.context(bad, correct)
        j5_organize._open_reorder_tile(ctx)
        self.assertEqual(ctx.type_keys.call_args_list, [call("reorder"), call("reorder")])
        self.assertEqual(ctx.close_ime.call_count, 2)
        self.assertEqual(ctx.tap.call_args_list, [
            call(rid="swToolsSearch", timeout=8), call(rid="swToolsClear", timeout=4),
            call(rid="swToolsSearch", timeout=8),
        ])
        ctx.tap_node.assert_called_once_with(correct, correct[-1])

    def test_j5_never_taps_even_a_named_tile_under_a_mangled_query(self):
        from journeys import j5_organize
        bad = self.hierarchy("reoder", "Reorder")
        ctx = self.context(bad, bad)
        with self.assertRaisesRegex(AssertionError, "Tools query differs"):
            j5_organize._open_reorder_tile(ctx)
        ctx.tap_node.assert_not_called()

    def test_j5_never_accepts_a_neighbor_result_for_the_verified_query(self):
        from journeys import j5_organize
        wrong_result = self.hierarchy("reorder", "Merge")
        ctx = self.context(wrong_result, wrong_result)
        with self.assertRaisesRegex(AssertionError, "Reorder tile missing"):
            j5_organize._open_reorder_tile(ctx)
        ctx.tap_node.assert_not_called()


class PassportPresetWitnessTest(unittest.TestCase):
    def hierarchy(self, title, width, height, *, dpi=True, selected="true", owner=None, spoken=None):
        root = ET.Element("hierarchy")
        owner = atlas.PKG if owner is None else owner
        rows = {"formReadyTitle": title, "formReadyWidth": width, "formReadyHeight": height}
        if dpi:
            rows["formReadyDpi300"] = "300"
        for rid, text in rows.items():
            root.append(node(**{"resource-id": owner + ":id/" + rid,
                                "package": owner, "text": text, "selected": selected,
                                "content-desc": (spoken if spoken is not None else title)
                                if rid == "formReadyTitle" else ""}))
        return root

    def test_requires_actual_passport_inputs_not_generic_form_or_name_only(self):
        self.assertFalse(atlas.passport_preset_bound(self.hierarchy("Form photo", "200", "230")))
        self.assertFalse(atlas.passport_preset_bound(self.hierarchy("Passport photo", "200", "230")))
        self.assertFalse(atlas.passport_preset_bound(self.hierarchy("Passport photo", "413", "531", selected="false")))
        self.assertFalse(atlas.passport_preset_bound(self.hierarchy("Passport photo", "413", "531", owner="foreign")))
        self.assertFalse(atlas.passport_preset_bound(
            self.hierarchy("Passport photo", "413", "531", spoken="Form photo")))
        self.assertFalse(atlas.passport_preset_bound(
            self.hierarchy("पासपोर्ट फ़ोटो", "413", "531", spoken="फ़ॉर्म फ़ोटो")))
        self.assertTrue(atlas.passport_preset_bound(self.hierarchy("Passport photo", "413", "531")))
        self.assertTrue(atlas.passport_preset_bound(self.hierarchy("पासपोर्ट फ़ोटो", "413", "531")))

    def test_compact_first_frame_retires_only_the_below_fold_dpi_requirement(self):
        first = self.hierarchy("Passport photo", "413", "531", dpi=False)
        self.assertFalse(atlas.passport_preset_bound(first))
        self.assertTrue(atlas.passport_preset_bound(first, compact=True))
        wrong = self.hierarchy("Passport photo", "413", "531", selected="false")
        self.assertFalse(atlas.passport_preset_bound(wrong, compact=True))


class AtlasLateWalkTest(unittest.TestCase):
    def owned(self, *ids, package=None):
        package = atlas.PKG if package is None else package
        root = ET.Element("hierarchy")
        for name in ids:
            root.append(node(**{"resource-id": package + ":id/" + name, "package": package}))
        return root

    def window(self, activity, package=None):
        return f"topResumedActivity={package or atlas.PKG}/.ui.{activity}"

    def test_photo_readiness_accepts_owned_review_with_both_anchors(self):
        with (patch.object(atlas, "hierarchy", return_value=self.owned("reviewStatus", "saveDock")),
              patch.object(atlas, "current_window", return_value=self.window("ScanReviewActivity")),
              patch.object(atlas.time, "sleep") as sleep):
            self.assertTrue(atlas.wait_for_photos_return())
        sleep.assert_not_called()

    def test_photo_readiness_waits_for_actual_review_owner_and_both_anchors(self):
        good = self.owned("reviewStatus", "saveDock")
        with (patch.object(atlas, "hierarchy", side_effect=[self.owned("reviewStatus"),
                  self.owned("reviewStatus", "saveDock", package="other.app"), good, good]),
              patch.object(atlas, "current_window", side_effect=[self.window("ScanReviewActivity", "other.app"),
                  self.window("ScanReviewActivity")]) as window,
              patch.object(atlas.time, "sleep") as sleep):
            self.assertTrue(atlas.wait_for_photos_return())
        self.assertEqual(window.call_count, 2)
        self.assertEqual(sleep.call_count, 3)

    def test_photo_readiness_retains_previous_library_destination(self):
        with (patch.object(atlas, "hierarchy", return_value=self.owned("swHomeSearch")),
              patch.object(atlas, "current_window") as window,
              patch.object(atlas.time, "sleep") as sleep):
            self.assertTrue(atlas.wait_for_photos_return())
        window.assert_not_called()
        sleep.assert_not_called()

    def test_settings_reopens_from_bound_me_only(self):
        w = self.window("ShellActivityCyan")
        self.assertTrue(atlas.settings_sample_me_ready(self.owned("swMeList", "swMeSettings"), w))
        for root, window in ((self.owned("swMeList", "swMeSettings", "swSheetRoot"), w),
                             (self.owned("swMeList", "swMeSettings", package="other.app"), w),
                             (self.owned("swMeList", "swMeSettings"), self.window("SettingsActivity")),
                             (self.owned("swMeList"), w)):
            self.assertFalse(atlas.settings_sample_me_ready(root, window))

    def test_first_settings_is_cold_later_owned_me_can_skip_force_stop(self):
        with (patch.object(atlas, "hierarchy", return_value=self.owned("swMeList", "swMeSettings")),
              patch.object(atlas, "current_window", side_effect=[self.window("ShellActivityCyan"),
                  self.window("SettingsActivity")]),
              patch.object(atlas, "tap", return_value=True) as tap,
              patch.object(atlas, "launch", return_value=True) as launch,
              patch.object(atlas, "wait_activity", return_value=True)):
            self.assertTrue(atlas.enter_settings_sample(False))
            self.assertTrue(atlas.enter_settings_sample(True))
        launch.assert_called_once()
        self.assertEqual(tap.call_args_list, [call({"rid": "swNavMe"}, timeout=8),
            call({"rid": "swMeSettings"}, timeout=7), call({"rid": "swMeSettings"}, timeout=7)])

    def test_settings_reuses_no_other_package_even_when_named_settings(self):
        with (patch.object(atlas, "hierarchy", return_value=self.owned("swMeList", "swMeSettings")),
              patch.object(atlas, "current_window", side_effect=[self.window("ShellActivityCyan"),
                  self.window("SettingsActivity", "other.app")]),
              patch.object(atlas, "tap", return_value=True) as tap,
              patch.object(atlas, "launch", return_value=True) as launch,
              patch.object(atlas, "wait_activity", return_value=True)):
            self.assertTrue(atlas.enter_settings_sample(True))
        launch.assert_called_once()
        self.assertEqual(tap.call_args_list, [call({"rid": "swMeSettings"}, timeout=7),
            call({"rid": "swNavMe"}, timeout=8), call({"rid": "swMeSettings"}, timeout=7)])


class GeometryTest(unittest.TestCase):
    def test_parse_bounds(self):
        self.assertEqual(atlas.parse_bounds("[10,20][110,120]"), (10, 20, 110, 120))
        self.assertIsNone(atlas.parse_bounds("[10,20]"))
        self.assertIsNone(atlas.parse_bounds(None))

    def test_px_to_dp_uses_density(self):
        self.assertAlmostEqual(atlas.px_to_dp(96, 2.0), 48.0)
        self.assertAlmostEqual(atlas.px_to_dp(48, 1.0), 48.0)

    def test_intersection_and_area(self):
        a, b = (0, 0, 100, 100), (50, 50, 150, 150)
        self.assertEqual(atlas.intersection(a, b), (50, 50, 100, 100))
        self.assertEqual(atlas.rect_area(atlas.intersection(a, b)), 2500)
        self.assertIsNone(atlas.intersection(a, (200, 200, 300, 300)))
        self.assertEqual(atlas.rect_area(None), 0)

    def test_slugify_is_fit_for_filenames(self):
        self.assertEqual(atlas.slugify("Tools / Search: PDF/A!"), "tools-search-pdf-a")
        self.assertEqual(atlas.slugify("  "), "screen")


class FlagTest(unittest.TestCase):
    def root_with(self, *nodes):
        root = ET.Element("hierarchy")
        for item in nodes:
            root.append(item)
        return root

    def test_small_clickable_targets_are_reported_in_dp(self):
        small = node("[0,0][90,90]", clickable="true", text="Tiny")
        big = node("[100,0][200,100]", clickable="true", text="Fine")
        flags = atlas.analyze(self.root_with(small, big), 2.0, 1080, 2400)
        self.assertEqual(len(flags["small_targets"]), 1)
        self.assertEqual(flags["small_targets"][0]["label"], "Tiny")
        self.assertEqual(flags["small_targets"][0]["dp"], [45.0, 45.0])

    def test_system_controls_are_not_touch_target_findings(self):
        system = node("[0,0][10,10]", clickable="true",
                      **{"resource-id": "com.android.systemui:id/back"})
        flags = atlas.analyze(self.root_with(system), 2.0, 1080, 2400)
        self.assertEqual(flags["small_targets"], [])

    def test_text_clipped_by_screen(self):
        clipped = node("[1000,200][1200,260]", text="Past the edge")
        flags = atlas.analyze(self.root_with(clipped), 2.0, 1080, 2400)
        self.assertEqual(len(flags["clipped_text"]), 1)
        self.assertEqual(flags["clipped_text"][0]["where"], "screen")

    def test_text_clipped_by_non_scrolling_parent(self):
        parent = node("[10,10][110,110]", clickable="false")
        child = node("[20,20][140,60]", text="Overflowing label")
        parent.append(child)
        flags = atlas.analyze(self.root_with(parent), 1.0, 1080, 2400)
        self.assertTrue(any(item["where"] == "parent" for item in flags["clipped_text"]))

    def test_scrolling_parent_does_not_count_as_clip(self):
        scroller = node("[10,10][110,110]", scrollable="true")
        child = node("[20,20][140,60]", text="Long row")
        scroller.append(child)
        flags = atlas.analyze(self.root_with(scroller), 1.0, 1080, 2400)
        self.assertEqual(flags["clipped_text"], [])

    def test_overlapping_siblings_are_flagged_but_nesting_is_not(self):
        a = node("[0,0][100,100]", clickable="true", text="A")
        b = node("[40,40][160,160]", clickable="true", text="B")
        flags = atlas.analyze(self.root_with(a, b), 1.0, 1080, 2400)
        self.assertEqual(len(flags["overlaps"]), 1)
        parent = node("[0,0][200,200]", clickable="true", text="Parent")
        child = node("[10,10][100,100]", clickable="true", text="Child")
        parent.append(child)
        self.assertEqual(atlas.analyze(self.root_with(parent), 1.0, 1080, 2400)["overlaps"], [])

    def test_bottom_sheet_touch_outside_is_not_an_overlap(self):
        outside = node("[0,0][1080,2400]", clickable="true",
                       **{"resource-id": "com.google.android.material:id/touch_outside"})
        close = node("[900,100][1000,200]", clickable="true", text="Close",
                     **{"resource-id": "pkg:id/swSheetClose"})
        flags = atlas.analyze(self.root_with(outside, close), 1.0, 1080, 2400)
        self.assertEqual(flags["overlaps"], [])

    def test_multiple_primary_buttons(self):
        one = node("[0,0][200,100]", clickable="true",
                   **{"resource-id": "pkg:id/swSheetPrimary"})
        two = node("[0,100][200,200]", clickable="true",
                   **{"resource-id": "pkg:id/swSheetPrimary2"})
        three = node("[0,200][200,300]", clickable="true",
                     **{"resource-id": "pkg:id/swSheetPrimary3"})
        flags = atlas.analyze(self.root_with(one, two, three), 1.0, 1080, 2400)
        self.assertEqual(len(flags["multiple_primaries"]), 3)

    def test_verbose_instruction_words(self):
        long_note = " ".join(["Read"] * 30)
        message = node("[0,0][400,400]", text=long_note,
                       **{"resource-id": "pkg:id/swSheetMessage"})
        flags = atlas.analyze(self.root_with(message), 1.0, 1080, 2400)
        self.assertEqual(flags["verbose_instructions"]["words"], 30)
        short = node("[0,0][400,400]", text="Got it",
                     **{"resource-id": "pkg:id/swSheetMessage"})
        self.assertFalse(atlas.analyze(self.root_with(short), 1.0, 1080,
                                       2400)["verbose_instructions"])

    def test_empty_or_broken_hierarchy_has_no_flags(self):
        self.assertTrue(all(not value for value in
                            atlas.analyze(None).values()))


class AdbTest(unittest.TestCase):
    def test_serial_is_passed_as_a_string(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), \
             patch.object(atlas, "SERIAL", "emulator-5554"), \
             patch.object(atlas.subprocess, "run") as run:
            run.return_value.stdout = b"ok"
            run.return_value.stderr = b""
            atlas.adb("shell", "id")
        self.assertEqual(run.call_args.args[0][:3], ["adb", "-s", "emulator-5554"])


class AdbGuardTest(unittest.TestCase):
    """adb() itself, not only main(), must refuse a local host / physical device."""

    def test_adb_refuses_a_non_ci_host(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "false", "CIRCLECI": ""}), \
             patch.object(atlas, "SERIAL", "emulator-5554"), \
             patch.object(atlas.subprocess, "run") as run:
            with self.assertRaises(AssertionError):
                atlas.adb("shell", "id")
        run.assert_not_called()

    def test_adb_refuses_a_missing_serial(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), \
             patch.object(atlas, "SERIAL", None), \
             patch.object(atlas.subprocess, "run") as run:
            with self.assertRaises(AssertionError):
                atlas.adb("shell", "id")
        run.assert_not_called()

    def test_adb_refuses_a_physical_serial(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), \
             patch.object(atlas, "SERIAL", "R5CT1234ABC"), \
             patch.object(atlas.subprocess, "run") as run:
            with self.assertRaises(AssertionError):
                atlas.adb("shell", "id")
        run.assert_not_called()

    def test_ctx_adb_refuses_outside_ci(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "false", "CIRCLECI": ""}), \
             patch.object(atlas, "SERIAL", "emulator-5554"), \
             patch.object(atlas.subprocess, "run") as run:
            with self.assertRaises(AssertionError):
                atlas.JourneyContext("probe").adb("shell", "id")
        run.assert_not_called()

    def test_circleci_is_accepted(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "", "CIRCLECI": "true"}), \
             patch.object(atlas, "SERIAL", "emulator-5554"), \
             patch.object(atlas.subprocess, "run") as run:
            run.return_value.stdout = b"ok"
            run.return_value.stderr = b""
            self.assertEqual(atlas.adb("shell", "id"), "ok")


class NeedsOldApkGuardTest(unittest.TestCase):
    """NEEDS_OLD_APK without the APK is a required journey error, never a skip."""

    def test_missing_old_apk_is_a_required_journey_error(self):
        walked = []
        module = types.SimpleNamespace(
            NEEDS_OLD_APK=True, walk=lambda ctx: walked.append(ctx))
        saved = list(atlas.ERRORS)
        try:
            with patch.object(atlas, "OLD_APK", ""):
                atlas.walk_journeys([("needs-old", module)])
            self.assertEqual(walked, [])
            errors = [e for e in atlas.ERRORS if e["slug"] == "journey-needs-old"]
            self.assertEqual(len(errors), 1)
            self.assertTrue(errors[0]["required"])
            self.assertIn("OLD_APK", errors[0]["error"])
        finally:
            atlas.ERRORS[:] = saved

    def test_present_old_apk_runs_the_walk(self):
        walked = []
        module = types.SimpleNamespace(
            NEEDS_OLD_APK=True, walk=lambda ctx: walked.append(ctx))
        saved = list(atlas.ERRORS)
        try:
            with tempfile.NamedTemporaryFile(suffix=".apk") as apk, \
                 patch.object(atlas, "OLD_APK", apk.name), \
                 patch.object(atlas, "MAX_MINUTES", 10 ** 6):
                atlas.walk_journeys([("needs-old", module)])
            self.assertEqual(len(walked), 1)
        finally:
            atlas.ERRORS[:] = saved


class IncidentHelperTest(unittest.TestCase):
    def test_anr_owner_is_named(self):
        self.assertEqual(atlas.classify_anr("ScanWhirl isn't responding"), "ScanWhirl")
        self.assertEqual(atlas.classify_anr("Pixel Launcher isn't responding"),
                         "Pixel Launcher")
        self.assertEqual(atlas.classify_anr(""), "unknown")

    def test_crash_log_is_parsed_and_nearest_screen_attached(self):
        raw = "\n".join([
            "100.0 100 100 E AndroidRuntime: FATAL EXCEPTION: main",
            "100.0 100 100 E AndroidRuntime: Process: com.scanwhirl.app.test, PID: 1",
            "100.0 100 100 E AndroidRuntime: java.lang.IllegalStateException: boom",
            "100.0 100 100 E AndroidRuntime: \tat com.scanwhirl.app.ui.ShellActivity.foo(ShellActivity.kt:1)",
        ])
        screens = [{"slug": "before", "captured_at": 90.0},
                   {"slug": "after", "captured_at": 110.0}]
        findings = atlas.parse_crash_log(raw, screens)
        self.assertEqual(len(findings), 1)
        self.assertEqual(findings[0]["app"], "com.scanwhirl.app.test")
        self.assertEqual(findings[0]["screen"], "before")
        self.assertIn("IllegalStateException: boom", findings[0]["top"])


class CaptureVerdictTest(unittest.TestCase):
    PNG = b"\x89PNG\r\n\x1a\n" + b"x" * 40

    def test_secure_blank_capture_is_by_design_and_never_a_defect(self):
        for payload, stats in ((b"", {"mean": None, "unique": 0}),
                               (self.PNG, {"mean": 0.1, "unique": 2})):
            verdict = atlas.classify_capture(payload, stats, secure=True, attempts=1)
            self.assertEqual(verdict["status"], "secure-by-design")
            self.assertEqual(verdict["label"], "secure (by design)")
            self.assertIsNone(verdict["failure"])

    def test_empty_non_secure_capture_fails_the_leg(self):
        verdict = atlas.classify_capture(b"", {"mean": None, "unique": 0}, False, 3)
        self.assertEqual(verdict["status"], "capture-failed")
        self.assertEqual(verdict["failure"]["kind"], "empty")
        self.assertEqual(verdict["failure"]["attempts"], 3)

    def test_all_black_non_secure_capture_fails_the_leg(self):
        verdict = atlas.classify_capture(self.PNG, {"mean": 0.5, "unique": 3}, False)
        self.assertEqual(verdict["failure"]["kind"], "black")

    def test_broken_png_is_not_a_false_green(self):
        stats = atlas.png_stats(Path("/no/such/atlas-frame.png"))
        self.assertIsNone(stats["mean"])
        verdict = atlas.classify_capture(self.PNG, stats, False)
        self.assertEqual(verdict["status"], "capture-failed")
        self.assertEqual(verdict["failure"]["kind"], "undecodable")

    def test_ordinary_frame_is_ok(self):
        verdict = atlas.classify_capture(
            self.PNG, {"mean": 120.0, "unique": 60}, False)
        self.assertEqual(verdict["status"], "ok")
        self.assertIsNone(verdict["failure"])

    def test_screencap_retries_a_transient_race(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "frame.png"
            with patch.object(atlas, "adb") as adb, \
                    patch.object(atlas, "png_stats", return_value={"mean": 120.0}):
                adb.side_effect = [b"", b"", self.PNG]
                payload, attempts, stats = atlas.read_screencap(path)
            self.assertEqual(payload, self.PNG)
            self.assertEqual(attempts, 3)
            self.assertEqual(stats["mean"], 120.0)
            self.assertEqual(path.read_bytes(), self.PNG)

    def test_screencap_retries_a_png_with_a_header_but_no_decodable_pixels(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "frame.png"
            with patch.object(atlas, "adb", return_value=self.PNG) as adb, \
                    patch.object(atlas.time, "sleep"):
                payload, attempts, stats = atlas.read_screencap(path)
            self.assertEqual(adb.call_count, 3)
            self.assertEqual(attempts, 3)
            self.assertEqual(payload, self.PNG)
            self.assertEqual(atlas.classify_capture(payload, stats, False)["failure"]["kind"],
                             "undecodable")

    def test_secure_window_takes_a_single_frame(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "frame.png"
            with patch.object(atlas, "adb", return_value=b"") as adb:
                _, attempts, _ = atlas.read_screencap(path, secure=True)
            self.assertEqual(attempts, 1)
            self.assertEqual(adb.call_count, 1)

    def test_always_secure_activities_are_recognised(self):
        self.assertEqual(atlas.secure_activity(
            "mResumedActivity: ... com.scanwhirl.app.test/"
            "com.scanwhirl.app.ui.vault.VaultActivity t51"), "VaultActivity")
        self.assertEqual(atlas.secure_activity(
            "ActivityRecord{... com.scanwhirl.app.ui.backup.BackupActivity t53}"),
            "BackupActivity")
        self.assertIsNone(atlas.secure_activity(
            "ActivityRecord{... com.scanwhirl.app.ui.shell.ShellActivityCyan t1}"))

    def test_landscape_dimensions_are_swapped(self):
        with patch.object(atlas, "WIDTH", 1080), patch.object(atlas, "HEIGHT", 2400):
            self.assertEqual(atlas.display_dimensions(1), (2400, 1080))
            self.assertEqual(atlas.display_dimensions("3"), (2400, 1080))
            self.assertEqual(atlas.display_dimensions(0), (1080, 2400))

    def test_secure_flag_is_scoped_to_our_windows(self):
        other = "Window #1 com.android.systemui:\n  FLAG_SECURE\n"
        mine = "Window #2 com.scanwhirl.app.test:\n  FLAG_SECURE\n"
        with patch.object(atlas, "adb", return_value=other):
            self.assertFalse(atlas.has_secure_flag())
        with patch.object(atlas, "adb", return_value=mine + other):
            self.assertTrue(atlas.has_secure_flag())


class DeepCoverageTest(unittest.TestCase):
    def test_every_deep_journey_has_a_locale_independent_search_alias(self):
        for tool_id in atlas.DEEP_TOOLS:
            self.assertIn(tool_id, atlas.TOOL_ALIASES)
            self.assertTrue(atlas.TOOL_ALIASES[tool_id].isascii())

    def test_every_tool_tile_has_a_unique_locale_free_alias(self):
        # Harm prevented: a translated Hindi title has no English keyword, so
        # "Add pages" / "PDF to JPG" found nothing in the Hindi leg; duplicate
        # aliases would tap another tile's row.
        self.assertEqual(set(atlas.TOOL_ALIASES), {tool_id for tool_id, _ in atlas.TOOLS})
        aliases = list(atlas.TOOL_ALIASES.values())
        self.assertEqual(len(aliases), len(set(aliases)))
        self.assertTrue(all(alias.isascii() for alias in aliases))

    def test_confirm_picker_prefers_add_over_selected_checkbox(self):
        # Harm prevented: the picker's "Selected" tick was tapped instead of
        # "Add (2)", so neither fictional photo was ever imported.
        root = ET.fromstring(
            '<hierarchy><node clickable="true" text="Selected" '
            'resource-id="pkg:id/preview_selected_check_button" bounds="[0,0][10,10]"/>'
            '<node clickable="true" text="Add (2)" '
            'resource-id="pkg:id/preview_add_button" bounds="[0,0][10,10]"/></hierarchy>')
        with patch.object(atlas, "hierarchy", return_value=root), \
             patch.object(atlas, "tap_node", return_value=True) as tap:
            atlas.confirm_picker()
        self.assertEqual(tap.call_args.args[1].get("text"), "Add (2)")

    def test_a_lone_language_chip_is_not_a_hindi_ui(self):
        chip = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swLanguageChip" text="A/अ"/>'
            '</hierarchy>')
        self.assertEqual(atlas.hindi_node_count(chip), 0)
        self.assertFalse(atlas.hindi_active(chip))
        real = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swLanguageChip" text="A/अ"/>'
            + ''.join('<node text="हिन्दी %d लाइब्रेरी" />' % i for i in range(6))
            + '</hierarchy>')
        self.assertTrue(atlas.hindi_active(real))

    def test_system_permission_prompt_only_finds_deny(self):
        root = ET.fromstring(
            '<hierarchy><node clickable="true" text="ALLOW" package="com.android.packageinstaller"/>'
            '<node clickable="true" text="DENY" package="com.android.packageinstaller"/>'
            '<node clickable="true" text="Deny" package="com.scanwhirl.app.test"/>'
            '</hierarchy>')
        node = atlas.system_deny_node(root)
        self.assertIsNotNone(node)
        self.assertEqual(node.get("text"), "DENY")

    def test_tool_capture_with_focused_search_is_detected(self):
        focused = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swToolsSearch" focused="true" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertTrue(atlas.tool_search_focused(focused))
        opened = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/toolSetupRun" focused="false" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertFalse(atlas.tool_search_focused(opened))

    def test_redact_alias_does_not_open_id_card(self):
        # "aadhaar" is also an ID-card keyword; "confidential" is unique.
        self.assertEqual(atlas.TOOL_ALIASES["redact"], "confidential")
        self.assertNotIn("aadhaar", atlas.TOOL_ALIASES["redact"])

    def test_id_card_alias_is_not_shared_with_redact(self):
        # Harm prevented: "aadhaar" matched both ID card and Redact, and Redact's
        # job card renders first, so the walk opened Redact's document picker and
        # recorded it as the ID card screen.
        self.assertEqual(atlas.TOOL_ALIASES["id_card"], "id card")
        self.assertNotIn("aadhaar", atlas.TOOL_ALIASES["id_card"])

    def test_picker_items_finds_media_thumbs_and_fixture_files(self):
        root = ET.fromstring(
            '<hierarchy><node clickable="true" bounds="[0,0][10,10]">'
            '<node resource-id="pkg:id/icon_thumbnail" bounds="[0,0][10,10]"/>'
            '</node><node clickable="true" text="atlas-photo-2.png" '
            'bounds="[0,0][10,10]"/><node clickable="false" text="Recent" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertEqual(len(atlas.picker_items(root)), 2)


class ToolScreenGateTest(unittest.TestCase):
    """ATLAS2 review §2: a tile counts only when its own screen is the top one."""

    WINDOW_SHELL = ("topResumedActivity=ActivityRecord{abc u0 com.scanwhirl.app.test/"
                    "com.scanwhirl.app.ui.shell.ShellActivityCyan t10}")
    WINDOW_SETUP = ("topResumedActivity=ActivityRecord{abc u0 com.scanwhirl.app.test/"
                    "com.scanwhirl.app.ui.tools.ToolSetupActivity t16}")
    WINDOW_QR = ("topResumedActivity=ActivityRecord{abc u0 com.scanwhirl.app.test/"
                 "com.scanwhirl.app.ui.qr.QrActivity t15}")
    WINDOW_GMS = ("topResumedActivity=ActivityRecord{abc u0 com.google.android.gms/"
                  ".chimera.container.ui.ModuleDownloadActivity t11}")
    WINDOW_DOCS = ("topResumedActivity=ActivityRecord{abc u0 "
                   "com.google.android.documentsui/com.android.documentsui.picker.PickActivity t13}")

    def test_every_tool_tile_has_an_explicit_expected_screen(self):
        # Harm prevented: a new or renamed tile silently "passes" because no
        # contract exists for it.
        self.assertEqual(set(atlas.TOOL_SCREENS), {tool_id for tool_id, _ in atlas.TOOLS})

    def test_own_activity_is_a_successful_tool_capture(self):
        root = ET.fromstring('<hierarchy><node resource-id="pkg:id/toolSetupRun" '
                             'bounds="[0,0][10,10]"/></hierarchy>')
        verdict = atlas.tool_screen_verdict("compress", self.WINDOW_SETUP, root)
        self.assertIsNone(verdict["failure"])
        self.assertEqual(verdict["screen"], "own screen")

    def test_another_tools_activity_is_a_failed_capture(self):
        # Harm prevented: add_text opened QrActivity and was counted as reached.
        root = ET.fromstring('<hierarchy><node resource-id="pkg:id/qrTitle" '
                             'text="QR code" bounds="[0,0][10,10]"/></hierarchy>')
        verdict = atlas.tool_screen_verdict("add_text", self.WINDOW_QR, root)
        self.assertEqual(verdict["failure"]["kind"], "wrong-activity")

    def test_gms_module_error_is_never_the_scan_screen(self):
        # Harm prevented: "Something went wrong / Try again later" from Play
        # services was recorded as the Scan tool and counted in coverage.
        root = ET.fromstring('<hierarchy><node text="Something went wrong" '
                             'bounds="[0,0][10,10]"/><node text="Try again later" '
                             'bounds="[0,0][10,10]"/></hierarchy>')
        verdict = atlas.tool_screen_verdict("scan", self.WINDOW_GMS, root)
        self.assertEqual(verdict["failure"]["kind"], "gms-module")

    def test_search_results_are_not_a_tool_screen(self):
        # Harm prevented: the previous code tapped the search field/result list
        # and recorded a "tool-*" capture there.
        focused = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swToolsSearch" text="scan" '
            'focused="true" bounds="[0,0][10,10]"/>'
            '<node resource-id="pkg:id/swToolLabel" text="Scan" bounds="[0,0][10,10]"/>'
            '</hierarchy>')
        verdict = atlas.tool_screen_verdict("scan", self.WINDOW_SHELL, focused)
        self.assertEqual(verdict["failure"]["kind"], "tool-search-focused")

    def test_picker_sheet_counts_for_picker_tools_only(self):
        # Harm prevented: any sheet over the shell counted as "the tool opened".
        picker = ET.fromstring('<hierarchy><node resource-id="pkg:id/docPickerSheetRoot" '
                               'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertIsNone(atlas.tool_screen_verdict(
            "sign", self.WINDOW_SHELL, picker)["failure"])
        self.assertEqual(atlas.tool_screen_verdict(
            "compress", self.WINDOW_SHELL, picker)["failure"]["kind"],
            "wrong-activity")

    def test_system_picker_counts_only_where_the_tool_opens_one(self):
        picker = ET.fromstring('<hierarchy><node text="Downloads" '
                               'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertIsNone(atlas.tool_screen_verdict(
            "import_pdf", self.WINDOW_DOCS, picker)["failure"])
        verdict = atlas.tool_screen_verdict("compress", self.WINDOW_DOCS, picker)
        self.assertEqual(verdict["failure"]["kind"], "system-screen")

    def test_picker_over_the_tools_hub_still_counts(self):
        # Harm prevented: the in-app picker opens over the Tools hub, whose search
        # field is still focused, so a search-first check failed every picker tool.
        root = ET.fromstring(
            '<hierarchy>'
            '<node resource-id="pkg:id/swToolsSearch" focused="true" '
            'text="sign signature ink" bounds="[0,0][10,10]"/>'
            '<node resource-id="pkg:id/swToolLabel" text="Sign" bounds="[0,0][10,10]"/>'
            '<node resource-id="pkg:id/docPickerSheetRoot" bounds="[0,0][10,10]"/>'
            '</hierarchy>')
        verdict = atlas.tool_screen_verdict("sign", self.WINDOW_SHELL, root)
        self.assertIsNone(verdict["failure"])
        self.assertEqual(verdict["screen"], "picker")

    def test_scan_fallback_sheet_is_the_apps_own_screen(self):
        # The google_apis API 24 image cannot load the ML Kit module; the app's
        # "Scanner not available" sheet is a real ScanWhirl screen (labelled).
        root = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swSheetRoot" bounds="[0,0][10,10]"/>'
            '<node resource-id="pkg:id/swSheetPrimary" text="Pick photos" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        verdict = atlas.tool_screen_verdict("scan", self.WINDOW_SHELL, root)
        self.assertIsNone(verdict["failure"])
        self.assertEqual(verdict["screen"], "fallback sheet")

    def test_failed_capture_is_not_counted_as_reached(self):
        self.assertTrue(atlas.capture_succeeded({"capture_status": "ok"}))
        self.assertTrue(atlas.capture_succeeded({"capture_status": "secure-by-design"}))
        self.assertFalse(atlas.capture_succeeded({"capture_status": "capture-failed"}))
        self.assertFalse(atlas.capture_succeeded(None))

    def test_search_query_must_equal_the_alias(self):
        matched = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swToolsSearch" text="Add text" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        partial = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swToolsSearch" text="text" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertTrue(atlas.search_query_matches(matched, "Add text"))
        self.assertFalse(atlas.search_query_matches(partial, "Add text"))
        self.assertFalse(atlas.search_query_matches(None, "Add text"))

    def test_top_screen_parses_relative_and_absolute_activities(self):
        self.assertEqual(atlas.top_screen(self.WINDOW_SETUP),
                         ("com.scanwhirl.app.test", "ToolSetupActivity"))
        self.assertEqual(atlas.top_screen(
            "mResumedActivity: ActivityRecord{1 u0 com.pkg/.ui.X t1}"),
            ("com.pkg", "X"))
        self.assertEqual(atlas.top_screen("unknown"), ("", ""))


class HindiLegTest(unittest.TestCase):
    def root(self, *texts):
        return ET.fromstring(
            "<hierarchy>" + "".join('<node text="%s" />' % t for t in texts)
            + "</hierarchy>")

    def test_english_ui_is_never_a_hindi_false_green(self):
        # Harm prevented: an English leg reported PASS with hindi_labels 0.
        english = self.root("Library", "Tools", "Recent documents", "Settings",
                            "Backup and restore", "Open Vault")
        self.assertFalse(atlas.hindi_active(english))
        self.assertEqual(atlas.hindi_ratio(english), 0.0)

    def test_hindi_ui_is_measured_as_devanagari_ratio(self):
        hindi = self.root("पुस्तकालय", "औज़ार", "हाल के दस्तावेज़", "सेटिंग्स",
                          "प्रति और पुनर्स्थापित करें", "तिजोरी खोलें")
        self.assertTrue(atlas.hindi_active(hindi))
        self.assertGreater(atlas.hindi_ratio(hindi), 0.9)

    def test_language_chip_alone_is_not_hindi(self):
        chip = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swLanguageChip" text="A/अ"/>'
            '<node text="Library"/><node text="Tools"/></hierarchy>')
        self.assertFalse(atlas.hindi_active(chip))


class ThemeLegTest(unittest.TestCase):
    """The light leg must reach real light through the app's own toggle."""

    def test_toggle_action_names_the_other_look(self):
        # The label names the ACTION, so a dark UI offers "light".
        self.assertEqual(atlas.theme_toggle_action("dark", "light"), "light")
        self.assertEqual(atlas.theme_toggle_action("light", "dark"), "dark")
        self.assertIsNone(atlas.theme_toggle_action("light", "light"))

    def test_toggle_selects_the_action_anchor_not_a_highlight(self):
        root = ET.fromstring(
            '<hierarchy>'
            '<node content-desc="Highlight marker" bounds="[0,0][10,10]"/>'
            '<node content-desc="Switch to light theme" bounds="[0,0][10,10]"/>'
            '</hierarchy>')
        node = atlas.theme_toggle(root, "light")
        self.assertIsNotNone(node)
        self.assertEqual(node.get("content-desc"), "Switch to light theme")
        self.assertIsNone(atlas.theme_toggle(root, "dark"))
        self.assertIsNone(atlas.theme_toggle(None, "light"))

    def test_declared_desc_anchor_must_be_on_screen(self):
        decl = {"name": "leg-light", "desc": atlas.THEME_TO_DARK}
        light = ET.fromstring(
            '<hierarchy><node content-desc="Switch to dark theme" /></hierarchy>')
        dark = ET.fromstring(
            '<hierarchy><node content-desc="Switch to light theme" /></hierarchy>')
        self.assertTrue(atlas.state_matches(decl, "", light)[0])
        self.assertFalse(atlas.state_matches(decl, "", dark)[0])
        self.assertFalse(atlas.state_matches(decl, "", None)[0])


class SearchTypingTest(unittest.TestCase):
    def test_keyevents_cover_every_alias_without_a_soft_ime(self):
        # Harm prevented: the Hindi IME transliterated 'aadhaar' to आधार and
        # autocorrected 'id', so the verified query never matched the tile.
        for alias in atlas.TOOL_ALIASES.values():
            codes = atlas.keycodes_for(alias)
            self.assertTrue(codes, alias)
            self.assertTrue(all(7 <= code <= 62 for code in codes), alias)

    def test_keycodes_map_letters_digits_and_space(self):
        self.assertEqual(atlas.keycodes_for("a z9"), [29, 62, 54, 16])
        self.assertEqual(atlas.keycodes_for("PDF/A"), [44, 32, 34, 29])

    def test_ime_shown_reads_both_dumpsys_formats(self):
        with patch.object(atlas, "adb", return_value="mInputShown=true"):
            self.assertTrue(atlas.ime_shown())
        with patch.object(atlas, "adb", return_value="mInputShown: true"):
            self.assertTrue(atlas.ime_shown())
        with patch.object(atlas, "adb", return_value="mInputShown=false"):
            self.assertFalse(atlas.ime_shown())

    def test_adbkeyboard_payload_is_exact_base64(self):
        # Harm prevented: the Hindi IME rewrote aadhaar; the pinned helper must
        # commit the exact bytes the atlas asks for.
        self.assertEqual(atlas.adbkeyboard_b64("aadhaar"), "YWFkaGFhcg==")
        self.assertEqual(atlas.adbkeyboard_b64("to powerpoint"),
                         "dG8gcG93ZXJwb2ludA==")
        self.assertEqual(atlas.ADBKEYBOARD_SHA256,
                         "e698adea5633135a067b038f9a0cf41baa4de09888713a81593fb2b9682cdc59")


class ImportFocusTest(unittest.TestCase):
    def test_focused_row_text_includes_child_labels(self):
        root = ET.fromstring(
            '<hierarchy><node focused="true" text="" bounds="[0,0][10,10]">'
            '<node text="atlas-qa-fixture.pdf" bounds="[0,0][10,10]"/>'
            '</node><node focused="false" text="Downloads"/></hierarchy>')
        self.assertTrue(atlas.focused_matches(root, atlas.FIXTURE_PDF))
        self.assertIn("atlas-qa-fixture.pdf", atlas.focused_text(root))

    def test_focus_on_another_row_never_presses_enter(self):
        # Harm prevented: blind TAB x4 + ENTER opened the drawer/another file.
        root = ET.fromstring(
            '<hierarchy><node focused="true" text="Downloads" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        self.assertFalse(atlas.focused_matches(root, atlas.FIXTURE_PDF))
        self.assertEqual(atlas.focused_text(None), "")


class DeviceWidthTest(unittest.TestCase):
    def test_wm_size_override_beats_the_physical_line(self):
        text = "Physical size: 768x1280\nOverride size: 640x1136"
        self.assertEqual(atlas.parse_wm_size(text), (640, 1136))
        self.assertEqual(atlas.parse_wm_size("Physical size: 1080x2400"), (1080, 2400))
        self.assertIsNone(atlas.parse_wm_size(""))

    def test_wm_density_override_beats_the_physical_line(self):
        self.assertEqual(atlas.parse_wm_density(
            "Physical density: 320\nOverride density: 240"), 240)
        self.assertEqual(atlas.parse_wm_density("Physical density: 420"), 420)
        self.assertIsNone(atlas.parse_wm_density(""))

    def test_true_320dp_is_not_the_384dp_nexus4(self):
        # Harm prevented: the "small24" leg was a 384 dp Nexus 4, so 320 dp
        # layouts were never actually exercised.
        self.assertAlmostEqual(atlas.dp_width(640, 320 / 160.0), 320.0)
        self.assertAlmostEqual(atlas.dp_width(480, 240 / 160.0), 320.0)
        self.assertAlmostEqual(atlas.dp_width(768, 320 / 160.0), 384.0)


class JourneyPluginTest(unittest.TestCase):
    def test_form_photo_accepts_documentsui_recent_as_a_leaf_node(self):
        from journeys import w5b_results

        ctx = atlas.JourneyContext("w5b")
        recent = node(text="Recent", package="com.android.documentsui")

        def choose_photo(**_):
            adb.assert_called_once_with("shell", "pm", "clear", "com.android.documentsui",
                                        timeout=30, check=True)
            return True

        with patch.object(w5b_results, "_reveal_photo_picker_button", return_value=True), \
                patch.object(ctx, "tap", side_effect=choose_photo), \
                patch.object(ctx, "wait_for_picker", return_value=recent), \
                patch.object(ctx, "adb", return_value="Success") as adb:
            self.assertTrue(w5b_results._open_photo_picker(ctx, legacy=True))

    def test_legacy_photo_activates_only_the_focused_exact_filename(self):
        from journeys import w5b_results

        ctx = atlas.JourneyContext("w5b")
        filename = "atlas-photo-1.png"

        def picker(focused):
            return ET.fromstring(
                f'<hierarchy><node focused="{str(focused == "pane").lower()}">'
                f'<node focused="{str(focused == "other").lower()}">'
                '<node resource-id="android:id/title" text="atlas-photo-2.png"/>'
                f'</node><node focused="{str(focused == "exact").lower()}">'
                f'<node resource-id="android:id/title" text="{filename}"/>'
                '</node></node></hierarchy>'
            )

        with patch.object(ctx, "adb") as adb, \
                patch.object(ctx, "wait_for", side_effect=[None, node(desc="Grid view")]), \
                patch.object(ctx, "hierarchy", side_effect=[
                    picker("pane"), picker("other"), picker("exact"), picker("exact"),
                ]), \
                patch.object(ctx, "capture"), \
                patch.object(ctx, "wait_for_any", return_value=node(text="Edit")):
            self.assertTrue(w5b_results._pick_photo(ctx, legacy=True))
            self.assertEqual([args[-1] for args, _ in adb.call_args_list],
                             ["KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_CENTER"])

    def test_discovery_finds_only_walkers_and_survives_a_broken_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "alpha.py").write_text("def walk(ctx):\n    pass\n")
            (folder / "_private.py").write_text("def walk(ctx):\n    pass\n")
            (folder / "nowalk.py").write_text("value = 1\n")
            (folder / "broken.py").write_text("raise RuntimeError('boom')\n")
            plugins, failures = atlas.discover_journeys(folder)
        self.assertEqual([name for name, _module in plugins], ["alpha"])
        self.assertEqual(sorted(name for name, _detail in failures),
                         ["broken", "nowalk"])

    def test_the_shipped_create_sheet_journey_is_discovered(self):
        plugins, failures = atlas.discover_journeys()
        self.assertIn("create_sheet", [name for name, _module in plugins])
        self.assertEqual(failures, [])

    def test_context_tap_maps_keywords_to_the_harness(self):
        with patch.object(atlas, "tap", return_value=True) as tap:
            self.assertTrue(atlas.JourneyContext().tap(rid="swNavTools", timeout=3))
        tap.assert_called_once_with({"rid": "swNavTools"}, 3)

    def test_wait_activity_matches_the_simple_name(self):
        window = ("topResumedActivity=ActivityRecord{abc u0 com.scanwhirl.app.test/"
                  "com.scanwhirl.app.ui.tools.ToolSetupActivity t1}")
        with patch.object(atlas, "current_window", return_value=window):
            self.assertTrue(atlas.wait_activity("ToolSetupActivity", timeout=0.2))
            self.assertFalse(atlas.wait_activity("CameraActivity", timeout=0.05))


class LegVerdictTest(unittest.TestCase):
    """The >= 10 screens rule is gone: only a complete required manifest passes."""

    SHA_A = "a" * 40
    SHA_B = "b" * 40

    def report(self, tmp, results=None, failures=None, errors=None, leg="light",
               dp_width=411.4, hindi_ratio=0.0, commit=None, must_differ=None):
        png = Path(tmp) / "010-fixture.png"
        png.write_bytes(b"fictional frame")
        digest = atlas.sha256_file(png)
        declared = [
            {"name": "fixture-imported", "modes": ["full"]},
            {"name": "core-tab-tools", "modes": ["full", "targeted"]},
        ]
        if results is None:
            results = [
                {"name": "fixture-imported", "status": "captured",
                 "png": png.name, "sha256": digest, "detail": ""},
                {"name": "core-tab-tools", "status": "captured",
                 "png": png.name + ".tab", "sha256": "d" * 64, "detail": ""},
            ]
        return {
            "leg": leg, "mode": {"name": "full"}, "dp_width": dp_width,
            "hindi_ratio": hindi_ratio,
            "provenance": {"commit": commit or self.SHA_A,
                           "apk_sha256": "e" * 64,
                           "files": {"tools/e2e/atlas.py": "f" * 64}},
            "required": {"declared": declared, "results": results,
                         "must_differ": must_differ or []},
            "capture": {"failures": failures or []},
            "navigation_errors": errors or [],
        }

    def reasons(self, report, tmp, **kwargs):
        kwargs.setdefault("expected_commit", self.SHA_A)
        return atlas.report_failures(report, out_dir=tmp, **kwargs)

    def test_complete_manifest_passes(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp)
            (Path(tmp) / "010-fixture.png.tab").write_bytes(b"second frame")
            report["required"]["results"][1]["sha256"] = atlas.sha256_file(
                Path(tmp) / "010-fixture.png.tab")
            self.assertEqual(self.reasons(report, tmp), [])

    def test_absent_fixture_fails_the_leg(self):
        # Harm prevented: an atlas that never imported its fixture passed on
        # ">= 10 screens" alone.
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp)
            report["required"]["results"] = [
                rec for rec in report["required"]["results"]
                if rec["name"] != "fixture-imported"]
            self.assertIn("missing required state: fixture-imported",
                          self.reasons(report, tmp))

    def test_missing_required_state_fails_the_leg(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp)
            report["required"]["declared"].append({"name": "tool-scan",
                                                   "modes": ["full"]})
            self.assertTrue(any("tool-scan" in reason
                                for reason in self.reasons(report, tmp)))

    def test_wrong_sha_report_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp, commit=self.SHA_B)
            self.assertTrue(any("wrong commit" in reason
                                for reason in self.reasons(report, tmp)))

    def test_stale_or_tampered_screenshot_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp)
            report["required"]["results"][0]["sha256"] = "0" * 64
            self.assertTrue(any("stale capture" in reason
                                for reason in self.reasons(report, tmp)))
            (Path(tmp) / "010-fixture.png").unlink()
            self.assertTrue(any("is missing" in reason
                                for reason in self.reasons(report, tmp)))

    def test_must_differ_pair_with_identical_hash_fails(self):
        # Negative control: a declared must_differ pair (e.g. grid vs after-drop)
        # that shows the same frame is a failed state, not an "unchanged screen".
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp, must_differ=[["fixture-imported",
                                                    "core-tab-tools"]])
            first, second = report["required"]["results"]
            second["sha256"] = first["sha256"]
            reasons = self.reasons(report, tmp, check_files=False)
            self.assertTrue(any("must differ but identical" in reason
                                for reason in reasons))

    def test_undeclared_identical_pair_passes_with_info(self):
        # Positive control: an unchanged Library frame re-captured for another
        # reason is INFO, never a red leg.
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp)
            first, second = report["required"]["results"]
            second["sha256"] = first["sha256"]
            self.assertEqual(self.reasons(report, tmp, check_files=False), [])
            infos = atlas.report_infos(report)
            self.assertTrue(any("undeclared" in info for info in infos))

    def test_shipped_journey_declares_its_must_differ_pair(self):
        plugins, _failures = atlas.discover_journeys()
        atlas.register_journey_states(plugins)
        names = {frozenset(pair) for pair in atlas.MUST_DIFFER}
        self.assertIn(frozenset(("create-sheet", "create-photo-picker")), names)

    def test_wrong_hindi_fails_the_leg(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp, leg="hindi", hindi_ratio=0.0)
            self.assertTrue(any("wrong locale" in reason
                                for reason in self.reasons(report, tmp)))

    def test_384dp_small_leg_fails(self):
        # Harm prevented: the Nexus 4 "small24" was 384 dp and the 320 dp
        # layout was never actually exercised.
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(tmp, leg="small24", dp_width=384.0)
            reasons = self.reasons(report, tmp, expected_dp_width=320.0)
            self.assertTrue(any("wrong width" in reason for reason in reasons))

    def test_black_capture_and_required_navigation_failure_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(
                tmp,
                failures=[{"kind": "black", "slug": "tool-scan",
                           "detail": "non-secure capture is all black", "attempts": 3}],
                errors=[{"slug": "import", "error": "boom", "required": True,
                         "trace": ""}])
            reasons = self.reasons(report, tmp)
            self.assertTrue(any("capture failure: black" in reason for reason in reasons))
            self.assertTrue(any("required navigation failure" in reason
                                for reason in reasons))


class ScanFallbackCleanupTest(unittest.TestCase):
    def test_discard_staged_scan_taps_the_discard_sheet_primary(self):
        # Harm prevented: the photo-fallback scan stayed staged, so every later
        # launch showed "Resume unsaved scan?" and no tool screen was reachable.
        root = ET.fromstring(
            '<hierarchy><node resource-id="pkg:id/swSheetPrimary" text="Discard" '
            'bounds="[0,0][10,10]"/></hierarchy>')
        with patch.object(atlas, "back"), \
                patch.object(atlas, "hierarchy", return_value=root), \
                patch.object(atlas, "tap_node", return_value=True) as tap:
            self.assertTrue(atlas.discard_staged_scan())
        self.assertEqual(tap.call_args.args[1].get("text"), "Discard")


class JourneyContextExampleTest(unittest.TestCase):
    """Example plugin: every ctx helper, driven against a fake device."""

    def setUp(self):
        self.ctx = atlas.JourneyContext("example")
        self.root = ET.fromstring('<hierarchy><node text="Library"/></hierarchy>')
        self.node = self.root.find("node")
        self.window = ("topResumedActivity=ActivityRecord{x u0 com.scanwhirl.app.test/"
                       "com.scanwhirl.app.ui.shell.ShellActivityCyan t1}")

    def test_helpers_delegate_to_the_harness(self):
        with patch.object(atlas, "tap", return_value=True) as tap, \
             patch.object(atlas, "wait_for", return_value=self.node) as wait, \
             patch.object(atlas, "wait_activity", return_value=True) as activity, \
             patch.object(atlas, "launch", return_value=True) as launch, \
             patch.object(atlas, "back") as back, \
             patch.object(atlas, "hierarchy", return_value=self.root), \
             patch.object(atlas, "find", return_value=self.node) as find, \
             patch.object(atlas, "tap_node", return_value=True) as tap_node, \
             patch.object(atlas, "wait_for_any", return_value=self.node) as any_, \
             patch.object(atlas, "scroll_page", return_value=True) as scroll, \
             patch.object(atlas, "select_picker_photos", return_value=1) as photos, \
             patch.object(atlas, "confirm_picker", return_value=True) as confirm, \
             patch.object(atlas, "recover", return_value=True) as recover, \
             patch.object(atlas, "capture", return_value={"capture_status": "ok"}) as capture:
            self.assertTrue(self.ctx.tap(rid="swNavTools", timeout=3))
            self.assertIs(self.ctx.wait_for(rid="swNavTools"), self.node)
            self.assertTrue(self.ctx.wait_activity("ShellActivityCyan"))
            self.assertTrue(self.ctx.launch())
            self.ctx.back()
            self.assertIs(self.ctx.hierarchy(), self.root)
            self.assertIs(self.ctx.find(self.root, rid="swNavTools"), self.node)
            self.assertTrue(self.ctx.tap_node(self.root, self.node))
            self.assertIs(self.ctx.wait_for_any([{"rid": "x"}]), self.node)
            self.assertTrue(self.ctx.scroll_page())
            self.assertEqual(self.ctx.select_picker_photos(1), 1)
            self.assertTrue(self.ctx.confirm_picker())
            self.assertTrue(self.ctx.recover("lost"))
            self.ctx.capture("journeys", "x", ["Library"])
            self.ctx.capture("journeys", "y", ["Library"], image_bytes=b"\x89PNG")
            self.assertEqual(capture.call_count, 2)
            self.assertEqual(capture.call_args.kwargs["image_bytes"], b"\x89PNG")
        tap.assert_called_once_with({"rid": "swNavTools"}, 3)
        activity.assert_called_once_with("ShellActivityCyan", 10.0)
        find.assert_called_once()
        tap_node.assert_called_once()
        any_.assert_called_once()
        scroll.assert_called_once()
        photos.assert_called_once_with(1)
        confirm.assert_called_once()
        recover.assert_called_once_with("lost")
        wait.assert_called_once()
        launch.assert_called_once()
        back.assert_called_once()

    def test_example_capture_tool_can_record_a_required_state(self):
        record = {"capture_status": "ok"}
        with patch.object(atlas, "capture", return_value=record) as capture:
            got, reached = self.ctx.capture_tool("sign", "Sign", state="j1-sign")
        self.assertIs(got, record)
        self.assertTrue(reached)
        self.assertEqual(capture.call_args.kwargs["state"], "j1-sign")
        self.assertEqual(capture.call_args.kwargs["tool_id"], "sign")

    def test_example_type_text_uses_adbkeyboard_when_active(self):
        with patch.object(atlas, "type_text") as ascii_, \
             patch.object(atlas, "type_with_adbkeyboard") as helper:
            atlas.ADBKEYBOARD["active"] = False
            self.ctx.type_text("j2 500")
            ascii_.assert_called_once_with("j2 500")
            atlas.ADBKEYBOARD["active"] = True
            self.ctx.type_text("aadhaar")
            helper.assert_called_once_with("aadhaar")
        atlas.ADBKEYBOARD["active"] = False

    def test_example_tab_to_fixture_passes_name_and_tries(self):
        with patch.object(atlas, "tab_to_fixture", return_value=True) as tab:
            self.assertTrue(self.ctx.tab_to_fixture("atlas-qa-fixture.pdf", 7))
        tab.assert_called_once_with(7, "atlas-qa-fixture.pdf")


class ScreenshotTest(unittest.TestCase):
    def test_black_frame_is_measurable(self):
        width, height = 32, 32
        rows = bytearray()
        for _ in range(height):
            rows.append(0)
            rows += bytes(width * 3)
        header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)

        def chunk(kind, payload):
            return (struct.pack(">I", len(payload)) + kind + payload
                    + struct.pack(">I", zlib.crc32(kind + payload) & 0xFFFFFFFF))

        data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
                + chunk(b"IDAT", zlib.compress(bytes(rows)))
                + chunk(b"IEND", b""))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "black.png"
            path.write_bytes(data)
            stats = atlas.png_stats(path)
        self.assertEqual(stats["mean"], 0.0)
        self.assertEqual(stats["unique"], 1)


class NeedsOldApkTest(unittest.TestCase):
    """The build jobs must only pay for the 1.3.0 APK when a plugin asks for it."""

    def _plugin(self, folder, name, body):
        (Path(folder) / (name + ".py")).write_text(body, encoding="utf-8")

    def test_no_plugin_means_no_old_apk(self):
        with tempfile.TemporaryDirectory() as tmp:
            self._plugin(tmp, "plain", "def walk(ctx):\n    pass\n")
            self.assertFalse(atlas.journeys_need_old_apk(tmp))

    def test_declaration_turns_it_on(self):
        with tempfile.TemporaryDirectory() as tmp:
            self._plugin(tmp, "plain", "def walk(ctx):\n    pass\n")
            self._plugin(tmp, "oldapk",
                         "NEEDS_OLD_APK = True\n\ndef walk(ctx):\n    pass\n")
            self.assertTrue(atlas.journeys_need_old_apk(tmp))

    def test_false_or_comment_does_not(self):
        with tempfile.TemporaryDirectory() as tmp:
            self._plugin(tmp, "off",
                         "NEEDS_OLD_APK = False\n# NEEDS_OLD_APK = True\n"
                         "def walk(ctx):\n    pass\n")
            self.assertFalse(atlas.journeys_need_old_apk(tmp))


class IncidentVerdictTest(unittest.TestCase):
    """An app-owned crash/ANR fails the leg; other processes stay INFO."""

    def report(self, crashes=(), anrs=()):
        return {
            "leg": "light", "mode": {"name": "full"},
            "required": {"declared": [], "results": [], "must_differ": []},
            "capture": {"failures": []}, "navigation_errors": [],
            "provenance": {"commit": "a" * 40, "apk_sha256": "b" * 64,
                           "files": {"tools/e2e/atlas.py": "c" * 64}},
            "crashes": list(crashes), "anrs": list(anrs),
        }

    def reasons(self, report):
        return atlas.report_failures(report, out_dir=None, check_files=False)

    def test_app_process_crash_fails_the_leg(self):
        for process in ("com.scanwhirl.app.test", "com.scanwhirl.app.test:remote",
                        "com.scanwhirl.app"):
            reasons = self.reasons(
                self.report(crashes=[{"app": process, "screen": "library"}]))
            self.assertTrue(any("app crash" in reason for reason in reasons), process)

    def test_system_crash_is_only_info(self):
        report = self.report(crashes=[{"app": "com.android.systemui",
                                       "screen": "library"}])
        self.assertEqual(self.reasons(report), [])
        self.assertTrue(any("crash outside the app" in info
                            for info in atlas.report_infos(report)))

    def test_unattributed_crash_is_not_guessed_as_ours(self):
        report = self.report(crashes=[{"app": "", "screen": "library"}])
        self.assertEqual(self.reasons(report), [])
        self.assertTrue(any("unattributed" in info
                            for info in atlas.report_infos(report)))

    def test_app_anr_fails_the_leg(self):
        reasons = self.reasons(self.report(anrs=[
            {"app": "ScanWhirl", "title": "ScanWhirl isn't responding"}]))
        self.assertTrue(any("app ANR" in reason for reason in reasons))

    def test_system_anr_is_only_info(self):
        report = self.report(anrs=[{"app": "Pixel Launcher",
                                    "title": "Pixel Launcher isn't responding"}])
        self.assertEqual(self.reasons(report), [])
        self.assertTrue(any("ANR outside the app" in info
                            for info in atlas.report_infos(report)))

    def test_classify_anr_keeps_ownership_names(self):
        self.assertEqual(atlas.classify_anr("ScanWhirl isn't responding"),
                         "ScanWhirl")
        self.assertEqual(atlas.classify_anr("Pixel Launcher isn't responding"),
                         "Pixel Launcher")


class JourneySelectionTest(unittest.TestCase):
    def test_no_request_selects_every_plugin(self):
        plugins = [("a", object()), ("b", object())]
        selected, errors = atlas.select_journeys(plugins, ())
        self.assertEqual([name for name, _module in selected], ["a", "b"])
        self.assertEqual(errors, [])

    def test_named_request_selects_only_that_plugin(self):
        plugins = [("a", object()), ("b", object())]
        selected, errors = atlas.select_journeys(plugins, ("b",))
        self.assertEqual([name for name, _module in selected], ["b"])
        self.assertEqual(errors, [])

    def test_unknown_name_is_a_required_error_naming_the_alternatives(self):
        selected, errors = atlas.select_journeys([("j5", object())], ("j55",))
        self.assertEqual(selected, [])
        self.assertEqual(len(errors), 1)
        self.assertEqual(errors[0]["slug"], "journey-j55")
        self.assertTrue(errors[0]["required"])
        self.assertIn("j55", errors[0]["error"])
        self.assertIn("available journeys: j5", errors[0]["error"])

    def test_broken_plugin_name_is_reported_as_a_load_failure(self):
        selected, errors = atlas.select_journeys(
            [], ("broken",), [("broken", "SyntaxError: boom")])
        self.assertEqual(selected, [])
        self.assertEqual(len(errors), 1)
        self.assertIn("failed to load", errors[0]["error"])
        self.assertTrue(errors[0]["required"])


class StateManifestTest(unittest.TestCase):
    """Duplicate state names fail; the shipped manifest stays valid on 5 legs."""

    def tables(self):
        return (patch.dict(atlas.REQUIRED_STATES, clear=True),
                patch.dict(atlas.OPTIONAL_STATES, clear=True),
                patch.object(atlas, "MUST_DIFFER", set()))

    def test_duplicate_state_name_fails_instead_of_overwriting(self):
        required, optional, must_differ = self.tables()
        with required, optional, must_differ:
            atlas.declare_state("dup", activity="A")
            with self.assertRaises(KeyError):
                atlas.declare_state("dup", activity="B")
            with self.assertRaises(KeyError):
                atlas.declare_state("dup", optional=True)

    def test_two_plugins_declaring_one_state_fail_with_the_plugin_named(self):
        required, optional, must_differ = self.tables()
        first = types.SimpleNamespace(REQUIRED=[{"name": "shared"}])
        second = types.SimpleNamespace(REQUIRED=[{"name": "shared"}])
        with required, optional, must_differ:
            with self.assertRaises(KeyError) as caught:
                atlas.register_journey_states([("first", first),
                                               ("second", second)])
        self.assertIn("second", str(caught.exception))
        self.assertIn("shared", str(caught.exception))

    def test_shipped_declarations_are_unique_on_all_five_legs(self):
        required_patch, optional_patch, must_differ_patch = self.tables()
        with required_patch, optional_patch, must_differ_patch:
            atlas.declare_core_states()
            plugins, failures = atlas.discover_journeys()
            self.assertEqual(failures, [])
            atlas.register_journey_states(plugins)
            # Stable baseline only: lanes add plugin files, so exact totals would
            # be a false failure. Duplicates are caught by registration itself.
            baseline = {"core-tab-tools", "core-tab-vault", "core-tab-me",
                        "core-tab-library", "shell-final", "leg-width",
                        "fixture-imported", "viewer-main", "tool-scan",
                        "create-sheet", "create-photo-picker", "j5-grid",
                        "j34-hide-armed", "w5b-result-pdf"}
            for leg in ("light", "dark", "font200", "small24", "hindi"):
                required = {decl["name"] for decl in atlas.REQUIRED_STATES.values()
                            if atlas.state_decl_applies(decl, leg, "full")}
                self.assertLessEqual(baseline, required, leg)
                self.assertEqual("locale-hindi" in required, leg == "hindi", leg)
                self.assertEqual("leg-light" in required, leg == "light", leg)
            pairs = {frozenset(pair) for pair in atlas.MUST_DIFFER}
            for pair in (("create-sheet", "create-photo-picker"),
                         ("j5-grid", "j5-after-drop"),
                         ("j34-review-hidden", "j34-review-original"),
                         ("w5b-result-pdf", "w5b-result-image")):
                self.assertIn(frozenset(pair), pairs)

    def test_viewer_states_prove_the_current_page_grid(self):
        required_patch, optional_patch, must_differ_patch = self.tables()
        with required_patch, optional_patch, must_differ_patch:
            atlas.declare_core_states()
            for name in ("fixture-imported", "viewer-main"):
                decl = atlas.REQUIRED_STATES[name]
                self.assertEqual(decl["activity"], "DocumentViewerActivity", name)
                self.assertEqual(decl["root"], atlas.VIEWER_ANCHOR, name)
            self.assertEqual(atlas.VIEWER_ANCHOR, "pageList")


if __name__ == "__main__":
    unittest.main()
