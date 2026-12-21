"""In-memory typed logging for one settled synthetic Review-to-Reader attempt."""
import json
from pathlib import Path
import re
import time

APP = "com.scanwhirl.app.test"
TAG = "SwSavedReviewPdf"
TRACE_NAME = "handoff-reasons-categories.json"
DOCUMENT = "com.scanwhirl.app.ui.DocumentViewerActivity"
READER = "com.scanwhirl.app.ui.PdfViewerActivity"
EVENTS = frozenset("""
window_down window_up window_cancel touch_down touch_up touch_cancel
click click_no_proof click_busy click_inactive click_display_changed click_checking
click_missing click_ineligible click_file_unavailable click_protected click_auth_stale
click_auth_refused click_read_failed click_auth_ready click_host_changed
click_inactive_after_check click_display_changed_after_check click_not_resumed
click_check_refused click_revision_moved launch reader_entry reader_initial_refused
reader_initial_ready reader_final_refused reader_descriptor_open reader_renderer_open
reader_open_refused reader_open_failed
""".split())
STAGES = frozenset(("before_input", "checked_input", "reader_resumed", "reader_not_observed"))
DISPATCH = frozenset(("not_attempted", "attempted", "exit_zero"))
LOG_STATUS = frozenset(("not_read", "read", "pid_unavailable", "pid_changed", "clock_unavailable", "read_failed"))
CATEGORIES = EVENTS | frozenset((
    "not_reached", "trace_unavailable", "no_in_app_marker", "touch_without_click",
    "click_without_terminal_reason", "launch_without_reader_terminal", "reader_observed",
))
TERMINALS = frozenset("""
click_no_proof click_busy click_inactive click_display_changed click_missing click_ineligible
click_file_unavailable click_protected click_auth_stale click_auth_refused click_read_failed
click_host_changed click_inactive_after_check click_display_changed_after_check
click_not_resumed click_check_refused click_revision_moved reader_initial_refused
reader_final_refused reader_open_refused reader_open_failed reader_renderer_open
""".split())
RECORD = re.compile(
    r"^\s*(?P<seconds>[0-9]{9,12})\.[0-9]{1,9}\s+(?P<pid>[0-9]{1,8})\s+"
    r"[0-9]{1,8}\s+[VDIWEF]\s+" + TAG + r"\s*:\s*(?P<event>[a-z_]{1,48})\s*$"
)


def classify(trace):
    events = trace["events"]
    terminal = next((name for name in reversed(events) if name in TERMINALS), None)
    if terminal is not None:
        return terminal
    if trace["stage"] == "reader_resumed":
        return "reader_observed"
    if trace["dispatch"] == "not_attempted":
        return "not_reached"
    if trace["log_status"] != "read":
        return "trace_unavailable"
    if "launch" in events:
        return "launch_without_reader_terminal"
    if "click" in events:
        return "click_without_terminal_reason"
    if any(name.startswith(("touch_", "window_")) for name in events):
        return "touch_without_click"
    return "no_in_app_marker"


def parse_events(raw, pid, since):
    """Never retain, return, or echo arbitrary data from logcat."""
    out = []
    for row in raw.splitlines():
        m = RECORD.fullmatch(row)
        if m and m["pid"] == pid and int(m["seconds"]) >= since and m["event"] in EVENTS:
            out.append(m["event"])
            if len(out) == 96:
                break
    return out


def safe_query(ctx, *args):
    try:
        return ctx.adb(*args, timeout=8, check=True).strip()
    except Exception:
        return None


def same_component(line, cls):
    component = re.escape(APP + "/" + cls)
    return re.search(r"(?<![\w.])" + component + r"(?![\w.$/])", line or "") is not None


def focussed_document(ctx):
    raw = safe_query(ctx, "shell", "dumpsys", "window")
    lines = (raw or "").splitlines()
    focused = [line for line in lines if re.search(r"\bmCurrentFocus\s*=", line)]
    return len(focused) == 1 and same_component(focused[0], DOCUMENT)


def pid_of_app(ctx):
    pid = safe_query(ctx, "shell", "pidof", APP)
    return pid if pid and re.fullmatch(r"[1-9][0-9]{0,7}", pid) else None


def app_trace(ctx, pid, since):
    if pid is None:
        return "pid_unavailable", []
    if since is None:
        return "clock_unavailable", []
    if pid_of_app(ctx) != pid:
        return "pid_changed", []
    raw = safe_query(ctx, "logcat", "-d", "--pid=" + pid, "-b", "main",
                     "-v", "epoch", "-s", TAG + ":I", "*:S")
    if raw is None:
        return "read_failed", []
    if pid_of_app(ctx) != pid:
        return "pid_changed", []
    return "read", parse_events(raw, pid, since)


def diagnostic_tap(ctx, out, name, saved_workspace, box, need):
    trace = {"stage": "before_input", "dispatch": "not_attempted",
             "log_status": "not_read", "events": []}
    try:
        # Never treat the proof frame as live after background OCR or a UI refresh.
        for attempt in range(4):
            fresh = ctx.hierarchy(force=True)
            need(fresh is not None, "No fresh saved hierarchy for the diagnostic")
            target = saved_workspace(fresh, name)
            if same_component(ctx.current_window(), DOCUMENT) and focussed_document(ctx):
                break
            if attempt < 3:
                ctx.sleep(.25)
        else:
            raise AssertionError("Owned saved workspace not both resumed and focused")
        x, y, right, bottom = box(target)
        need(0 <= x < right <= 1080 and 0 <= y < bottom <= 2400, "Invalid View PDF target")
        pid = pid_of_app(ctx)
        clock = safe_query(ctx, "shell", "date", "+%s")
        since = int(clock) if clock and re.fullmatch(r"[1-9][0-9]{8,11}", clock) else None
        trace["stage"] = "checked_input"
        trace["dispatch"] = "attempted"
        # The exact guarded center is injected once. No substitute, coordinate retry, or second Save.
        need(ctx.adb("shell", "input", "tap", (x + right) // 2, (y + bottom) // 2,
                     timeout=10, check=True) == "", "Unexpected checked tap output")
        trace["dispatch"] = "exit_zero"
        deadline = time.monotonic() + 20
        try:
            while time.monotonic() < deadline:
                if same_component(ctx.current_window(), READER):
                    trace["stage"] = "reader_resumed"
                    return
                ctx.sleep(.25)
            trace["stage"] = "reader_not_observed"
            raise AssertionError("Owned Reader never settled after one checked input")
        finally:
            trace["log_status"], trace["events"] = app_trace(ctx, pid, since)
    finally:
        artifact = Path(out) / TRACE_NAME
        # The historical probe still performs both independent Reader raster checks after this returns.
        artifact.write_text(json.dumps(trace, sort_keys=True) + "\n", encoding="utf-8")
