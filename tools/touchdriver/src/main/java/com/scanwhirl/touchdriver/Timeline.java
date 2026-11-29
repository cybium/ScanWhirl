package com.scanwhirl.touchdriver;

import java.util.Locale;

/** Compact single-line JSON for the injected event timeline. */
final class Timeline {
    private final String gesture;
    private final StringBuilder events = new StringBuilder();
    private int count;

    Timeline(String gesture) {
        this.gesture = gesture;
    }

    /** Record one event: t = ms since the first DOWN, action, pointer coordinates. */
    void add(long t, String action, float[] xs, float[] ys) {
        if (count > 0) {
            events.append(',');
        }
        events.append("{\"t\":").append(t)
              .append(",\"action\":\"").append(action).append("\",\"p\":[");
        for (int i = 0; i < xs.length; i++) {
            if (i > 0) {
                events.append(',');
            }
            events.append('[').append(i).append(',')
                  .append(round(xs[i])).append(',')
                  .append(round(ys[i])).append(']');
        }
        events.append("]}");
        count++;
    }

    String json(String gestureName, float cx, float cy, float from, float to,
                float dx, float dy, long ms, long hold, int steps) {
        return String.format(Locale.US,
                "{\"ok\":true,\"gesture\":\"%s\",\"cx\":%.1f,\"cy\":%.1f,\"from\":%.1f,"
                        + "\"to\":%.1f,\"dx\":%.1f,\"dy\":%.1f,\"ms\":%d,\"hold\":%d,\"steps\":%d,"
                        + "\"events\":[%s]}",
                gestureName, cx, cy, from, to, dx, dy, ms, hold, steps, events);
    }

    private static long round(float value) {
        return Math.round(value);
    }

    static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }
}
