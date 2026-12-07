import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

import osv_scan as s


class VersionComparison(unittest.TestCase):
    def assertOrder(self, *versions):
        """Each version must sort strictly before the next."""
        for lower, higher in zip(versions, versions[1:]):
            self.assertLess(s.compare_versions(lower, higher), 0, f"{lower} < {higher}")
            self.assertGreater(s.compare_versions(higher, lower), 0, f"{higher} > {lower}")

    def assertEqualVersions(self, a, b):
        self.assertEqual(s.compare_versions(a, b), 0, f"{a} == {b}")
        self.assertEqual(s.compare_versions(b, a), 0, f"{b} == {a}")

    def test_numeric_segments(self):
        self.assertOrder("1", "1.1", "1.2", "1.10", "2", "10")
        self.assertOrder("1.0.9", "1.0.10")
        self.assertOrder("2.9.10", "2.13.0")

    def test_trailing_zeros_are_insignificant(self):
        self.assertEqualVersions("1", "1.0")
        self.assertEqualVersions("1.0.0", "1")
        self.assertEqualVersions("1.0-ga", "1.0")
        self.assertEqualVersions("1.0-final", "1")
        self.assertEqualVersions("2.0.0.RELEASE", "2.0.0")

    def test_qualifier_order(self):
        self.assertOrder(
            "1.0-alpha", "1.0-beta", "1.0-milestone", "1.0-rc", "1.0-snapshot", "1.0", "1.0-sp", "1.0-xyz"
        )

    def test_qualifier_aliases_and_case(self):
        self.assertEqualVersions("1.0-cr1", "1.0-rc1")
        self.assertEqualVersions("1.0-RC1", "1.0-rc-1")
        self.assertEqualVersions("1.0-alpha1", "1.0-a1")
        self.assertEqualVersions("1.0-beta1", "1.0-b1")
        self.assertEqualVersions("1.0-m1", "1.0-milestone-1")

    def test_prerelease_before_release(self):
        self.assertOrder("1.0-alpha-1", "1.0-alpha-2", "1.0-beta-1", "1.0-rc-1", "1.0")
        self.assertOrder("2.0.0-SNAPSHOT", "2.0.0")
        self.assertOrder("2.5.0-RC1", "2.5.0", "2.5.1")

    def test_hyphen_numeric_suffix_is_after_release(self):
        self.assertOrder("1.0", "1.0-1", "1.0-2", "1.1")
        self.assertOrder("1.0.0", "1.0.0-sp1")

    def test_dot_and_hyphen_separators(self):
        self.assertOrder("1.0.0.1", "1.0.0.2")
        self.assertOrder("1.0-1", "1.0.1")  # sublists sort before further numeric segments
        self.assertOrder("4.1.8.Final", "4.1.9.Final")
        self.assertOrder("1.0.0.RC1", "1.0.0")

    def test_list_compared_with_null_looks_at_every_item(self):
        # Maven 3.9 (MNG-6964): a trailing sub-list is compared item by item, not just by its first item.
        # (Expected orders verified against maven-artifact 3.9.11 ComparableVersion.)
        self.assertOrder("1.0", "1.0-ga.1")
        self.assertOrder("3", "3-final.01")
        self.assertOrder("1", "1-final.1")
        self.assertOrder("1.0-ga-0.1", "1.0-1")
        self.assertEqualVersions("1.0-ga.0", "1.0")
        self.assertOrder("1.0-rc.0.1", "1.0-0.rc")
        for a, b in [("1.0", "1.0-ga.1"), ("1", "1-final.1"), ("2.0-alpha.0.1", "2.0")]:
            self.assertEqual(s.compare_versions(a, b), -s.compare_versions(b, a))

    def test_android_and_jre_style_versions(self):
        self.assertOrder("31.1-jre", "32.0.0-jre")
        self.assertOrder("2.0.0-beta01", "2.0.0-beta02", "2.0.0-rc01", "2.0.0")


