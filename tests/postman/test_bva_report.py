"""Offline batch selection, evidence import, redaction and retest checks."""

from contextlib import redirect_stdout
import csv
import io
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
from xml.etree import ElementTree
from zipfile import ZipFile

if __package__:
    from . import bva_report, run
else:
    import bva_report
    import run


class ReportTest(TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name).resolve()
        self.env = self.root / "private.json"
        self.runner = self.enterContext(patch.object(run, "newman_batch", side_effect=self.batch))
        self.enterContext(patch("socket.socket.connect", side_effect=AssertionError("no network")))
        self.values = {v["key"]: v["value"] for v in run.read(run.BVA_ENV)["values"]}
        self.assertEqual(self.values["bvaMode"], "READ")
        self.assertEqual(self.values["bvaIsolated"], "false")
        self.values.update(bvaOrigin="http://127.0.0.1:51000", bvaIsolated="true", bvaSha="a" * 40,
                           bvaFixture="b" * 32, bvaMode="REGRESSION", bvaRunKey="1a2b3c4d",
                           bvaWriteConsent="DISPOSABLE_ONLY")
        for key in self.values:
            if key.endswith("Token"):
                self.values[key] = "private.test.token"
            elif key.endswith("Id"):
                self.values[key] = "11111111-1111-4111-8111-111111111111"
            elif key.startswith("ids_"):
                self.values[key] = json.dumps(["fixture" + str(i) for i in range(103)])
        self.fail = set()

    def cli(self, *args, expected=0):
        out = io.StringIO()
        with redirect_stdout(out):
            code = run.main(["bva", *args])
        self.assertEqual(code, expected)
        self.assertNotIn("private.test.token", out.getvalue())
        return json.loads(out.getvalue())

    def batch(self, group, env, _):
        trials = []
        refs = run.bva_refs(group)
        for item in group["item"]:
            key = item["name"].split()[0]
            ref = refs[key]
            self.assertEqual(item["name"], ref["name"])
            stamp = "|".join(["BVA", key, env["bvaMode"], env["bvaSha"], env["bvaFixture"],
                              env["bvaRunKey"] if env["bvaMode"] == "REGRESSION" else "-"])
            bad = key in self.fail
            trials.append(dict(name=ref["name"], status=409 if bad else ref["status"],
                               assertions=[[ref["input"], "PASS"], [ref["result"], "FAIL" if bad else "PASS"],
                                           [stamp, "PASS"]]))
        return dict(failures=sum(t["status"] == 409 for t in trials), attempts=trials, requests=len(trials))

    def fixture(self):
        run.private_json(self.env, run.environment("offline", self.values))
        return ["--environment", str(self.env)]

    def test_private_template_and_dry_run(self):
        with redirect_stdout(io.StringIO()):
            run.main(["bva", "--init-env", str(self.env)])
            with self.assertRaises(FileExistsError):
                run.main(["bva", "--init-env", str(self.env)])
        self.assertEqual(self.env.stat().st_mode & 0o777, 0o600)
        fields = run.fixture_values(self.env)
        self.assertRegex(fields["bvaRunKey"], "^[0-9a-f]{8}$")
        self.assertFalse(any(v for k, v in fields.items() if k.endswith("Token")))
        self.assertEqual(self.cli("--all", "--dry-run")["totals"]["NOT RUN"], 442)
        self.assertEqual(self.cli("--reads", "--dry-run")["selected"], 312)
        self.assertEqual(self.cli("--folder", "API-139", "--dry-run")["selected"], 92)
        check = self.cli("--all", "--check", "--environment", str(self.env), expected=2)
        self.assertIn("managerToken", check["missing"]["API-122"])
        self.runner.assert_not_called()

    def test_full_batch_in_memory(self):
        profile = self.fixture()
        self.assertTrue(self.cli("--all", "--check", "--allow-write", *profile)["ready"])
        self.runner.assert_not_called()
        result = self.cli("--all", "--isolated", "--allow-write", *profile, "--report", str(self.root))
        self.assertEqual(result["totals"]["PASS"], 442)
        self.assertEqual(self.runner.call_count, 24)
        for call, folder in zip(self.runner.call_args_list, run.read(run.BVA_FILE)["item"], strict=True):
            self.assertEqual(call.args[0]["event"], folder["event"])
            self.assertEqual(call.args[0]["item"], folder["item"])
        path = Path(result["report"])
        report = run.read(path / "report.json")
        self.assertEqual([x["method"] for x in report["cases"]], ["GET"] * 312 + ["POST"] * 130)
        first = [tag for c in report["cases"] for tag in c["newPassed"]]
        self.assertEqual(len(set(first)), 597)
        self.assertEqual(len(first), 597)
        self.assertEqual(len(list(path.glob("*.csv"))), 7)
        with ZipFile(path / "Core-BVA.xlsx") as book:
            self.assertIsNone(book.testzip())
            self.assertIn(b'spreadsheetml.sheet.main+xml', book.read("[Content_Types].xml"))
            self.assertEqual(sum(k.startswith("xl/worksheets/") for k in book.namelist()), 7)
            for k in book.namelist():
                ElementTree.fromstring(book.read(k))
                self.assertNotIn(b"private.test.token", book.read(k))
        for file in path.iterdir():
            self.assertNotIn(b"private.test.token", file.read_bytes())
            self.assertNotIn(b"fixture102", file.read_bytes())
        with self.assertRaises(FileExistsError):
            bva_report.save(report, self.root)

    def test_missing_actor_and_disabled_writes_leave_explicit_gaps(self):
        self.values.update(managerToken="", bvaMode="READ")
        result = self.cli("--all", "--isolated", *self.fixture(), "--report", str(self.root), expected=2)
        self.assertEqual(result["totals"]["SKIPPED"], 130)
        self.assertGreaterEqual(result["totals"]["BLOCKED"], 20)
        self.assertGreater(result["totals"]["PASS"], 0)
        self.assertTrue(all(c.args[0]["item"][0]["request"]["method"] == "GET"
                            for c in self.runner.call_args_list))

    def test_retest_preserves_previous_failure_and_adds_control(self):
        self.fail.add("TC-BVA-122-02-11")
        result = self.cli("--operation", "API-122", "--isolated", *self.fixture(), "--report", str(self.root),
                          expected=2)
        path = Path(result["report"])
        self.assertEqual(result["totals"]["FAIL"], 1)
        with (path / "Partitions.csv").open(encoding="utf-8-sig") as f:
            high = next(r for r in csv.DictReader(f) if r["Tag"] == "X-122-02-HIGH")
        self.assertEqual(high["Coverage"], "PARTIAL")
        self.fail.clear()
        self.env = self.root / "second.json"
        self.values["bvaSha"] = "c" * 40
        again = self.cli("--retest", str(path / "report.json"), "--isolated", *self.fixture(),
                         "--report", str(self.root))
        self.assertEqual(again["totals"]["PASS"], 2)
        self.assertEqual(run.read(path / "report.json")["totals"]["FAIL"], 1)
        history = run.read(Path(again["report"]) / "report.json")["history"]
        self.assertEqual([x["status"] for x in history], ["PASS", "FAIL", "PASS", "PASS"])
        self.assertNotEqual(history[1]["sha"], history[-1]["sha"])

    def test_failed_control_masks_variants(self):
        self.fail.add("TC-N-122")
        result = self.cli("--operation", "API-122", "--isolated", *self.fixture(), expected=2)
        self.assertEqual(result["totals"]["BLOCKED"], 19)
        self.assertEqual(result["totals"]["PASS"], 0)
        self.assertFalse(any(c["passedTags"] for c in result["cases"]))

    def test_import_desktop_requires_receipts_and_unique_attempts(self):
        suite = run.read(run.BVA_FILE)
        group = next(g for g in suite["item"] if g["name"].startswith("API-122 "))
        trial = self.batch(group, self.values, None)["attempts"][0]
        export = dict(name=trial["name"], responseCode=dict(code=200),
                      tests={k: True for k, _ in trial["assertions"]})
        path = self.root / "desktop.json"
        run.private_json(path, dict(count=1, results=[export]))
        args = ["--operation", "API-122", "--import-results", str(path), *self.fixture()]
        imported = self.cli(*args, expected=2)
        self.assertEqual(imported["totals"]["PASS"], 1)
        self.assertEqual(imported["totals"]["BLOCKED"], 19)
        with self.assertRaises(ValueError):
            run.desktop_batch(dict(results=[export, export]))
        with self.assertRaises(ValueError):
            run.desktop_batch(dict(count=2, results=[export]))
        export["tests"].popitem()
        bad = self.root / "no-receipt.json"
        run.private_json(bad, dict(results=[export]))
        args[3] = str(bad)
        self.assertEqual(self.cli(*args, expected=2)["totals"]["PASS"], 0)
        self.runner.assert_not_called()

    def test_desktop_full_import_and_read_only_retest_selection(self):
        suite = run.read(run.BVA_FILE)
        exports = []
        for folder in suite["item"]:
            for trial in self.batch(folder, self.values, None)["attempts"]:
                code = trial["status"]
                tests = {k: True for k, _ in trial["assertions"]}
                # Exercise the importer with a simulated failure on the three cursor lists.
                if code == 400 and folder["name"].split()[0] in {"API-174", "API-177", "API-181"}:
                    code = 500
                    tests[trial["assertions"][1][0]] = False
                exports.append(dict(name=trial["name"], responseCode=dict(code=code), allTests=[tests]))
        path = self.root / "desktop-full.json"
        run.private_json(path, dict(count=1, results=exports))
        result = self.cli("--all", "--import-results", str(path), *self.fixture(),
                          "--report", str(self.root), expected=2)
        self.assertEqual(result["totals"]["PASS"], 430)
        self.assertEqual(result["totals"]["FAIL"], 12)
        selection = self.cli("--retest", str(Path(result["report"]) / "report.json"), "--dry-run",
                             "--report", str(self.root))
        self.assertEqual(selection["selected"], 15)
        cases = run.read(Path(selection["report"]) / "report.json")["cases"]
        self.assertEqual({c["method"] for c in cases}, {"GET"})
        self.assertEqual({c["control"] for c in cases}, {"TC-N-174", "TC-N-177", "TC-N-181"})
        self.runner.assert_not_called()
