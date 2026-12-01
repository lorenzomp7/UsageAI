"""Antigravity (mod. 19, solo Windows): quote di Gemini e di Claude/GPT lette dall'app desktop Antigravity aperta.

Versione minima (D13–D16): nessun OAuth Google, nessun `agy`, niente Android, niente account in più. Si attiva
solo con la spunta «Leggi le quote dall'app Antigravity aperta su questo PC» (spenta di default), che salva la
credenziale AUTO come per Gemini CLI.

Fonte: CodexBar `a26ca57` (MIT), senza codice copiato: `docs/antigravity.md` r. 200-262 e 326-349,
`AntigravityStatusProbe.swift` r. 1156-1311 (riconoscimento del processo e dei flag), r. 1384-1415, 1580-1590 e
1714-1735 (richiesta), `AntigravityQuotaSummaryParser.swift` (risposta).

- Il `language_server` dell'app riceve sulla riga di comando `--csrf_token`, `--extension_server_port` e
  `--extension_server_csrf_token`. La riga di comando si legge con PowerShell (`Get-CimInstance Win32_Process`):
  percorso assoluto, argomenti fissi, nessuna shell, nessuna finestra, `stdin` chiuso, 15 s, al massimo 1 MB.
  CIM non dà le righe di comando dei processi di altri utenti senza diritti di amministratore: si leggono solo
  quelli dell'utente, senza privilegi.
- Richiesta: POST http://127.0.0.1:<extension_server_port>/exa.language_server_pb.LanguageServerService/
  RetrieveUserQuotaSummary, JSON {"forceRefresh": true}, `Connect-Protocol-Version: 1`, `X-Codeium-Csrf-Token`
  (prima il token del server delle estensioni, poi `--csrf_token` se è diverso). Solo HTTP e solo 127.0.0.1 (D15):
  con un client proprio, senza proxy e senza redirezioni, così il token non esce mai dal PC.

Privacy (D14): il token CSRF resta **solo in memoria** (`_BERSAGLIO`), mai nel `cache` del provider (finisce in
state.json), nei log, nelle risposte salvate, nel registro diagnostico o nel testo degli errori.

Da confermare con una prova vera (docs/registrare-risposte.md, sezione 5): il nome del processo su Windows, la
presenza di `--extension_server_port` nella riga di comando, la forma della risposta.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import threading
import urllib.error
import urllib.request
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone

from ..core import Window, parse_datetime
from . import base
from .base import ApiError, Provider, number

AUTO = "auto:antigravity"
PERCORSO = "/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary"
CORPO = '{"forceRefresh": true}'

SOLO_WINDOWS = "Antigravity si legge solo su Windows."
NON_APERTA = "Antigravity non è aperta su questo PC: le quote si leggono solo con l'app aperta."
SENZA_PORTA = ("Antigravity è aperta ma non indica la porta locale: serve una prova "
               "(vedi docs/registrare-risposte.md).")
RIFIUTATA = "Antigravity ha rifiutato la richiesta locale: riprovo al prossimo controllo."
NON_RISPONDE = "Antigravity non risponde sul suo server locale: riprovo al prossimo controllo."
ERRORE = "Antigravity ha risposto con un errore."
CAMBIATA = "Risposta di Antigravity cambiata."
SENZA_QUOTE = "Antigravity non riporta quote misurate (limiti non disponibili)."

# PowerShell di sistema, mai quello trovato in PATH o nella cartella corrente. Solo apici singoli nel comando:
# nessuna virgoletta doppia da proteggere nella riga di comando di Windows.
_COMANDO = ("[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
            "Get-CimInstance -ClassName Win32_Process "
            "-Filter 'Name LIKE ''language_server%'' OR Name LIKE ''language-server%''' "
            "| Select-Object ProcessId,CommandLine | ConvertTo-Json -Compress")
TIMEOUT_PROCESSI = 15        # secondi
MAX_USCITA = 1024 * 1024     # byte
TIMEOUT_RICHIESTA = 8        # secondi, come CodexBar

_RE_SERVER = re.compile(r"(^|[/\\])language(?:_|-)server(?:[_-][a-z0-9]+)*(?:\.exe)?(\s|\"|$)")
# La CLI (`agy`, `antigravity-cli`) si riconosce solo per ignorarla; su Windows anche con «.exe».
_RE_CLI_PERCORSO = re.compile(r"(^|[/\\])(antigravity-cli|antigravity_cli)(?:\.exe)?([\s/\\\"]|$)")
_RE_AGY = re.compile(r"(^|[/\\])agy(?:\.exe)?(\s|\"|$)")
_SEGNI_IDE = ("antigravity ide.app/", "antigravity ide.app\\", "--app_data_dir antigravity-ide",
              "--app_data_dir=antigravity-ide", "/extensions/antigravity/bin/language_server",
              "\\extensions\\antigravity\\bin\\language_server")

# Il bersaglio che ha risposto: {"pid", "porta", "token"}. Solo in memoria (D14).
_BERSAGLIO: dict = {}
_LOCK = threading.Lock()


@dataclass(frozen=True)
class Candidato:
    pid: int
    csrf: str
    porta_ext: int | None
    csrf_ext: str | None

    def __repr__(self) -> str:   # i token non finiscono mai in un repr (log, errori, assert dei test)
        return f"Candidato(pid={self.pid}, porta_ext={self.porta_ext})"


# ---------- processi ----------

def _di_antigravity(cmd: str) -> bool:
    if "--app_data_dir" in cmd and "antigravity" in cmd:
        return True
    return any(s in cmd for s in ("antigravity.app/", "antigravity.app\\", "/gemini.app/", "\\gemini.app\\",
                                  "antigravity ide.app/", "antigravity ide.app\\", "/antigravity/",
                                  "\\antigravity\\"))


def classifica(cmd: str) -> str | None:
    """«app» (server di linguaggio dell'app desktop), «ide» (estensione dell'IDE), «cli» (`agy`) o None."""
    if not isinstance(cmd, str):
        return None
    c = cmd.lower()
    if _RE_SERVER.search(c) and _di_antigravity(c):
        return "ide" if any(s in c for s in _SEGNI_IDE) else "app"
    if _RE_CLI_PERCORSO.search(c) or _RE_AGY.search(c):
        return "cli"
    return None


def flag(cmd: str, nome: str) -> str | None:
    """Valore di un flag («--csrf_token x» o «--csrf_token=x»), senza distinguere le maiuscole del nome; senza le
    virgolette ai lati. None se manca o è vuoto."""
    if not isinstance(cmd, str):
        return None
    m = re.search(re.escape(nome) + r"[=\s]+(\S+)", cmd, re.I)
    if not m:
        return None
    v = m.group(1).strip("\"'")
    return v or None


def _porta(valore: str | None) -> int | None:
    if valore is None or not valore.isdigit():
        return None
    n = int(valore)
    return n if 0 < n < 65536 else None


def candidati(testo_json: str) -> list[Candidato]:
    """I server di linguaggio dell'app (non IDE, non CLI) con `--csrf_token`, dall'uscita di ConvertTo-Json (vuota,
    un oggetto o una lista). Testo non valido → []."""
    t = (testo_json or "").lstrip("\ufeff").strip()
    if not t:
        return []
    try:
        dati = json.loads(t)
    except ValueError:
        return []
    voci = dati if isinstance(dati, list) else [dati]
    out: list[Candidato] = []
    for v in voci:
        if not isinstance(v, dict):
            continue
        cmd, pid = v.get("CommandLine"), v.get("ProcessId")
        if not isinstance(cmd, str) or isinstance(pid, bool) or not isinstance(pid, int):
            continue
        if classifica(cmd) != "app":
            continue
        csrf = flag(cmd, "--csrf_token")
        if csrf is None:   # l'app senza token si salta (CodexBar)
            continue
        out.append(Candidato(pid, csrf, _porta(flag(cmd, "--extension_server_port")),
                             flag(cmd, "--extension_server_csrf_token")))
    return out


def bersagli(c: Candidato) -> list[tuple[int, str]]:
    """(porta, token) da provare: porta delle estensioni con il suo token, poi con `--csrf_token` se è diverso."""
    if c.porta_ext is None:
        return []
    out = []
    if c.csrf_ext:
        out.append((c.porta_ext, c.csrf_ext))
    if c.csrf != c.csrf_ext:
        out.append((c.porta_ext, c.csrf))
    return out


def _powershell() -> str:
    radice = os.environ.get("SystemRoot") or os.environ.get("windir") or r"C:\Windows"
    return os.path.join(radice, "System32", "WindowsPowerShell", "v1.0", "powershell.exe")


def elenca_processi(run=subprocess.run) -> str:
    """Uscita JSON di PowerShell con pid e riga di comando dei `language_server` dell'utente; "" se PowerShell
    non c'è, va in errore, supera il tempo o scrive più di MAX_USCITA byte. Senza shell e senza finestra."""
    exe = _powershell()
    try:
        r = run([exe, "-NoProfile", "-NonInteractive", "-Command", _COMANDO],
                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                timeout=TIMEOUT_PROCESSI, shell=False,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000) if sys.platform == "win32" else 0)
    except (OSError, ValueError, subprocess.SubprocessError):
        return ""
    if getattr(r, "returncode", 1) != 0:
        return ""
    out = getattr(r, "stdout", b"") or b""
    if len(out) > MAX_USCITA:
        return ""
    return out.decode("utf-8", "replace") if isinstance(out, bytes) else str(out)


