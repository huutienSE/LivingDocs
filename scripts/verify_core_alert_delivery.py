"""Run the local receiver or exercise Prometheus -> Alertmanager -> receiver in isolation."""
import argparse
import http.server
import json
from pathlib import Path
import subprocess as sp
import tempfile
import time


def receive():
    class Receiver(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            try:
                size = int(self.headers.get("Content-Length", "-1"))
                if self.path != "/notify" or not 0 < size <= 65536:
                    return self.send_error(400)
                doc = json.loads(self.rfile.read(size))
                state = doc["status"]
                if state not in ("firing", "resolved"):
                    return self.send_error(400)
                test = all(a["labels"]["alertname"] == "CoreDeliveryProbe" for a in doc["alerts"])
                if not doc["alerts"]:
                    return self.send_error(400)
                print("probe" if test else "alert", state, len(doc["alerts"]), flush=True)
                self.send_response(204)
                self.end_headers()
            except (TypeError, KeyError, ValueError):
                self.send_error(400)

    http.server.HTTPServer(("0.0.0.0", 9088), Receiver).serve_forever()


def exercise(output):
    from core_release import ROOT, preflight, run, validate, verify_archive
    preflight()
    verify_archive(output)
    manifest = json.loads((output / "manifest.json").read_text())
    validate(manifest)
    receiver = manifest["images"]["ai-service"]["ref"]
    manager = "prom/alertmanager@sha256:27c475db5fb156cab31d5c18a4251ac7ed567746a2483ff264516437a39b15ba"
    prometheus = "prom/prometheus@sha256:63805ebb8d2b3920190daf1cb14a60871b16fd38bed42b857a3182bc621f4996"
    network = "ld-alert-"+str(time.time_ns())
    run("docker", "network", "create", "--internal", network)
    ids = []

    def start(alias, *args):
        cid = run("docker", "run", "-d", "--rm", "--network", network,
                  "--network-alias", alias, "--memory=192m", *args)
        ids.append(cid)
        return cid

    try:
        with tempfile.TemporaryDirectory() as folder:
            tmp = Path(folder)
            tmp.chmod(0o755)
            config = ROOT/"infrastructure/monitoring"
            discovery = (config/"prometheus/prometheus.yml").read_text()
            block = discovery.split("# BEGIN local receiver\n")[1].split("# END local receiver")[0]
            (tmp/"prom.yml").write_text("global: {evaluation_interval: 1s}\n"
                                        "rule_files: [/probe/rules.yml]\n"+block)
            (tmp/"core-alertmanager.json").write_text('[{"targets":["alertmanager:9093"]}]')
            (tmp/"rules.yml").write_text("groups:\n- name: local\n  rules:\n"
                "  - alert: CoreDeliveryProbe\n    expr: vector(1)\n")
            for f in tmp.iterdir():
                f.chmod(0o644)
            sink = start("alert-receiver", "-v", f"{Path(__file__).resolve()}:/receiver.py:ro",
                         receiver, "python", "/receiver.py", "--receive")
            start("alertmanager", "--tmpfs", "/alertmanager:mode=1777,size=32m",
                  "-v", f"{config}/alertmanager.yml:/config.yml:ro", manager,
                  "--config.file=/config.yml", "--cluster.listen-address=")
            prom = start("prometheus", "--tmpfs", "/prometheus:mode=1777,size=64m",
                         "-v", f"{tmp}:/probe:ro", "-v", f"{tmp}:/etc/livingdocs-alerts:ro",
                         prometheus, "--rules.alert.resend-delay=5s", "--config.file=/probe/prom.yml", "--storage.tsdb.path=/prometheus")
            for status in ("firing", "resolved"):
                for _ in range(90):
                    if "probe "+status in run("docker", "logs", sink):
                        break
                    time.sleep(1)
                else:
                    raise RuntimeError("Missing delivery: "+status)
                print("PASS receiver", status, flush=True)
                if status == "firing":
                    rule = tmp/"rules.yml"
                    rule.write_text(rule.read_text().replace("vector(1)", "vector(1) > 2"))
                    run("docker", "kill", "--signal=HUP", prom)
    finally:
        for cid in reversed(ids):
            sp.run(["docker", "stop", "-t", "5", cid], stdout=sp.DEVNULL)
        sp.run(["docker", "network", "rm", network], check=True, stdout=sp.DEVNULL)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--receive", action="store_true")
    mode.add_argument("--apply", action="store_true")
    parser.add_argument("--images", type=Path)
    args = parser.parse_args()
    if args.receive:
        receive()
    elif args.apply:
        if not args.images:
            parser.error("--apply requires --images")
        exercise(args.images)
    else:
        print("Dry run. --apply starts one internal delivery fixture.")
