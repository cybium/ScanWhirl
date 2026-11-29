package com.scanwhirl.touchdriver;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

/**
 * Injects 1-3 pointer gestures through {@link UiAutomation#injectInputEvent} with a controlled
 * timeline. No permissions beyond what instrumentation grants; no network; no app dependency.
 *
 * Events are injected system-wide: they land on whatever window has focus, which is the ScanWhirl
 * screen the lab brought to the front before running the instrumentation.
 */
final class Gestures {
    private static final int SOURCE = InputDevice.SOURCE_TOUCHSCREEN;

    private Gestures() {
    }

    static String run(Instrumentation instr, Bundle args) throws Exception {
        String gesture = str(args, "gesture", "pinch").toLowerCase();
        float cx = num(args, "cx", 540f);
        float cy = num(args, "cy", 1200f);
        float from = num(args, "from", 200f);
        float to = num(args, "to", 600f);
        float dx = num(args, "dx", 0f);
        float dy = num(args, "dy", 0f);
        float gap = num(args, "gap", 120f);
        float x2 = num(args, "x2", 150f);
        float y2 = num(args, "y2", 0f);
        long ms = clamp((long) num(args, "ms", 400f), 0L, 60000L);
        long hold = clamp((long) num(args, "hold", 300f), 0L, 60000L);
        int steps = (int) clamp((long) num(args, "steps", Math.max(2f, ms / 16f)), 1L, 600L);

        UiAutomation ui = instr.getUiAutomation(0);
        if (ui == null) {
            throw new IllegalStateException("UiAutomation is unavailable in this instrumentation");
        }

        Timeline timeline = new Timeline(gesture);
        long t0 = SystemClock.uptimeMillis();
        if ("pinch".equals(gesture)) {
            pinch(ui, timeline, t0, cx, cy, from, to, ms, steps);
        } else if ("twofinger".equals(gesture) || "pan".equals(gesture)) {
            twoFinger(ui, timeline, t0, cx, cy, gap, dx, dy, ms, steps);
        } else if ("longpress".equals(gesture)) {
            longPress(ui, timeline, t0, cx, cy, ms > 0 ? ms : Math.max(hold, 800L));
        } else if ("drag".equals(gesture)) {
            drag(ui, timeline, t0, cx, cy, dx, dy, ms, steps, hold);
        } else if ("secondfinger".equals(gesture)) {
            secondFinger(ui, timeline, t0, cx, cy, dx, dy, ms, steps, x2, y2, hold);
        } else {
            throw new IllegalArgumentException("unknown gesture '" + gesture
                    + "' (pinch|twofinger|longpress|drag|secondfinger)");
        }
        return timeline.json(gesture, cx, cy, from, to, dx, dy, ms, hold, steps);
    }