# ---------- risposta ----------

def _codice_buono(code) -> bool:
    if code is None:
        return True
    if isinstance(code, bool):
        return False
    if isinstance(code, int):
        return code == 0
    if isinstance(code, str):
        return code.lower() in ("ok", "success") or code == "0"
    return False


def _testo(v) -> str | None:
    return v.strip() if isinstance(v, str) and v.strip() else None


def _famiglia(nome: str | None) -> str:
    """«Gemini Models» → «Gemini», «Gemini 4 Argon Models» → «Gemini 4 Argon», Claude o GPT → «Claude e GPT»."""
    if not nome:
        return "Quota"
    basso = nome.lower()
    if "gemini" in basso:
        return re.sub(r"\s+models?$", "", nome, flags=re.I).strip() or "Gemini"
    if "claude" in basso or "gpt" in basso:
        return "Claude e GPT"
    return nome


def _cadenza(bucket: dict, bid: str) -> tuple[str | None, timedelta | None]:
    for v in (bucket.get("window"), bid, bucket.get("displayName"), bucket.get("name")):
        s = v.lower() if isinstance(v, str) else ""
        if "5h" in s or "five" in s or "5-hour" in s or "5 hour" in s:
            return "Sessione 5 ore", timedelta(hours=5)
        if "week" in s:
            return "Settimana", timedelta(days=7)
    return None, None


