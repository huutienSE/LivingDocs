"""Export a single Postman function or run it against an isolated local fixture."""

import argparse
import csv
import hashlib
import json
from functools import cache
from collections import Counter
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory, mkdtemp
from urllib.parse import parse_qsl, urlsplit
from uuid import uuid4

if __package__:
    from . import bva_report
    from .fixtures import ai, flows, identity, provisioning
else:
    import bva_report
    from fixtures import ai, flows, identity, provisioning

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MODULES = (
    "identity",
    "platform",
    "workspace",
    "repository",
    "authoring",
    "review",
    "approval",
    "ai",
    "flows",
    "monitoring",
)
IDENTITY = (
    "register",
    "login",
    "session",
    "access-context",
    "internal-authorization",
    "owner-reads",
    "onboarding",
)
PLATFORM = ("platform-admin", "provision-tenant", "provisioning-decisions", "platform-requests")
AI = {"context-index": ai.context_index, "execution": ai.execution, "controlled-draft": ai.controlled_draft}
LIVE = (*AI, "github-consent", "workspace-collections")
PROFILES = (*IDENTITY, *PLATFORM, *LIVE, "developer-document")
BOUNDARIES = {"Registration boundaries": "identity", "Approval queue boundaries": "approval"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    path = Path(path)
    require(not path.is_symlink() and path.is_file(), "Expected a regular file")
    return json.loads(path.read_text(encoding="utf-8-sig"))


def private_json(path, data):
    path = Path(path)
    require(
        not any(p.is_symlink() and p not in (Path("/var"), Path("/tmp")) for p in path.parents),
        "Symlinked parent directory",
    )
    flags = os.O_CREAT | os.O_EXCL | os.O_WRONLY | getattr(os, "O_NOFOLLOW", 0)
    with os.fdopen(os.open(path, flags, 0o600), "w", encoding="utf-8") as output:
        json.dump(data, output, ensure_ascii=False, indent=2)
        output.write("\n")
    return path


def module_path(module):
    require(module in MODULES, "Unknown module")
    return HERE / "collections" / f"{module}.postman_collection.json"


def select(items, name):
    matches = [i for i in items if i["name"] == name and "item" in i]
    require(len(matches) == 1 and matches[0]["item"], "Missing, empty or ambiguous folder")
    return matches[0]


def slug(function):
    return function.lower().replace(" ", "-")


def project(module, function, folder=None):
    """Undo only the module wrapper. Root scripts and defaults belong to this suite alone."""
    document = read(module_path(module))
    suite = select(document["item"], function)
    name, _, description = suite["description"].partition("\n\n")
    info = {"name": name, "schema": document["info"]["schema"]}
    if "id" in suite:
        info["_postman_id"] = suite["id"]
    if description:
        info["description"] = description
    result = {"info": info, "item": suite["item"]}
    for key in ("auth", "event"):
        if key in suite:
            result[key] = suite[key]
    prefix = slug(function) + "__"
    variables = [
        dict(v, key=v["key"].removeprefix(prefix))
        for v in document.get("variable", [])
        if v["key"].startswith(prefix)
    ]
    if variables:
        require(len({v["key"] for v in variables}) == len(variables), "Duplicate default")
        result["variable"] = variables
    prefix = function + " · "
    for child in result["item"]:
        if "item" in child:
            require(child["name"].startswith(prefix), "Foreign phase")
            child["name"] = child["name"].removeprefix(prefix)
    phase_names = [child["name"] for child in result["item"] if "item" in child]
    require(len(phase_names) == len(set(phase_names)), "Ambiguous phase names")
    if folder is not None:
        select(result["item"], folder)
    return result


def export(module, function, directory, folder=None):
    data = project(module, function, folder)
    return private_json(Path(directory) / f"{module}-{slug(function)}.postman_collection.json", data)


# Runner processes can reference the same file for hashing, selection and execution.
# Allocate it only on demand. No worktree output or filesystem changes during import.
@cache
def suite_file(module, function):
    import atexit

    directory = TemporaryDirectory(prefix="livingdocs-suite-")
    atexit.register(directory.cleanup)
    return export(module, function, Path(directory.name).resolve())


def environment(name, fields):
    values = []
    for key, value in fields.items():
        sensitive = re.search(r"password|secret|basic|jwt|token|assertion", key, re.I)
        values.append(
            {"key": key, "value": value, "enabled": True, "type": "secret" if sensitive else "default"}
        )
    return {"name": name, "values": values, "_postman_variable_scope": "environment"}


def prepare(profile, argv, allow_live=False):
    require(profile in PROFILES, "Unknown profile")
    require(profile not in LIVE or allow_live, "Explicit --allow-live is required for this profile")
    output = fixture = document = None
    if profile in AI and profile != "controlled-draft":
        require("--output" in argv, "Missing private output path")
        index = argv.index("--output") + 1
        require(index < len(argv), "Missing private output path")
        dest = Path(argv[index])
        require(
            not dest.exists()
            and not dest.is_symlink()
            and dest.parent.is_dir()
            and not dest.resolve().is_relative_to(ROOT),
            "Choose a new private path outside Git",
        )
    if profile in IDENTITY:
        values = identity.prepare(profile, argv)
    elif profile in PLATFORM:
        values = provisioning.platform(profile, argv)
    elif profile == "workspace-collections":
        values, fixture = provisioning.workspace_collections(argv)
    elif profile in AI:
        values, output = AI[profile](argv)
    elif profile == "github-consent":
        document = flows.github_consent(argv, ROOT)
    else:
        require(not argv, "Unexpected developer document arguments")
        document = flows.developer_document(project("authoring", "Developer document")["variable"])
    if document is None:
        document = environment(profile, values)
    if output is None:
        target = None
        if profile == "developer-document":
            target = ROOT / "backend/document-governance-service/target"
            require(not target.is_symlink(), "Unexpected target directory")
            target.mkdir(parents=True, exist_ok=True)
        output = (
            Path(mkdtemp(prefix="livingdocs-postman-", dir=target)).resolve()
            / "PRIVATE.postman_environment.json"
        )
    elif output.resolve().is_relative_to(ROOT):
        raise ValueError("Private output must be outside Git")
    if fixture is not None:
        private_json(output.parent / "PRIVATE.fixture.json", fixture)
    return private_json(output, document)


def boundary_rows(function, maximum=100):
    """Keep both middle integers. Deduplicate overlapping points without losing labels."""
    if function == "Registration boundaries":
        axes = [("ascii", 12, 64), ("utf8", 12, 72)]
    else:
        require(function == "Approval queue boundaries" and 1 <= maximum <= 2147483645, "Invalid BVA range")
        axes = [("size", 1, maximum)]
    rows = []
    for axis, low, high in axes:
        points = {}
        for label, center in (("min", low), ("max", high)):
            for delta in range(-2, 3):
                points.setdefault(center + delta, []).append(f"{label}{delta:+}" if delta else label)
        for value in sorted({(low + high) // 2, (low + high + 1) // 2}):
            points.setdefault(value, []).append("middle")
        for value, labels in sorted(points.items()):
            good = 200 if axis == "size" else 201
            rows.append(
                {
                    "caseId": f"{axis} {value} ({', '.join(labels)})",
                    "axis": axis,
                    "value": value,
                    "expected": good if low <= value <= high else 400,
                }
            )
    return rows


def requests(items):
    for item in items:
        if "item" in item:
            yield from requests(item["item"])
        else:
            yield item["request"]


def request_names(items):
    names = Counter()
    for item in items:
        if "item" in item:
            names.update(request_names(item["item"]))
        else:
            names[item["name"]] += 1
    return names


def fixture_values(path):
    document = read(path)
    if os.name != "nt":
        require(not (path.stat().st_mode & 0o077), "Expected an owner-only environment")
    active = [v for v in document["values"] if v.get("enabled", True)]
    values = {v["key"]: v["value"] for v in active}
    require(len(values) == len(active), "Duplicate fixture variable")
    return values


def check_fixture(suite, folder, values, function):
    # The shared Compose ports are reserved. Never infer a fixture from a collection default.
    items = suite["item"] if folder is None else select(suite["item"], folder)["item"]
    origins = set()
    for request in requests(items):
        url = request["url"]
        raw = url if isinstance(url, str) else url["raw"]
        match = re.match(r"^\{\{(\w+)\}\}/", raw)
        require(match, "Unexpected request target")
        origins.add(match[1])
    if function in ("Execution", "Context index"):
        origins.add("s01BaseUrl")
    for key in values:
        if re.search(r"(?:url|base|origin)$", key, re.I) and values[key]:
            origins.add(key)
    for key in origins:
        origin = urlsplit(values.get(key, ""))
        require(
            origin.scheme in ("http", "https")
            and origin.hostname in ("localhost", "127.0.0.1", "::1")
            and not (origin.username or origin.password or origin.path or origin.query or origin.fragment)
            and origin.port
            and origin.port >= 1024
            and origin.port not in (3000, 5432, 6379, 8000, 8080, 8081, 8082, 8083, 8084, 8090, 9092, 11434),
            "Missing or unsafe isolated origin",
        )
    if function in ("Onboarding and source access", "GitHub consent"):
        require(values.get("installationId"), "Missing installation fixture")
        if function == "Onboarding and source access":
            require(values.get("githubRepositoryId"), "Missing repository fixture")
    if function == "Approval queue boundaries":
        for key in ("managerToken", "olderVersionId", "newerVersionId", "repositoryFreeVersionId"):
            require(values.get(key), "Incomplete Manager queue fixture")


def execute(module, function, folder, path, maximum, newman):
    suite = project(module, function, folder)
    values = fixture_values(path)
    check_fixture(suite, folder, values, function)
    with TemporaryDirectory(prefix="livingdocs-newman-") as directory:
        root = Path(directory).resolve()
        report = root / "result.json"
        source = export(module, function, root, folder)
        cmd = [
            newman,
            "run",
            str(source),
            "-e",
            str(path),
            "--ignore-redirects",
            "--reporters",
            "json",
            "--reporter-json-export",
            str(report),
        ]
        if folder is not None:
            cmd.extend(["--folder", folder])
        rows = None
        if function in BOUNDARIES:
            rows = boundary_rows(function, maximum)
            cmd.extend(["-d", str(private_json(root / "cases.json", rows))])
        process = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=900)
        if not report.is_file():
            return process.returncode or 1, {"status": "FAIL", "reason": "missing Newman report"}
        run = read(report)["run"]
        stats = run["stats"]
        total = stats["requests"]["total"]
        assertions = stats["assertions"]["total"]
        skipped = sum(bool(a.get("skipped")) for x in run["executions"] for a in x.get("assertions", []))
        failed = (
            not total
            or not assertions
            or run["failures"]
            or stats["requests"]["failed"]
            or stats["assertions"]["failed"]
            or (rows and total != len(rows))
        )
        if rows:
            expected_labels = {row["caseId"] for row in rows}
            actual_labels = {
                a["assertion"]
                for x in run["executions"]
                for a in x.get("assertions", [])
                if not a.get("skipped") and not a.get("error")
            }
            failed = failed or not expected_labels.issubset(actual_labels)
        # skipRequest can omit an entire item without producing a skipped assertion.
        # Repeated polls cannot compensate for missing, distinct request names.
        items = suite["item"] if folder is None else select(suite["item"], folder)["item"]
        expected_names = request_names(items)
        executed_names = Counter(e.get("item", {}).get("name") for e in run["executions"])
        missing = sum((expected_names - executed_names).values())
        code = process.returncode or (1 if failed else 0)
        return code, {
            "status": "FAIL" if code else "PARTIAL" if missing else "SKIPPED" if skipped else "PASS",
            "missingRequests": missing,
            "requests": total,
            "assertions": assertions,
            "skipped": skipped,
        }


# These existing runners coordinate their own disposable state, actors and outages.
RUNNERS = {
    "submit": ("submit_integration", "--gateway-newman"),
    "queue": ("review_queue_integration",),
    "context": ("review_context_integration",),
    "history": ("review_history",),
    "comments": ("review_comments_read",),
    "feedback": ("review_comments_create",),
    "correction": ("review_minor_edit",),
    "approval": ("approval_read_integration", "--newman"),
}


def run_steps(args):
    if args.command == "test":
        steps = [
            dict(module=args.module, function=args.function, folder=args.folder, environment=args.environment)
        ]
    elif args.plan:
        steps = read(args.plan)
    elif args.dry_run:
        steps = [{"runner": key} for key in RUNNERS]
    else:
        raise ValueError("An explicit isolated fixture plan is required")
    require(isinstance(steps, list) and steps, "Empty selection")
    require(0 < args.max_page_size <= 2147483645, "Invalid pagination configuration")
    require(args.dry_run or args.isolated, "An isolated fixture is required")
    # Resolve all selections before the first request. Never fall back to a whole collection.
    for step in steps:
        require(isinstance(step, dict), "Invalid step")
        if "runner" in step:
            require(set(step) == {"runner"} and step["runner"] in RUNNERS, "Unknown integration runner")
            if not args.dry_run:
                require(
                    args.newman_cli and args.newman_cli.is_file(), "Missing Newman CLI for fixture runner"
                )
        else:
            require(set(step) <= {"module", "function", "folder", "environment"}, "Unknown step option")
            function, folder = step["function"], step.get("folder")
            suite = project(step["module"], function, folder)
            if not args.dry_run:
                require(step.get("environment"), "Each step needs a private environment")
                check_fixture(suite, folder, fixture_values(Path(step["environment"])), function)
    status = 0
    for step in steps:
        label = step.get("runner") or step["function"]
        if args.dry_run or status:
            summary = {"status": "NOT RUN"}
        elif "runner" in step:
            script, *flags = RUNNERS[label]
            target = ROOT / "tests/acceptance/documents" / (script + ".py")
            with TemporaryDirectory(prefix="livingdocs-acceptance-") as directory:
                output = Path(directory) / "evidence.json"
                result = subprocess.run(
                    [
                        sys.executable,
                        "-B",
                        str(target),
                        *flags,
                        "--newman-cli",
                        str(args.newman_cli.resolve()),
                        "--output",
                        str(output),
                    ],
                    cwd=ROOT,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=1800,
                )
                status = result.returncode or int(
                    not output.is_file() or read(output).get("result") != "PASS"
                )
            summary = {"status": "FAIL" if status else "PASS"}
        else:
            status, summary = execute(
                step["module"],
                label,
                step.get("folder"),
                Path(step["environment"]),
                args.max_page_size,
                args.newman,
            )
            if summary["status"] in ("SKIPPED", "PARTIAL"):
                status = 2
        print(json.dumps({"suite": label, **summary}), flush=True)
    if args.command == "acceptance":
        # Never turn a selection of HTTP checks into an end-to-end release verdict.
        for checkpoint in (
            "GF1 browser, actors and publish",
            "GF2 webhook, Qwen, publish and matching drift",
        ):
            print(json.dumps({"checkpoint": checkpoint, "status": "NOT RUN" if args.dry_run else "BLOCKED"}))
        if not args.dry_run:
            return status or 2
    return status


# Static cases stay separate from MODULES and the legacy iteration-data runner.
BVA_FILE = HERE / "collections/boundary-value-analysis.postman_collection.json"
BVA_MATRIX = HERE.parent / "design/bva-test-matrix.csv"
BVA_SCRIPT_SHA256 = "d84b81ebac7e47adb35d430970e7bdf15628267ffc9f5436705b47bfef6b5303"


def bva_refs(group):
    """Read the pinned JSON literal from both folder hooks without evaluating JavaScript."""
    tables = []
    for hook in group["event"]:
        lines = hook["script"]["exec"]
        require(lines[0] == "const bvaRefs = {", "Missing case references")
        tables.append(json.loads("{" + "\n".join(lines[1:lines.index("};")]) + "}"))
    require(len(tables) == 2 and tables[0] == tables[1], "Mismatched case references")
    return tables[0]


def bva_index(suite):
    """Validate every folder once before selecting any requests for execution."""
    require(set(suite) == {"info", "item", "auth"} and suite["auth"] == {"type": "noauth"},
            "Unexpected collection options")
    scripts = json.dumps([g.get("event") for g in suite["item"]], sort_keys=True).encode()
    require(hashlib.sha256(scripts).hexdigest() == BVA_SCRIPT_SHA256, "Unreviewed scripts")
    index = {}
    for folder in suite["item"]:
        require(set(folder) == {"name", "description", "item", "event"}, "Unexpected folder options")
        refs = bva_refs(folder)
        require(list(refs) == [i["name"].split()[0] for i in folder["item"]], "Folder order drift")
        for item in folder["item"]:
            case = item["name"].split()[0]
            require(case not in index and refs[case]["op"] == folder["name"].split()[0], "Case scope drift")
            index[case] = (refs[case], item, folder["event"])
    return index


def bva_selection(row, index):
    """Check the selected request against its design row and the immutable folder reference."""
    case = row["Case ID"]
    require(case in index, "Incomplete case")
    ref, item, events = index[case]
    req = item["request"]
    method = row["Method"]
    require(method in ("GET", "POST") and req["method"] == ref["method"] == method, "Unexpected method")
    require(set(item) == {"name", "request", "protocolProfileBehavior"}, "Unsafe item")
    require(item["protocolProfileBehavior"] == {"followRedirects": False}, "Redirects forbidden")
    require(set(req) == {"url", "method", "header", "description"} | ({"body"} if method == "POST" else set()),
            "Unexpected request options")
    path = row["Full request or query"] if method == "GET" else row["Path"]
    path = re.sub(r"{(\w+)}", r"{{\1}}", path)
    head, _, query = path.partition("?")
    url = {"raw": "{{bvaOrigin}}" + path, "host": ["{{bvaOrigin}}"], "path": head[1:].split("/")}
    if query:
        url["query"] = [dict(key=k, value=v) for k, v in parse_qsl(query)]
    require(req["url"] == url and ref["path"] == path and head.startswith("/api/v1/"), "Target changed")
    headers = []
    if row["Operation"] != "API-001":
        headers.append(dict(key="Authorization", value="Bearer {{" + ref["token"] + "}}"))
    if row["Operation"] == "API-100":
        headers.append(dict(key="Idempotency-Key", value="{{bvaTrialKey}}"))
    if method == "POST":
        headers.append(dict(key="Content-Type", value="application/json"))
        require(req["body"]["mode"] == "raw", "Only literal JSON is allowed")
        expected = json.loads(row["Full request or query"])
        if row["Operation"] == "API-001":
            require(expected["email"] == "bva-identity@example.test", "Email control changed")
            expected["email"] = "{{bvaTrialEmail}}"
        if row["Operation"] == "API-139" and row["Changed field"] != "name":
            require(expected["name"] == "T" * 128, "Template control changed")
            expected["name"] = "{{bvaTrialName}}"
        require(json.loads(req["body"]["raw"]) == expected, "Body changed")
    require(ref["control"] == "TC-" + row["Nominal ID"] and ref["ordinal"] == int(row["Order"]),
            "Control drift")
    require(req["header"] == headers and req.get("body", {}).get("raw", "") == ref["raw"], "Input drift")
    require(item["name"] == ref["name"] and item["name"].endswith(" | " + row["All target tags"]),
            "Incorrect tags")
    for key, column in (("op", "Operation"), ("actor", "Actor"), ("status", "Expected HTTP"),
                        ("code", "Expected code"), ("input", "Before send"), ("result", "After response")):
        require(str(ref[key]) == row[column], "Oracle drift")
    return item, events


def check_bva_fixture(row, values, allow_write):
    require(values.get("bvaIsolated") == "true" and values.get("bvaCase") == row["Case ID"], "Case mismatch")
    require(values.get("bvaOperation") == row["Operation"] and values.get("bvaActor") == row["Actor"],
            "Wrong fixture")
    require(values.get("bvaProfile") == row["Profile"] == "core-default-100", "Wrong profile")
    require(re.fullmatch(r"http://127\.0\.0\.1:5[0-9]{4}", values.get("bvaOrigin", "")), "Unsafe origin")
    require(re.fullmatch("[a-f0-9]{40}", values.get("bvaSha", "")), "Missing candidate")
    require(re.fullmatch("[a-f0-9]{32}", values.get("bvaFixture", "")), "Missing fixture fingerprint")
    keys = {"bvaCase", "bvaActor", "bvaOperation", "bvaOrigin", "bvaProfile", "bvaSha", "bvaFixture", "bvaIsolated"}
    if row["Operation"] != "API-001":
        keys.add("bvaToken")
        require(re.fullmatch(r"[\w-]+\.[\w-]+\.[\w-]+", values.get("bvaToken", ""), re.ASCII), "Need actor")
    for key in re.findall(r"{(\w+Id)}", row["Path"] + row["Full request or query"]):
        keys.add(key)
        require(re.fullmatch("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}", values.get(key, "")), "Invalid ID")
    if row["Method"] == "POST":
        keys.add("bvaFreshWrite")
        require(allow_write and values.get("bvaFreshWrite") == row["Case ID"], "Writes disabled")
    else:
        keys.add("bvaOrderedIds")
        ids = json.loads(values["bvaOrderedIds"])
        minimum = 103 if row["Operation"] in ("API-079", "API-122") else 1
        require(isinstance(ids, list) and len(ids) >= minimum and len(set(ids)) == len(ids)
                and all(re.fullmatch(r"[\w:-]{1,128}", i, re.ASCII) for i in ids), "Incomplete scope oracle")
    require(set(values) == keys, "Unexpected environment override")


# Use Newman's Node API so raw bodies, credentials and redirects never enter report files.
BVA_NEWMAN = """
const {collection, environment} = JSON.parse(require('fs').readFileSync(0, 'utf8'));
const newman = require(process.argv[1]);
newman.run({collection, environment, ignoreRedirects:true, timeout:600000, timeoutRequest:30000,
            insecure:false, reporters:[], silent:true}, (error, summary) => {
    if (error || !summary) process.exit(2);
    const run = summary.run;
    const attempts = run.executions.map(e => ({
        name:e.item.name, status:e.response && e.response.code,
        assertions:(e.assertions || []).map(a => [a.assertion, a.skipped ? 'SKIPPED' : a.error ? 'FAIL' : 'PASS'])
    }));
    process.stdout.write(JSON.stringify({attempts, failures:run.failures.length, requests:run.stats.requests.total}));
});
"""


def bva_outcome(row, report):
    attempts = report["attempts"]
    keys = [row["Before send"], row["After response"]]
    results = {k: "NOT RUN" for k in keys}
    status, actual = "BLOCKED", None
    if len(attempts) == report["requests"] == 1:
        attempt = attempts[0]
        checks = attempt["assertions"]
        if attempt["name"].split()[0] == row["Case ID"] and [k for k, _ in checks] == keys:
            actual = attempt.get("status")
            for key, outcome in checks:
                require(outcome in ("PASS", "FAIL", "SKIPPED"), "Unexpected outcome")
                results[key] = outcome
            if actual and "SKIPPED" not in results.values() and results[keys[0]] == "PASS":
                status = "FAIL"
                if not report["failures"] and actual == int(row["Expected HTTP"]) and results[keys[1]] == "PASS":
                    status = "PASS"
    # A generic failure can mask the target. Only an exact match earns automatic credit.
    tags = row["All target tags"].split() if status == "PASS" else []
    return dict(status=status, assertions=results, http=actual, passedTags=tags)


BVA_ENV = HERE / "environments/core-bva.postman_environment.json"


def group_issues(values, ref, allow_write):
    """Return field names only. A bad actor/fixture blocks its own operation."""
    bad = []
    for key, pattern in (("bvaOrigin", r"http://127\.0\.0\.1:5[0-9]{4}"), ("bvaIsolated", "true"),
                         ("bvaSha", "[a-f0-9]{40}"), ("bvaFixture", "[a-f0-9]{32}"),
                         ("bvaProfile", "core-default-100"), ("bvaMode", "READ|REGRESSION")):
        if not re.fullmatch(pattern, values.get(key, "")):
            bad.append(key)
    if ref["token"] and not re.fullmatch(r"[\w-]+\.[\w-]+\.[\w-]+", values.get(ref["token"], ""), re.ASCII):
        bad.append(ref["token"])
    for key in set(re.findall(r"{{(\w+Id)}}", ref["path"] + ref["raw"])):
        if not re.fullmatch("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}", values.get(key, "")):
            bad.append(key)
    if ref["method"] == "POST":
        if not allow_write or values.get("bvaMode") != "REGRESSION":
            bad.append("writes disabled")
        if values.get("bvaWriteConsent") != "DISPOSABLE_ONLY":
            bad.append("bvaWriteConsent")
        if not re.fullmatch("[a-f0-9]{8}", values.get("bvaRunKey", "")):
            bad.append("bvaRunKey")
    else:
        key = "ids_" + ref["op"]
        try:
            ids = json.loads(values.get(key, "[]"))
            minimum = 103 if ref["op"] in ("API-079", "API-122") else 1
            if not (isinstance(ids, list) and len(ids) >= minimum and len(set(ids)) == len(ids)
                    and all(re.fullmatch(r"[\w:-]{1,128}", i, re.ASCII) for i in ids)):
                bad.append(key)
        except (ValueError, TypeError):
            bad.append(key)
    return sorted(bad)


def bva_groups(args, rows, suite, previous, single):
    index = bva_index(suite)
    require(len(index) == len(rows) and index.keys() == {row["Case ID"] for row in rows},
            "Case inventory drift")
    selected = {row["Case ID"] for row in rows if args.all or
                args.reads and row["Method"] == "GET" or row["Case ID"] == args.case or
                row["Operation"] == args.operation}
    if previous is not None:
        selected = {r["case"] for r in previous["cases"] if r["status"] in ("FAIL", "BLOCKED", "SKIPPED")}
    require(selected and selected <= {r["Case ID"] for r in rows}, "No matching cases")
    if not single:
        selected.update({"TC-" + r["Nominal ID"] for r in rows if r["Case ID"] in selected})
    groups = {}
    for row in sorted(rows, key=lambda r: r["Method"] != "GET"):
        case = row["Case ID"]
        if case in selected:
            item, events = bva_selection(row, index)
            op = row["Operation"]
            # A CLI batch runs one folder as a standalone collection, preserving its two hooks.
            group, cases = groups.setdefault(op, (dict(info=suite["info"], auth=suite["auth"],
                                                      event=events, item=[]), []))
            require(group["event"] is events, "Operation split across folders")
            cases.append(row)
            group["item"].append(item)
    require(sum(len(cases) for _, cases in groups.values()) == len(selected), "Incomplete selection")
    return groups


def newman_batch(suite, values, binary):
    executable = shutil.which(binary)
    require(executable, "Install Newman")
    package = Path(executable).resolve().parents[1]
    require(read(package / "package.json")["name"] == "newman", "Expected npm Newman")
    payload = dict(collection=suite, environment=environment("BVA", values))
    proc = subprocess.run(
        ["node", "-e", BVA_NEWMAN, str(package)], input=json.dumps(payload), capture_output=True,
        text=True, timeout=615, check=True, env={"PATH": os.environ["PATH"], "NO_PROXY": "127.0.0.1"},
    )
    return json.loads(proc.stdout)


def evaluate_batch(suite, rows, values, run):
    """Reconcile by case, never by position or by Newman's aggregate exit code."""
    names = {item["name"] for item in suite["item"]}
    attempts = {}
    for item in run["attempts"]:
        name = item["name"]
        require(name in names and name not in attempts, "Unexpected or repeated case")
        attempts[name] = item
    require(len(attempts) == run["requests"], "Incomplete execution evidence")
    results = {}
    stamp = [values.get("bvaMode", "SINGLE"), values["bvaSha"], values["bvaFixture"],
             values["bvaRunKey"] if values.get("bvaMode") == "REGRESSION" else "-"]
    for row, item in zip(rows, suite["item"], strict=True):
        tc = row["Case ID"]
        control = "TC-" + row["Nominal ID"]
        trial = attempts.get(item["name"])
        if stamp[0] != "SINGLE" and tc != control and results[control]["status"] != "PASS":
            results[tc] = dict(status="BLOCKED", reason="Control did not pass")
            continue
        if not trial:
            results[tc] = dict(status="BLOCKED", reason="No execution receipt")
            continue
        checks = trial["assertions"]
        if not checks or checks[-1] != ["|".join(["BVA", tc, *stamp]), "PASS"]:
            results[tc] = dict(status="BLOCKED", reason="Missing or mismatched receipt")
            continue
        filtered = dict(trial, assertions=checks[:-1])
        result = bva_outcome(row, dict(requests=1, attempts=[filtered], failures=0))
        if result["status"] == "BLOCKED":
            result["reason"] = "Missing, skipped or invalid assertion"
        if result["status"] == "FAIL":
            result["reason"] = "HTTP or response assertion mismatch"
        results[tc] = result
    if run["failures"] and all(r["status"] == "PASS" for r in results.values()):
        raise ValueError("Unattributed Newman error")
    return results


def desktop_batch(exported):
    """Only accept single-iteration Desktop Runner exports with explicit assertion booleans."""
    require(exported.get("count", 1) == 1 and isinstance(exported.get("results"), list), "One iteration only")
    attempts = {}
    for item in exported["results"]:
        name = item["name"]
        require(name not in attempts, "Duplicate result")
        tests = item.get("tests") or {}
        history = item.get("allTests") or []
        require(len(history) <= 1 and isinstance(tests, dict), "Unsupported report layout")
        if history:
            require(not tests or tests == history[0], "Ambiguous test outcomes")
            tests = history[0]
        require(isinstance(tests, dict) and all(type(v) is bool for v in tests.values()), "Expected booleans")
        code = (item.get("responseCode") or {}).get("code")
        require(code is None or type(code) is int and 100 <= code <= 599, "Invalid response code")
        checks = [[key, "PASS" if passed else "FAIL"] for key, passed in tests.items()]
        checks.sort(key=lambda c: 2 if c[0].startswith("BVA|") else int(c[0].endswith("-RESULT")))
        attempts[name] = dict(name=name, status=code, assertions=checks)
    return attempts


def run_bva(args):
    if args.init_env:
        require(not args.init_env.resolve().is_relative_to(ROOT), "Private destination required")
        template = read(BVA_ENV)
        next(v for v in template["values"] if v["key"] == "bvaRunKey")["value"] = uuid4().hex[:8]
        print(private_json(args.init_env, template))
        return 0
    with BVA_MATRIX.open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    suite = read(BVA_FILE)
    previous = read(args.retest) if args.retest else None
    if args.retest:
        require(isinstance(previous, dict) and previous, "Invalid prior report")
        bva_report.validate_previous(previous, rows)
    values = {}
    if args.environment:
        require(not args.environment.resolve().is_relative_to(ROOT), "Private environment only")
        values = fixture_values(args.environment)
        require(all(isinstance(value, str) for value in values.values()), "Use environment strings")
    single = bool(args.case and not values.get("bvaMode"))
    if single and not args.dry_run:
        require(not args.import_results, "Use a shared environment for Desktop imports")
    elif values:
        require(values.keys() <= {v["key"] for v in read(BVA_ENV)["values"]}, "Unexpected variable")
    groups = bva_groups(args, rows, suite, previous, single)
    selected = [row for _, group in groups.values() for row in group]
    desktop = None
    if args.import_results:
        require(not args.check and not args.dry_run, "Choose import or validation")
        desktop = desktop_batch(read(args.import_results))
        require(desktop.keys() <= {i["name"] for group, _ in groups.values() for i in group["item"]},
                "Mismatched Desktop report")
    require(args.dry_run or args.environment and (args.check or args.isolated or desktop is not None),
            "Need an isolated fixture")
    require(not (args.dry_run and args.check), "Choose one validation mode")
    if args.report:
        require(not args.report.resolve().is_relative_to(ROOT), "External report directory required")
        if not args.check:
            args.report.mkdir(mode=0o700, parents=True, exist_ok=True)
            require(args.report.is_dir() and os.access(args.report, os.W_OK), "Unwritable report directory")
    if previous and not args.dry_run:
        require(previous["mode"] == values.get("bvaMode", "SINGLE"), "Do not mix modes on retest")
        if previous["mode"] == "REGRESSION" and any(r["Method"] == "POST" for r in selected):
            require(previous.get("writeKey") != values.get("bvaRunKey"), "Use a new regression run key")
    results, issues = {}, {}
    for op, (group, cases) in groups.items():
        if args.dry_run:
            continue
        ref = bva_refs(group)[cases[0]["Case ID"]]
        if single:
            check_bva_fixture(cases[0], values, args.allow_write)
            bad = []
        else:
            bad = group_issues(values, ref, args.allow_write or desktop is not None)
        if bad:
            issues[op] = bad
            status = "SKIPPED" if "writes disabled" in bad else "BLOCKED"
            for row in cases:
                results[row["Case ID"]] = dict(status=status, reason=", ".join(bad))
            continue
        if args.check:
            continue
        try:
            if desktop is not None:
                items = [desktop[i["name"]] for i in group["item"] if i["name"] in desktop]
                raw = dict(requests=len(items), attempts=items, failures=0)
            else:
                raw = newman_batch(group, values, args.newman)
            results.update(evaluate_batch(group, cases, values, raw))
        except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
            for row in cases:
                results[row["Case ID"]] = dict(status="BLOCKED", reason="Runner or evidence error")
    if args.check:
        print(json.dumps(dict(selected=len(selected), ready=not issues, missing=issues), indent=2))
        return 2 if issues else 0
    source = "DESIGN" if args.dry_run else "DESKTOP" if desktop is not None else "NEWMAN"
    report = bva_report.build(selected, results, values, source, previous, BVA_MATRIX)
    summary = dict(run=report["run"], selected=len(selected), source=source, totals=report["totals"])
    if args.report:
        summary["report"] = str(bva_report.save(report, args.report))
    if len(selected) == 1:
        summary.update(report["cases"][0])
    elif not args.report and not args.dry_run:
        summary["cases"] = report["cases"]
    print(json.dumps(summary))
    return 0 if args.dry_run or report["totals"]["PASS"] == len(selected) else 2


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    subs = parser.add_subparsers(dest="command", required=True)
    bva = subs.add_parser("bva", allow_abbrev=False, help="Run Core boundary cases")
    scope = bva.add_mutually_exclusive_group(required=True)
    scope.add_argument("--case")
    scope.add_argument("--all", action="store_true")
    scope.add_argument("--reads", action="store_true")
    scope.add_argument("--operation", "--folder")
    scope.add_argument("--retest", type=Path, help="Prior report.json")
    scope.add_argument("--init-env", type=Path, help="Create a new private batch environment")
    bva.add_argument("--report", type=Path, help="External parent for a new run directory")
    bva.add_argument("--import-results", type=Path, help="Offline Postman Desktop results")
    bva.add_argument("--check", action="store_true", help="Inspect environment without sending HTTP")
    bva.add_argument("--environment", type=Path)
    bva.add_argument("--newman", default="newman")
    bva.add_argument("--dry-run", action="store_true")
    bva.add_argument("--isolated", action="store_true")
    bva.add_argument("--allow-write", action="store_true")
    prep = subs.add_parser("prepare", allow_abbrev=False)
    prep.add_argument("--profile", required=True, choices=PROFILES)
    prep.add_argument(
        "--allow-live", action="store_true", help="Permit this profile's live reads or authentication"
    )
    for name in ("export", "test", "regression", "acceptance"):
        sub = subs.add_parser(name, allow_abbrev=False)
        if name in ("test", "export"):
            sub.add_argument("--module", choices=MODULES, required=True)
            sub.add_argument("--function", required=True)
            sub.add_argument("--folder")
        else:
            sub.add_argument("--plan", type=Path)
        if name == "export":
            continue
        if name == "test":
            sub.add_argument("--environment", type=Path)
        sub.add_argument("--newman", default="newman", help="Installed Newman executable")
        sub.add_argument("--newman-cli", type=Path, help="Newman JS entry for integration runners")
        sub.add_argument("--dry-run", action="store_true")
        sub.add_argument("--isolated", action="store_true", help="Confirm disposable test fixtures only")
        sub.add_argument("--max-page-size", type=int, default=100)
    args, extra = parser.parse_known_args(argv)
    if args.command == "prepare":
        print(prepare(args.profile, extra, args.allow_live))
        return 0
    require(not extra, "Unknown arguments")
    if args.command == "bva":
        return run_bva(args)
    if args.command == "export":
        project(args.module, args.function, args.folder)
        print(
            export(
                args.module, args.function, Path(mkdtemp(prefix="livingdocs-export-")).resolve(), args.folder
            )
        )
        return 0
    return run_steps(args)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except subprocess.TimeoutExpired:
        sys.exit("FAIL: runner timed out")
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError):
        # Path, URL, SQL and response errors may carry sensitive input.
        sys.exit("BLOCKED: invalid selection, unavailable fixture or failed runner (details withheld)")
