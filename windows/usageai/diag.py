r"""Registro diagnostico (mod. 41): le ultime 200 risposte dei servizi, senza segreti.

Ogni riga: ora, servizio, esito, codice HTTP, host e percorso (senza query, identificativi
mascherati) e, solo per le risposte che non sono 2xx, i primi 300 caratteri della risposta,
mascherata PRIMA di essere tagliata. Non contiene mai intestazioni, parametri dell'URL,
credenziali, token, cookie, email o nomi. Stesse regole e stessi casi di prova di
android/.../DiagLogic.kt.

Costo limitato: si maschera al massimo un prefisso di PREFISSO caratteri; se il testo era più
lungo si tolgono anche gli ultimi CODA caratteri, dove un segreto spezzato dal taglio potrebbe
non essere più riconoscibile. Tutte le espressioni sono ASCII (re.ASCII, lookaround espliciti
al posto di \b) e hanno quantificatori limitati dove potrebbero diventare quadratiche.

Forme NON coperte (meglio saperlo prima di incollare il registro): token corti (meno di 40
caratteri) senza un prefisso noto e fuori da una chiave JSON riconosciuta, per esempio in HTML o
JavaScript (var token = 'abc', csrf in un attributo); JSON codificato più di due volte; email
scritte con escape (\u0040) o codificate con %40 fuori dai percorsi; nomi e numeri di telefono
nel testo libero; dati codificati in base64 più corti di 40 caratteri. Email e Bearer accettano
anche caratteri e spazi non ASCII. Prima di mandare il registro, guardalo.

Un errore del registro non deve mai fermare un controllo: tutto è dentro try/except.
"""
from __future__ import annotations

import os
import re
import threading
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit

from .sanifica import CHIAVI_ID, CHIAVI_SEGRETE, NOMI_TECNICI

MAX_LINES = 200
EXCERPT = 300
PREFISSO = 16384   # caratteri mascherati al massimo
CODA = 200         # caratteri tolti in coda quando il testo è stato troncato

# Chiavi JSON il cui valore (testo, numero di telefono, lista od oggetto) si toglie sempre.
_SEGRETE = CHIAVI_SEGRETE + ("device_code", "user_code", "device_auth", "credential", "csrf", "session_id",
                             "sessionid", "bearer", "private", "api-key", "cf_clearance")
# Chiavi con dati personali o identificativi: il valore diventa <id>. Anche la chiave esatta «id».
_ID = CHIAVI_ID + ("address", "tracking_id", "image", "picture", "photo", "_list")
_ID_ESATTE = ("id", "_id")
# Etichette tecniche che contengono «name» ma non sono persone. Diversamente da sanifica.py,
# display_name NON è fra queste: in un registro da mandare a qualcuno può essere il nome dell'utente.
_TECNICI = tuple(n for n in NOMI_TECNICI if n != "display_name")

_A = re.ASCII
_PRIMA = r"(?<![A-Za-z0-9_])"   # come \b, ma uguale in Python e in Kotlin
_DOPO = r"(?![A-Za-z0-9_])"

# Chiave JSON: "chiave": oppure, dentro JSON scritto come stringa, \"chiave\":
_RE_CHIAVE_JSON = re.compile(r'(\\?)"([^"\\]{1,100})\1"(\s*:\s*)', _A)
_RE_NUMERO = re.compile(r"-?\d+(?:\.\d+)?", _A)
_RE_JWT = re.compile(r"(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*", _A)
_RE_CHIAVE = re.compile(_PRIMA + r"(sk-ant-[A-Za-z0-9_-]+|sk-or-[A-Za-z0-9_-]+|sk-[A-Za-z0-9]{20,}|"
                        r"gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xai-[A-Za-z0-9]{20,}|"
                        r"AIza[0-9A-Za-z_-]{35,})" + _DOPO, _A)
# Righe di intestazione HTTP finite nel testo: tutto il valore va via.
_RE_INTESTAZIONE = re.compile(_PRIMA + r"(set-cookie|cookie|authorization|proxy-authorization|x-api-key|api-key)"
                              r"([ \t]*:[ \t]*)[^\r\n]*", re.I | _A)
