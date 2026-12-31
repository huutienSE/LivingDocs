"""Run API-120's live folder against an operator-provided environment, without provisioning data."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--environment", type=Path, required=True,
                        help="Private Postman environment containing real credentials/resource references")
    parser.add_argument("--ca-file", type=Path, help="Trusted local CA PEM; certificate verification stays enabled")
    parser.add_argument("--output", type=Path, help="Write a sanitized summary; never includes requests/tokens/passwords")
    parser.add_argument("--folder", choices=["06 Live source validation", "07 Live Submit to Staff PASS"],
                        default="06 Live source validation")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    environment = args.environment.resolve(strict=True)
    document = json.loads(environment.read_text(encoding="utf-8-sig"))
    values = {entry["key"]: entry.get("value", "") for entry in document.get("values", [])
              if entry.get("enabled", True)}
    required = ("s01Url", "s04Url", "email", "password")
    if args.folder == "06 Live source validation":
        required += ("liveVersionId", "liveIfMatch", "liveKey", "liveEvidenceId", "liveStaleVersionId",
                     "liveStaleIfMatch", "liveStaleKey", "liveStaleEvidenceId")
    else:
        required += ("developerEmail", "developerPassword", "flowVersionId", "flowEvidenceId", "flowSubmitKey", "flowPassKey")
    if any(not isinstance(values.get(key), str) or not values[key].strip() for key in required):
        parser.error("Environment is missing required enabled credential/resource variables; see the LIV-118 report.")
    if args.folder == "06 Live source validation" and values["liveVersionId"] == values["liveStaleVersionId"]:
        parser.error("Current-source and stale-source versions must be distinct.")
    npx = shutil.which("npx.cmd") or shutil.which("npx")
    if not npx:
        parser.error("Node.js/npm with npx is required.")
    if args.output and args.output.resolve() == environment:
        parser.error("Summary output must not overwrite the private environment.")
    with tempfile.TemporaryDirectory(prefix="livingdocs-api120-newman-") as private:
        raw_report = Path(private) / "PRIVATE.json"
        command = [npx, "--yes", "newman@6.2.3", "run",
                   str(suite_file("review", "Review decisions")),
                   "--environment", str(environment), "--folder", args.folder,
                   "--timeout-request", "30000", "--timeout", "150000",
                   "--reporters", "json", "--reporter-json-export", str(raw_report)]
        if args.ca_file:
            command += ["--ssl-extra-ca-certs", str(args.ca_file.resolve(strict=True))]
        # Raw Newman output can contain substituted credentials. Capture it, never stream it into logs.
        process = subprocess.run(command, cwd=root, capture_output=True, timeout=180)
        if not raw_report.exists():
            raise SystemExit("Newman produced no JSON report; inspect local Node/network/CA configuration. Raw output withheld.")
        run = json.loads(raw_report.read_text(encoding="utf-8"))["run"]
        summary = {
            "scope": "Live API-120 folder using supplied real resources; no fixture provisioning or direct SQL",
            "folder": args.folder,
            "newmanVersion": "6.2.3",
            "requests": run["stats"]["requests"],
            "assertions": run["stats"]["assertions"],
            "failureCount": len(run["failures"]),
            "exitCode": process.returncode,
            "checks": [{"name": item["item"]["name"],
                        "status": item.get("response", {}).get("code"),
                        "assertions": [{"name": check.get("assertion"), "passed": not check.get("error")}
                                       for check in item.get("assertions", [])]}
                       for item in run["executions"]],
            "limits": ["Fresh Submit/PASS needs an unused Draft and keys for folder 07; use separate fresh data for a rerun.",
                       "PASS may be an exact replay if the provided idempotency key was already used in folder 06.",
                       "Fresh PASS requires an unconsumed STAFF_REVIEW version bound to current GitHub head.",
                       "Setup/API-047/producer, database readback and restart/outage require separate evidence."]
        }
        rendered = json.dumps(summary, ensure_ascii=False, indent=2)
        if args.output:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_text(rendered + "\n", encoding="utf-8")
        print(rendered)
        expected = 7 if args.folder == "07 Live Submit to Staff PASS" else 4
        complete = (len(run["executions"]) == expected and run["stats"]["assertions"]["total"] >= expected
                    and not run["stats"]["assertions"]["pending"])
        return process.returncode or (1 if run["failures"] or not complete else 0)


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (subprocess.TimeoutExpired, OSError, ValueError, KeyError):
        raise SystemExit("Live runner failed; verify private environment, Node and reachable services. Sensitive diagnostics withheld.")
