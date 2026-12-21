"""Write allowlisted CI results without captured output, payloads, URLs or credentials."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET


def write_report(output, suite, evidence):
    output.parent.mkdir(parents=True, exist_ok=True)
    metadata = {key: os.environ.get(key, "") for key in (
        "GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB", "GITHUB_EVENT_NAME",
    )}
    output.write_text(json.dumps({"execution": metadata, "suite": suite, **evidence}, indent=2) + "\n")


def case_report(cases):
    return {"total": len(cases), "counts": dict(Counter(case["status"] for case in cases)), "cases": cases}


def junit(source):
    cases = []
    for report in sorted(source.glob("TEST-*.xml")):
        for test in ET.parse(report).iter("testcase"):
            failure = next((status for status in ("failure", "error", "skipped") if test.find(status) is not None), None)
            item = {"test": f"{test.get('classname')}.{test.get('name')}",
                    "status": {"failure": "FAIL", "error": "ERROR", "skipped": "SKIPPED", None: "PASS"}[failure]}
            if failure == "skipped":
                message = test.find("skipped").get("message", "")
                if "livingdocs.github.live" in message:
                    item["reason"] = "Live GitHub opt-in property livingdocs.github.live is disabled"
                else:
                    item["reason"] = "JUnit reported a skip. Runner message omitted from artifact."
            cases.append(item)
    return case_report(cases)


def vitest(source):
    report = json.loads(source.read_text())
    cases = []
    root = Path(os.environ.get("GITHUB_WORKSPACE", Path.cwd()))
    failed_suites = []
    for suite in report["testResults"]:
        path = Path(suite["name"])
        try:
            path = path.relative_to(root)
        except ValueError:
            path = Path(path.name)
        if suite["status"] == "failed":
            failed_suites.append(str(path))
        for test in suite["assertionResults"]:
            status = test["status"]
            case = {"file": str(path), "test": test["fullName"],
                    "status": {"passed": "PASS", "failed": "FAIL", "pending": "SKIPPED",
                               "skipped": "SKIPPED", "todo": "NOT RUN"}.get(status, "UNKNOWN")}
            if case["status"] in ("SKIPPED", "NOT RUN"):
                case["reason"] = f"Vitest assertion status: {status}"
            cases.append(case)
    return {**case_report(cases), "success": report["success"], "failedSuites": failed_suites}


def newman(source, label):
    run = json.loads(source.read_text())["run"]
    stats = {name: {key: int(run["stats"][name].get(key, 0)) for key in ("total", "pending", "failed")}
             for name in ("iterations", "items", "scripts", "prerequests", "requests", "tests", "assertions")}
    requests = []
    for index, execution in enumerate(run["executions"], 1):
        response = execution.get("response") or {}
        requests.append({"ordinal": index, "httpStatus": response.get("code"),
                         "assertions": ["FAIL" if assertion.get("error") else
                                        "SKIPPED" if assertion.get("skipped") else "PASS"
                                        for assertion in execution.get("assertions", [])]})
    evidence = {"stats": stats, "requests": requests, "failures": len(run["failures"])}
    if label == "liv138":
        evidence["conditionalSkips"] = [
            {"reason": "Provisioned, revoked and expired scenarios disabled by CI fixture flags",
             "flags": ["runProvisioned=false", "runRevoked=false", "runExpired=false"]},
        ]
    return evidence


INFRASTRUCTURE_LIMITS = {
    "INF-03": "CI performs a broker round-trip without broker restart.",
    "INF-06": "CI profile excludes Ollama model provisioning.",
    "INF-07": "CI profile excludes live model inference.",
    "INF-09": "CI checks app-to-PostgreSQL connectivity. Ollama is excluded.",
    "INF-11": "The application business runtime regression runs in a separate acceptance phase.",
}


def infrastructure(source):
    report = json.loads(source.read_text())
    gates = []
    for gate in report["results"]:
        item = {key: gate[key] for key in ("gateId", "status", "durationMs")}
        if gate["gateId"] in INFRASTRUCTURE_LIMITS:
            item["scope"] = INFRASTRUCTURE_LIMITS[gate["gateId"]]
        gates.append(item)
    return {"overall": report["overall"], "counts": report["summary"], "gates": gates}


class EvidenceResult(unittest.TextTestResult):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.cases = []

    def addSuccess(self, test):
        super().addSuccess(test)
        self.cases.append({"test": test.id(), "status": "PASS"})

    def addFailure(self, test, err):
        super().addFailure(test, err)
        self.cases.append({"test": test.id(), "status": "FAIL"})

    def addError(self, test, err):
        super().addError(test, err)
        self.cases.append({"test": test.id(), "status": "ERROR"})

    def addSkip(self, test, reason):
        super().addSkip(test, reason)
        safe_reason = ("Requires isolated S05 PostgreSQL (S05_DISPOSABLE_PG_TEST=true)"
                       if reason == "requires isolated S05 PostgreSQL" else "unittest reported a skip")
        self.cases.append({"test": test.id(), "status": "SKIPPED", "reason": safe_reason})

    def addExpectedFailure(self, test, err):
        super().addExpectedFailure(test, err)
        self.cases.append({"test": test.id(), "status": "EXPECTED FAILURE"})

    def addUnexpectedSuccess(self, test):
        super().addUnexpectedSuccess(test)
        self.cases.append({"test": test.id(), "status": "UNEXPECTED SUCCESS"})

    def addSubTest(self, test, subtest, err):
        super().addSubTest(test, subtest, err)
        if err is not None:
            status = "FAIL" if issubclass(err[0], test.failureException) else "ERROR"
            self.cases.append({"test": test.id(), "status": status, "subtest": True})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", choices=("junit", "vitest", "python", "newman", "infrastructure"))
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--suite", required=True)
    parser.add_argument("--pattern", default="test*.py")
    args = parser.parse_args()

    if args.kind == "python":
        sys.path.insert(0, str(Path.cwd()))
        tests = unittest.defaultTestLoader.discover(str(args.source), pattern=args.pattern)
        result = unittest.TextTestRunner(verbosity=2, resultclass=EvidenceResult).run(tests)
        write_report(args.output, args.suite, {**case_report(result.cases), "total": result.testsRun})
        return 0 if result.wasSuccessful() and result.testsRun else 1
    if args.kind == "junit":
        evidence = junit(args.source)
        if not evidence["total"]:
            return 0
    elif not args.source.is_file() or args.source.stat().st_size == 0:
        return 0
    elif args.kind == "vitest":
        evidence = vitest(args.source)
    elif args.kind == "newman":
        evidence = newman(args.source, args.suite)
    else:
        evidence = infrastructure(args.source)
    write_report(args.output, args.suite, evidence)
    return 0


if __name__ == "__main__":
    sys.exit(main())
