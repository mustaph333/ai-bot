# ============================================================
#  phonelink.py - phone Nova <-> PC Nova, LAN only (v3.0)
#
#  Phone xs already speaks this contract (Jarvis PC link):
#    POST http://<pc-ip>:8765/command   {"command": "..."}
#  This is the PC side that was missing.
#
#  Safety, in code:
#   - OFF by default. Isaac turns it on in config.py and
#     invents a long token; no token = server refuses to start.
#   - Token required on every request (X-XS-Token header or
#     "token" in the JSON), compared in constant time.
#   - LAN only: non-private client IPs are rejected.
#   - Commands go through the SAME router/dry-run gate as
#     voice: dangerous still needs Isaac's Yes on the PC,
#     delete/send/pay/password/shell are still refused.
#   - PC -> phone: "send to phone ..." queues a line in
#     phone_queue.jsonl; the phone can GET /queue (token)
#     and POST /queue/ack to clear what it took.
#   - Small bodies, rate limit, every command logged.
# ============================================================

import hmac
import ipaddress
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
QUEUE_FILE = os.path.join(HERE, "phone_queue.jsonl")
MAX_BODY = 4096
MIN_TOKEN_LEN = 16


def _is_private(ip):
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        return False
    return addr.is_private or addr.is_loopback


def queue_to_phone(text, queue_file=None):
    """Append one PC -> phone line. Returns queue size."""
    text = str(text or "").strip()
    if not text:
        return 0
    path = queue_file or QUEUE_FILE
    entry = {"text": text[:500], "at": int(time.time())}
    with open(path, "a", encoding="utf-8") as f:
        f.write(json.dumps(entry) + "\n")
    return len(read_queue(path))


def read_queue(queue_file=None):
    path = queue_file or QUEUE_FILE
    try:
        with open(path, encoding="utf-8") as f:
            return [json.loads(ln) for ln in f if ln.strip()]
    except (OSError, ValueError):
        return []


def clear_queue(queue_file=None):
    path = queue_file or QUEUE_FILE
    try:
        os.remove(path)
    except OSError:
        pass


class PhoneLink:
    """LAN command listener. on_command(text) routes like voice."""

    def __init__(self, on_command, token="", port=8765,
                 enabled=False, queue_file=None, log=None):
        self.on_command = on_command
        self.token = str(token or "")
        self.port = int(port or 8765)
        self.enabled = bool(enabled)
        self.queue_file = queue_file or QUEUE_FILE
        self.log = log or (lambda msg: None)
        self._server = None
        self._thread = None
        self._hits = []          # rate-limit timestamps
        self._lock = threading.Lock()

    @property
    def running(self):
        return self._server is not None

    def status(self):
        if not self.enabled:
            return ("Phone link off. Set PHONE_LINK_ENABLED = True "
                    "and a long PHONE_LINK_TOKEN in config.py.")
        if len(self.token) < MIN_TOKEN_LEN:
            return ("Phone link needs a token of 16+ characters "
                    "in config.py - I won't run without one.")
        if self.running:
            queued = len(read_queue(self.queue_file))
            return (f"Phone link on, port {self.port}. "
                    f"{queued} message(s) queued for your phone.")
        return "Phone link enabled but not running."

    def start(self):
        """Returns (ok, message). Never raises."""
        if not self.enabled:
            return False, self.status()
        if len(self.token) < MIN_TOKEN_LEN:
            return False, self.status()
        if self.running:
            return True, self.status()
        link = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass  # cat.log is our log, not stderr spam

            def _reply(self, code, payload):
                body = json.dumps(payload).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def _authed(self, data=None):
                given = (self.headers.get("X-XS-Token")
                         or (data or {}).get("token") or "")
                return hmac.compare_digest(str(given), link.token)

            def _guard(self, data=None):
                if not _is_private(self.client_address[0]):
                    self._reply(403, {"ok": False,
                                      "error": "LAN only"})
                    return False
                now = time.time()
                with link._lock:
                    link._hits = [t for t in link._hits
                                  if now - t < 60]
                    if len(link._hits) >= 30:
                        self._reply(429, {"ok": False,
                                          "error": "slow down"})
                        return False
                    link._hits.append(now)
                if not self._authed(data):
                    link.log("phone link: bad token refused")
                    self._reply(401, {"ok": False,
                                      "error": "bad token"})
                    return False
                return True

            def do_GET(self):
                if self.path.rstrip("/") in ("/queue", "/status"):
                    if not self._guard():
                        return
                    self._reply(200, {
                        "ok": True,
                        "queue": read_queue(link.queue_file),
                        "status": link.status()})
                else:
                    self._reply(404, {"ok": False})

            def do_POST(self):
                try:
                    length = int(self.headers.get(
                        "Content-Length") or 0)
                except ValueError:
                    length = 0
                if length <= 0 or length > MAX_BODY:
                    self._reply(413, {"ok": False,
                                      "error": "body size"})
                    return
                try:
                    data = json.loads(
                        self.rfile.read(length).decode("utf-8"))
                except (ValueError, UnicodeDecodeError):
                    self._reply(400, {"ok": False,
                                      "error": "bad json"})
                    return
                if not isinstance(data, dict) \
                        or not self._guard(data):
                    return
                path = self.path.rstrip("/")
                if path == "/command":
                    command = str(data.get("command") or "").strip()
                    if not command:
                        self._reply(400, {"ok": False,
                                          "error": "no command"})
                        return
                    link.log(f"phone link command: {command[:200]}")
                    # Same gate as voice: dry-run/dangerous rules
                    # in main.py decide; nothing runs blind here.
                    threading.Thread(
                        target=link.on_command, args=(command,),
                        daemon=True).start()
                    self._reply(200, {"ok": True,
                                      "queued": command})
                elif path == "/queue/ack":
                    clear_queue(link.queue_file)
                    self._reply(200, {"ok": True, "queue": []})
                else:
                    self._reply(404, {"ok": False})

        try:
            self._server = ThreadingHTTPServer(
                ("0.0.0.0", self.port), Handler)
        except OSError as exc:
            self._server = None
            return False, f"Phone link couldn't start: {exc}"
        self._thread = threading.Thread(
            target=self._server.serve_forever, daemon=True)
        self._thread.start()
        return True, self.status()

    def stop(self):
        if self._server:
            self._server.shutdown()
            self._server = None
