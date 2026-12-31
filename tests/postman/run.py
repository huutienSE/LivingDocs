"""Export a single Postman function or run it against an isolated local fixture."""

import argparse
import json
from functools import cache
from collections import Counter
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory, mkdtemp
from urllib.parse import urlsplit

if __package__:
    from .fixtures import ai, flows, identity, provisioning
else:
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


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    subs = parser.add_subparsers(dest="command", required=True)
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
