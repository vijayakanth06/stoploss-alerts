"""Small JSON API plus the app page. Standard library only."""
from __future__ import annotations
import hmac
import json
import logging
import re
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse, parse_qs

from .service import BadInput

WEB = Path(__file__).parent / "web"
log = logging.getLogger("stoploss.http")
MANIFEST = {"name": "Stop-loss alerts", "short_name": "Stop-loss", "start_url": "/", "display": "standalone",
            "background_color": "#ffffff", "theme_color": "#ffffff",
            "icons": [{"src": "/icon.svg", "sizes": "any", "type": "image/svg+xml"}]}
ICON = ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96"><rect width="96" height="96" rx="22" fill="#0b57d0"/>'
        '<path d="M18 62l18-18 14 12 28-28" fill="none" stroke="#fff" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"/>'
        '<path d="M18 74h60" stroke="#8ab4f8" stroke-width="5" stroke-dasharray="6 6" stroke-linecap="round"/></svg>')


def make_handler(svc, token: str):
    class H(BaseHTTPRequestHandler):
        server_version = "stoploss"

        def log_message(self, fmt, *a):
            log.debug(fmt, *a)

        def _send(self, code, body, ctype="application/json"):
            data = body if isinstance(body, bytes) else (json.dumps(body, ensure_ascii=False) if ctype == "application/json" else body).encode()
            self.send_response(code)
            self.send_header("Content-Type", ctype + ("; charset=utf-8" if "json" in ctype or "html" in ctype else ""))
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(data)

        def _authed(self) -> bool:
            got = self.headers.get("X-Token", "")
            if hmac.compare_digest(got.encode(), token.encode()):
                return True
            self._send(401, {"error": "Enter the app token"})
            return False

        def _body(self) -> dict:
            n = int(self.headers.get("Content-Length") or 0)
            if n > 100_000:
                raise BadInput("Request too large")
            raw = self.rfile.read(n) if n else b"{}"
            try:
                d = json.loads(raw or b"{}")
            except ValueError:
                raise BadInput("Not valid JSON")
            if not isinstance(d, dict):
                raise BadInput("Expected an object")
            return d

        def _route(self, method):
            url = urlparse(self.path)
            path = url.path
            if method == "GET" and path in ("/", "/index.html"):
                return self._send(200, (WEB / "index.html").read_bytes(), "text/html")
            if method == "GET" and path == "/manifest.webmanifest":
                return self._send(200, json.dumps(MANIFEST).encode(), "application/manifest+json")
            if method == "GET" and path == "/icon.svg":
                return self._send(200, ICON.encode(), "image/svg+xml")
            if not path.startswith("/api/"):
                return self._send(404, {"error": "not found"})
            if not self._authed():
                return
            try:
                if method == "GET" and path == "/api/state":
                    return self._send(200, svc.snapshot())
                if method == "GET" and path == "/api/suggest":
                    q = parse_qs(url.query)
                    sym = (q.get("symbol") or [""])[0].strip().upper()
                    if not re.match(r"^[A-Z0-9&\-]{1,20}$", sym):
                        raise BadInput("Use the NSE or BSE symbol, like SBIN")
                    s = svc.suggest(sym, (q.get("exchange") or ["NSE"])[0].upper())
                    return self._send(200, s.__dict__)
                if method == "POST" and path == "/api/positions":
                    return self._send(201, {"id": svc.add(self._body())["id"]})
                if method == "POST" and path == "/api/ipos":
                    return self._send(201, {"id": svc.save_ipo(self._body())["id"]})
                if method == "POST" and path == "/api/test-alert":
                    ok = svc.notifier.send("test", "Test alert from Stop-loss alerts", "If you can read this on your phone, alerts work.")
                    return self._send(200, {"sent": ok, "phone_ready": svc.notifier.configured})
                if method == "POST" and path == "/api/check-now":
                    ran = svc.tick(force=True)
                    return self._send(200, {"ran": ran, "log": list(svc.log)[:5]})
                m = re.match(r"^/api/(positions|ipos)/(\d+)(/rearm|/restore)?$", path)
                if m:
                    kind, i, extra = m.group(1), int(m.group(2)), m.group(3)
                    if kind == "positions":
                        if method == "PUT":
                            svc.edit(i, self._body()); return self._send(200, {"ok": True})
                        if method == "DELETE":
                            svc.delete(i); return self._send(200, {"ok": True})
                        if method == "POST" and extra == "/rearm":
                            svc.rearm(i); return self._send(200, {"ok": True})
                        if method == "POST" and extra == "/restore":
                            svc.restore(i); return self._send(200, {"ok": True})
                    else:
                        if method == "PUT":
                            svc.save_ipo(self._body(), i); return self._send(200, {"ok": True})
                        if method == "DELETE":
                            svc.delete_ipo(i); return self._send(200, {"ok": True})
                return self._send(404, {"error": "not found"})
            except BadInput as e:
                return self._send(400, {"error": str(e)})
            except KeyError:
                return self._send(404, {"error": "That stock is no longer in your list"})
            except Exception:
                log.exception("request failed")
                return self._send(500, {"error": "Something went wrong on the server"})

        def do_GET(self):
            self._route("GET")

        def do_POST(self):
            self._route("POST")

        def do_PUT(self):
            self._route("PUT")

        def do_DELETE(self):
            self._route("DELETE")

    return H


def serve(svc, host: str, port: int, token: str) -> ThreadingHTTPServer:
    httpd = ThreadingHTTPServer((host, port), make_handler(svc, token))
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd
