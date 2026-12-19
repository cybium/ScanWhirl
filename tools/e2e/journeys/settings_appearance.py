"""Capture Me > Settings > Theme gallery without changing appearance preferences."""

import re

LEGS = ()  # light, dark, font200, small24 and hindi: ids are locale-independent

REQUIRED = [
    # The Me tab that hosts the Settings row.
    {"name": "settings-appearance-me", "activity": "ShellActivityCyan",
     "root": "swMeList"},
    # SettingsActivity has no root id; the appearance row is the stable anchor.
    {"name": "settings-appearance-settings", "activity": "SettingsActivity",
     "root": "rowThemeGallery"},
    # The gallery screen itself, then the brightness axis at its bottom.
    {"name": "settings-appearance-gallery", "activity": "ThemeGalleryActivity",
     "root": "themeGalleryRoot"},
    {"name": "settings-appearance-brightness", "activity": "ThemeGalleryActivity",
     "root": "themeBrightnessRow"},
]

def _reveal(ctx, rid, max_scrolls=6):
    """Scroll down until the accessibility dump reports visible row bounds."""
    for attempt in range(max_scrolls + 1):
        node = ctx.wait_for(rid=rid, timeout=4 if attempt == 0 else 1.5)
        if node is not None:
            bounds = re.findall(r"-?\d+", node.get("bounds", ""))
            if len(bounds) == 4:
                left, top, right, bottom = map(int, bounds)
                if right > left and bottom > top:
                    return node
        if attempt == max_scrolls or not ctx.scroll_page():
            return None


def walk(ctx):
    def journey():
        path = ["Library", "Me", "Settings", "Appearance"]
        ctx.launch()

        if not ctx.tap(rid="swNavMe", timeout=8):
            raise AssertionError("Me tab missing")
        if ctx.wait_for(rid="swMeList", timeout=10) is None:
            raise AssertionError("Me list missing")
        if _reveal(ctx, "swMeSettings") is None:
            raise AssertionError("Settings row is not reachable on the Me screen")
        ctx.capture("settings-appearance", "me", path[:2],
                    state="settings-appearance-me")

        if not ctx.tap(rid="swMeSettings", timeout=6):
            raise AssertionError("Settings row did not tap")
        if not ctx.wait_activity("SettingsActivity", timeout=12):
            raise AssertionError("SettingsActivity did not open")
        if _reveal(ctx, "rowThemeGallery") is None:
            raise AssertionError("Theme gallery row is not reachable in Settings")
        ctx.capture("settings-appearance", "settings", path,
                    state="settings-appearance-settings")

        if not ctx.tap(rid="rowThemeGallery", timeout=6):
            raise AssertionError("Theme gallery row did not tap")
        if not ctx.wait_activity("ThemeGalleryActivity", timeout=12):
            raise AssertionError("ThemeGalleryActivity did not open")
        if ctx.wait_for(rid="themeGalleryRoot", timeout=8) is None:
            raise AssertionError("Theme gallery root missing")
        ctx.capture("settings-appearance", "gallery", path + ["Theme"],
                    state="settings-appearance-gallery")

        if _reveal(ctx, "themeBrightnessRow") is None:
            raise AssertionError("Brightness axis is not reachable in the gallery")
        ctx.capture("settings-appearance", "gallery-brightness", path + ["Brightness"],
                    state="settings-appearance-brightness")

        # Leave without choosing a theme or a brightness value.
        ctx.back()
        if not ctx.wait_activity("SettingsActivity", timeout=10):
            raise AssertionError("Back did not return to Settings")
        ctx.back()
        if not ctx.wait_activity("ShellActivityCyan", timeout=10):
            raise AssertionError("Back did not return to the shell")
        return "appearance path captured without changing the theme"

    ctx.step("settings-appearance", "settings-appearance-complete",
             ["Library", "Me", "Settings", "Theme"], journey)
    ctx.recover("after settings appearance journey")
    return True
