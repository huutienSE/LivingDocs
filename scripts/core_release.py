"""Local ARM64 candidate packaging. Mutating commands need --apply."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import tarfile
import tempfile
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SERVICES = {
    "frontend": "frontend",
    "api-gateway": "infrastructure/api-gateway",
    "identity-organization-service": "backend/identity-organization-service",
    "repository-integration-service": "backend/repository-integration-service",
    "source-intelligence-service": "backend/source-intelligence-service",
    "document-governance-service": "backend/document-governance-service",
    "ai-service": "ai-service",
}
PACKAGING = ("Dockerfile", "nginx.conf", ".dockerignore")
VERSION = "0.1.0-rc.1"
CORE_VERSION = "0.1.0"
PREFIX = "org.opencontainers.image."
PROJECT = "livingdocs-rc-check"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def run(*args, **kw):
    return sp.check_output(args, cwd=ROOT, **kw).decode().strip()


def checksum(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def preflight():
    if os.getenv("GITHUB_ACTIONS") == "true" and os.getenv("RUNNER_ENVIRONMENT") == "github-hosted":
        require(os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch", "Manual dispatch only")
        require(os.getenv("GITHUB_SHA") == run("git", "rev-parse", "HEAD"), "Runner SHA mismatch")
        require(os.getenv("GITHUB_REF") in {"refs/heads/main", "refs/heads/develop"}, "Protected branch only")
        require(shutil.disk_usage(ROOT).free >= 10*1024**3, "Insufficient runner disk")
        return
    require(run("docker", "context", "show") == "desktop-linux", "Select Docker Desktop")
    require(not os.getenv("DOCKER_HOST"), "Unset DOCKER_HOST")
    vm = "df -k / | tail -1; grep MemAvailable /proc/meminfo"
    disk, ram = run("docker", "exec", "livingdocs-postgres-1", "sh", "-c", vm).splitlines()
    free, available = int(disk.split()[3]), int(ram.split()[1])
    print("Available KiB disk/memory", free, available, flush=True)
    require(free >= 10 * 1024**2 and available >= 2 * 1024**2, "Insufficient VM headroom")
    require(len(run("docker", "exec", "livingdocs-ollama-1", "ollama", "ps").splitlines()) == 1,
            "Wait for model unload")


def context(name, sha, draft):
    folder = SERVICES[name]
    root = name in ("source-intelligence-service", "document-governance-service")
    paths = [folder, "contracts/events"] if root else []
    data = sp.check_output(["git", "archive", "--format=tar", sha if root else sha + ":" + folder,
                            *paths], cwd=ROOT)
    overrides = {}
    if draft and name == "frontend":
        overrides = {n: (ROOT / folder / n).read_bytes() for n in PACKAGING}
    # Only tracked build inputs, plus the explicitly reviewed frontend packaging draft.
    output = io.BytesIO()
    with tarfile.open(fileobj=io.BytesIO(data)) as source, tarfile.open(fileobj=output, mode="w") as out:
        for info in source:
            if not info.isfile() or info.name in overrides:
                continue
            if name == "frontend" and not info.name.startswith("src/") and info.name not in (
                    *PACKAGING, "index.html", "package.json", "package-lock.json",
                    "tsconfig.json", "vite.config.ts"):
                continue
            require(not info.name.endswith((".key", ".p12", ".pem", "/.env")), "Private file in context")
            info.mtime = 0
            info.pax_headers = {}
            out.addfile(info, source.extractfile(info))
        for path, content in overrides.items():
            info = tarfile.TarInfo(path)
            info.size = len(content)
            out.addfile(info, io.BytesIO(content))
    return output.getvalue(), folder + "/Dockerfile" if root else "Dockerfile"


def inspect_image(ref):
    return json.loads(run("docker", "image", "inspect", ref))[0]


def verify_image(actual, item, sha, version):
    require(actual["Id"] == item["id"], "Image ID mismatch")
    require((actual["Os"], actual["Architecture"]) == ("linux", "arm64"), "Wrong platform")
    labels = actual["Config"]["Labels"] or {}
    require(labels.get(PREFIX+"revision") == sha and labels.get(PREFIX+"version") == version,
            "Wrong image revision/version")
    require(labels.get("io.livingdocs.input-sha256") == item["input"], "Wrong context hash")
    require("chain.jar" not in str(actual["Config"].get("Entrypoint")), "Overlay rejected")


def package(name, sha, version, draft):
    preflight()
    data, recipe = context(name, sha, draft)
    digest = hashlib.sha256(data).hexdigest()
    ref = f"livingdocs-local/{name}:v{version}-{sha[:12]}-{digest[:12]}"
    print("Building", ref, flush=True)
    with tempfile.TemporaryDirectory() as folder:
        with tarfile.open(fileobj=io.BytesIO(data)) as archive_file:
            archive_file.extractall(folder, filter="data")
        sp.run(["docker", "build", "--platform", "linux/arm64", "-q", "-f", recipe, "-t", ref,
            "--label", PREFIX+"revision="+sha, "--label", PREFIX+"version="+version,
            "--label", "io.livingdocs.input-sha256="+digest, folder], cwd=folder, check=True)
    actual = inspect_image(ref)
    item = {"ref": ref, "input": digest, "id": actual["Id"], "platform": "linux/arm64"}
    verify_image(actual, item, sha, version)
    return item


def package_version(version, draft):
    require(version in (VERSION, CORE_VERSION), "Unsupported package version")
    require(isinstance(draft, bool), "Invalid draft flag")
    require(not draft or version == VERSION, "Official version cannot use draft inputs")
    return version + (".draft" if draft else "")


def validate(manifest):
    sha = manifest["revision"]
    require(re.fullmatch("[a-f0-9]{40}", sha), "Bad revision")
    version = manifest["version"]
    require(version == package_version(version.removesuffix(".draft"), manifest.get("draft")),
            "Manifest version and draft flag disagree")
    require(set(manifest["images"]) == set(SERVICES), "Incomplete release")
    for name, item in manifest["images"].items():
        expected = f"livingdocs-local/{name}:v{manifest['version']}-{sha[:12]}-{item['input'][:12]}"
        require(item["ref"] == expected, "Unexpected image")
        verify_image(inspect_image(item["ref"]), item, sha, manifest["version"])


def build(out, draft, version=VERSION):
    version = package_version(version, draft)
    sha = run("git", "rev-parse", "HEAD")
    if not draft:
        require(not run("git", "status", "--porcelain"), "Commit the reviewed inputs first")
    manifest = {"revision": sha, "version": version, "draft": draft, "images": {}}
    require(not (out/"manifest.json").exists(), "Use a new output directory")
    out.mkdir(parents=True, exist_ok=True)
    for name in SERVICES:
        item = package(name, sha, version, draft)
        manifest["images"][name] = item
    validate(manifest)
    (out/"manifest.json").write_text(json.dumps(manifest, indent=2)+"\n")


def archive(out, manifest):
    preflight()
    target = out/"images.tar"
    require(not target.exists(), "Archive exists")
    ids = [x["ref"] for x in manifest["images"].values()]
    size = sum(inspect_image(i)["Size"] for i in ids)
    require(shutil.disk_usage(out).free > 2*size + 5*1024**3, "Insufficient archive space")
    with target.open("xb") as f:
        sp.run(["docker", "image", "save", *ids], stdout=f, check=True)
    with tarfile.open(target) as bundle:
        tags = {tag for row in json.load(bundle.extractfile("manifest.json")) for tag in row["RepoTags"]}
        require(tags == set(ids), "Archive inventory mismatch")
    with (out/"SHA256SUMS").open("x") as f:
        for path in (target, out/"manifest.json"):
            print(checksum(path), path.name, sep="  ", file=f)
    verify_archive(out)


def compatible(previous, current):
    old, new = previous["revision"], current["revision"]
    require(not run("git", "diff", "--name-only", old, new, "--",
                    "backend", "ai-service/migrations", "contracts"),
            "Data or contract compatibility needs separate review")


def verify_archive(out):
    for key in ("images.tar", "manifest.json"):
        entries = [line.split() for line in (out/"SHA256SUMS").read_text().splitlines()]
        require([checksum(out/key), key] in entries, "Checksum mismatch")
    images = json.loads((out/"manifest.json").read_text())["images"]
    with tarfile.open(out/"images.tar") as bundle:
        rows = json.load(bundle.extractfile("manifest.json"))
        tags = {tag for row in rows for tag in row["RepoTags"]}
        require(tags == {item["ref"] for item in images.values()}, "Archive tag mismatch")
        if "index.json" in bundle.getnames():
            index = json.load(bundle.extractfile("index.json"))["manifests"]
            for item in images.values():
                matches = []
                for entry in index:
                    labels = entry.get("annotations", {})
                    name = labels.get("io.containerd.image.name") or labels.get(
                        "org.opencontainers.image.ref.name", "")
                    if name.removeprefix("docker.io/") == item["ref"]:
                        matches.append(entry)
                require(len(matches) == 1, "Unexpected archive index")
                digest = matches[0]["digest"]
                require(re.fullmatch("sha256:[a-f0-9]{64}", digest), "Bad index digest")
                encoded = bundle.extractfile("blobs/sha256/"+digest[7:]).read()
                require(hashlib.sha256(encoded).hexdigest() == digest[7:], "Corrupt index entry")
                obj = json.loads(encoded)
                # Classic Docker stores config IDs. Desktop can use the whole OCI index ID.
                allowed = {digest, obj.get("config", {}).get("digest")}
                for platform in obj.get("manifests", []):
                    if platform.get("platform", {}).get("architecture") == "arm64":
                        ref = platform["digest"]
                        require(re.fullmatch("sha256:[a-f0-9]{64}", ref), "Bad manifest digest")
                        raw = bundle.extractfile("blobs/sha256/"+ref[7:]).read()
                        require(hashlib.sha256(raw).hexdigest() == ref[7:], "Corrupt manifest")
                        allowed.add(json.loads(raw)["config"]["digest"])
                require(item["id"] in allowed, "Archive image mismatch")
        else:
            for item in images.values():
                configs = [row["Config"] for row in rows if item["ref"] in row["RepoTags"]]
                require(len(configs) == 1, "Unexpected archive configuration")
                actual = hashlib.sha256(bundle.extractfile(configs[0]).read()).hexdigest()
                require("sha256:"+actual == item["id"], "Archive config mismatch")


def check_config(config, images):
    for name, svc in config["services"].items():
        for port in svc.get("ports", []):
            require(port.get("host_ip") == "127.0.0.1", "Non-loopback publish")
        source = "ai-service" if name in {"s05-execution-worker", "s05-index-worker"} else name
        if source in images:
            require(not svc.get("build") and svc.get("image") == images[source]["ref"],
                    "Startup must use the reviewed image")
            require(not any(v["target"].startswith("/app") for v in svc.get("volumes", [])),
                    "Application overlay rejected")
    gate = config["services"]["api-gateway"]["environment"]
    require(all(gate.get(k) for k in ("JWT_ISSUER_URI", "JWT_AUDIENCE", "JWT_JWK_SET_URI")),
            "Missing auth settings")


def compose(images, *args):
    env = {k: v for k, v in os.environ.items() if k in ("HOME", "PATH", "USER", "TMPDIR")}
    env.update({"RC_"+n.upper().replace("-", "_"): item["ref"] for n, item in images.items()})
    # Only the stateless acceptance pair runs. No operator or demo secrets are loaded.
    env.update(S01_OPERATOR_DB_LOGIN="inactive", S01_OPERATOR_DB_PASSWORD="unused",
               RC_S01_URI="http://host.docker.internal:8081")
    base = ["docker", "compose", "-p", PROJECT, "--env-file", "infrastructure/docker/.env.example",
            "-f", "infrastructure/docker/compose.yaml", "-f", "infrastructure/docker/compose.release.yaml",
            "--profile", "*"]
    rendered = json.loads(run(*base, "config", "--format", "json", env=env))
    check_config(rendered, images)
    if args:
        return run(*base, *args, env=env)


def smoke():
    for endpoint, expected in (("19091/actuator/health", 200), ("13000/", 200),
                               ("13000/documents", 200), ("13000/api/v1/users/me", 401),
                               ("13000/actuator/health", 404), ("13000/integrations/github/webhooks", 404)):
        for _ in range(45):
            try:
                with urllib.request.urlopen("http://127.0.0.1:"+endpoint, timeout=3) as reply:
                    code = reply.status
                    if endpoint.startswith("13000/") and expected == 200:
                        require(b'id="root"' in reply.read(), "Missing frontend")
            except urllib.error.HTTPError as exc:
                code = exc.code
            except OSError:
                code = 0
            if code == expected:
                break
            time.sleep(1)
        require(code == expected, f"Unexpected smoke response: {endpoint} {code}")
        print(endpoint, code)


def deploy(images):
    preflight()
    compose(images, "up", "-d", "--no-deps", "--no-build", "--pull", "never",
            "--wait", "--wait-timeout", "90", "api-gateway", "frontend")
    for name in ("frontend", "api-gateway"):
        cid = compose(images, "ps", "-q", name)
        d = json.loads(run("docker", "inspect", cid))[0]
        require(d["Image"] == images[name]["id"] and
                all(m["Type"] == "tmpfs" for m in d["Mounts"]), "Runtime mismatch")
        print("Verified running", name, d["Image"])
    smoke()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("action", choices=["build", "verify", "archive", "up", "stop", "smoke", "rollback"])
    p.add_argument("output", type=Path)
    p.add_argument("--draft", action="store_true")
    p.add_argument("--version", choices=(VERSION, CORE_VERSION), help=f"Build only (default {VERSION})")
    p.add_argument("--apply", action="store_true")
    p.add_argument("--previous", type=Path)
    args = p.parse_args()
    out = args.output.resolve()
    require(not out.is_relative_to(ROOT), "Keep artifacts outside the repo")
    if args.action != "build" and (args.version or args.draft):
        p.error("--version and --draft are build options only")
    version = args.version or VERSION
    if not args.apply and args.action not in ("verify", "smoke"):
        print("Dry run:", args.action, out, package_version(version, args.draft) if args.action == "build" else "")
        return
    if args.action == "build":
        build(out, args.draft, version)
        return
    if os.getenv("GITHUB_ACTIONS") == "true":
        require(args.action == "archive" and os.getenv("RUNNER_ENVIRONMENT") == "github-hosted",
                "Only packaging on hosted runners")
        preflight()
    else:
        require(run("docker", "context", "show") == "desktop-linux" and not os.getenv("DOCKER_HOST"),
                "Select local Desktop")
    manifest = json.loads((out/"manifest.json").read_text())
    require(manifest["revision"] == run("git", "rev-parse", "HEAD"), "Checkout mismatch")
    validate(manifest)
    images = manifest["images"]
    for name, item in images.items():
        data, _ = context(name, manifest["revision"], manifest["draft"])
        require(hashlib.sha256(data).hexdigest() == item["input"], "Build input mismatch")
    if args.action == "archive":
        archive(out, manifest)
        return
    verify_archive(out)
    compose(images)
    if args.action == "up":
        deploy(images)
    elif args.action == "stop":
        compose(images, "stop", "frontend", "api-gateway")
    elif args.action == "rollback":
        require(args.previous is not None, "Previous verified package required")
        verify_archive(args.previous)
        previous = json.loads((args.previous/"manifest.json").read_text())
        validate(previous)
        compatible(previous, manifest)
        deploy(previous["images"])
    elif args.action == "smoke":
        smoke()
    print("PASS", args.action)


if __name__ == "__main__":
    main()
