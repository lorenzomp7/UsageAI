"""Registro diagnostico (mod. 41): le ultime 200 risposte dei servizi, senza segreti.

Ogni riga: ora, servizio, esito, codice HTTP, host e percorso (senza query, identificativi
mascherati) e i primi 300 caratteri della risposta, mascherata PRIMA di essere tagliata.
Non contiene mai intestazioni, parametri dell'URL, credenziali, token, cookie, email o nomi.
Stesse regole di android/.../DiagLogic.kt (stessi casi di prova).

Un errore del registro non deve mai fermare un controllo: tutto è dentro try/except.
"""
from __future__ import annotations

import re
import threading
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit

from .sanifica import CHIAVI_ID, CHIAVI_SEGRETE, NOMI_TECNICI, RE_CHIAVE, RE_EMAIL, RE_JWT, RE_UUID

MAX_LINES = 200
EXCERPT = 300

# Chiavi JSON il cui valore testuale si toglie sempre (oltre a quelle di sanifica.py).
_SEGRETE = CHIAVI_SEGRETE + ("device_code", "user_code", "credential", "csrf", "session_id", "sessionid",
                             "bearer", "private", "api-key")
# Chiavi con dati personali o identificativi: il valore diventa <id>.
_ID = CHIAVI_ID + ("address", "tracking_id")
# Etichette tecniche che contengono «name» ma non sono persone. Diversamente da sanifica.py,
# display_name NON è fra queste: in un registro da mandare a qualcuno può essere il nome dell'utente.
_TECNICI = tuple(n for n in NOMI_TECNICI if n != "display_name")

# "chiave":"valore" oppure "chiave":123, anche dentro JSON scritto come stringa (\"chiave\":\"valore\").
_RE_COPPIA = re.compile(r'(\\?)"([^"\\]{1,100})\1"(\s*:\s*)(?:\1"((?:[^"\\]|\\.)*?)\1"|(-?\d+(?:\.\d+)?))')
# Righe di intestazione HTTP finite nel testo: tutto il valore va via.
_RE_INTESTAZIONE = re.compile(r"\b(set-cookie|cookie|authorization|proxy-authorization|x-api-key|api-key)"
                              r"([ \t]*:[ \t]*)[^\r\n]*", re.I)
_RE_BEARER = re.compile(r"\bBearer\s+[A-Za-z0-9._~+/=-]+", re.I)
# Query di un indirizzo nel testo (può contenere codici o token).
_RE_URL_QUERY = re.compile(r"(https?://[^\s\"'<>?#]+)\?[^\s\"'<>]*")
# Cookie e parametri nome=valore con un nome da segreto (sessionKey, __Secure-…, ory_session_…).
_RE_NOME_VALORE = re.compile(
    r"(?<![A-Za-z0-9_.-])(__(?:Secure|Host)-[A-Za-z0-9_.-]+|[A-Za-z0-9_.-]*"
    r"(?:session|token|secret|passw|sid|auth|key|cookie|signature|csrf)[A-Za-z0-9_.-]*)=([^;&\s\"',]+)", re.I)
# Sequenze lunghe di lettere e cifre (token senza prefisso noto).
_RE_LUNGO = re.compile(r"(?<![A-Za-z0-9_-])(?=[A-Za-z_-]*\d)(?=[0-9_-]*[A-Za-z])[A-Za-z0-9_-]{40,}(?![A-Za-z0-9_-])")
_RE_SPAZI = re.compile(r"\s+")

SERVIZI = (
    ("claude.ai", "claude"),
    ("chatgpt.com", "codex"), ("auth.openai.com", "codex"),
    ("gemini.google.com", "gemini"),
    ("cursor.com", "cursor"),
    ("api.github.com", "copilot"), ("github.com", "copilot"),
    ("perplexity.ai", "perplexity"),
    ("grok.com", "grok"), ("x.ai", "grok"),
    ("mistral.ai", "mistral"),
    ("openrouter.ai", "openrouter"),
    ("kimi.com", "kimi"), ("moonshot.cn", "kimi"), ("moonshot.ai", "kimi"),
)


def _identificativo(chiave: str) -> bool:
    return any(k in chiave for k in _ID) and not any(t in chiave for t in _TECNICI)


def _coppia(m: re.Match) -> str:
    esc, chiave, sep, testo, numero = m.groups()
    low = chiave.lower()
    q = esc + '"'
    if testo is not None:
        if any(k in low for k in _SEGRETE):
            valore = q + "<rimosso>" + q
        elif _identificativo(low):
            valore = q + "<id>" + q
        else:
            return m.group(0)   # testo normale: lo pulisce il resto di maschera()
    elif "phone" in low:
        valore = "<rimosso>"
    elif _identificativo(low):
        valore = "<id>"
    else:
        return m.group(0)       # numeri (percentuali, contatori): restano
    return f"{q}{chiave}{q}{sep}{valore}"


