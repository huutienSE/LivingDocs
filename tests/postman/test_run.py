"""Deterministic tests. No HTTP, database, container, or credential dependencies."""

import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

if __package__:
    from . import run
else:
    import run

POSTMAN = Path(__file__).resolve().parent
SENSITIVE = {"developerJwt", "outOfScopeDeveloperJwt", "s04WorkloadSecret"}


class OfflineTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.enterContext(
            patch.dict(os.environ, {"PATH": os.environ["PATH"], "TMPDIR": str(self.root)}, clear=True)
        )
        self.enterContext(patch("tempfile.tempdir", str(self.root)))
        self.enterContext(patch.object(run, "ROOT", self.root / "project"))
        self.enterContext(patch("socket.socket.connect", side_effect=AssertionError("network forbidden")))

    def values(self, profile, *argv, live=False):
        path = run.prepare(profile, list(argv), live)
        if os.name != "nt":
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)
            self.assertEqual(stat.S_IMODE(path.parent.stat().st_mode), 0o700)
        return run.fixture_values(path)


class SetupDeveloperEnvironmentTest(OfflineTest):
    def setUp(self):
        super().setUp()
        self.postman = self.root / "tests/postman"
        shutil.copytree(POSTMAN, self.postman, ignore=shutil.ignore_patterns("__pycache__"))
        self.suite = run.project("authoring", "Developer document")

    def run_script(self, **inputs):
        return subprocess.run(
            [
                sys.executable,
                "-B",
                str(self.postman / "run.py"),
                "prepare",
                "--profile",
                "developer-document",
            ],
            cwd=self.root,
            env={**os.environ, **inputs},
            text=True,
            capture_output=True,
            timeout=10,
        )

    def generated_file(self, result):
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(result.stdout.splitlines()), 1)
        path = Path(result.stdout.strip())
        self.assertTrue(path.is_relative_to(self.root / "backend/document-governance-service/target"))
        return path

    def test_template_matches_collection_defaults_and_keeps_credentials_blank(self):
        result = self.run_script(LIV164_DEVELOPER_JWT="fake-jwt", LIV164_S04_WORKLOAD_SECRET="fake-secret")
        path = self.generated_file(result)
        if os.name != "nt":
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)
        environment = json.loads(path.read_text(encoding="utf-8"))
        collection = self.suite
        actual = {item["key"]: item["value"] for item in environment["values"]}
        self.assertEqual(
            actual,
            {
                item["key"]: "" if item["key"] in SENSITIVE else item["value"]
                for item in collection["variable"]
            },
        )
        self.assertEqual(environment["_postman_variable_scope"], "environment")
        self.assertEqual(
            {item["key"] for item in environment["values"] if item["type"] == "secret"}, SENSITIVE
        )
        self.assertNotIn("fake-jwt", result.stdout)
        self.assertNotIn("fake-secret", result.stdout)

    def test_prefills_urls_and_scope_in_a_new_file_each_run(self):
        uuid = "12345678-ABCD-4567-8ABC-123456789ABC"
        inputs = {
            "LIV164_S01_BASE_URL": "http://127.0.0.1:18481/",
            "LIV164_S02_BASE_URL": "http://127.0.0.1:18482/",
            "LIV164_GATEWAY_BASE_URL": "http://127.0.0.1:18480/",
            "LIV164_TENANT_ID": uuid,
            "LIV164_WORKSPACE_ID": uuid,
            "LIV164_REPOSITORY_CONNECTION_ID": uuid,
            "LIV164_COLLECTION_ID": uuid,
        }
        first = self.generated_file(self.run_script(**inputs))
        second = self.generated_file(self.run_script(**inputs))
        self.assertNotEqual(first, second)
        values = {
            item["key"]: item["value"] for item in json.loads(second.read_text(encoding="utf-8"))["values"]
        }
        self.assertEqual(
            [values[key] for key in ("s01Base", "s02Base", "s04Base")],
            ["http://127.0.0.1:18481", "http://127.0.0.1:18482", "http://127.0.0.1:18480"],
        )
        for key in ("tenantId", "workspaceId", "repositoryConnectionId", "collectionId"):
            self.assertEqual(values[key], uuid.lower())

    def test_invalid_uuid_fails_without_generating_an_environment(self):
        result = self.run_script(LIV164_COLLECTION_ID="bad-uuid")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("LIV164_COLLECTION_ID must contain a valid UUID.", result.stderr)
        self.assertFalse(list(self.root.glob("backend/**/PRIVATE.postman_environment.json")))