# Spazi, anche non ASCII (U+00A0 e simili): stessa classe in Kotlin.
_SPAZIO = r"\s\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"
_RE_BEARER = re.compile(_PRIMA + r"Bearer[" + _SPAZIO + r"]+[A-Za-z0-9._~+/=-]+", re.I | _A)
# Query di un indirizzo nel testo (può contenere codici o token).
_RE_URL_QUERY = re.compile(r"(https?://[^\s\"'<>?#]{1,2048})\?[^\s\"'<>]*", _A)
# Cookie e parametri nome=valore con un nome da segreto (sessionKey, __Secure-…, ory_session_…, cf_clearance).
_RE_NOME_VALORE = re.compile(
    r"(?<![A-Za-z0-9_.-])(__(?:Secure|Host)-[A-Za-z0-9_.-]{1,128}|[A-Za-z0-9_.-]{0,64}"
    r"(?:session|token|secret|passw|sid|auth|key|cookie|signature|csrf|clearance)[A-Za-z0-9_.-]{0,64})"
    r"=([^;&\s\"',]+)", re.I | _A)
# Email anche con lettere non ASCII: tutto tranne spazi e separatori, con limiti di lunghezza.
_FUORI_EMAIL = _SPAZIO + r"""@<>"'()\[\],;:\\/?#&=`«»"""
_RE_EMAIL = re.compile(r"[^" + _FUORI_EMAIL + r"]{1,64}@[^" + _FUORI_EMAIL + r"]{1,253}\.[^"
                       + _FUORI_EMAIL + r".]{2,24}", _A)
_RE_UUID = re.compile(_PRIMA + r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}" + _DOPO, re.I | _A)
# Sequenze lunghe di lettere e cifre (token senza prefisso noto).
_RE_LUNGO = re.compile(r"(?<![A-Za-z0-9_-])(?=[A-Za-z_-]*\d)(?=[0-9_-]*[A-Za-z])[A-Za-z0-9_-]{40,}(?![A-Za-z0-9_-])", _A)
_RE_SPAZI = re.compile(r"\s+", _A)

SERVIZI = (
    ("claude.ai", "claude"),
    ("chatgpt.com", "codex"), ("auth.openai.com", "codex"),
    ("gemini.google.com", "gemini"),
    ("cloudcode-pa.googleapis.com", "geminicli"),   # mod. 10
    ("127.0.0.1", "antigravity"),   # mod. 19: l'unico servizio letto in locale
    ("cursor.com", "cursor"),
    ("api.github.com", "copilot"), ("github.com", "copilot"),
    ("opencode.ai", "opencode"), ("ampcode.com", "amp"),
    ("windsurf.com", "windsurf"), ("app.devin.ai", "windsurf"),
    ("perplexity.ai", "perplexity"),
    ("grok.com", "grok"), ("management-api.x.ai", "xai"), ("x.ai", "grok"),
    ("mistral.ai", "mistral"),
    ("openrouter.ai", "openrouter"),
    ("kimi.com", "kimi"), ("moonshot.cn", "moonshot"), ("moonshot.ai", "moonshot"),
    ("z.ai", "zai"), ("bigmodel.cn", "zai"),
    ("deepseek.com", "deepseek"),
    ("deepinfra.com", "deepinfra"), ("fal.ai", "fal"),
)


def _identificativo(chiave: str) -> bool:
    return chiave in _ID_ESATTE or (any(k in chiave for k in _ID) and not any(t in chiave for t in _TECNICI))


def _car(s: str, p: int, esc: str) -> tuple[str, int]:
    """Carattere del JSON al livello giusto in posizione p: (carattere, larghezza).

    Con esc vuoto si legge il testo così com'è. Con esc = una barra rovesciata il JSON è scritto
    dentro una stringa: ogni carattere preceduto dalla barra vale quel carattere (larghezza 2) e
    un doppio apice nudo chiude la stringa che lo contiene, quindi vale come fine ("", 0).
    """
    c = s[p]
    if not esc:
        return c, 1
    if c == "\\":
        return (s[p + 1], 2) if p + 1 < len(s) else ("", 0)
    if c == '"':
        return "", 0
    return c, 1


def _fine_valore(s: str, j: int, esc: str) -> int:
    """Fine (esclusa) del valore stringa, lista od oggetto che comincia in j; len(s) se non si chiude."""
    n, p, prof, in_stringa = len(s), j, 0, False
    while p < n:
        c, w = _car(s, p, esc)
        if w == 0:
            return p
        p += w
        if in_stringa:
            if c == "\\":   # carattere con escape: si salta
                if p < n:
                    _, w2 = _car(s, p, esc)
                    if w2 == 0:
                        return p
                    p += w2
            elif c == '"':
                in_stringa = False
                if prof == 0:
                    return p
        elif c == '"':
            in_stringa = True
        elif c in "[{":
            prof += 1
        elif c in "]}":
            prof -= 1
            if prof <= 0:
                return p
    return n


