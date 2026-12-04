"""Server locale (mod. 33, solo Windows): i valori di UsageAI in JSON su http://127.0.0.1:<porta>/usage.

Come `codexbar serve` di CodexBar (docs/cli.md): legato solo a 127.0.0.1 (mai 0.0.0.0), rifiuta le intestazioni
Host che non sono di questo PC (difesa dal DNS rebinding), niente CORS, niente TLS. Qui in più (D20): sola
lettura (solo GET /usage e /health), nessun token perché non c'è niente di segreto (nessuna credenziale nel JSON:
i messaggi d'errore sono quelli del menu), spento di default.
"""
from __future__ import annotations

import json
import logging
import socket
import threading
import time
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

from .core import PROVIDER_NAMES

log = logging.getLogger("usageai")

INDIRIZZO = "127.0.0.1"
PORTA_PREDEFINITA = 8787
PORTA_MIN, PORTA_MAX = 1024, 65535
MAX_CONNESSIONI = 8   # rev. 6: le altre si chiudono subito (ogni connessione muta tiene un thread 10 s)


def host_valido(host: str | None, porta: int) -> bool:
    """Vero solo per «127.0.0.1:<porta>» o «localhost:<porta>» (maiuscole indifferenti)."""
    if not host:
        return False
    return host.strip().lower() in (f"127.0.0.1:{porta}", f"localhost:{porta}")


def _iso(dt: datetime | None) -> str | None:
    return dt.astimezone(timezone.utc).isoformat().replace("+00:00", "Z") if dt is not None else None


def _copia(d: dict) -> dict:
    """Copia di un dizionario che il thread dei controlli può cambiare nello stesso momento."""
    for _ in range(5):
        try:
            return dict(d)
        except RuntimeError:
            continue
    return {}


def corpo_usage(app, now: datetime) -> dict:
    """Il JSON di GET /usage: finestre e righe informative di tutti i servizi, ed errori come nel menu."""
    windows, errors = _copia(app.windows), _copia(app.errors)
    righe = []
    for p in app.providers:
        for w in windows.get(p.id, []) or []:
            righe.append({
                "service": w.provider,
                "service_name": PROVIDER_NAMES.get(w.provider, getattr(p, "name", w.provider)),
                "key": w.key,
                "label": w.label,
                "percent": None if w.is_info else round(float(w.utilization), 1),
                "resets_at": _iso(w.resets_at),
                "info": w.note if w.is_info else None,
            })
    errori = {pid: str(msg) for pid, msg in errors.items()}
    if getattr(app, "general_error", None):
        errori["usageai"] = str(app.general_error)
    return {
        "app": "UsageAI",
        "updated_at": _iso(getattr(app, "last_check", None)),
        "generated_at": _iso(now),
        "windows": righe,
        "errors": errori,
    }


class _Gestore(BaseHTTPRequestHandler):
    server_version = "UsageAI"
    sys_version = ""
    timeout = 10   # secondi: una connessione muta (o lentissima) si chiude, non tiene un thread per sempre

    def log_message(self, format, *args):   # niente righe su stderr (l'app è senza console)
        pass

    def _rispondi(self, codice: int, corpo: dict, extra: dict | None = None) -> None:
        dati = json.dumps(corpo, ensure_ascii=False).encode("utf-8")
        self.send_response(codice)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(dati)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(dati)

    def do_GET(self):
        porta = self.server.server_address[1]
        if not host_valido(self.headers.get("Host"), porta):
            self._rispondi(403, {"error": "host non consentito"})
            return
        path = urlsplit(self.path).path
        if path == "/health":
            self._rispondi(200, {"status": "ok"})
        elif path == "/usage":
            try:
                corpo = corpo_usage(self.server.app, datetime.now(timezone.utc))
            except Exception:
                log.exception("server locale: risposta non preparata")
                self._rispondi(500, {"error": "errore interno"})
                return
            self._rispondi(200, corpo)
        else:
            self._rispondi(404, {"error": "non trovato"})

    def _non_consentito(self):
        self._rispondi(405, {"error": "solo GET"}, {"Allow": "GET"})

    do_POST = do_PUT = do_DELETE = do_PATCH = do_OPTIONS = do_HEAD = _non_consentito


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False   # su Windows permetterebbe a due programmi la stessa porta

    def __init__(self, porta: int, app):
        self._posti = threading.BoundedSemaphore(MAX_CONNESSIONI)   # rev. 6
        self.avviato = threading.Event()   # serve_forever partito: solo allora shutdown() non si blocca
        super().__init__((INDIRIZZO, porta), _Gestore)
        self.app = app

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):   # Windows: nessun altro programma sulla stessa porta
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()

    def process_request(self, request, client_address):
        if not self._posti.acquire(blocking=False):
            self.shutdown_request(request)   # troppe connessioni insieme: questa si chiude subito
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self._posti.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self._posti.release()


_lock = threading.Lock()
_attivo: dict = {}   # {"server": _Server, "porta": int}


def porta_attiva() -> int | None:
    """La porta su cui il server sta rispondendo, o None se è fermo."""
    s = _attivo.get("server")
    return s.server_address[1] if s is not None else None


def ferma() -> None:
    with _lock:
        _ferma()


def _servi(s) -> None:
    s.avviato.set()
    s.serve_forever()


def _ferma() -> None:
    """Non si blocca mai (rev. 6, D8): shutdown() solo se serve_forever è partito, e al massimo 5 secondi in tutto."""
    s = _attivo.pop("server", None)
    if s is not None:
        fine = time.monotonic() + 5
        try:
            if s.avviato.wait(2):
                t = threading.Thread(target=s.shutdown, daemon=True)
                t.start()
                t.join(max(0.0, fine - time.monotonic()))
        finally:
            s.server_close()
        log.info("server locale fermato")


def applica(app) -> None:
    """Avvia, ferma o riavvia il server secondo le Impostazioni (server_enabled, server_port)."""
    voluto = bool(getattr(app.settings, "server_enabled", False))
    porta = int(getattr(app.settings, "server_port", PORTA_PREDEFINITA))
    with _lock:
        s = _attivo.get("server")
        if s is not None and (not voluto or s.server_address[1] != porta or s.app is not app):
            _ferma()
            s = None
        if not voluto or s is not None:
            return
        try:
            s = _Server(porta, app)
        except OSError as e:
            log.warning("server locale: porta %d non disponibile (%s)", porta, type(e).__name__)
            app.notify(f"UsageAI: la porta {porta} è occupata", "Cambia porta nelle Impostazioni (Server locale).")
            return
        _attivo["server"] = s
        threading.Thread(target=_servi, args=(s,), name="usageai-server", daemon=True).start()
        log.info("server locale su http://%s:%d/usage", INDIRIZZO, porta)
