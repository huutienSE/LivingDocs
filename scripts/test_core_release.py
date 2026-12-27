import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import core_release as release


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.sha = "a"*40
        self.item = {"id": "sha256:local", "input": "b"*64}
        self.actual = {"Id": self.item["id"], "Architecture": "arm64", "Os": "linux",
                       "Config": {"Labels": {release.PREFIX+"revision": self.sha,
                                             release.PREFIX+"version": release.VERSION,
                                             "io.livingdocs.input-sha256": self.item["input"]}}}
        self.gateway = {"image": "candidate", "ports": [{"host_ip": "127.0.0.1"}],
                        "environment": dict(JWT_AUDIENCE="api", JWT_ISSUER_URI="issuer",
                                            JWT_JWK_SET_URI="http://s01/jwks")}

    def check(self):
        release.verify_image(self.actual, self.item, self.sha, release.VERSION)

    def config(self):
        release.check_config({"services": {"api-gateway": self.gateway}},
                             {"api-gateway": {"ref": "candidate"}})

    def test_valid(self):
        self.check()
        self.config()

    def test_wrong_sha(self):
        self.sha = "c"*40
        with self.assertRaises(ValueError):
            self.check()

    def test_wrong_digest(self):
        self.actual["Id"] = "sha256:other"
        with self.assertRaises(ValueError):
            self.check()

    def test_wrong_arch(self):
        self.actual["Architecture"] = "amd64"
        with self.assertRaises(ValueError):
            self.check()

    def test_no_loader_overlay(self):
        self.actual["Config"]["Entrypoint"] = ["java", "-Dloader.path=/app/chain.jar"]
        with self.assertRaises(ValueError):
            self.check()

    def test_no_startup_build(self):
        self.gateway["build"] = {"context": "."}
        with self.assertRaises(ValueError):
            self.config()

    def test_no_public_bind(self):
        self.gateway["ports"][0]["host_ip"] = "0.0.0.0"
        with self.assertRaises(ValueError):
            self.config()

    def test_missing_auth_redacts_settings(self):
        self.gateway["environment"].update(JWT_AUDIENCE="", PASSWORD="private-sentinel")
        with self.assertRaises(ValueError) as err:
            self.config()
        self.assertNotIn("private-sentinel", str(err.exception))

    @patch.object(release, "run", return_value="backend/schema.sql")
    def test_schema_change_requires_review(self, _):
        with self.assertRaises(ValueError):
            release.compatible({"revision": "old"}, {"revision": "new"})

    def test_archive_tamper(self):
        with tempfile.TemporaryDirectory() as folder:
            out = Path(folder)
            (out/"images.tar").write_bytes(b"changed")
            (out/"SHA256SUMS").write_text("invalid images.tar\n")
            with self.assertRaises(ValueError):
                release.verify_archive(out)

    def test_standard_checksum_list(self):
        with tempfile.TemporaryDirectory() as folder:
            out = Path(folder)
            (out/"manifest.json").write_text("{}")
            with patch.object(release, "preflight"), patch.object(release, "verify_archive"), \
                 patch.object(release.sp, "run"), patch.object(release.tarfile, "open"), \
                 patch.object(release.json, "load", return_value=[]), \
                 patch.object(release.shutil, "disk_usage") as usage:
                usage.return_value.free = 10*1024**3
                release.archive(out, {"images": {}})
            for line in (out/"SHA256SUMS").read_text().splitlines():
                self.assertRegex(line, r"^[0-9a-f]{64}  (images.tar|manifest.json)$")

    @patch.dict("os.environ", {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                               "GITHUB_EVENT_NAME": "pull_request"})
    def test_no_pr_runner(self):
        with self.assertRaisesRegex(ValueError, "Manual dispatch"):
            release.preflight()

    @patch.dict("os.environ", {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                               "GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_SHA": "a"*40})
    @patch.object(release, "run", return_value="b"*40)
    def test_wrong_runner_revision(self, _):
        with self.assertRaisesRegex(ValueError, "Runner SHA"):
            release.preflight()


if __name__ == "__main__":
    unittest.main()