def _coppie(s: str) -> str:
    """Valori delle chiavi segrete o identificative → <rimosso> / <id>, anche liste e oggetti."""
    out, pos = [], 0
    while True:
        m = _RE_CHIAVE_JSON.search(s, pos)
        if m is None:
            break
        esc, chiave, sep = m.groups()
        low = chiave.lower()
        j = m.end()
        q = esc + '"'
        segreta = any(k in low for k in _SEGRETE)
        ident = not segreta and _identificativo(low)
        out.append(s[pos:j])
        pos = j
        if s.startswith(q, j):                                   # testo
            if segreta or ident:
                out.append(q + ("<rimosso>" if segreta else "<id>") + q)
                pos = _fine_valore(s, j, esc)
        elif j < len(s) and s[j] in "[{":                       # lista od oggetto
            if segreta or ident:
                out.append("<rimosso>" if segreta else "<id>")
                pos = _fine_valore(s, j, esc)
            else:
                out.append(s[j])
                pos = j + 1                                     # si guarda dentro
        else:
            num = _RE_NUMERO.match(s, j)
            if num is not None:                                 # numero: resta, tranne segreti e id
                if segreta:
                    out.append("<rimosso>")
                elif ident:
                    out.append("<id>")
                else:
                    out.append(num.group(0))
                pos = num.end()
    out.append(s[pos:])
    return "".join(out)


def maschera(text: str) -> str:
    """Toglie segreti e dati personali da un testo qualsiasi (JSON, HTML, messaggi)."""
    s = _coppie(text)
    s = _RE_JWT.sub("<rimosso>", s)
    s = _RE_CHIAVE.sub("<rimosso>", s)
    s = _RE_INTESTAZIONE.sub(lambda m: m.group(1) + m.group(2) + "<rimosso>", s)
    s = _RE_BEARER.sub("Bearer <rimosso>", s)
    s = _RE_URL_QUERY.sub(r"\1?<rimosso>", s)
    s = _RE_NOME_VALORE.sub(r"\1=<rimosso>", s)
    s = _RE_EMAIL.sub("utente@example.com", s)
    s = _RE_UUID.sub("<id>", s)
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


_CIFRE = frozenset("0123456789")
_LETTERE = frozenset("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ")


def _segmento(seg: str) -> str:
    if (_RE_UUID.fullmatch(seg) or _RE_EMAIL.search(seg) or "%40" in seg.upper()
            or (len(seg) >= 4 and all(c in _CIFRE for c in seg))
            or (len(seg) >= 20 and any(c in _CIFRE for c in seg) and any(c in _LETTERE for c in seg))):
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
    """Primi EXCERPT caratteri del testo mascherato (maschera prima, poi taglia)."""
    text = text or ""
    s = maschera(text[:PREFISSO])
    if len(text) > PREFISSO:   # un segreto spezzato dal taglio può non essere riconosciuto: via la coda
        s = s[:max(0, len(s) - CODA)]
    return _RE_SPAZI.sub(" ", s).strip(" ")[:EXCERPT]


def _ora(at: datetime, tz) -> str:
    if at.tzinfo is None:
        at = at.replace(tzinfo=timezone.utc)
    return f"{at.astimezone(tz):%Y-%m-%d %H:%M:%S}"


def riga(at: datetime, url: str, status: int, body: str, tz=None) -> str:
    """Riga di una risposta HTTP. Per le risposte 2xx niente estratto: contengono i dati dell'account."""
    parti = [_ora(at, tz), servizio(url), esito(status), f"HTTP {status}", percorso(url)]
    if not 200 <= status < 300:
        parti.append(_estratto(body))
    return " · ".join(parti)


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
                testo = self.path.read_text(encoding="utf-8")
                self._lines = [r for r in testo.split("\n") if r][-max_lines:]
            except (OSError, ValueError):
                self._lines = []

    def _scrivi(self) -> None:
        if self.path is None:
            return
        testo = "".join(line + "\n" for line in self._lines)
        tmp = self.path.with_name(self.path.name + ".tmp")
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp.write_text(testo, encoding="utf-8")
            os.replace(tmp, self.path)   # scrittura atomica: mai un file a metà
        except OSError:
            try:   # es. file aperto in esclusiva da un altro programma
                self.path.write_text(testo, encoding="utf-8")
                tmp.unlink(missing_ok=True)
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