class ProfilesTest(OfflineTest):
    def test_prepare_baseline(self):
        self.assertEqual(len(run.PROFILES), 17)
        for name in ("register", "login", "access-context", "session", "platform-requests"):
            with self.subTest(profile=name):
                first = self.values(name)
                second = self.values(name)
                self.assertTrue(first)
                if name in ("session", "platform-requests"):
                    self.assertNotEqual(first, second)
        self.assertEqual(self.values("access-context", "--baseline")["runProvisioned"], "false")

    def test_scope_and_actor_separation(self):
        tenant, workspace, other, repo = [str(uuid4()) for _ in range(4)]
        for prefix in ("LIV163_", "LIV187_"):
            os.environ.update(
                {
                    prefix + "OWNER_EMAIL": "owner@example.test",
                    prefix + "OWNER_PASSWORD": "example",
                    prefix + "TENANT_ID": tenant,
                    prefix + "WORKSPACE_ID": workspace,
                }
            )
        self.assertNotEqual(self.values("onboarding")["recipientPassword"], "example")
        self.assertEqual(self.values("owner-reads")["workspaceId"], workspace)
        os.environ.update(
            LIV138_PROVISIONED_EMAIL="c@example.test",
            LIV138_PROVISIONED_PASSWORD="testing",
            LIV138_TENANT_ID=tenant,
            LIV138_REVIEW_WORKSPACE_ID=workspace,
            LIV138_OTHER_WORKSPACE_ID=other,
            LIV138_PENDING_REPOSITORY_ID=repo,
        )
        self.assertEqual(self.values("access-context", "--provisioned")["expectedTenantId"], tenant)
        os.environ["LIV138_OTHER_WORKSPACE_ID"] = workspace
        with self.assertRaises(SystemExit):
            self.values("access-context", "--provisioned")
        os.environ.update(
            LIV138_PR2_B_EMAIL="b@example.test",
            LIV138_PR2_B_PASSWORD="testing",
            LIV138_PR2_TENANT_ID=tenant,
            LIV138_PR2_WORKSPACE_ID=workspace,
            LIV138_PR2_OTHER_WORKSPACE_ID=other,
            LIV138_PR2_REPOSITORY_ID=repo,
            LIV138_PR2_SECRET_DIR=str(self.root),
        )
        for key in ("s02", "s03", "s04"):
            (self.root / (key + ".secret")).write_text("synthetic-" + key)
        values = self.values("internal-authorization")
        self.assertEqual(values["repositoryConnectionId"], repo)
        self.assertEqual(len({values[k + "WorkloadBasic"] for k in ("s02", "s03", "s04")}), 3)

    def test_platform_admin_handoff(self):
        with (
            patch.dict(os.environ, GITHUB_ACTIONS="true"),
            patch.object(
                run.provisioning, "ci_admin", return_value=("admin@example.test", "synthetic", str(uuid4()))
            ) as signup,
        ):
            path = run.prepare("provisioning-decisions", ["--ci"])
            signup.assert_called_once_with("http://127.0.0.1:8080")
        for profile in ("platform-admin", "provision-tenant"):
            fields = self.values(profile, "--admin-environment", str(path))
            self.assertEqual(fields["adminEmail"], "admin@example.test")
            self.assertEqual(fields["adminPassword"], "synthetic")
            self.assertNotIn("adminIdentityId", fields)
        if os.name != "nt":
            path.chmod(0o644)
            with patch("sys.stderr", io.StringIO()), self.assertRaises(SystemExit):
                self.values("platform-admin", "--admin-environment", str(path))

    def test_no_implicit_live_access(self):
        with patch("subprocess.check_output", side_effect=AssertionError("Docker forbidden")):
            for name in run.LIVE:
                with self.subTest(profile=name), self.assertRaises(ValueError):
                    run.prepare(name, [])
        with patch("sys.stderr", io.StringIO()), self.assertRaises(SystemExit):
            run.prepare("provisioning-decisions", ["--ci"])
        with self.assertRaises(ValueError):
            run.prepare("unknown", [])
        os.environ["S01_BASE_URL"] = "https://example.test"
        with self.assertRaises(SystemExit):
            run.prepare("login", [])

    def test_workspace_requires_dedicated_port_and_distinct_actor(self):
        with (
            patch("os.isatty", return_value=True),
            patch("sys.stderr", io.StringIO()),
            patch.object(
                run.provisioning,
                "login",
                return_value=("token", {"identityId": "same", "tenantId": "tenant"}),
            ) as login,
        ):
            with self.assertRaises(SystemExit):
                self.values("workspace-collections", "--provision-fixture", live=True)
            login.assert_not_called()
            with self.assertRaises(SystemExit):
                self.values("workspace-collections", live=True)

    def test_github_consent_from_contract(self):
        contract = run.project("repository", "GitHub authorization")
        self.assertEqual(run.flows.consent_from_contract(contract), run.project("flows", "GitHub consent"))
        with self.assertRaises(SystemExit):
            self.values("github-consent", "--session", str(self.root / "foreign.json"), live=True)

    def test_ai_context_with_synthetic_metadata(self):
        secret = self.root / "fixture"
        secret.write_text("synthetic")
        doc, version = str(uuid4()), str(uuid4())
        output = self.root / "context.json"
        with patch.object(run.ai, "fixture", return_value={"documentId": doc}) as reader:
            values = self.values(
                "context-index",
                "--document-id",
                doc,
                "--version-id",
                version,
                "--s03-secret-file",
                str(secret),
                "--s05-secret-file",
                str(secret),
                "--output",
                str(output),
                live=True,
            )
            reader.assert_called_once()
        self.assertNotEqual(values["s03Basic"], values["s05Basic"])
        self.assertEqual(values["documentId"], doc)

    def test_execution_rejects_mismatched_published_scope(self):
        secret = self.root / "key"
        secret.write_text("fixture")
        payload = {
            "scope": {"tenantId": "correct"},
            "candidates": [{"documentId": str(uuid4()), "documentVersionId": str(uuid4())}],
        }
        path = run.private_json(self.root / "input.json", payload)
        with (
            patch("sys.stderr", io.StringIO()),
            patch.object(run.ai, "fixture", return_value={"tenantId": "foreign"}),
            self.assertRaises(SystemExit),
        ):
            self.values(
                "execution",
                "--request",
                str(path),
                "--s03-secret-file",
                str(secret),
                "--model-digest",
                "fixture",
                "--output",
                str(self.root / "execution.json"),
                live=True,
            )
        self.assertFalse((self.root / "execution.json").exists())

    def test_controlled_draft_requires_head_and_job(self):
        with patch("sys.stderr", io.StringIO()), self.assertRaises(SystemExit):
            self.values(
                "controlled-draft",
                "--workflow-state",
                "DRAFT_CREATED",
                "--tenant",
                str(uuid4()),
                "--workspace",
                str(uuid4()),
                "--repository",
                str(uuid4()),
                "--s03-secret",
                "unused",
                live=True,
            )

    def test_private_files_never_overwrite(self):
        path = run.private_json(self.root / "file", {"original": True})
        with self.assertRaises(FileExistsError):
            run.private_json(path, {})
        link = self.root / "link"
        link.symlink_to(path)
        with self.assertRaises((OSError, ValueError)):
            run.private_json(link, {})
        with self.assertRaises(ValueError):
            run.read(link)
        self.assertTrue(run.read(path)["original"])