def _frazione(bucket: dict) -> float | None:
    f = number(bucket.get("remainingFraction"))
    if f is not None:
        return f
    r = bucket.get("remaining")
    if not isinstance(r, dict):
        return None
    f = number(r.get("remainingFraction"))
    if f is None and r.get("case") == "remainingFraction":
        f = number(r.get("value"))
    return f


def _reset(v) -> datetime | None:
    if isinstance(v, str):
        d = parse_datetime(v)
        if d is not None:
            return d
    return base.from_epoch(v)


def _chiave(bid: str) -> str:
    k = re.sub(r"[^a-z0-9-]+", "-", bid.lower()).strip("-")[:40].strip("-")
    return k


def parse(data, now: datetime | None = None) -> list[Window]:
    """Una riga per bucket misurato e non disabilitato: «Gemini · Sessione 5 ore», «Claude e GPT · Settimana»;
    usato = (1 − frazione rimasta) × 100, limitato a 0..100."""
    if not isinstance(data, dict):
        raise ApiError(CAMBIATA)
    if not _codice_buono(data.get("code")):
        raise ApiError(ERRORE)
    payload = None
    for k in ("response", "summary"):
        if isinstance(data.get(k), dict):
            payload = data[k]
            break
    if payload is None and isinstance(data.get("groups"), list):
        payload = data
    if payload is None or not isinstance(payload.get("groups"), list):
        raise ApiError(CAMBIATA)
    out: list[Window] = []
    chiavi: set[str] = set()
    for g in payload["groups"]:
        if not isinstance(g, dict) or not isinstance(g.get("buckets"), list):
            continue
        famiglia = _famiglia(_testo(g.get("displayName")) or _testo(g.get("name")))
        for b in g["buckets"]:
            if not isinstance(b, dict) or b.get("disabled") is True:
                continue
            bid = _testo(b.get("bucketId")) or _testo(b.get("id"))
            f = _frazione(b)
            if bid is None or f is None:
                continue
            chiave = _chiave(bid)
            if not chiave or chiave in chiavi:
                continue
            chiavi.add(chiave)
            cadenza, durata = _cadenza(b, bid)
            if cadenza is None:
                cadenza = _testo(b.get("displayName")) or _testo(b.get("name")) or bid
            uso = round(min(100.0, max(0.0, (1.0 - f) * 100.0)), 4)
            out.append(Window("antigravity", f"antigravity:{chiave}", f"{famiglia} · {cadenza}", uso,
                              _reset(b.get("resetTime")), durata))
    if not out:
        raise ApiError(SENZA_QUOTE)
    return out


# ---------- richiesta locale ----------

class _Resp:
    def __init__(self, status_code: int, text: str):
        self.status_code = status_code
        self.text = text


class _SenzaRedirezioni(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):   # una redirezione porterebbe il token altrove: si ferma qui
        return None


