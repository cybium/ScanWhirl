#!/usr/bin/env bash
# Fetch the Robolectric android-all jars up front with retry/backoff so a Maven 429 cannot fail
# hundreds of tests. Byte-for-byte the gate.yml block, kept in one place for Semaphore.
# Integrity is proven by the sha512 check, so a mirror cannot substitute a jar.
set -euo pipefail

mirrors="https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2"
path=org/robolectric/android-all-instrumented
for v in 15-robolectric-12650502-i7 12.1-robolectric-8229987-i7 9-robolectric-4913185-2-i7 8.1.0-robolectric-4611349-i7; do
  dir="$HOME/.m2/repository/org/robolectric/android-all-instrumented/$v"
  mkdir -p "$dir"
  for f in "android-all-instrumented-$v.pom" "android-all-instrumented-$v.pom.sha512" "android-all-instrumented-$v.jar.sha512" "android-all-instrumented-$v.jar"; do
    if [ ! -s "$dir/$f" ]; then
      ok=0
      for m in $mirrors; do
        if curl -fsSL --retry 5 --retry-delay 10 --retry-all-errors --connect-timeout 30 -o "$dir/$f.part" "$m/$path/$v/$f"; then ok=1; break; fi
        echo "warning: $m failed for $f, trying next mirror"
      done
      [ "$ok" = 1 ] || { echo "error: all mirrors failed for $f"; exit 1; }
      mv "$dir/$f.part" "$dir/$f"
    fi
  done
  want=$(cut -c1-128 "$dir/android-all-instrumented-$v.jar.sha512")
  got=$(sha512sum "$dir/android-all-instrumented-$v.jar" | cut -c1-128)
  if [ "$want" != "$got" ]; then echo "error: sha512 mismatch for $v"; rm -f "$dir/android-all-instrumented-$v.jar"; exit 1; fi
  echo "robolectric android-all $v ok"
done
