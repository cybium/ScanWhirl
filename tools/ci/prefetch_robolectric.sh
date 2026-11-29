#!/usr/bin/env bash
# Fetch every Robolectric android-all-instrumented jar the suite uses, mirror-first, sha512-checked,
# into TWO places:
#   * ~/.m2/repository/org/robolectric/android-all-instrumented/<version>/  (the historical cache path)
#   * ~/.robolectric-deps/<jar>                                            (flat; Robolectric offline dir)
#
# The version list comes from tools/ci/robolectric-sdks.txt, which is keyed by the @Config(sdk = ...)
# levels in app/src/test; robolectric_sdks.py --check fails first when a test uses an SDK whose jar is
# not pinned. Robolectric fetches these at TEST RUNTIME with its own resolver (not through Gradle), so
# the shard init script then runs it offline from ~/.robolectric-deps: a runtime 429 cannot happen.
set -euo pipefail
cd "$(dirname "$0")/../.."

python3 tools/ci/robolectric_sdks.py --check

deps_dir="${ROBOLECTRIC_DEPS_DIR:-$HOME/.robolectric-deps}"
m2_dir="$HOME/.m2/repository/org/robolectric/android-all-instrumented"
mkdir -p "$deps_dir" "$m2_dir"

mirrors="https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2"
path=org/robolectric/android-all-instrumented
versions=$(python3 tools/ci/robolectric_sdks.py --pinned)
[ -n "$versions" ] || { echo "error: no pinned Robolectric versions"; exit 1; }

for v in $versions; do
  dir="$m2_dir/$v"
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
  cp -f "$dir/android-all-instrumented-$v.jar" "$deps_dir/"
  echo "robolectric android-all $v ok"
done

echo "robolectric offline dir: $deps_dir ($(ls -1 "$deps_dir" | wc -l) jar(s))"