class _HttpLocale:
    """Client solo per 127.0.0.1: niente proxy (né di sistema né d'ambiente), niente redirezioni, niente cookie.
    La sessione dell'app (curl_cffi) non si usa: potrebbe passare da un proxy e portargli il token."""

    def __init__(self):
        self._opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), _SenzaRedirezioni())

    def post(self, url: str, headers: dict, data, timeout: float = TIMEOUT_RICHIESTA):
        if not url.startswith("http://127.0.0.1:"):
            raise ValueError("solo 127.0.0.1")
        corpo = data.encode("utf-8") if isinstance(data, str) else data
        req = urllib.request.Request(url, data=corpo, headers=headers, method="POST")
        try:
            with self._opener.open(req, timeout=min(timeout, TIMEOUT_RICHIESTA)) as r:
                return _Resp(r.status, r.read(MAX_USCITA).decode("utf-8", "replace"))
        except urllib.error.HTTPError as e:
            try:
                testo = e.read(4096).decode("utf-8", "replace") if e.fp else ""
            except OSError:
                testo = ""
            return _Resp(e.code, testo)


def _senza_token(testo: str, token: str) -> str:
    return testo.replace(token, "<rimosso>") if token else testo


def _richiesta(http, porta: int, token: str) -> tuple[int, str]:
    """POST al server locale. Come base.post per il registro diagnostico e le risposte salvate, ma il token è tolto
    da tutto quello che esce (una risposta che lo ripetesse non lo porta nel registro) e gli errori hanno un testo
    fisso. (0, "") per un errore di rete."""
    url = f"http://127.0.0.1:{porta}{PERCORSO}"
    headers = {"Content-Type": "application/json", "Connect-Protocol-Version": "1",
               "X-Codeium-Csrf-Token": token, "Accept": "application/json"}
    try:
        r = http.post(url, headers=headers, data=CORPO, timeout=TIMEOUT_RICHIESTA)
    except Exception as e:
        base._diagnosi(url, 0, type(e).__name__)
        return 0, ""
    status = getattr(r, "status_code", 0)
    text = _senza_token(getattr(r, "text", "") or "", token)
    base._diagnosi(url, status, text)
    if status == 200:
        for osserva in list(base.OSSERVATORI):
            try:
                osserva(url, text)
            except Exception:   # un problema di salvataggio non deve mai fermare il controllo
                pass
    return status, text


def _righe(text: str, now: datetime) -> list[Window]:
    try:
        data = json.loads(text)
    except ValueError:
        raise ApiError(CAMBIATA) from None
    return parse(data, now)


def _scopri(run, http, now: datetime) -> list[Window]:
    """Cerca l'app con PowerShell e prova i bersagli in ordine. Il primo che risponde 200 resta in memoria (anche se
    la risposta non ha quote: il server è quello giusto, non serve rifare la scoperta al prossimo controllo)."""
    cands = candidati(elenca_processi(run))
    if not cands:
        raise ApiError(NON_APERTA)
    prove = [(c.pid, porta, tok) for c in cands for porta, tok in bersagli(c)]
    if not prove:
        raise ApiError(SENZA_PORTA)
    rifiutata = False
    for pid, porta, tok in prove:
        status, text = _richiesta(http, porta, tok)
        if status == 200:
            _BERSAGLIO.update({"pid": pid, "porta": porta, "token": tok})
            return _righe(text, now)
        rifiutata = rifiutata or status in (401, 403)
    raise ApiError(RIFIUTATA if rifiutata else NON_RISPONDE)


class AntigravityProvider(Provider):
    id = "antigravity"
    name = "Antigravity"
    credential_label = "Niente da incollare (si legge l'app Antigravity aperta)"
    help = ("Niente da incollare: con l'app Antigravity aperta su questo PC, UsageAI legge le quote dal suo server "
            "locale (Gemini e Claude/GPT, sessione 5 ore e settimana). Con l'app chiusa resta l'ultimo dato. Non "
            "avvia Antigravity, non usa `agy` e non tocca l'accesso Google.")
    # Solo con la spunta nelle Impostazioni (spenta di default): settings_ui salva questo valore come credenziale.
    su_richiesta = AUTO
    su_richiesta_testo = "Leggi le quote dall'app Antigravity aperta su questo PC"

    def auto_credential(self) -> str | None:
        return None   # mai da solo, anche se Antigravity è aperta

    def fetch(self, credential: str, http, cache: dict, now: datetime | None = None,
              run=None, http_locale=None) -> list[Window]:
        """`http` (la sessione dell'app) non si usa: le richieste passano solo da un client locale senza proxy.
        Mai AuthError: con l'app chiusa o un token cambiato non c'è niente da rifare a mano."""
        if sys.platform != "win32":
            raise ApiError(SOLO_WINDOWS)
        now = now or datetime.now(timezone.utc)
        run = run or subprocess.run
        loc = http_locale if http_locale is not None else _HttpLocale()
        with _LOCK:
            if _BERSAGLIO:
                status, text = _richiesta(loc, _BERSAGLIO["porta"], _BERSAGLIO["token"])
                if status == 200:
                    return _righe(text, now)
                _BERSAGLIO.clear()   # app riavviata o token cambiato: una nuova scoperta, una volta sola
            return _scopri(run, loc, now)
