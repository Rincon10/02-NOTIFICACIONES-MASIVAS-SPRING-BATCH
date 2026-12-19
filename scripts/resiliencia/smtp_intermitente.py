"""SMTP intermitente para las demos de resiliencia.

Escucha en --port y reenvia al SMTP real (--target, por defecto Mailpit en 127.0.0.1:1025).
Simula fallas del servidor de correo de dos formas:
  --fallar-primeras N   rechaza las primeras N conexiones con "421 Service not available"
  --caida-desde S --caida-hasta E   rechaza todas las conexiones entre los segundos S y E desde que arranca
Cada conexion queda en el log con su hora exacta, para ver los reintentos y las esperas (backoff).
"""
import argparse
import socket
import threading
import time
from datetime import datetime

p = argparse.ArgumentParser()
p.add_argument("--port", type=int, default=2525)
p.add_argument("--target", default="127.0.0.1:1025")
p.add_argument("--fallar-primeras", type=int, default=0)
p.add_argument("--caida-desde", type=float, default=-1)
p.add_argument("--caida-hasta", type=float, default=-1)
a = p.parse_args()
host, port = a.target.split(":")
inicio = time.time()
contador = 0
lock = threading.Lock()


def log(msg):
    print(f"{datetime.now().strftime('%H:%M:%S.%f')[:-3]}  {msg}", flush=True)


def pipe(src, dst):
    try:
        while True:
            data = src.recv(65536)
            if not data:
                break
            dst.sendall(data)
    except OSError:
        pass
    finally:
        for s in (src, dst):
            try:
                s.close()
            except OSError:
                pass


def atender(cliente):
    global contador
    with lock:
        contador += 1
        n = contador
    t = time.time() - inicio
    caida = a.caida_desde <= t < a.caida_hasta
    if n <= a.fallar_primeras or caida:
        motivo = f"conexion {n} rechazada" + (" (ventana de caida)" if caida else "")
        log(f"{motivo}: 421 Service not available")
        cliente.sendall(b"421 mailpit.test Service not available, try again later\r\n")
        cliente.close()
        return
    log(f"conexion {n} aceptada -> {a.target}")
    destino = socket.create_connection((host, int(port)))
    threading.Thread(target=pipe, args=(cliente, destino), daemon=True).start()
    threading.Thread(target=pipe, args=(destino, cliente), daemon=True).start()


srv = socket.socket()
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1", a.port))
srv.listen(50)
log(f"SMTP intermitente en :{a.port} -> {a.target} (fallar-primeras={a.fallar_primeras}, caida={a.caida_desde}..{a.caida_hasta}s)")
while True:
    c, _ = srv.accept()
    threading.Thread(target=atender, args=(c,), daemon=True).start()
