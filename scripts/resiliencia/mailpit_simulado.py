"""Sustituto de Mailpit para las pruebas de resiliencia (no reemplaza a Mailpit en el benchmark).
Sustituto minimo de Mailpit SOLO para la prueba local: SMTP en 1025 y API en 8025."""
import asyncore, email, json, re, smtpd, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

lock = threading.Lock()
messages = []
stats = {"pdf_ok": 0, "pdf_corrupto": 0, "html": 0, "sin_adjunto": 0}

def pdf_valido(b):
    m = re.search(rb"startxref\n(\d+)\n%%EOF", b)
    return bool(m) and b[int(m.group(1)):].startswith(b"xref\n")

class Sink(smtpd.SMTPServer):
    def process_message(self, peer, mailfrom, rcpttos, data, **kw):
        msg = email.message_from_bytes(data)
        kind = "sin_adjunto"
        for part in msg.walk():
            if part.get_content_disposition() == "attachment":
                body = part.get_payload(decode=True)
                if part.get_content_type() == "application/pdf":
                    kind = "pdf_ok" if pdf_valido(body) else "pdf_corrupto"
                else:
                    kind = "html"
        with lock:
            messages.extend(rcpttos)
            stats[kind] += 1

class Api(BaseHTTPRequestHandler):
    def _send(self, obj):
        body = json.dumps(obj).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        with lock:
            n, unique = len(messages), len(set(messages))
        if self.path.startswith("/api/v1/info"):
            self._send({"Messages": n, "RuntimeStats": {"destinatarios_unicos": unique, **stats}})
        else:
            self._send({"total": n})
    def do_DELETE(self):
        with lock:
            messages.clear()
            for k in stats: stats[k] = 0
        self._send({})
    def log_message(self, *a):
        pass

Sink(("127.0.0.1", 1025), None, decode_data=False)
threading.Thread(target=lambda: ThreadingHTTPServer(("127.0.0.1", 8025), Api).serve_forever(), daemon=True).start()
asyncore.loop()
