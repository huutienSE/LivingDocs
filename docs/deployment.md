# Local Core package check

This manual procedure builds seven images from a reviewed checkout. The startup check covers the packaged frontend and Gateway only. Use [fresh setup](local-setup.md) for the development stack. Full release startup requires separate acceptance.


Use Python 3.11.4+ with the tar extraction data filter, Docker Desktop on
Apple Silicon, the `desktop-linux` context,
and Compose with `!override` support. Keep the existing `livingdocs` PostgreSQL
and Ollama containers running for resource checks. Wait for model unload.
Leave at least 10 GiB free in the VM, 2 GiB available RAM and enough host
space for the archive. These are script guards, not platform sizing results.
Keep the private settings from [setup](local-setup.md) outside the checkout. Do not use example
credentials for a deployment. The smoke project reads example settings only
for interpolation and never starts database services or workers.

Run from a clean, reviewed checkout. Use a new output directory and compare
HEAD with the approved full SHA. Before integration only, append `--draft` to
the build command to include the three reviewed frontend packaging files from
the worktree. A draft cannot establish final release provenance.

```sh
test "$(git rev-parse HEAD)" = "${LD_CANDIDATE_SHA:?Set the approved SHA}" || exit 1
out="$HOME/livingdocs-packages/$(git rev-parse HEAD)/0.1.0-rc.1"
python3 -B scripts/test_core_release.py
python3 -B scripts/core_release.py build "$out" --version 0.1.0-rc.1 --apply
python3 -B scripts/core_release.py archive "$out" --apply
(cd "$out" && shasum -a 256 -c SHA256SUMS)
python3 -B scripts/core_release.py verify "$out"
python3 -B scripts/core_release.py up "$out" --apply
python3 -B scripts/core_release.py smoke "$out"
python3 -B scripts/core_release.py stop "$out" --apply
```

The project `livingdocs-rc-check` starts only frontend and Gateway with
`--no-deps --no-build --pull never`. Reserve loopback ports 13000, 18080
and 19091. Keep S01 reachable via Docker Desktop on port 8081 for the
additional route check. Other backends are outside this project. Do not
use this origin for real sessions without reviewing TLS and cookie policy.
Leave the base development project and its volumes intact.

## Version and release checks

The default build version is `0.1.0-rc.1`. Only after approval, use a separate output directory and `--version 0.1.0` on build. Official packaging rejects draft inputs. Omit `--apply` for a build dry run. The version does not create a Git tag or publish images.

Compare each manifest entry with the local image ID, ARM64 platform, OCI revision and version labels and input digest. Keep the archive, checksums and per-image SBOMs outside Git. Review vulnerabilities, licenses and independent checksum evidence before distribution. The manual GitHub Actions workflow checks packaging on approved refs. It does not deploy to the local machine.

## Isolated acceptance

Obtain operator approval for fixture creation and failure testing. Run the following checks sequentially. The recovery fixture uses tmpfs,
pgvector and Flyway (AMD64 emulation on Apple Silicon). It validates a
logical restore and starts services in sequence. The alert fixture sends
synthetic firing and resolved notifications on an internal Docker network.

```sh
python3 -B scripts/verify_core_recovery.py --images "$out" --apply
python3 -B scripts/verify_core_alert_delivery.py --images "$out" --apply
python3 -B scripts/verify_core_kubernetes.py "$out"
```

The last command renders the manifest. Docker Desktop kind may have a
separate image store. After verifying the archive and confirming the sole
ARM64 node is the local `desktop-control-plane`, load just the two images
if missing. Use a shell with pipefail and check VM headroom first.

```sh
kubectl --context docker-desktop get nodes
docker exec desktop-control-plane ctr -n k8s.io images list -q
gateway=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["images"]["api-gateway"]["ref"])' "$out/manifest.json")
probe=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["images"]["ai-service"]["ref"])' "$out/manifest.json")
docker image save "$gateway" "$probe" | docker exec -i desktop-control-plane ctr -n k8s.io images import --platform linux/arm64 -
```

Append `--apply` to the Kubernetes verification command only on a ready,
single-node `docker-desktop` cluster with local images visible to the node,
the namespace available and private connectivity to S01. The exercise
restarts the Deployment, removes one test Pod and scales the replicas to
zero afterwards. It leaves the namespace for review.

For a compatible previous package with verified local images and an approved
schema comparison, run `python3 -B scripts/core_release.py rollback "$out" --previous "$previous" --apply`.
Repeat smoke checks, then use `up` with the current package to return.
This only changes the stateless pair. Database recovery and document
version rollback are separate operations. Verify the checksum list against
a trusted copy before any archive import.
