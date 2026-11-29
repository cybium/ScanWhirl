package com.scanwhirl.touchdriver;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.util.Log;

/**
 * Instrumentation entry point. Reads the {@code -e} arguments, injects one gesture through
 * {@link Gestures} and prints a single-line JSON timeline.
 *
 * <pre>
 * adb shell am instrument -w -e gesture pinch -e cx 540 -e cy 1200 -e from 200 -e to 600 -e ms 400 \
 *     com.scanwhirl.touchdriver/.Driver
 * </pre>
 *
 * The JSON is sent as the instrumentation stream result (printed by {@code -w}) and repeated in the
 * result bundle as {@code json=...}. Exit status: {@code INSTRUMENTATION_CODE: -1} = ok,
 * {@code 0} = the gesture failed (the JSON then carries an "error" field).
 */
public final class Driver extends Instrumentation {
    private static final String TAG = "TouchDriver";
    private Bundle arguments;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments;
        start();
    }

    @Override
    public void onStart() {
        Bundle args = arguments == null ? new Bundle() : arguments;
        String json;
        boolean ok;
        try {
            json = Gestures.run(this, args);
            ok = true;
        } catch (Throwable t) {
            Log.e(TAG, "gesture failed", t);
            json = "{\"ok\":false,\"error\":\"" + Timeline.escape(String.valueOf(t)) + "\"}";
            ok = false;
        }

        Bundle stream = new Bundle();
        stream.putString(REPORT_KEY_STREAMRESULT, json + "\n");
        sendStatus(1, stream);

        Bundle result = new Bundle();
        result.putString("json", json);
        result.putString("ok", ok ? "true" : "false");
        finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
