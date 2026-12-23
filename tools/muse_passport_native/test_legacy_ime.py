"""Offline documented API-24 IME format checks, without a device."""
import unittest
from passport_probe import legacy_ime


def dump(value, shown):
    return f"Current Input Method Manager state:\n  mImeWindowVis={value}\n  mShowRequested=true mInputShown={shown}\n"


class LegacyImeTest(unittest.TestCase):
    def test_aosp_symbolic_flags_and_explicit_empty(self):
        for value in ("", "Active"):
            self.assertEqual(legacy_ime(dump(value, "false")), ("hidden", "symbolic"))
        for value in ("Visible", "Active|Visible"):
            self.assertEqual(legacy_ime(dump(value, "true")), ("visible", "symbolic"))

    def test_explicit_numeric_masks(self):
        for value in ("0", "0x1", "4"):
            self.assertEqual(legacy_ime(dump(value, "false")), ("hidden", "numeric"))
        for value in ("2", "0x3", "6"):
            self.assertEqual(legacy_ime(dump(value, "true")), ("visible", "numeric"))

    def test_absence_is_not_the_empty_value(self):
        self.assertEqual(legacy_ime("mInputShown=false\n"), ("unknown", "missing-window"))
        self.assertEqual(legacy_ime("mImeWindowVis=\n"), ("unknown", "missing-shown"))
        self.assertEqual(legacy_ime("mInputShown=false\nnotmImeWindowVis=\n"), ("unknown", "missing-window"))

    def test_conflicts_and_unrecognized_values_are_never_hidden(self):
        self.assertEqual(legacy_ime(dump("Active", "true")), ("unknown", "conflicting"))
        self.assertEqual(legacy_ime(dump("Active|Visible", "false")), ("unknown", "conflicting"))
        self.assertEqual(legacy_ime(dump("8", "false")), ("unknown", "malformed-window"))
        self.assertEqual(legacy_ime(dump("unknown", "false")), ("unknown", "malformed-window"))
        self.assertEqual(legacy_ime(dump("", "false")+dump("Active|Visible", "true")), ("unknown", "conflicting"))