    /** Two fingers at (cx, cy -/+ from) spread or pinch to (cx, cy -/+ to). */
    private static void pinch(UiAutomation ui, Timeline tl, long t0, float cx, float cy,
                              float from, float to, long ms, int steps) throws InterruptedException {
        long down = SystemClock.uptimeMillis();
        inject(ui, ev(down, down, MotionEvent.ACTION_DOWN, -1,
                new float[]{cx}, new float[]{cy - from}));
        tl.add(0, "DOWN", new float[]{cx}, new float[]{cy - from});

        at(t0, 16);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN, 1,
                new float[]{cx, cx}, new float[]{cy - from, cy + from}));
        tl.add(16, "POINTER_DOWN(1)", new float[]{cx, cx}, new float[]{cy - from, cy + from});

        for (int i = 1; i <= steps; i++) {
            float fraction = (float) i / steps;
            float distance = from + (to - from) * fraction;
            long offset = 16 + (ms * i) / steps;
            at(t0, offset);
            float[] xs = {cx, cx};
            float[] ys = {cy - distance, cy + distance};
            inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, -1, xs, ys));
            tl.add(offset, "MOVE", xs, ys);
        }

        long end = 16 + ms;
        float[] xs = {cx, cx};
        float[] ys = {cy - to, cy + to};
        at(t0, end + 16);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_UP, 1, xs, ys));
        tl.add(end + 16, "POINTER_UP(1)", xs, ys);

        at(t0, end + 32);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, -1,
                new float[]{cx}, new float[]{cy - to}));
        tl.add(end + 32, "UP", new float[]{cx}, new float[]{cy - to});
    }

    /** Two fingers side by side (2 * gap apart) moving together by (dx, dy). */
    private static void twoFinger(UiAutomation ui, Timeline tl, long t0, float cx, float cy,
                                  float gap, float dx, float dy, long ms, int steps)
            throws InterruptedException {
        long down = SystemClock.uptimeMillis();
        float x0 = cx - gap;
        float x1 = cx + gap;
        inject(ui, ev(down, down, MotionEvent.ACTION_DOWN, -1,
                new float[]{x0}, new float[]{cy}));
        tl.add(0, "DOWN", new float[]{x0}, new float[]{cy});

        at(t0, 16);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN, 1,
                new float[]{x0, x1}, new float[]{cy, cy}));
        tl.add(16, "POINTER_DOWN(1)", new float[]{x0, x1}, new float[]{cy, cy});

        for (int i = 1; i <= steps; i++) {
            float fraction = (float) i / steps;
            long offset = 16 + (ms * i) / steps;
            at(t0, offset);
            float[] xs = {x0 + dx * fraction, x1 + dx * fraction};
            float[] ys = {cy + dy * fraction, cy + dy * fraction};
            inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, -1, xs, ys));
            tl.add(offset, "MOVE", xs, ys);
        }

        long end = 16 + ms;
        float[] xs = {x0 + dx, x1 + dx};
        float[] ys = {cy + dy, cy + dy};
        at(t0, end + 16);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_UP, 1, xs, ys));
        tl.add(end + 16, "POINTER_UP(1)", xs, ys);

        at(t0, end + 32);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, -1,
                new float[]{x0 + dx}, new float[]{cy + dy}));
        tl.add(end + 32, "UP", new float[]{x0 + dx}, new float[]{cy + dy});
    }

    /** One finger down at (cx, cy), hold, up. */
    private static void longPress(UiAutomation ui, Timeline tl, long t0, float cx, float cy,
                                  long holdMs) throws InterruptedException {
        long down = SystemClock.uptimeMillis();
        inject(ui, ev(down, down, MotionEvent.ACTION_DOWN, -1,
                new float[]{cx}, new float[]{cy}));
        tl.add(0, "DOWN", new float[]{cx}, new float[]{cy});

        at(t0, holdMs);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, -1,
                new float[]{cx}, new float[]{cy}));
        tl.add(holdMs, "UP", new float[]{cx}, new float[]{cy});
    }

    /** One finger from (cx, cy) to (cx+dx, cy+dy) over ms, held for `hold` before lifting. */
    private static void drag(UiAutomation ui, Timeline tl, long t0, float cx, float cy,
                             float dx, float dy, long ms, int steps, long hold)
            throws InterruptedException {
        long down = SystemClock.uptimeMillis();
        inject(ui, ev(down, down, MotionEvent.ACTION_DOWN, -1,
                new float[]{cx}, new float[]{cy}));
        tl.add(0, "DOWN", new float[]{cx}, new float[]{cy});

        for (int i = 1; i <= steps; i++) {
            float fraction = (float) i / steps;
            long offset = (ms * i) / steps;
            at(t0, offset);
            float x = cx + dx * fraction;
            float y = cy + dy * fraction;
            inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, -1,
                    new float[]{x}, new float[]{y}));
            tl.add(offset, "MOVE", new float[]{x}, new float[]{y});
        }

        long upAt = ms + hold;
        at(t0, upAt);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, -1,
                new float[]{cx + dx}, new float[]{cy + dy}));
        tl.add(upAt, "UP", new float[]{cx + dx}, new float[]{cy + dy});
    }

    /**
     * "Finger 1 down, move, finger 2 down": pointer 0 goes down at (cx, cy), travels (dx, dy) over
     * ms, pointer 1 then goes down at (cx+dx+x2, cy+dy+y2), everything is held for `hold`, then both
     * lift. This is the second-finger-down case that cancels a scroll/drag in the app.
     */
    private static void secondFinger(UiAutomation ui, Timeline tl, long t0, float cx, float cy,
                                     float dx, float dy, long ms, int steps, float x2, float y2,
                                     long hold) throws InterruptedException {
        long down = SystemClock.uptimeMillis();
        inject(ui, ev(down, down, MotionEvent.ACTION_DOWN, -1,
                new float[]{cx}, new float[]{cy}));
        tl.add(0, "DOWN", new float[]{cx}, new float[]{cy});

        for (int i = 1; i <= steps; i++) {
            float fraction = (float) i / steps;
            long offset = (ms * i) / steps;
            at(t0, offset);
            float x = cx + dx * fraction;
            float y = cy + dy * fraction;
            inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, -1,
                    new float[]{x}, new float[]{y}));
            tl.add(offset, "MOVE", new float[]{x}, new float[]{y});
        }

        long secondAt = ms + 16;
        float x = cx + dx;
        float y = cy + dy;
        float sx = x + x2;
        float sy = y + y2;
        at(t0, secondAt);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN, 1,
                new float[]{x, sx}, new float[]{y, sy}));
        tl.add(secondAt, "POINTER_DOWN(1)", new float[]{x, sx}, new float[]{y, sy});

        long holdAt = secondAt + Math.max(hold, 1L);
        at(t0, holdAt);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_UP, 1,
                new float[]{x, sx}, new float[]{y, sy}));
        tl.add(holdAt, "POINTER_UP(1)", new float[]{x, sx}, new float[]{y, sy});

        at(t0, holdAt + 16);
        inject(ui, ev(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, -1,
                new float[]{x}, new float[]{y}));
        tl.add(holdAt + 16, "UP", new float[]{x}, new float[]{y});
    }

    private static MotionEvent ev(long downTime, long when, int action, int actionIndex,
                                  float[] xs, float[] ys) {
        int count = xs.length;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            MotionEvent.PointerProperties property = new MotionEvent.PointerProperties();
            property.id = i;
            property.toolType = MotionEvent.TOOL_TYPE_FINGER;
            properties[i] = property;
            MotionEvent.PointerCoords coord = new MotionEvent.PointerCoords();
            coord.x = xs[i];
            coord.y = ys[i];
            coord.pressure = 1f;
            coord.size = 1f;
            coords[i] = coord;
        }
        int packed = action;
        if (actionIndex >= 0) {
            packed = action | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        }
        return MotionEvent.obtain(downTime, when, packed, count, properties, coords,
                0, 0, 1f, 1f, 0, 0, SOURCE, 0);
    }

    private static void inject(UiAutomation ui, MotionEvent event) {
        int action = event.getActionMasked();
        boolean injected = false;
        try {
            injected = ui.injectInputEvent(event, true);
        } finally {
            event.recycle();
        }
        if (!injected) {
            throw new IllegalStateException("injectInputEvent returned false (action " + action
                    + "): is the screen on and unlocked?");
        }
    }

    /** Sleep until t0 + offset, so the injected timeline matches `ms`/`hold` exactly. */
    private static void at(long t0, long offset) throws InterruptedException {
        long target = t0 + offset;
        long now;
        while ((now = SystemClock.uptimeMillis()) < target) {
            Thread.sleep(Math.min(5L, target - now));
        }
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String str(Bundle args, String key, String fallback) {
        String value = args.getString(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static float num(Bundle args, String key, float fallback) {
        String value = args.getString(key);
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("-e " + key + " must be a number, got '" + value + "'");
        }
    }
}
