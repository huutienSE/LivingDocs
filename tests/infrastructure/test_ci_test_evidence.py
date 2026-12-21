import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from ci_test_evidence import infrastructure, junit, newman, vitest


class CiTestEvidenceTest(unittest.TestCase):
    def setUp(self):
        files = tempfile.TemporaryDirectory()
        self.addCleanup(files.cleanup)
        self.directory = Path(files.name)

    def write_json(self, name, report):
        path = self.directory / name
        path.write_text(json.dumps(report))
        return path

    def test_junit_drops_properties_output_and_failure_messages(self):
        (self.directory / "TEST-Fixture.xml").write_text("""
            <testsuite><properties><property name="hidden" value="private-fixture"/></properties>
              <testcase name="checksAuthority" classname="Fixture">
                <failure message="private-fixture">private-fixture</failure>
              </testcase>
              <testcase name="contactsGitHub" classname="Fixture">
                <skipped message="System property [livingdocs.github.live] is absent"/>
              </testcase>
              <system-out>private-fixture</system-out>
            </testsuite>
        """)
        report = junit(self.directory)
        self.assertEqual(report["counts"], {"FAIL": 1, "SKIPPED": 1})
        self.assertIn("livingdocs.github.live", report["cases"][1]["reason"])
        self.assertNotIn("private-fixture", json.dumps(report))

    def test_vitest_keeps_compile_failure_and_drops_failure_body(self):
        source = self.write_json("vitest.json", {
            "testResults": [
                {"name": "/runner/src/Broken.test.ts", "status": "failed", "message": "private-fixture",
                 "assertionResults": []},
                {"name": "/runner/src/Healthy.test.ts", "status": "passed",
                 "assertionResults": [{"fullName": "pending check", "status": "pending"}]},
            ],
            "success": False,
        })
        report = vitest(source)
        self.assertFalse(report["success"])
        self.assertEqual(report["counts"], {"SKIPPED": 1})
        self.assertEqual(report["failedSuites"], ["Broken.test.ts"])
        self.assertNotIn("private-fixture", json.dumps(report))

    def test_newman_drops_request_response_and_assertion_payloads(self):
        stats = {name: {"total": 1, "pending": 0, "failed": 0} for name in
                 ("iterations", "items", "scripts", "prerequests", "requests", "tests", "assertions")}
        source = self.write_json("newman.json", {"run": {
            "stats": stats,
            "failures": [{"message": "private-fixture"}],
            "executions": [{
                "request": {"headers": ["private-fixture"]},
                "response": {"code": 401, "body": "private-fixture"},
                "assertions": [{"assertion": "private-fixture", "error": {"message": "private-fixture"}},
                               {"skipped": True}, {}],
            }],
        }})
        report = newman(source, "liv138")
        self.assertEqual(report["requests"], [
            {"ordinal": 1, "httpStatus": 401, "assertions": ["FAIL", "SKIPPED", "PASS"]},
        ])
        self.assertEqual(report["failures"], 1)
        self.assertIn("runExpired=false", report["conditionalSkips"][0]["flags"])
        self.assertNotIn("private-fixture", json.dumps(report))

    def test_infrastructure_drops_runtime_details_and_keeps_skip_scope(self):
        source = self.write_json("infra.json", {"results": [{
            "gateId": "INF-07", "status": "NOT RUN", "durationMs": 0, "detail": "private-fixture",
        }], "overall": "PASS", "summary": {"NOT RUN": 1}, "runtime": {"url": "private-fixture"}})
        report = infrastructure(source)
        self.assertEqual(report["gates"][0]["status"], "NOT RUN")
        self.assertIn("live model", report["gates"][0]["scope"])
        self.assertNotIn("private-fixture", json.dumps(report))