class RangeMatching(unittest.TestCase):
    def events(self, *pairs):
        return [{k: v} for k, v in pairs]

    def test_introduced_zero_and_fixed(self):
        ev = self.events(("introduced", "0"), ("fixed", "2.0"))
        self.assertTrue(s.range_affects(ev, "1.9"))
        self.assertTrue(s.range_affects(ev, "0.1"))
        self.assertFalse(s.range_affects(ev, "2.0"))
        self.assertFalse(s.range_affects(ev, "2.1"))

    def test_introduced_is_inclusive_and_fixed_exclusive(self):
        ev = self.events(("introduced", "1.5"), ("fixed", "1.5.3"))
        self.assertFalse(s.range_affects(ev, "1.4.9"))
        self.assertTrue(s.range_affects(ev, "1.5"))
        self.assertTrue(s.range_affects(ev, "1.5.2"))
        self.assertFalse(s.range_affects(ev, "1.5.3"))

    def test_last_affected_is_inclusive(self):
        ev = self.events(("introduced", "0"), ("last_affected", "3.0"))
        self.assertTrue(s.range_affects(ev, "3.0"))
        self.assertTrue(s.range_affects(ev, "3.0.0"))
        self.assertFalse(s.range_affects(ev, "3.0.1"))

    def test_open_ended_range(self):
        ev = self.events(("introduced", "1.0"))
        self.assertFalse(s.range_affects(ev, "0.9"))
        self.assertTrue(s.range_affects(ev, "99"))

    def test_multiple_intervals(self):
        ev = self.events(("introduced", "0"), ("fixed", "1.2"), ("introduced", "2.0"), ("fixed", "2.3"))
        self.assertTrue(s.range_affects(ev, "1.1"))
        self.assertFalse(s.range_affects(ev, "1.2"))
        self.assertFalse(s.range_affects(ev, "1.9"))
        self.assertTrue(s.range_affects(ev, "2.0"))
        self.assertTrue(s.range_affects(ev, "2.2.9"))
        self.assertFalse(s.range_affects(ev, "2.3"))

    def test_events_out_of_order(self):
        ev = self.events(("fixed", "2.0"), ("introduced", "0"))
        self.assertTrue(s.range_affects(ev, "1.0"))
        self.assertFalse(s.range_affects(ev, "2.0"))

    def test_fixed_and_introduced_at_same_version(self):
        ev = self.events(("introduced", "0"), ("fixed", "1.0"), ("introduced", "1.0"), ("fixed", "1.1"))
        self.assertTrue(s.range_affects(ev, "1.0"))
        self.assertFalse(s.range_affects(ev, "1.1"))

    def test_prerelease_is_before_fix(self):
        ev = self.events(("introduced", "0"), ("fixed", "2.5.0"))
        self.assertTrue(s.range_affects(ev, "2.5.0-RC1"))

    def test_explicit_versions_and_ranges(self):
        entry = {"versions": ["1.0", "1.1"], "ranges": [{"type": "ECOSYSTEM", "events": self.events(("introduced", "5.0"), ("fixed", "5.2"))}]}
        self.assertTrue(s.affected_entry_matches(entry, "1.1"))
        self.assertTrue(s.affected_entry_matches(entry, "5.1"))
        self.assertFalse(s.affected_entry_matches(entry, "1.2"))
        self.assertFalse(s.affected_entry_matches(entry, "5.2"))

    def test_explicit_versions_are_compared_as_maven_versions(self):
        entry = {"versions": ["1.0.0", "2.0-RELEASE"]}
        self.assertTrue(s.affected_entry_matches(entry, "1.0"))
        self.assertTrue(s.affected_entry_matches(entry, "1"))
        self.assertTrue(s.affected_entry_matches(entry, "2.0"))
        self.assertFalse(s.affected_entry_matches(entry, "1.0.1"))

    def test_limit_event_is_an_exclusive_upper_bound(self):
        ev = self.events(("introduced", "1.0"), ("limit", "2.0"))
        self.assertTrue(s.range_affects(ev, "1.5"))
        self.assertFalse(s.range_affects(ev, "2.0"))
        self.assertFalse(s.range_affects(ev, "3.0"))
        self.assertFalse(s.range_affects(ev, "0.5"))
        with_fix = self.events(("introduced", "0"), ("fixed", "1.5"), ("limit", "9.0"))
        self.assertTrue(s.range_affects(with_fix, "1.0"))
        self.assertFalse(s.range_affects(with_fix, "1.5"))
        self.assertFalse(s.range_affects(with_fix, "9.0"))

    def test_several_limit_events_use_the_most_restrictive(self):
        for limits in (("3.0", "2.0"), ("2.0", "3.0")):  # order must not matter
            ev = self.events(("introduced", "1.0"), ("limit", limits[0]), ("limit", limits[1]))
            self.assertTrue(s.range_affects(ev, "1.5"), limits)
            self.assertFalse(s.range_affects(ev, "2.0"), limits)
            self.assertFalse(s.range_affects(ev, "2.5"), limits)

    def test_non_ecosystem_ranges_are_ignored(self):
        entry = {"ranges": [{"type": "GIT", "events": self.events(("introduced", "0"))}]}
        self.assertFalse(s.affected_entry_matches(entry, "1.0"))

    def test_fixed_versions(self):
        entry = {"ranges": [{"type": "ECOSYSTEM", "events": self.events(("introduced", "0"), ("fixed", "2.10"), ("introduced", "3.0"), ("fixed", "3.2"))}]}
        self.assertEqual(s.fixed_versions(entry), ["2.10", "3.2"])


