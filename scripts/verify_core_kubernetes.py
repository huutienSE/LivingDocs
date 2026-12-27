"""Local Docker Desktop only. Use a fresh namespace, never the default context."""
import argparse
import json
import subprocess as sp
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Event
from urllib.parse import urlsplit

from core_release import ROOT, preflight, require, run, validate, verify_archive

NS = "ld-core-acceptance"
CTX = "docker-desktop"
MANIFEST = ROOT / "infrastructure/kubernetes/core-acceptance.yaml"


def kubectl(*args, data=None):
    return run("kubectl", "--context", CTX, "--namespace", NS, *args,
               input=data.encode() if data else None, timeout=290)


def check_context():
    server = kubectl("config", "view", "--minify", "-o", "jsonpath={.clusters[0].cluster.server}")
    url = urlsplit(server)
    require(url.scheme == "https" and url.hostname in
            {"127.0.0.1", "localhost", "kubernetes.docker.internal"}, "Non-local cluster")
    nodes = json.loads(kubectl("get", "nodes", "-o", "json"))["items"]
    require(len(nodes) == 1 and nodes[0]["status"]["nodeInfo"]["architecture"] == "arm64",
            "Expected one local ARM64 node")
    require("desktop" in nodes[0]["metadata"]["name"], "Unexpected node")


def endpoints():
    data = json.loads(kubectl("get", "endpointslice", "-l", "kubernetes.io/service-name=gateway",
                              "-o", "json"))
    live = {ep["targetRef"]["name"]: ep["addresses"][0]
            for item in data["items"] for ep in item["endpoints"] if ep["conditions"].get("ready")}
    require(len(live) == 2 and all(n.startswith("gateway-") for n in live), "Two ready Pods required")
    return live


def probe(script):
    return kubectl("exec", "probe", "--", "python", "-B", "-c", script)


CLIENT = """
import socket,time,urllib.request as u,urllib.error as err,json
dns='gateway.ld-core-acceptance.svc.cluster.local'
def request():
    try:
        req=u.Request('http://'+dns+':8080/api/v1/auth/login',data=b'{}',
                      headers={'Content-Type':'application/json','Connection':'close'})
        return u.urlopen(req,timeout=3).status
    except err.HTTPError as e:
        return e.code
    except OSError:
        return 0
"""


def traffic():
    live = endpoints()
    script = CLIENT + "hosts="+repr(live)+"\n"+"""
def counts():
    result={}
    for name,ip in hosts.items():
        base='http://'+ip+':9091/actuator/'
        for path in ['health/liveness','health/readiness']:
            assert u.urlopen(base+path,timeout=3).status==200
        lines=u.urlopen(base+'prometheus',timeout=4).read().decode().splitlines()
        result[name]=sum(float(l.split()[-1]) for l in lines if
            l.startswith('spring_cloud_gateway_requests_seconds_count{') and
            'routeId="s01-post-api-001-034"' in l and 'httpStatusCode="400"' in l)
    return result
initial=counts()
for _ in range(12):
    assert request()==400
    current=counts()
    if all(current[n]>initial[n] for n in hosts):break
print(json.dumps([socket.gethostbyname(dns),{n:current[n]-initial[n] for n in hosts}]))
"""
    dns, delta = json.loads(probe(script))
    require(dns == kubectl("get", "svc", "gateway", "-o", "jsonpath={.spec.clusterIP}"), "DNS mismatch")
    print("Route S01 validation counts by Pod", delta, flush=True)
    require(len(delta) == 2 and min(delta.values()) > 0, "Did not establish distribution")
    return live


def observe(done, ready):
    responses = []
    while not done.is_set():
        responses.append(int(probe(CLIENT + "\nprint(request())")))
        ready.set()
        done.wait(0.5)
    return responses


def verify():
    kubectl("wait", "--for=condition=Ready", "pod/probe", "--timeout=100s")
    kubectl("rollout", "status", "deployment/gateway", "--timeout=240s")
    for operation in ("rolling", "failure"):
        live = traffic()
        with ThreadPoolExecutor(max_workers=1) as pool:
            done, ready = Event(), Event()
            checks = pool.submit(observe, done, ready)
            try:
                require(ready.wait(15), "Probe did not start")
                start = time.monotonic()
                if operation == "rolling":
                    kubectl("rollout", "restart", "deployment/gateway")
                else:
                    kubectl("delete", "pod", sorted(live)[0], "--wait=false")
                kubectl("rollout", "status", "deployment/gateway", "--timeout=240s")
                for _ in range(60):
                    try:
                        current = endpoints()
                        if len(set(live)-set(current)) == (2 if operation == "rolling" else 1):
                            break
                    except ValueError:
                        pass
                    time.sleep(2)
                else:
                    raise RuntimeError("Replica recovery unverified")
                print(operation, "seconds to two updated endpoints", round(time.monotonic()-start, 2))
                time.sleep(2)
            finally:
                done.set()
            results = checks.result()
            print(operation, "status counts", {v: results.count(v) for v in set(results)}, flush=True)
            require(len(results) >= 3 and all(v == 400 for v in results), "Interrupted or unexpected response")
    traffic()
    print("PASS negative S01 route, probes, per-Pod metrics, distribution and recovery")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("output", type=Path)
    p.add_argument("--apply", action="store_true")
    args = p.parse_args()
    verify_archive(args.output)
    manifest = json.loads((args.output/"manifest.json").read_text())
    require(manifest["revision"] == run("git", "rev-parse", "HEAD"), "Revision mismatch")
    validate(manifest)
    images = manifest["images"]
    rendered = MANIFEST.read_text().replace("GATEWAY_IMAGE", images["api-gateway"]["ref"])
    rendered = rendered.replace("PROBE_IMAGE", images["ai-service"]["ref"])
    if not args.apply:
        print(rendered)
        return
    preflight()
    check_context()
    require(not kubectl("get", "ns", NS, "--ignore-not-found", "-o", "name"), "Namespace exists")
    kubectl("create", "-f", "-", data=rendered.split("---")[0])
    # Only public issuer/audience settings. No JWT signing keys or access tokens.
    identity = {"apiVersion": "v1", "kind": "Secret", "metadata": {"name": "gateway-identity"},
                "stringData": {"JWT_ISSUER_URI": "urn:livingdocs:s01", "JWT_AUDIENCE": "livingdocs-api"}}
    kubectl("create", "-f", "-", data=json.dumps(identity))
    kubectl("create", "-f", "-", data=rendered.split("---", 1)[1])
    try:
        verify()
    finally:
        kubectl("scale", "deployment/gateway", "--replicas=0")
        kubectl("delete", "pod/probe", "--ignore-not-found")


if __name__ == "__main__":
    main()