class CollectionsTest(OfflineTest):
    def test_module_inventory(self):
        counts = {
            "identity": 118,
            "platform": 125,
            "workspace": 75,
            "repository": 125,
            "authoring": 93,
            "review": 254,
            "approval": 114,
            "ai": 27,
            "flows": 73,
            "monitoring": 8,
        }
        totals = [0, 0, 0, 0, 0]
        for module in run.MODULES:
            suites = run.read(run.module_path(module))["item"]
            count = 0
            for suite in suites:
                name = suite["name"]
                doc = run.project(module, name)
                if name in run.BOUNDARIES:
                    self.assertEqual(len(list(run.requests(doc["item"]))), 1)
                    continue
                count += len(list(run.requests(doc["item"])))
                for phase in doc["item"]:
                    if "item" in phase:
                        if phase["item"]:
                            run.select(doc["item"], phase["name"])
                        else:
                            self.assertEqual(
                                (name, phase["name"]), ("GitHub consent", "3 · Browser consent GitHub")
                            )
                            self.assertIn("contextId", phase["description"])
                            with self.assertRaises(ValueError):
                                run.select(doc["item"], phase["name"])
                        totals[1] += 1
                totals[0] += 1
                totals[2] += len(doc.get("variable", []))
                totals[3] += int("event" in doc)
                totals[4] += int("auth" in doc)
            self.assertEqual(count, counts[module], module)
        self.assertEqual(totals, [44, 130, 73, 3, 2])

    def test_scope_restored(self):
        for function, base in (
            ("Registration", "http://127.0.0.1:8081"),
            ("GitHub login", "https://localhost:3000"),
        ):
            doc = run.project("identity", function)
            self.assertEqual({v["key"]: v["value"] for v in doc["variable"]}["baseUrl"], base)
            self.assertEqual("event" in doc, function == "Registration")
        self.assertNotIn("auth", run.project("authoring", "Submit"))
        self.assertEqual(run.project("authoring", "Developer document")["auth"]["type"], "bearer")
        self.assertNotIn("variable", run.project("review", "Review history"))

    def test_no_ambiguous_selection(self):
        with self.assertRaises(ValueError):
            run.project("review", "Approval")
        with self.assertRaises(ValueError):
            run.project("review", "Review queue", "missing")
        with self.assertRaises(ValueError):
            run.select([{"name": "A", "item": [{}]}] * 2, "A")

    def test_ci_selectors_and_ids(self):
        workflow = (POSTMAN.parents[1] / ".github/workflows/auth-chain-ci.yaml").read_text()
        commands = re.findall(
            r"export --module (\w+) --function '([^']+)'.*\n\s+bash scripts/run_ci_newman.sh (liv\d+) ",
            workflow,
        )
        found = {}
        for module, name, key in commands:
            doc = run.project(module, name)
            if key == "liv163":
                self.assertIn('--folder "Route smoke"', workflow)
                doc = run.select(doc["item"], "Route smoke")
            found[key] = len(list(run.requests(doc["item"])))
        self.assertEqual(len(commands), 9)
        self.assertEqual(
            found,
            {
                "liv137": 33,
                "liv187": 14,
                "liv138": 13,
                "liv162": 6,
                "liv163": 14,
                "liv190": 18,
                "liv191": 27,
                "liv192": 31,
                "liv194": 49,
            },
        )

    def test_boundary_points(self):
        registration = run.boundary_rows("Registration boundaries")
        for axis, points in (
            ("ascii", [10, 11, 12, 13, 14, 38, 62, 63, 64, 65, 66]),
            ("utf8", [10, 11, 12, 13, 14, 42, 70, 71, 72, 73, 74]),
        ):
            rows = [r for r in registration if r["axis"] == axis]
            self.assertEqual([r["value"] for r in rows], points)
            self.assertEqual([r["expected"] for r in rows], [400, 400] + [201] * 7 + [400, 400])
            for n in points:
                two = max(n - 40, 0) if axis == "utf8" else 0
                password = "é" * two + "x" * (n - 2 * two)
                self.assertEqual(len(password.encode()), n)
                self.assertLessEqual(len(password), 64 if axis == "utf8" else 66)
        queue = run.boundary_rows("Approval queue boundaries")
        self.assertEqual([r["value"] for r in queue], [-1, 0, 1, 2, 3, 50, 51, 98, 99, 100, 101, 102])
        self.assertEqual([r["expected"] for r in queue], [400, 400] + [200] * 8 + [400, 400])
        collapsed = run.boundary_rows("Approval queue boundaries", 1)
        self.assertEqual(len(collapsed), 5)
        self.assertIn("middle", collapsed[2]["caseId"])

    def test_missing_request_is_not_a_pass(self):
        path = run.private_json(
            self.root / "private.json", run.environment("test", {"baseUrl": "http://localhost:18481"})
        )

        def command(cmd, **kwargs):
            case = run.read(cmd[2])["item"][0]
            stats = {"requests": {"total": 1, "failed": 0}, "assertions": {"total": 2, "failed": 0}}
            run.private_json(
                Path(cmd[cmd.index("--reporter-json-export") + 1]),
                {"run": {"stats": stats, "executions": [{"item": {"name": case["name"]}}], "failures": []}},
            )
            return subprocess.CompletedProcess(cmd, 0)

        with patch("subprocess.run", side_effect=command):
            status, report = run.execute("identity", "Registration", None, path, 100, "newman")
        self.assertEqual(status, 0)
        self.assertEqual(report["status"], "PARTIAL")
        self.assertEqual(report["missingRequests"], 15)

    def test_guard_and_timeout(self):
        suite = run.project("identity", "Registration boundaries")
        for url in ("http://127.0.0.1:8081", "https://example.test", "http://127.0.0.1:18081/other"):
            with self.assertRaises(ValueError):
                run.check_fixture(suite, None, {"baseUrl": url}, "Registration boundaries")
        env = run.private_json(
            self.root / "env.json", run.environment("test", {"baseUrl": "http://127.0.0.1:18081"})
        )
        with (
            patch("subprocess.run", side_effect=subprocess.TimeoutExpired("newman", 900)),
            self.assertRaises(subprocess.TimeoutExpired),
        ):
            run.execute("identity", "Registration boundaries", None, env, 100, "newman")

    def test_cli_enforces_preflight_for_every_step(self):
        path = run.private_json(
            self.root / "private.json", run.environment("test", {"baseUrl": "http://127.0.0.1:18481"})
        )
        step = {"module": "identity", "function": "Registration", "environment": str(path)}
        plan = run.private_json(self.root / "plan.json", [step, dict(step, function="missing")])
        with (
            patch("subprocess.run", side_effect=AssertionError("must preflight all steps")),
            self.assertRaises(ValueError),
        ):
            run.main(["regression", "--plan", str(plan), "--isolated"])

    def test_runner_does_not_claim_manual_approval(self):
        plan = run.private_json(self.root / "plan.json", [{"runner": "queue"}])
        fake_cli = self.root / "newman.js"
        fake_cli.touch()

        def command(cmd, **kwargs):
            self.assertTrue(cmd[2].endswith("review_queue_integration.py"))
            run.private_json(Path(cmd[-1]), {"result": "PASS", "raw": "do-not-print"})
            return subprocess.CompletedProcess(cmd, 0)

        with patch("subprocess.run", side_effect=command), patch("sys.stdout", io.StringIO()) as stdout:
            code = run.main(["acceptance", "--plan", str(plan), "--isolated", "--newman-cli", str(fake_cli)])
        self.assertEqual(code, 2)
        self.assertNotIn("do-not-print", stdout.getvalue())
        self.assertEqual(
            [json.loads(line)["status"] for line in stdout.getvalue().splitlines()],
            ["PASS", "BLOCKED", "BLOCKED"],
        )

    def test_newman_exit_code_and_sanitized_boundary_counts(self):
        private = run.private_json(
            self.root / "private.json", run.environment("test", {"baseUrl": "http://localhost:18481"})
        )

        def execute(code, omit):
            def command(cmd, **kwargs):
                cases = run.read(cmd[cmd.index("-d") + 1])
                self.assertEqual(len(cases), 22)
                self.assertEqual(len(run.read(cmd[2])["item"]), 1)
                executions = [
                    {
                        "item": {"name": "Registration boundaries by value"},
                        "assertions": [{"assertion": row["caseId"]}],
                    }
                    for row in cases
                ]
                if omit:
                    executions[-1] = executions[0]
                stats = {"requests": {"total": 22, "failed": 0}, "assertions": {"total": 22, "failed": 0}}
                run.private_json(
                    Path(cmd[cmd.index("--reporter-json-export") + 1]),
                    {
                        "run": {
                            "stats": stats,
                            "executions": executions,
                            "failures": [],
                            "other": "secret-marker",
                        }
                    },
                )
                return subprocess.CompletedProcess(cmd, code)

            with patch("subprocess.run", side_effect=command):
                status, summary = run.execute(
                    "identity", "Registration boundaries", None, private, 100, "newman"
                )
                self.assertNotIn("secret-marker", str(summary))
                return status, summary["status"]

        self.assertEqual(execute(0, False), (0, "PASS"))
        self.assertEqual(execute(0, True), (1, "FAIL"))
        self.assertEqual(execute(7, False), (7, "FAIL"))

    def test_controlled_draft_preserves_actor_and_workload_scope(self):
        key = self.root / "key"
        key.write_text("synthetic")
        actor = run.private_json(
            self.root / "actor.json",
            {
                "actors": {
                    "member": {"credentials": {"email": "synthetic@example.test", "password": "sample"}}
                }
            },
        )
        ids = [str(uuid4()) for _ in range(5)]
        args = [
            "--actor-file",
            str(actor),
            "--s03-secret",
            str(key),
            "--tenant",
            ids[0],
            "--workspace",
            ids[1],
            "--repository",
            ids[2],
            "--draft",
            ids[3],
            "--job",
            ids[4],
            "--head",
            "a" * 40,
            "--workflow-state",
            "DRAFT_CREATED",
        ]
        with patch.object(run.ai, "login", side_effect=["actor", "workload"]) as login:
            result = self.values("controlled-draft", *args, live=True)
            self.assertEqual(result["userToken"], "actor")
            self.assertEqual(result["workloadToken"], "workload")
            self.assertEqual(result["draftVersionId"], ids[3])
            workload = login.call_args.args[2]
            self.assertEqual(workload["repositoryConnectionId"], ids[2])
            self.assertEqual(workload["operation"], "document-candidate:read")

    def test_github_consent_session_scope(self):
        target = run.ROOT / "backend/repository-integration-service/target/livingdocs_liv151_flow1_tmp"
        target.mkdir(parents=True)
        data = run.read(POSTMAN / "environments/local.postman_environment.json")
        for v in data["values"]:
            v["enabled"] = True
        path = run.private_json(target / "PRIVATE.postman_environment.json", data)
        session = run.private_json(
            target / "postman-session.json",
            {
                "status": "READY",
                "gateway": "http://localhost:18480",
                "environmentPath": str(path),
                "database": "fixture",
            },
        )
        key = str(uuid4())
        with patch.object(run.flows.socket, "create_connection") as connection:
            values = self.values("github-consent", "--session", str(session), "--context-id", key, live=True)
            connection.assert_called_once()
        self.assertEqual(values["contextId"], key)
        self.assertEqual(run.read(path), data)

    def test_dry_run_and_plan_guard(self):
        with (
            patch("subprocess.run", side_effect=AssertionError("runner invoked")),
            patch("sys.stdout", io.StringIO()),
        ):
            self.assertEqual(run.main(["acceptance", "--dry-run"]), 0)
            with self.assertRaises(ValueError):
                run.main(["regression", "--isolated"])
            with self.assertRaises(ValueError):
                run.main(["test", "--module", "identity", "--function", "Login"])


if __name__ == "__main__":
    unittest.main()
