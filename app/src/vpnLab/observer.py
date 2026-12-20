"""Emulator host only. No forwarding, DNS lookups, address logs, request logs or files."""
import re
import sys
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from socketserver import BaseRequestHandler, UDPServer
from threading import Event, Thread
from time import monotonic

ROUTES = {
    18601: "manga", 18602: "independent", 18603: "coil", 18604: "download",
    18605: "tracker", 18606: "update", 18607: "web", 18608: "image",
    18609: "redirect", 18610: "target", 18612: "ipv4", 18613: "pack",
}
PATHS = {f"/{mode}/{phase}" for mode in ("raw", "guard") for phase in (
    "control", "pending", "tun", "lost", "revoked", "restart", "off",
)}


def dns_observation(message):
    # DNS control for a disposable emulator started with -dns-server 127.0.0.1.
    # Never forward anything. Retain neither labels nor client addresses.
    if len(message) < 24 or message[2] & 128 or message[4:6] != b"\0\1":
        return None
    end = 13 + message[12]
    if message[end:end + 6].lower() != b"\x04test\0" or len(message) < end + 10:
        return None
    label = message[13:end].lower()
    match = re.fullmatch(rb"miyo-(guard|raw)-([a-z]+)-[0-9]{1,20}", label)
    if not match:
        return None
    path = "/" + "/".join(part.decode("ascii") for part in match.groups())
    if path not in PATHS or message[end + 8:end + 10] != b"\0\1":
        return None
    # A synthetic NXDOMAIN is enough to observe a direct DNS attempt.
    answer = message[:2] + b"\x81\x83\0\1" + bytes(6) + message[12:end + 10]
    return path[1:], answer


class Resolver(BaseRequestHandler):
    def handle(self):
        message, sock = self.request
        result = dns_observation(message)
        if result is not None:
            phase, answer = result
            print(f"{monotonic():.3f} dns {phase}", flush=True)
            sock.sendto(answer, self.client_address)


class Observer(ThreadingHTTPServer):
    def get_request(self):
        conn, addr = super().get_request()
        conn.settimeout(4)
        self.record("accept")
        return conn, addr

    def record(self, event):
        print(f"{monotonic():.3f} {ROUTES[self.server_port]} {event}", flush=True)

    def handle_error(self, request, client_address):
        self.record("incomplete")


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path not in PATHS:
            self.send_error(404)
            return
        port = self.server.server_port
        self.server.record(self.path[1:])
        body, mime = b"lab", "text/plain"
        if port == 18609:
            self.send_response(302)
            self.send_header("Location", "http://10.0.2.2:18610" + self.path)
            body = b""
        elif port == 18604 and self.headers.get("Range") == "bytes=1-":
            self.send_response(206)
            self.send_header("Content-Range", "bytes 1-2/3")
            body = body[1:]
        else:
            self.send_response(200)
            if port in (18603, 18608):
                body = bytes.fromhex("47494638396101000100800000000000ffffff21f90401000000002c"
                                     "00000000010001000002024401003b")
                mime = "image/gif"
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    with ExitStack() as stack:
        if sys.argv[1:] == ["--isolated-dns"]:
            server = stack.enter_context(UDPServer(("127.0.0.1", 53), Resolver))
            Thread(target=server.serve_forever, daemon=True).start()
            print("Synthetic DNS observer ready on host loopback", flush=True)
        for port in ROUTES:
            server = stack.enter_context(Observer(("127.0.0.1", port), Handler))
            Thread(target=server.serve_forever, daemon=True).start()
        print("Ready. Run unbound controls before arming and after explicit off.", flush=True)
        try:
            Event().wait()
        except KeyboardInterrupt:
            pass
