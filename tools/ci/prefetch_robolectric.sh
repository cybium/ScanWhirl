#!/usr/bin/env bash
# Fetch every Robolectric android-all-instrumented jar the suite uses, mirror-first with a sha512
# check, into the ONE flat directory Robolectric reads offline: ~/.robolectric-deps.
#
# The version list comes from tools/ci/robolectric-sdks.txt, keyed by the @Config(sdk = ...) levels in
# app/src/test; robolectric_sdks.py --check fails first when a test uses an SDK whose jar is not
# pinned. Robolectric fetches these at TEST RUNTIME with its own resolver, so shard.init.gradle sets
# robolectric.offline=true + robolectric.dependency.dir=~/.robolectric-deps: a runtime 429 (or an
# unparseable POM from a mirror) cannot fail a test.
#
# Only the jar and its .sha512 are kept (no POM, no second ~/.m2 copy): the directory is the CI cache
# entry, and duplicating every jar used to make that entry ~1.3 GB.
set -euo pipefail
cd "$(dirname "$0")/../.."

python3 tools/ci/robolectric_sdks.py --check

deps_dir="${ROBOLECTRIC_DEPS_DIR:-$HOME/.robolectric-deps}"
mkdir -p "$deps_dir"

mirrors="https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2"
path=org/robolectric/android-all-instrumented
versions=$(python3 tools/ci/robolectric_sdks.py --pinned)
[ -n "$versions" ] || { echo "error: no pinned Robolectric versions"; exit 1; }

for v in $versions; do
  jar="android-all-instrumented-$v.jar"
  if [ ! -s "$deps_dir/$jar" ] || [ ! -s "$deps_dir/$jar.sha512" ]; then
    for f in "$jar.sha512" "$jar"; do
      [ -s "$deps_dir/$f" ] && continue
      ok=0
      for m in $mirrors; do
        if curl -fsSL --retry 5 --retry-delay 10 --retry-all-errors --connect-timeout 30 -o "$deps_dir/$f.part" "$m/$path/$v/$f"; then ok=1; break; fi
        echo "warning: $m failed for $f, trying next mirror"
      done
      [ "$ok" = 1 ] || { echo "error: all mirrors failed for $f"; exit 1; }
      mv "$deps_dir/$f.part" "$deps_dir/$f"
    done
  fi
  want=$(cut -c1-128 "$deps_dir/$jar.sha512")
  got=$(sha512sum "$deps_dir/$jar" | cut -c1-128)
  if [ "$want" != "$got" ]; then echo "error: sha512 mismatch for $v"; rm -f "$deps_dir/$jar"; exit 1; fi
  echo "robolectric android-all $v ok"
done

echo "robolectric offline dir: $deps_dir ($(ls -1 "$deps_dir"/*.jar 2>/dev/null | wc -l) jar(s), $(du -sm "$deps_dir" | cut -f1) MB)"
