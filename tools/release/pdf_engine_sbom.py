#!/usr/bin/env python3
"""Build a release-runtime SBOM and licence list from Gradle's dependency report.

Reads the text produced by
    ./gradlew :app:dependencies --configuration releaseRuntimeClasspath
and resolves each unique coordinate's POM from the Gradle module cache. Prints a
sorted TSV (`coordinate  license  licenseUrl`) and fails closed when Bouncy Castle
is present. Missing POM/licence entries are printed as UNKNOWN and counted; the
workflow surfaces the count, so a silent omission is visible in the artifact.

This is evidence for W7b-1, not a replacement for a full CycloneDX generator.
"""
import argparse
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

COORDINATE = re.compile(
    r"(?<![\w.-])([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([A-Za-z0-9_.+-]+)"
    r"(?:\s*->\s*([A-Za-z0-9_.+-]+))?"
)
FORBIDDEN_GROUPS = {"org.bouncycastle"}
FORBIDDEN_ARTIFACTS = {"bcprov-jdk15to18", "bcpkix-jdk15to18", "bcutil-jdk15to18"}
REPOSITORIES = (
    "https://dl.google.com/dl/android/maven2",
    "https://repo1.maven.org/maven2",
)


def coordinates(report):
    found = {}
    for line in report.splitlines():
        # Only dependency-tree rows; Gradle's startup warnings also contain "x:y:z".
        if "---" not in line:
            continue
        for match in COORDINATE.finditer(line):
            group, artifact, requested, resolved = match.groups()
            version = resolved or requested
            found[(group, artifact, version)] = None
    return sorted(found)


def pom_for(cache, group, artifact, version):
    base = os.path.join(cache, group, artifact, version)
    if not os.path.isdir(base):
        return None
    wanted = f"{artifact}-{version}.pom"
    for entry in os.listdir(base):
        candidate = os.path.join(base, entry, wanted)
        if os.path.isfile(candidate):
            return candidate
    return None


def fetch_pom(group, artifact, version, fetch_cache):
    """The Gradle metadata cache does not always keep raw POMs; fetch them once."""
    target = os.path.join(
        fetch_cache, group, artifact, version, f"{artifact}-{version}.pom"
    )
    if os.path.isfile(target):
        return target
    relative = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.pom"
    for repository in REPOSITORIES:
        try:
            request = urllib.request.Request(
                f"{repository}/{relative}", headers={"User-Agent": "ScanWhirl-CI-SBOM/1"}
            )
            with urllib.request.urlopen(request, timeout=30) as response:
                data = response.read()
        except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError):
            continue
        if not data:
            continue
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as stream:
            stream.write(data)
        return target
    return None


def licences(pom_path, cache, fetch_cache, depth=0):
    try:
        root = ET.parse(pom_path).getroot()
    except (OSError, ET.ParseError):
        return [], []
    # Maven POMs use the default http://maven.apache.org/POM/4.0.0 namespace; strip it
    # so the same path expressions work for namespaced and older un-namespaced POMs.
    for element in root.iter():
        if "}" in element.tag:
            element.tag = element.tag.split("}", 1)[1]
    names = [" ".join(node.text.split()) for node in root.findall("licenses/license/name") if node.text]
    urls = [" ".join(node.text.split()) for node in root.findall("licenses/license/url") if node.text]
    if names or depth >= 2:
        return names, urls
    parent = root.find("parent")
    if parent is None:
        return [], []
    group = parent.findtext("groupId")
    artifact = parent.findtext("artifactId")
    version = parent.findtext("version")
    if not (group and artifact and version):
        return [], []
    inherited = pom_for(cache, group, artifact, version) or fetch_pom(
        group, artifact, version, fetch_cache
    )
    if inherited is None:
        return [], []
    return licences(inherited, cache, fetch_cache, depth + 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", help="Gradle dependency report text")
    parser.add_argument(
        "--cache",
        default=os.path.expanduser("~/.gradle/caches/modules-2/files-2.1"),
        help="Gradle module cache root",
    )
    parser.add_argument(
        "--fetch-cache",
        default=os.path.expanduser("~/.cache/scanwhirl-sbom-poms"),
        help="where fetched POMs are kept",
    )
    parser.add_argument("--out", help="write the TSV here instead of stdout")
    args = parser.parse_args()

    with open(args.report, encoding="utf-8", errors="replace") as stream:
        report = stream.read()

    rows = []
    missing = []
    forbidden = []
    for group, artifact, version in coordinates(report):
        if group in FORBIDDEN_GROUPS or artifact in FORBIDDEN_ARTIFACTS:
            forbidden.append(f"{group}:{artifact}:{version}")
            continue
        pom = pom_for(args.cache, group, artifact, version) or fetch_pom(
            group, artifact, version, args.fetch_cache
        )
        names, urls = licences(pom, args.cache, args.fetch_cache) if pom else ([], [])
        if not names:
            missing.append(f"{group}:{artifact}:{version}")
            names, urls = ["UNKNOWN"], [""]
        rows.append(
            "\t".join(
                [
                    f"{group}:{artifact}:{version}",
                    "; ".join(names),
                    "; ".join(urls),
                ]
            )
        )

    lines = [
        "# ScanWhirl W7b-1 release SBOM (releaseRuntimeClasspath)",
        f"# components={len(rows)} unknown_license={len(missing)} bouncycastle={len(forbidden)}",
        "# coordinate\tlicense\tlicenseUrl",
    ]
    lines.extend(rows)
    if missing:
        lines.append("# UNKNOWN LICENCES")
        lines.extend(f"UNKNOWN\t{coordinate}" for coordinate in missing)
    text = "\n".join(lines) + "\n"
    if args.out:
        with open(args.out, "w", encoding="utf-8") as stream:
            stream.write(text)
    else:
        sys.stdout.write(text)

    if forbidden:
        sys.stderr.write("Bouncy Castle is on the release runtime classpath:\n")
        sys.stderr.write("\n".join(forbidden) + "\n")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
