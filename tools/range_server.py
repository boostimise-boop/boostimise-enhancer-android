"""A small web server that behaves like GitHub's release downloads, for testing the app's pack downloader.

    android-tools\venv-phone\Scripts\python.exe -I boostimise-android\tools\range_server.py FILE [--port 8765]
        [--expire SECONDS] [--drop-every N]

  GET /pack.zip        302 -> /blob?t=<token>           (like github.com -> release-assets.githubusercontent.com)
  GET /blob?t=<token>  200 / 206 with Range support; a suffix range (bytes=-N) answers 501, as GitHub's does;
                       a token older than --expire seconds answers 403 (the signed address ran out);
                       every N-th ranged request is cut off half way (--drop-every), to test resuming.
"""
from __future__ import annotations

import argparse
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

args = None
tokens: dict[str, float] = {}
lock = threading.Lock()
count = 0
stats = {"redirects": 0, "ranged": 0, "refused": 0, "dropped": 0, "bytes": 0}


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def do_GET(self):
        global count
        u = urlsplit(self.path)
        if u.path == "/stats":
            body = repr(stats).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if u.path == "/pack.zip":
            tok = secrets.token_hex(8)
            with lock:
                tokens[tok] = time.time()
                stats["redirects"] += 1
            self.send_response(302)
            self.send_header("Location", f"/blob?t={tok}")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if u.path != "/blob":
            self.send_error(404)
            return
        tok = (parse_qs(u.query).get("t") or [""])[0]
        with lock:
            born = tokens.get(tok)
        if born is None or (args.expire and time.time() - born > args.expire):
            stats["refused"] += 1
            self.send_response(403)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        data = Path(args.file)
        size = data.stat().st_size
        rng = self.headers.get("Range")
        if not rng:
            self.send_response(200)
            self.send_header("Content-Length", str(size))
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            with data.open("rb") as f:
                self._send(f, size, 0)
            return
        m = re.fullmatch(r"bytes=(\d*)-(\d*)", rng.strip())
        if not m or not m.group(1):
            self.send_response(501)                               # suffix ranges: GitHub's CDN refuses them
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        a = int(m.group(1))
        b = min(size - 1, int(m.group(2))) if m.group(2) else size - 1
        if a > b:
            self.send_response(416)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        with lock:
            count += 1
            stats["ranged"] += 1
            drop = bool(args.drop_every) and count % args.drop_every == 0 and (b - a) > 1_000_000
        n = b - a + 1
        self.send_response(206)
        self.send_header("Content-Range", f"bytes {a}-{b}/{size}")
        self.send_header("Content-Length", str(n))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        with data.open("rb") as f:
            self._send(f, n, a, cut=n // 2 if drop else None)
        if drop:
            stats["dropped"] += 1
            self.close_connection = True

    def _send(self, f, n, start, cut=None):
        f.seek(start)
        left = n if cut is None else cut
        try:
            while left > 0:
                chunk = f.read(min(256 * 1024, left))
                if not chunk:
                    break
                self.wfile.write(chunk)
                left -= len(chunk)
                stats["bytes"] += len(chunk)
            if cut is not None:
                self.wfile.flush()
                self.connection.shutdown(2)
        except (BrokenPipeError, ConnectionResetError, OSError):
            self.close_connection = True


def main():
    global args
    ap = argparse.ArgumentParser()
    ap.add_argument("file")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--expire", type=float, default=0)
    ap.add_argument("--drop-every", type=int, default=0)
    ap.add_argument("--lifetime", type=float, default=0, help="exit by itself after this many seconds")
    args = ap.parse_args()
    if args.lifetime:
        import os
        threading.Timer(args.lifetime, lambda: os._exit(0)).start()
    srv = ThreadingHTTPServer(("127.0.0.1", args.port), H)
    print(f"serving {args.file} on http://127.0.0.1:{args.port}/pack.zip", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