class GradleOutputParsing(unittest.TestCase):
    def parse(self, line, constraints=False):
        return s.parse_dependency_line(line, constraints)

    def test_plain_and_resolved(self):
        self.assertEqual(self.parse("+--- org.a:b:1.0"), ("org.a", "b", "1.0"))
        self.assertEqual(self.parse("|    \\--- org.a:b:1.0 -> 1.2"), ("org.a", "b", "1.2"))
        self.assertEqual(self.parse("     +--- org.a:b:1.0 -> 1.2 (*)"), ("org.a", "b", "1.2"))
        self.assertEqual(self.parse("\\--- org.a:b:1.0 (*)"), ("org.a", "b", "1.0"))

    def test_version_only_after_arrow(self):
        self.assertEqual(self.parse("+--- org.a:b -> 3.4.5"), ("org.a", "b", "3.4.5"))

    def test_rich_versions(self):
        self.assertEqual(self.parse("+--- org.a:b:{strictly 1.0} -> 1.0"), ("org.a", "b", "1.0"))
        self.assertEqual(self.parse("+--- org.a:b:{require 1.0; reject 1.1} -> 1.0"), ("org.a", "b", "1.0"))
        self.assertEqual(self.parse("+--- org.a:b:{strictly 2.0}"), ("org.a", "b", "2.0"))
        self.assertEqual(self.parse("+--- org.a:b:{prefer 2.0}"), ("org.a", "b", "2.0"))

    def test_constraints_are_skipped_unless_requested(self):
        line = "+--- org.a:b:1.0 -> 1.1 (c)"
        self.assertIsNone(self.parse(line))
        self.assertEqual(self.parse(line, constraints=True), ("org.a", "b", "1.1"))

    def test_not_resolved_and_projects_and_failures_are_skipped(self):
        self.assertIsNone(self.parse("+--- org.a:b:1.0 (n)"))
        self.assertIsNone(self.parse("+--- project :other"))

    def test_failed_lines_are_still_scanned(self):
        self.assertEqual(self.parse("+--- org.a:b:1.0 FAILED"), ("org.a", "b", "1.0"))

    def test_substitution_to_other_module(self):
        self.assertEqual(self.parse("+--- org.old:x:1.0 -> org.new:y:2.0"), ("org.new", "y", "2.0"))

    def test_non_tree_lines_are_ignored(self):
        for line in ("", "classpath", "No dependencies", "runtimeClasspath - Runtime classpath", "(c) - A dependency constraint"):
            self.assertIsNone(self.parse(line))

    def test_parse_output(self):
        out = "\n".join(
            [
                "classpath",
                "+--- org.a:b:1.0",
                "|    \\--- org.c:d:2.0 -> 2.1",
                "\\--- org.a:b:1.0 (*)",
                "implementation - Implementation dependencies",
                "\\--- org.e:f:3.0 (n)",
            ]
        )
        self.assertEqual(s.parse_gradle_output(out), {("org.a", "b", "1.0"), ("org.c", "d", "2.1")})


class DatabaseMatching(unittest.TestCase):
    def test_findings_and_withdrawn(self):
        import json
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as tmp:
            def write(name, doc):
                (Path(tmp) / name).write_text(json.dumps(doc))

            affected = [{"package": {"ecosystem": "Maven", "name": "org.a:b"},
                         "ranges": [{"type": "ECOSYSTEM", "events": [{"introduced": "0"}, {"fixed": "1.5"}]}]}]
            write("a.json", {"id": "GHSA-1", "aliases": ["CVE-1"], "summary": "bad", "affected": affected})
            write("b.json", {"id": "GHSA-2", "withdrawn": "2020-01-01T00:00:00Z", "affected": affected})
            write("c.json", {"id": "GHSA-3", "affected": [{"package": {"ecosystem": "npm", "name": "org.a:b"},
                         "ranges": [{"type": "SEMVER", "events": [{"introduced": "0"}]}]}]})
            db = s.Database(Path(tmp))
            found = db.findings("org.a", "b", "1.4")
            self.assertEqual([f["id"] for f in found], ["GHSA-1"])
            self.assertEqual(found[0]["fixed"], ["1.5"])
            self.assertEqual(db.findings("org.a", "b", "1.5"), [])
            self.assertEqual(db.findings("org.x", "y", "1.0"), [])
            self.assertEqual(db.withdrawn, 1)


