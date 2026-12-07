#!/usr/bin/env python3
"""Scan the resolved Gradle dependency graph against the OSV Maven advisory database.

Usage:
    python3 scripts/osv_scan.py [OSV_DB_DIR] [options]

OSV_DB_DIR is a directory of unzipped OSV advisories (one JSON file per advisory, e.g. the contents of
https://osv-vulnerabilities.storage.googleapis.com/Maven/all.zip). When it is omitted, the database is
downloaded and unzipped into a temporary directory.

Coordinates (group:artifact:version) come from Gradle (`dependencies` of every resolvable configuration
and `buildEnvironment`, i.e. the plugin/buildscript classpath), or from --coordinates FILE.

Exit status: 0 = clean, 1 = vulnerable dependencies found, 2 = the scan could not be performed (including
unexpected errors, which print a traceback).
Standard library only.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import traceback
import urllib.request
import zipfile
from functools import cmp_to_key
from pathlib import Path
from typing import Iterable, Iterator



class ScanError(Exception):
    """The scan could not be performed (as opposed to: it ran and found vulnerabilities). Exit status 2."""


OSV_MAVEN_ZIP = "https://osv-vulnerabilities.storage.googleapis.com/Maven/all.zip"

# --------------------------------------------------------------------------------------------------
# Maven version comparison (a port of org.apache.maven.artifact.versioning.ComparableVersion)
# --------------------------------------------------------------------------------------------------

_QUALIFIERS = ["alpha", "beta", "milestone", "rc", "snapshot", "", "sp"]
_ALIASES = {"ga": "", "final": "", "release": "", "cr": "rc"}
_RELEASE_INDEX = str(_QUALIFIERS.index(""))


class _Int:
    __slots__ = ("value",)

    def __init__(self, value: int) -> None:
        self.value = value

    def is_null(self) -> bool:
        return self.value == 0

    def compare(self, other) -> int:
        if other is None:
            return 0 if self.value == 0 else 1
        if isinstance(other, _Int):
            return (self.value > other.value) - (self.value < other.value)
        return 1  # int > string, int > list


class _Str:
    __slots__ = ("value",)

    def __init__(self, value: str, followed_by_digit: bool) -> None:
        if followed_by_digit and len(value) == 1:
            value = {"a": "alpha", "b": "beta", "m": "milestone"}.get(value, value)
        self.value = _ALIASES.get(value, value)

    def is_null(self) -> bool:
        return self.value == ""

    @staticmethod
    def _comparable(qualifier: str) -> str:
        if qualifier in _QUALIFIERS:
            return str(_QUALIFIERS.index(qualifier))
        return f"{len(_QUALIFIERS)}-{qualifier}"

    def compare(self, other) -> int:
        if other is None:
            a, b = self._comparable(self.value), _RELEASE_INDEX
        elif isinstance(other, _Str):
            a, b = self._comparable(self.value), self._comparable(other.value)
        else:
            return -1  # string < int, string < list
        return (a > b) - (a < b)


class _List:
    __slots__ = ("items",)

    def __init__(self) -> None:
        self.items: list = []

    def is_null(self) -> bool:
        return not self.items

    def normalize(self) -> None:
        for i in range(len(self.items) - 1, -1, -1):
            last = self.items[i]
            if last.is_null():
                del self.items[i]
            elif not isinstance(last, _List):
                break

    def compare(self, other) -> int:
        if other is None:
            # Maven >= 3.9 (MNG-6964): the whole list is compared with "null", not just the first item.
            for item in self.items:
                result = item.compare(None)
                if result != 0:
                    return result
            return 0
        if isinstance(other, _Int):
            return -1
        if isinstance(other, _Str):
            return 1
        for i in range(max(len(self.items), len(other.items))):
            left = self.items[i] if i < len(self.items) else None
            right = other.items[i] if i < len(other.items) else None
            if left is None:
                result = -right.compare(None)
            else:
                result = left.compare(right)
            if result != 0:
                return result
        return 0


def _parse_item(is_digit: bool, buf: str):
    return _Int(int(buf)) if is_digit else _Str(buf, False)


def parse_version(version: str) -> _List:
    version = version.lower()
    root = _List()
    current = root
    stack = [root]
    is_digit = False
    start = 0

    def descend() -> None:
        nonlocal current
        sub = _List()
        current.items.append(sub)
        current = sub
        stack.append(sub)

    for i, c in enumerate(version):
        if c == ".":
            current.items.append(_Int(0) if i == start else _parse_item(is_digit, version[start:i]))
            start = i + 1
        elif c == "-":
            current.items.append(_Int(0) if i == start else _parse_item(is_digit, version[start:i]))
            start = i + 1
            descend()
        elif c.isdigit():
            if not is_digit and i > start:
                # "1.0.0.X1" < "1.0.0-X2": treat ".X" as "-X" for any string qualifier X
                if current.items:
                    descend()
                current.items.append(_Str(version[start:i], True))
                start = i
                descend()
            is_digit = True
        else:
            if is_digit and i > start:
                current.items.append(_parse_item(True, version[start:i]))
                start = i
                descend()
            is_digit = False

    if len(version) > start:
        if not is_digit and current.items:
            descend()
        current.items.append(_parse_item(is_digit, version[start:]))

    while stack:
        stack.pop().normalize()
    return root


def compare_versions(a: str, b: str) -> int:
    """Maven-style comparison: negative if a < b, 0 if equal, positive if a > b."""
    return parse_version(a).compare(parse_version(b))


# --------------------------------------------------------------------------------------------------
# OSV matching
# --------------------------------------------------------------------------------------------------


def _is_maven(ecosystem: str | None) -> bool:
    return ecosystem == "Maven" or (ecosystem or "").startswith("Maven:")


_EVENT_KINDS = ("introduced", "fixed", "last_affected")  # "limit" is handled separately


def _event(event: dict) -> tuple[str, str]:
    kind = next(k for k in _EVENT_KINDS if k in event)
    return kind, str(event[kind])


def _event_order(a: tuple[str, str], b: tuple[str, str]) -> int:
    (kind_a, value_a), (kind_b, value_b) = a, b
    if value_a != value_b:
        if value_a == "0":
            return -1
        if value_b == "0":
            return 1
        c = compare_versions(value_a, value_b)
        if c != 0:
            return c
    # At the same version closing events come first, so `fixed: X` + `introduced: X` leaves X affected.
    return (kind_a == "introduced") - (kind_b == "introduced")


def range_affects(events: list[dict], version: str) -> bool:
    """Evaluate one OSV ECOSYSTEM range (introduced / fixed / last_affected events) for `version`."""
    # `limit` is an exclusive upper bound for the whole range: nothing at or above it is affected. With several
    # limit events the most restrictive (lowest) one applies.
    limits = [str(e["limit"]) for e in events if "limit" in e]
    if limits:
        lowest = min(limits, key=cmp_to_key(compare_versions))
        if compare_versions(version, lowest) >= 0:
            return False
    ordered = sorted((_event(e) for e in events if any(k in e for k in _EVENT_KINDS)), key=cmp_to_key(_event_order))
    affected = False
    for kind, value in ordered:
        if kind == "introduced":
            if value == "0" or compare_versions(version, value) >= 0:
                affected = True
        elif kind == "fixed":
            if compare_versions(version, value) >= 0:
                affected = False
        else:  # last_affected (inclusive)
            if compare_versions(version, value) > 0:
                affected = False
    return affected


def affected_entry_matches(entry: dict, version: str) -> bool:
    # Compare with Maven ordering, not as strings: "1.0" and "1.0.0" are the same version.
    if any(compare_versions(version, str(listed)) == 0 for listed in entry.get("versions", [])):
        return True
    for rng in entry.get("ranges", []):
        if rng.get("type") == "ECOSYSTEM" and range_affects(rng.get("events", []), version):
            return True
    return False


def fixed_versions(entry: dict) -> list[str]:
    return sorted(
        {
            str(event["fixed"])
            for rng in entry.get("ranges", [])
            if rng.get("type") == "ECOSYSTEM"
            for event in rng.get("events", [])
            if "fixed" in event
        },
        key=cmp_to_key(compare_versions),
    )


class Database:
    """Maven advisories from an OSV dump, indexed by `group:artifact`."""

    def __init__(self, directory: Path) -> None:
        self.by_package: dict[str, list[tuple[dict, dict]]] = {}
        self.advisories = 0
        self.withdrawn = 0
        for path in sorted(directory.rglob("*.json")):
            try:
                advisory = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError) as exc:
                print(f"warning: cannot read {path.name}: {exc}", file=sys.stderr)
                continue
            if not isinstance(advisory, dict) or "id" not in advisory:
                continue
            if advisory.get("withdrawn"):
                self.withdrawn += 1
                continue
            maven = False
            for entry in advisory.get("affected", []):
                package = entry.get("package", {})
                if _is_maven(package.get("ecosystem")) and package.get("name"):
                    self.by_package.setdefault(package["name"], []).append((advisory, entry))
                    maven = True
            self.advisories += maven

    def findings(self, group: str, artifact: str, version: str) -> list[dict]:
        found: dict[str, dict] = {}
        for advisory, entry in self.by_package.get(f"{group}:{artifact}", []):
            if affected_entry_matches(entry, version):
                item = found.setdefault(
                    advisory["id"],
                    {
                        "id": advisory["id"],
                        "aliases": advisory.get("aliases", []),
                        "summary": advisory.get("summary") or (advisory.get("details") or "").strip().split("\n")[0],
                        "fixed": set(),
                    },
                )
                item["fixed"].update(fixed_versions(entry))
        for item in found.values():
            item["fixed"] = sorted(item["fixed"], key=cmp_to_key(compare_versions))
        return sorted(found.values(), key=lambda f: f["id"])


def obtain_database(path: str | None) -> tuple[Path, Path | None]:
    """Returns (database directory, temporary directory to delete afterwards)."""
    if path:
        directory = Path(path)
        if not directory.is_dir():
            raise ScanError(f"OSV database directory not found: {directory}")
        return directory, None
    tmp = Path(tempfile.mkdtemp(prefix="osv-maven-"))
    archive = tmp / "all.zip"
    print(f"Downloading {OSV_MAVEN_ZIP} ...", file=sys.stderr)
    try:
        with urllib.request.urlopen(OSV_MAVEN_ZIP, timeout=120) as response, open(archive, "wb") as out:
            shutil.copyfileobj(response, out)
        target = tmp / "db"
        target.mkdir()
        with zipfile.ZipFile(archive) as zf:
            zf.extractall(target)  # zipfile strips absolute paths and ".." components
    except Exception as exc:  # network, TLS, corrupt archive ...
        shutil.rmtree(tmp, ignore_errors=True)
        raise ScanError(f"could not download the OSV database: {exc}")
    archive.unlink()
    return target, tmp


# --------------------------------------------------------------------------------------------------
# Gradle dependency output parsing
# --------------------------------------------------------------------------------------------------

_TREE_LINE = re.compile(r"^[|\s]*[+\\]--- (?P<rest>.+?)\s*$")
_MARKER = re.compile(r"\s+\((?P<marker>[c*n])\)\s*$")
_BRACED = re.compile(r"^\{(?P<body>[^}]*)\}$")


def _version_from_braces(text: str) -> str | None:
    """`{strictly 1.0}`, `{require 1.0; reject 1.1}`, `{prefer 1.0}` -> the first concrete version."""
    match = _BRACED.match(text)
    if not match:
        return text or None
    for clause in match.group("body").split(";"):
        parts = clause.split(None, 1)
        if len(parts) == 2 and parts[0] in ("strictly", "require", "prefer"):
            return parts[1].strip()
    return None


def parse_dependency_line(line: str, include_constraints: bool = False) -> tuple[str, str, str] | None:
    """Parses one Gradle dependency-tree line into (group, artifact, resolved version), or None."""
    match = _TREE_LINE.match(line)
    if not match:
        return None
    rest = match.group("rest")
    markers = set()
    while True:
        m = _MARKER.search(rest)
        if not m:
            break
        markers.add(m.group("marker"))
        rest = rest[: m.start()]
    if "c" in markers and not include_constraints:
        return None  # a constraint, not a resolved component (the component has its own line)
    if "n" in markers:
        return None  # declared in a configuration that is not resolvable; resolved lines carry the truth
    rest = rest.strip()
    if rest.endswith(" FAILED"):
        # Could not be resolved right now, but the requested coordinate is still scanned (conservative).
        print(f"warning: unresolved dependency (scanned as requested): {rest}", file=sys.stderr)
        rest = rest[: -len(" FAILED")].rstrip()
    if rest.startswith("project ") or rest.startswith("Project "):
        return None

    left, _, right = rest.partition(" -> ")
    parts = left.strip().split(":", 2)
    if len(parts) < 2 or not all(parts[:2]):
        return None
    group, artifact = parts[0], parts[1]
    declared = parts[2] if len(parts) == 3 else None
    right = right.strip()
    if right:
        if ":" in right:
            # substitution/relocation to another module: group:artifact:version
            r = right.split(":", 2)
            return (r[0], r[1], r[2]) if len(r) == 3 and all(r) else None
        version = right
    else:
        version = _version_from_braces(declared) if declared else None
    if not version or any(ch in version for ch in "[](),"):
        print(f"warning: no concrete version for: {rest}", file=sys.stderr)
        return None
    return group, artifact, version


def parse_gradle_output(output: str, include_constraints: bool = False) -> set[tuple[str, str, str]]:
    found = set()
    for line in output.splitlines():
        parsed = parse_dependency_line(line, include_constraints)
        if parsed:
            found.add(parsed)
    return found


def read_coordinates_file(path: Path) -> set[tuple[str, str, str]]:
    coordinates = set()
    for number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        parts = line.split(":")
        if len(parts) != 3 or not all(parts):
            raise ScanError(f"{path}:{number}: expected group:artifact:version, got {raw!r}")
        coordinates.add((parts[0], parts[1], parts[2]))
    return coordinates


def run_gradle(gradle: str, project_dir: Path, tasks: Iterable[str]) -> str:
    command = [gradle, "-q", "--console=plain", *tasks]
    print("Running:", " ".join(command), file=sys.stderr)
    result = subprocess.run(command, cwd=project_dir, capture_output=True, text=True)
    if result.returncode != 0:
        sys.stderr.write(result.stdout[-4000:])
        sys.stderr.write(result.stderr[-4000:])
        raise ScanError(f"gradle exited with status {result.returncode}")
    return result.stdout


def collect_coordinates(args: argparse.Namespace) -> set[tuple[str, str, str]]:
    if args.coordinates:
        return read_coordinates_file(Path(args.coordinates))
    project_dir = Path(args.project_dir).resolve()
    gradle = args.gradle or str(project_dir / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    tasks = ["dependencies", "buildEnvironment"]
    for project in args.project or ["composeApp"]:
        tasks += [f":{project}:dependencies", f":{project}:buildEnvironment"]
    output = run_gradle(gradle, project_dir, tasks)
    if args.dump_gradle_output:
        Path(args.dump_gradle_output).write_text(output, encoding="utf-8")
    return parse_gradle_output(output, args.include_constraints)


# --------------------------------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    """Runs the scan. Returns 0 (clean), 1 (vulnerabilities found) or 2 (the scan could not be performed)."""
    try:
        return _run(argv)
    except ScanError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2
    except OSError as exc:  # unreadable coordinates file, gradle wrapper missing, ...
        print(f"error: {exc}", file=sys.stderr)
        return 2
    except Exception:  # a bug (malformed advisory, ...): never let it look like "vulnerabilities found" (1)
        traceback.print_exc()
        print("error: unexpected failure; the scan was not completed", file=sys.stderr)
        return 2


def _run(argv: list[str] | None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("db", nargs="?", help="directory of unzipped OSV advisories (default: download)")
    parser.add_argument("--coordinates", metavar="FILE", help="file with one group:artifact:version per line")
    parser.add_argument("--project-dir", default=".", help="Gradle project root (default: current directory)")
    parser.add_argument("--gradle", help="Gradle executable (default: <project-dir>/gradlew)")
    parser.add_argument("--project", action="append", help="Gradle subproject to scan (repeatable; default: composeApp)")
    parser.add_argument("--include-constraints", action="store_true", help="also scan dependency constraint lines")
    parser.add_argument("--dump-coordinates", metavar="FILE", help="write the scanned coordinates to FILE")
    parser.add_argument("--dump-gradle-output", metavar="FILE", help="write the raw Gradle output to FILE")
    args = parser.parse_args(argv)

    coordinates = collect_coordinates(args)
    if not coordinates:
        print("error: no dependency coordinates found; refusing to report a clean scan", file=sys.stderr)
        return 2
    if args.dump_coordinates:
        Path(args.dump_coordinates).write_text(
            "".join(f"{g}:{a}:{v}\n" for g, a, v in sorted(coordinates)), encoding="utf-8"
        )

    directory, tmp = obtain_database(args.db)
    try:
        database = Database(directory)
    finally:
        if tmp:
            shutil.rmtree(tmp, ignore_errors=True)
    if not database.by_package:
        print(f"error: no Maven advisories found in {directory}", file=sys.stderr)
        return 2

    print(
        f"OSV database: {database.advisories} Maven advisories "
        f"({database.withdrawn} withdrawn advisories ignored)"
    )
    print(f"Scanned {len(coordinates)} coordinates")

    vulnerable = 0
    for group, artifact, version in sorted(coordinates):
        for finding in database.findings(group, artifact, version):
            vulnerable += 1
            aliases = ", ".join(finding["aliases"]) or "-"
            fixed = ", ".join(finding["fixed"]) or "no fix known"
            print(f"VULNERABLE {group}:{artifact}:{version}")
            print(f"    {finding['id']} (aliases: {aliases})")
            print(f"    {finding['summary']}")
            print(f"    fixed in: {fixed}")
    print(f"Findings: {vulnerable}")
    return 1 if vulnerable else 0


if __name__ == "__main__":
    sys.exit(main())
