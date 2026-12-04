"""Temporary, loopback-only GitHub webhook receiver for App registration demos.

The public tunnel must point only at this process, never at S01/Gateway/S02.
It verifies X-Hub-Signature-256 and discards payloads without side effects.
This is not the production S02 webhook ingest implementation.
"""
import argparse
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import secrets
import threading

PORT = 18444
MAX_BODY = 1024 * 1024
EVENTS = frozenset({'ping', 'push', 'pull_request', 'installation', 'installation_repositories'})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--directory', type=Path, required=True)
    parser.add_argument('--secret-path', type=Path, help='Reuse an existing local secret file when restarting the demo receiver')
    args = parser.parse_args()
    directory = args.directory.resolve()
    directory.mkdir(parents=True, exist_ok=True)
    secret_path = args.secret_path.resolve() if args.secret_path else directory/'webhook-secret.txt'
    if args.secret_path:
        secret = secret_path.read_bytes().strip()
        if not 32 <= len(secret) <= 255: raise SystemExit('Invalid demo secret file length')
    else:
        if secret_path.exists(): raise SystemExit('Refusing to overwrite an existing demo webhook secret')
        secret = secrets.token_urlsafe(48).encode('ascii')
        secret_path.write_bytes(secret + b'\n')
    counters = {event:0 for event in EVENTS}
    lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_): pass

        def respond(self, code):
            self.send_response(code)
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', '0')
            self.end_headers()

        def do_GET(self):
            return self.respond(204 if self.path == '/health' else 404)

        def do_POST(self):
            if self.path != '/github/webhook': return self.respond(404)
            if self.headers.get('Transfer-Encoding'): return self.respond(400)
            try: length = int(self.headers.get('Content-Length', '-1'))
            except ValueError: return self.respond(400)
            if length < 0 or length > MAX_BODY: return self.respond(413)
            content_type = self.headers.get('Content-Type', '').split(';', 1)[0].lower()
            if content_type != 'application/json': return self.respond(415)
            event = self.headers.get('X-GitHub-Event', '')
            if event not in EVENTS: return self.respond(400)
            signature = self.headers.get('X-Hub-Signature-256', '')
            if len(signature) != 71 or not signature.startswith('sha256='):
                return self.respond(403)
            payload = self.rfile.read(length)
            if len(payload) != length: return self.respond(400)
            expected = 'sha256=' + hmac.new(secret, payload, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(signature, expected): return self.respond(403)
            with lock:
                counters[event] += 1
                print('VERIFIED ' + event + ' count=' + str(counters[event]), flush=True)
            return self.respond(204)

    server = ThreadingHTTPServer(('127.0.0.1', PORT), Handler)
    print('READY port=' + str(PORT) + ' secretPath=' + str(secret_path), flush=True)
    try: server.serve_forever()
    except KeyboardInterrupt: pass
    finally: server.server_close()


if __name__ == '__main__':
    main()