class MainExitCodes(unittest.TestCase):
    """main() returns 0 (clean), 1 (findings) or 2 (the scan could not be performed)."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        self.addCleanup(self._tmp.cleanup)
        self.db = self.tmp / "db"
        self.db.mkdir()
        affected = [{"package": {"ecosystem": "Maven", "name": "org.bad:lib"},
                     "ranges": [{"type": "ECOSYSTEM", "events": [{"introduced": "0"}, {"fixed": "2.0"}]}]}]
        (self.db / "GHSA-1.json").write_text(json.dumps({"id": "GHSA-1", "summary": "bad lib", "affected": affected}))

    def coordinates(self, *lines, name="coords.txt"):
        path = self.tmp / name
        path.write_text("\n".join(lines) + "\n")
        return str(path)

    def run_main(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = s.main(list(argv))
        return code, out.getvalue(), err.getvalue()

    def test_clean_scan_exits_0(self):
        code, out, _ = self.run_main(str(self.db), "--coordinates", self.coordinates("org.bad:lib:2.0", "org.ok:x:1.0"))
        self.assertEqual(code, 0)
        self.assertIn("Scanned 2 coordinates", out)
        self.assertIn("Findings: 0", out)

    def test_findings_exit_1(self):
        code, out, _ = self.run_main(str(self.db), "--coordinates", self.coordinates("org.bad:lib:1.9"))
        self.assertEqual(code, 1)
        self.assertIn("VULNERABLE org.bad:lib:1.9", out)
        self.assertIn("GHSA-1", out)

    def test_missing_database_exits_2(self):
        code, _, err = self.run_main(str(self.tmp / "nope"), "--coordinates", self.coordinates("org.a:b:1"))
        self.assertEqual(code, 2)
        self.assertIn("not found", err)

    def test_empty_database_exits_2(self):
        empty = self.tmp / "empty"
        empty.mkdir()
        code, _, err = self.run_main(str(empty), "--coordinates", self.coordinates("org.a:b:1"))
        self.assertEqual(code, 2)
        self.assertIn("no Maven advisories", err)

    def test_bad_coordinates_file_exits_2(self):
        code, _, err = self.run_main(str(self.db), "--coordinates", self.coordinates("not-a-coordinate"))
        self.assertEqual(code, 2)
        self.assertIn("expected group:artifact:version", err)
        code, _, _ = self.run_main(str(self.db), "--coordinates", str(self.tmp / "missing.txt"))
        self.assertEqual(code, 2)

    def test_empty_coordinates_exit_2(self):
        code, _, err = self.run_main(str(self.db), "--coordinates", self.coordinates("# only a comment"))
        self.assertEqual(code, 2)
        self.assertIn("refusing to report a clean scan", err)

    def test_gradle_failure_exits_2(self):
        failing = self.tmp / "fail.sh"
        failing.write_text("#!/bin/sh\necho boom >&2\nexit 3\n")
        failing.chmod(0o755)
        code, _, err = self.run_main(str(self.db), "--gradle", str(failing), "--project-dir", str(self.tmp))
        self.assertEqual(code, 2)
        self.assertIn("gradle exited with status 3", err)

    def test_missing_gradle_exits_2(self):
        code, _, _ = self.run_main(str(self.db), "--gradle", str(self.tmp / "no-such-gradle"), "--project-dir", str(self.tmp))
        self.assertEqual(code, 2)

    def test_gradle_output_is_scanned(self):
        fake = self.tmp / "gradle.sh"
        fake.write_text("#!/bin/sh\necho '+--- org.bad:lib:1.0'\n")
        fake.chmod(0o755)
        code, out, _ = self.run_main(str(self.db), "--gradle", str(fake), "--project-dir", str(self.tmp))
        self.assertEqual(code, 1)
        self.assertIn("org.bad:lib:1.0", out)

    def test_unexpected_exception_exits_2_with_traceback(self):
        original = s.collect_coordinates

        def boom(args):
            raise RuntimeError("kaboom")

        s.collect_coordinates = boom
        self.addCleanup(setattr, s, "collect_coordinates", original)
        code, _, err = self.run_main(str(self.db), "--coordinates", self.coordinates("org.a:b:1"))
        self.assertEqual(code, 2)
        self.assertIn("Traceback", err)
        self.assertIn("kaboom", err)

    def test_download_failure_exits_2(self):
        original = s.OSV_MAVEN_ZIP
        s.OSV_MAVEN_ZIP = (self.tmp / "does-not-exist.zip").as_uri()
        self.addCleanup(setattr, s, "OSV_MAVEN_ZIP", original)
        code, _, err = self.run_main("--coordinates", self.coordinates("org.a:b:1"))
        self.assertEqual(code, 2)
        self.assertIn("could not download", err)


if __name__ == "__main__":
    unittest.main()
