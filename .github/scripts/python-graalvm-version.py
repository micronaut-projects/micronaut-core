#!/usr/bin/env python3
"""Prints the GraalVM version that the Python tests of a repository need, for python.yml.

GraalPy only runs on the GraalVM JDK of its own Truffle line: GraalPy 25.6.x needs GraalVM 25.6, and a mismatch
fails the Python compile with "Compiler initialization failed". Repositories, and branches of one repository, use
different GraalPy lines, so the version is read from the repository. In order:

1. python-ci-graalvm-version=<version> in gradle.properties
2. the managed-graalpy version of the [versions] table of gradle/libs.versions.toml (Micronaut Core)
3. the graalpy.version of the micronaut-core-bom named by the `micronaut` or `managed-micronaut-core` version of
   that table, from Maven Central or, for a -SNAPSHOT, the Central snapshots repository. Maven Central downloads go to
   Google's Maven Central mirror first, as Central answers CI with HTTP 429 when it rate-limits, and fall back to
   Central when the mirror fails or does not have the file yet

Writes version=<GraalVM version> and java-version=<JDK feature version> to $GITHUB_OUTPUT when it is set, and
prints them otherwise. Run from the root of the repository.
"""
import http.client
import os
import re
import sys
import tomllib
import urllib.error
import urllib.request
import xml.etree.ElementTree as ElementTree

PROPERTY = "python-ci-graalvm-version"
CENTRAL = "https://repo.maven.apache.org/maven2/"
CENTRAL_MIRROR = "https://maven-central.storage-download.googleapis.com/maven2/"
RELEASES = f"{CENTRAL}io/micronaut/micronaut-core-bom"
SNAPSHOTS = "https://central.sonatype.com/repository/maven-snapshots/io/micronaut/micronaut-core-bom"
VERSION = re.compile(r"[0-9]+\.[0-9]+(\.[0-9]+)*")


class ResolutionError(Exception):
    pass


def sources(url):
    """The URLs to try for url, in order: Google's Maven Central mirror ahead of Maven Central itself."""
    if url.startswith(CENTRAL):
        return [CENTRAL_MIRROR + url[len(CENTRAL):], url]
    return [url]


def fetch(url, urlopen=urllib.request.urlopen):
    errors = []
    for source in sources(url):
        request = urllib.request.Request(source, headers={"User-Agent": "micronaut-python-ci"})
        last = None
        for _ in range(3):
            try:
                with urlopen(request, timeout=30) as response:
                    return response.read().decode("utf-8")
            except urllib.error.HTTPError as e:
                last = e
                if e.code == 404:
                    # Missing, or not on the mirror yet: asking the same server again will not change that
                    break
            except (OSError, http.client.HTTPException) as e:
                # HTTPException covers a response cut short (IncompleteRead), which is not an OSError
                last = e
        errors.append(f"{source}: {last}")
    raise ResolutionError(f"Cannot download {url} ({'; '.join(errors)}). Set {PROPERTY} in gradle.properties.")


def gradle_property(path, key):
    """The last value of key in a Java properties file, or None."""
    if not os.path.isfile(path):
        return None
    value = None
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line[0] in "#!":
                continue
            match = re.match(r"([^=:\s]+)\s*[=:\s]\s*(.*)$", line)
            if match and match.group(1) == key:
                value = match.group(2).strip()
    return value or None


def catalog_version(versions, key):
    """A version of the [versions] table: a string, or a rich version such as { strictly = "..." }."""
    value = versions.get(key)
    if isinstance(value, dict):
        value = value.get("strictly") or value.get("require") or value.get("prefer")
    return value if isinstance(value, str) and value else None


def bom_graalpy(core, fetch):
    if core.endswith("-SNAPSHOT"):
        base = f"{SNAPSHOTS}/{core}"
        metadata = ElementTree.fromstring(fetch(f"{base}/maven-metadata.xml"))
        stamp = core
        for snapshot in metadata.iter("snapshotVersion"):
            if snapshot.findtext("extension") == "pom" and not snapshot.findtext("classifier"):
                stamp = snapshot.findtext("value") or core
        pom = f"{base}/micronaut-core-bom-{stamp}.pom"
    else:
        pom = f"{RELEASES}/{core}/micronaut-core-bom-{core}.pom"
    root = ElementTree.fromstring(fetch(pom))
    for element in root.iter():
        if element.tag.rsplit("}", 1)[-1] == "graalpy.version" and element.text:
            return element.text.strip(), pom
    raise ResolutionError(f"{pom} has no graalpy.version. Set {PROPERTY} in gradle.properties.")


def resolve(root=".", fetch=fetch):
    """Returns (GraalVM version, JDK feature version, where the version came from)."""
    version = gradle_property(os.path.join(root, "gradle.properties"), PROPERTY)
    if version:
        source = f"{PROPERTY} in gradle.properties"
    else:
        catalog = os.path.join(root, "gradle", "libs.versions.toml")
        versions = {}
        if os.path.isfile(catalog):
            with open(catalog, "rb") as f:
                try:
                    versions = tomllib.load(f).get("versions", {})
                except tomllib.TOMLDecodeError as e:
                    raise ResolutionError(f"Cannot read gradle/libs.versions.toml: {e}")
        graalpy = catalog_version(versions, "managed-graalpy")
        if graalpy:
            source = f"GraalPy {graalpy}, from managed-graalpy in gradle/libs.versions.toml"
        else:
            core = catalog_version(versions, "micronaut") or catalog_version(versions, "managed-micronaut-core")
            if not core:
                raise ResolutionError(
                    "Cannot tell which GraalVM the Python tests need: the [versions] table of "
                    "gradle/libs.versions.toml has neither managed-graalpy nor a micronaut or managed-micronaut-core "
                    f"version. Set {PROPERTY} in gradle.properties.")
            graalpy, pom = bom_graalpy(core, fetch)
            source = f"GraalPy {graalpy}, from {pom}"
        # GraalPy 25.6.5.1 runs on GraalVM 25.6
        version = ".".join(graalpy.split(".")[:2])
    if not VERSION.fullmatch(version):
        raise ResolutionError(f"'{version}' ({source}) is not a GraalVM version")
    # A GraalVM line runs the JDK of its major version: GraalVM 25.6 is a JDK 25
    return version, version.split(".")[0], source


def main():
    try:
        version, java_version, source = resolve()
    except ResolutionError as e:
        print(f"::error::{e}")
        return 1
    print(f"Running the Python tests on GraalVM {version}, JDK {java_version}: {source}")
    lines = f"version={version}\njava-version={java_version}\n"
    output = os.environ.get("GITHUB_OUTPUT")
    if output:
        with open(output, "a", encoding="utf-8") as f:
            f.write(lines)
    else:
        sys.stdout.write(lines)
    return 0


if __name__ == "__main__":
    sys.exit(main())