def maschera(text: str) -> str:
    """Toglie segreti e dati personali da un testo qualsiasi (JSON, HTML, messaggi)."""
    s = _RE_COPPIA.sub(_coppia, text)
    s = RE_JWT.sub("<rimosso>", s)
    s = RE_CHIAVE.sub("<rimosso>", s)
    s = _RE_INTESTAZIONE.sub(lambda m: m.group(1) + m.group(2) + "<rimosso>", s)
    s = _RE_BEARER.sub("Bearer <rimosso>", s)
    s = _RE_URL_QUERY.sub(r"\1?<rimosso>", s)
    s = _RE_NOME_VALORE.sub(r"\1=<rimosso>", s)
    s = RE_EMAIL.sub("utente@example.com", s)
    s = RE_UUID.sub("<id>", s)
    s = _RE_LUNGO.sub("<rimosso>", s)
    return s


def _parti(url: str) -> tuple[str, str]:
    try:
        u = urlsplit(url.strip())
        return (u.hostname or "").lower(), u.path or ""
    except ValueError:
        return "", ""


def servizio(url: str) -> str:
    host, path = _parti(url)
    if (host == "github.com" or host.endswith(".github.com")) and "/releases/" in path:
        return "aggiornamenti"   # update-*.json e APK di UsageAI, non Copilot
    for dominio, nome in SERVIZI:
        if host == dominio or host.endswith("." + dominio):
            return nome
    return host or "sconosciuto"


def _segmento(seg: str) -> str:
    if (RE_UUID.fullmatch(seg) or RE_EMAIL.search(seg) or (seg.isdigit() and len(seg) >= 4)
            or (len(seg) >= 20 and any(c.isdigit() for c in seg) and any(c.isalpha() for c in seg))):
        return "<id>"
    return seg


def percorso(url: str) -> str:
    """host/percorso senza query, frammento, porta e credenziali; identificativi → <id>."""
    host, path = _parti(url)
    path = "/".join(_segmento(s) for s in path.split("/"))
    return maschera(host + path)


def esito(status: int) -> str:
    if status == 200:
        return "ok"
    if status in (401, 403):
        return "accesso negato"
    if status == 429:
        return "troppe richieste"
    if status >= 500:
        return "errore del servizio"
    return "risposta inattesa"


def _estratto(text: str) -> str:
    return _RE_SPAZI.sub(" ", maschera(text or "")).strip()[:EXCERPT]


def _ora(at: datetime, tz) -> str:
    if at.tzinfo is None:
        at = at.replace(tzinfo=timezone.utc)
    return f"{at.astimezone(tz):%Y-%m-%d %H:%M:%S}"


def riga(at: datetime, url: str, status: int, body: str, tz=None) -> str:
    return " · ".join((_ora(at, tz), servizio(url), esito(status), f"HTTP {status}", percorso(url), _estratto(body)))


def riga_rete(at: datetime, url: str, message: str, tz=None) -> str:
    return " · ".join((_ora(at, tz), servizio(url), "errore di rete", "HTTP –", percorso(url), _estratto(message)))


class Registro:
    """Registro circolare: al massimo max_lines righe, le più vecchie escono. File riscritto a ogni riga."""

    def __init__(self, path: Path | None, max_lines: int = MAX_LINES):
        self.path = Path(path) if path is not None else None
        self.max_lines = max_lines
        self._lock = threading.Lock()
        self._lines: list[str] = []
        if self.path is not None:
            try:
                self._lines = self.path.read_text(encoding="utf-8").splitlines()[-max_lines:]
            except (OSError, ValueError):
                self._lines = []

    def _scrivi(self) -> None:
        if self.path is None:
            return
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            self.path.write_text("".join(line + "\n" for line in self._lines), encoding="utf-8")
        except OSError:
            pass

    def add(self, line: str) -> None:
        with self._lock:
            self._lines.append(line.replace("\r", " ").replace("\n", " "))
            del self._lines[:-self.max_lines]
            self._scrivi()

    def lines(self) -> list[str]:
        with self._lock:
            return list(self._lines)

    def clear(self) -> None:
        with self._lock:
            self._lines = []
            self._scrivi()

    def hook(self, url: str, status: int, text: str) -> None:
        """Chiamato da providers.base: status 0 = errore di rete (text = nome dell'errore)."""
        try:
            now = datetime.now(timezone.utc)
            self.add(riga_rete(now, url, text) if status == 0 else riga(now, url, status, text))
        except Exception:   # il registro non deve mai fermare un controllo
            pass


def install(folder: Path) -> Registro:
    from .providers import base
    reg = Registro(Path(folder) / "diagnosi.log")
    base.DIAGNOSI.append(reg.hook)
    return reg
