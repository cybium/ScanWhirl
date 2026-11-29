# touchdriver â€” multi-touch injection for the physical-device lab

`adb shell input` can only drive **one** pointer. This is a tiny self-instrumenting APK that injects
**1â€“3 pointer** gestures through `UiAutomation.injectInputEvent`, with a controlled timeline, on an
**unrooted** phone. It is a standalone build (`com.scanwhirl.touchdriver`), not part of `:app`, and it
instruments itself (`targetPackage` = its own package), so no app signing material is involved.

The injected events are system-wide: they go to whatever window has focus, i.e. the ScanWhirl screen
you brought to the front before running the command.

## Get the APK

CI builds it and publishes the APK with its sha256 (workflow **touchdriver**, artifact
**touchdriver-apk**; triggers on `ci/touchdriver*` and on manual dispatch):

```
gh run download <run-id> -R cybium/ScanWhirl -n touchdriver-apk -D /tmp/touchdriver
cd /tmp/touchdriver && sha256sum -c touchdriver-apk.sha256   # artifact root: touchdriver-debug.apk + touchdriver-apk.sha256
```

Local build (needs JDK 17 and the Android SDK; this is a separate Gradle build, it does **not** touch
`:app` and never runs the app's gate):

```
./gradlew -p tools/touchdriver :assembleDebug
# tools/touchdriver/build/outputs/apk/debug/touchdriver-debug.apk
```

## Install and run

```
adb install -r touchdriver-debug.apk
adb shell wm size            # e.g. 1080x2400 -> cx/cy are pixels in that space
# bring the app under test to the front first, then:
adb shell am instrument -w -e gesture pinch -e cx 540 -e cy 1200 -e from 200 -e to 600 -e ms 400 \
    com.scanwhirl.touchdriver/.Driver
```

The JSON timeline is printed as the instrumentation stream (and repeated as `INSTRUMENTATION_RESULT:
json=...`). `INSTRUMENTATION_CODE: -1` means the gesture was injected; `0` means it failed and the
JSON carries `"error"`.

| gesture | what it does | useful args |
|---|---|---|
| `pinch` | two fingers at `(cx, cy âˆ“ from)` move to `(cx, cy âˆ“ to)`; `from < to` = pinch-out/zoom, `from > to` = pinch-in | `cx cy from to ms` |
| `twofinger` (alias `pan`) | two fingers `2*gap` apart, both move by `(dx, dy)` | `cx cy gap dx dy ms` |
| `longpress` | one finger down, hold, up | `cx cy ms` (or `hold`) |
| `drag` | one finger from `(cx, cy)` to `(cx+dx, cy+dy)` over `ms`, then holds `hold` before lifting (a fling needs `hold` small, a hold-drag larger) | `cx cy dx dy ms hold` |
| `secondfinger` | **finger 1 down â†’ moves `(dx, dy)` over `ms` â†’ finger 2 goes down** at `(cx+dx+x2, cy+dy+y2)` â†’ hold â†’ lift | `cx cy dx dy ms x2 y2 hold` |

Other args: `steps` (interpolated MOVE count, default `max(2, ms/16)`), `ms` (moving phase, default
400), `hold` (default 300). Unknown gestures and non-numeric args fail with a clear message.

Examples:

```
# pinch-in (zoom out) on a 1080x2400 phone
adb shell am instrument -w -e gesture pinch -e cx 540 -e cy 1200 -e from 600 -e to 200 -e ms 400 \
    com.scanwhirl.touchdriver/.Driver

# two-finger pan up by 500 px
adb shell am instrument -w -e gesture twofinger -e cx 540 -e cy 1400 -e gap 140 -e dy -500 -e ms 300 \
    com.scanwhirl.touchdriver/.Driver

# long-press at (540, 1600) for 900 ms
adb shell am instrument -w -e gesture longpress -e cx 540 -e cy 1600 -e ms 900 \
    com.scanwhirl.touchdriver/.Driver

# drag with a 600 ms hold at the end (drag-and-hold, e.g. reorder)
adb shell am instrument -w -e gesture drag -e cx 400 -e cy 800 -e dx 0 -e dy -300 -e ms 500 -e hold 600 \
    com.scanwhirl.touchdriver/.Driver

# second finger down while finger 1 is still moving (cancels a scroll/drag)
adb shell am instrument -w -e gesture secondfinger -e cx 540 -e cy 1500 -e dy -200 -e ms 250 -e x2 160 \
    com.scanwhirl.touchdriver/.Driver
```

## Output format

One line of JSON, e.g.

```json
{"ok":true,"gesture":"pinch","cx":540.0,"cy":1200.0,"from":200.0,"to":600.0,"dx":0.0,"dy":0.0,
 "ms":400,"hold":300,"steps":25,
 "events":[{"t":0,"action":"DOWN","p":[[0,540,1000]]},
           {"t":16,"action":"POINTER_DOWN(1)","p":[[0,540,1000],[1,540,1400]]},
           {"t":32,"action":"MOVE","p":[[0,540,984],[1,540,1416]]},
           ...,
           {"t":416,"action":"POINTER_UP(1)","p":[[0,540,600],[1,540,1800]]},
           {"t":432,"action":"UP","p":[[0,540,600]]}]}
```

`t` is milliseconds since the first `DOWN` (the requested offsets, not wall clock), `action` is the
MotionEvent action, `p` is `[pointerId, x, y]` per pointer. Use it to prove what the app received
(e.g. match it against a gesture detector log) and to reproduce a report exactly.

## Notes and troubleshooting

- The screen must be **on and unlocked**, and the app under test in the foreground. Otherwise
  `injectInputEvent` returns `false` and you get `"error": "... is the screen on and unlocked?"`.
- No permissions, no network: the APK only uses `UiAutomation` from instrumentation.
- `INSTRUMENTATION_CODE: -1` = success (Android's OK), `0` = failure. `am instrument -w` exits 0 in
  both cases, so parse the JSON (`"ok":true`) rather than the shell status.
- The runner interpolates `steps` MOVEs over `ms` and sleeps to hit each offset, so the app sees the
  requested timing; very small `ms` values are still limited by the input dispatcher (~8â€“16 ms).
- Coordinates are pixels (`adb shell wm size`); the lab script should compute them from the screen
  size, not hard-code 1080x2400.
- The APK is debug-signed and self-instrumenting; it is a lab tool, never shipped.
