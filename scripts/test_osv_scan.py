import unittest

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


if __name__ == "__main__":
    unittest.main()
