"""Loopback-only browser entry for manual Postman acceptance; no auth/state shortcuts.

The real S02 sets and validates the HttpOnly nonce cookie. TLS files are local
fixtures, never installed into OS trust. Request queries/headers/bodies aren't logged.
"""
import html
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import ssl
import subprocess
import threading
from urllib.parse import parse_qs, urlsplit

SCRIPT = """
document.querySelector('form').addEventListener('submit', async event => {
  event.preventDefault();
  const notice=document.querySelector('#notice');
  const password=document.querySelector('#password');
  notice.textContent='Đang đăng nhập S01 và bắt đầu consent...';
  try {
    const login=await fetch('/api/v1/auth/login',{method:'POST',credentials:'same-origin',
      headers:{'Content-Type':'application/json'},body:JSON.stringify({email:document.querySelector('#email').value,password:password.value})});
    password.value='';
    if(!login.headers.get('Content-Type')?.includes('json'))throw Error('LOGIN_HTTP_'+login.status);
    const identity=await login.json();
    if(!login.ok)throw Error(identity.code || 'LOGIN_FAILED');
    const started=await fetch('/api/v1/integrations/github/authorization-contexts',{method:'POST',credentials:'same-origin',
      headers:{'Content-Type':'application/json','Authorization':'Bearer '+identity.data.accessToken},
      body:JSON.stringify({workspaceId:document.querySelector('#workspace').value})});
    if(!started.headers.get('Content-Type')?.includes('json'))throw Error('CONTEXT_HTTP_'+started.status);
    const result=await started.json();
    if(!started.ok)throw Error(result.code || 'CONTEXT_CREATE_FAILED');
    const destination=new URL(result.data.authorizationUrl);
    if(destination.origin!=='https://github.com' || destination.pathname!=='/login/oauth/authorize')throw Error('UNEXPECTED_AUTHORIZE_URL');
    location.assign(destination.href);
  } catch(error) {notice.textContent=error.message;}
});
"""


def start(directory: Path, gateway: str, email: str, workspace: str, openssl: str):
    directory.mkdir(parents=True, exist_ok=True)
    certificate, key = directory/'localhost.crt', directory/'localhost.key'
    config=directory/'openssl.cnf'
    if certificate.exists() != key.exists(): raise RuntimeError('Incomplete local HTTPS fixture certificate')
    if not certificate.exists():
        config.write_text('[req]\ndistinguished_name=dn\nprompt=no\nx509_extensions=extensions\n[dn]\nCN=localhost\n[extensions]\nsubjectAltName=DNS:localhost,IP:127.0.0.1\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n')
        created=subprocess.run([openssl,'req','-x509','-newkey','rsa:2048','-nodes','-days','3',
            '-config',str(config),
            '-keyout',str(key),'-out',str(certificate)],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        if created.returncode: raise RuntimeError('Cannot create the local HTTPS fixture certificate')
    upstream=urlsplit(gateway)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass

        def send(self, body, content_type='text/html; charset=utf-8', status=200):
            payload=body.encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type',content_type)
            self.send_header('Content-Length',str(len(payload)))
            self.send_header('Cache-Control','no-store')
            self.send_header('Referrer-Policy','no-referrer')
            self.send_header('Content-Security-Policy',"default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'")
            self.end_headers();self.wfile.write(payload)

        def do_GET(self):
            parsed=urlsplit(self.path)
            if parsed.path=='/postman/github/start.js': return self.send(SCRIPT,'text/javascript; charset=utf-8')
            if parsed.path=='/postman/github/start':
                return self.send('''<!doctype html><html lang="vi"><meta charset="utf-8"><title>LivingDocs · GitHub consent</title>
                    <style>body{font:16px system-ui;max-width:650px;margin:48px auto;padding:20px}label{display:block;margin:16px 0}input{display:block;width:100%;padding:10px;box-sizing:border-box}button{padding:12px}#notice{white-space:pre-wrap}</style>
                    <h1>Bắt đầu consent GitHub thật</h1><p>Trang kiểm thử local: đăng nhập S01 thật, sau đó S02 tạo context và nonce cookie trong chính trình duyệt này.</p>
                    <form><label>Email<input id="email" type="email" autocomplete="off" required value="'''+html.escape(email,quote=True)+'''"></label>
                    <label>Mật khẩu tài khoản kiểm thử<input id="password" type="password" autocomplete="off" required></label>
                    <label>Workspace<input id="workspace" required value="'''+html.escape(workspace,quote=True)+'''"></label>
                    <button>Bắt đầu với GitHub</button></form><p id="notice"></p><script src="/postman/github/start.js"></script></html>''')
            if parsed.path=='/postman/github/complete':
                context=parse_qs(parsed.query).get('contextId',[''])[0]
                return self.send('<!doctype html><html lang="vi"><meta charset="utf-8"><title>GitHub callback</title><h1>GitHub đã quay về LivingDocs</h1><p>Đặt contextId dưới đây vào environment Postman, rồi gọi API đọc context để kiểm tra trạng thái. Trang này không thay thế kết quả xác minh của backend.</p><code>'+html.escape(context)+'</code></html>')
            return self.proxy()

        def do_POST(self): return self.proxy()
        def do_DELETE(self): return self.proxy()

        def proxy(self):
            if not urlsplit(self.path).path.startswith('/api/v1/') or self.headers.get('Transfer-Encoding'):
                return self.send('Unsupported local fixture request','text/plain',400)
            try: size=int(self.headers.get('Content-Length','0'))
            except ValueError: return self.send('Invalid body length','text/plain',400)
            if not 0<=size<=16384: return self.send('Body too large','text/plain',413)
            blocked={'host','connection','transfer-encoding','upgrade','keep-alive','proxy-authorization','proxy-authenticate','te','trailer'}
            headers={name:value for name,value in self.headers.items() if name.lower() not in blocked and not name.lower().startswith('x-forwarded-')}
            body=self.rfile.read(size) if size else None
            client=http.client.HTTPConnection(upstream.hostname,upstream.port,timeout=15)
            try:
                client.request(self.command,self.path,body=body,headers=headers)
                response=client.getresponse();payload=response.read(2*1024*1024+1)
                if len(payload)>2*1024*1024: return self.send('Response too large','text/plain',502)
                self.send_response(response.status)
                for name,value in response.getheaders():
                    if name.lower() not in blocked|{'content-length'}: self.send_header(name,value)
                self.send_header('Content-Length',str(len(payload)));self.end_headers();self.wfile.write(payload)
            except (OSError,http.client.HTTPException): self.send('Local upstream unavailable','text/plain',502)
            finally: client.close()

    server=ThreadingHTTPServer(('127.0.0.1',18443),Handler)
    context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);context.load_cert_chain(certificate,key)
    server.socket=context.wrap_socket(server.socket,server_side=True)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    return server
