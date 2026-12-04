"""Pezzi comuni ai servizi: errori, risposta HTTP, utilità di parsing."""
from __future__ import annotations

import json
import math
import ntpath
import os
import subprocess
import sys
from datetime import datetime, timedelta, timezone


class AuthError(Exception):
    """Credenziale scaduta o non valida: va rifatto l'accesso."""


class ApiError(Exception):
    """Qualsiasi altro problema (rete, Cloudflare, risposta cambiata)."""

    def __init__(self, message: str, status: int = 0, body: str = ""):
        super().__init__(message)
        self.status = status
        self.body = body


class Provider:
    id: str = ""
    name: str = ""
    credential_label: str = ""
    help: str = ""

    def auto_credential(self) -> str | None:
        """Credenziale trovata da sola sul PC (es. login di una CLI), se esiste."""
        return None

    def fetch(self, credential: str, http, cache: dict) -> list:
        raise NotImplementedError


def kill_tree(proc) -> None:
    """Ferma una CLI e i suoi figli (Amp, Codex). Su Windows «amp.cmd»/«codex.cmd» è cmd.exe che lancia node.exe:
    proc.kill() ferma solo cmd.exe e node.exe resta vivo con le pipe aperte, quindi taskkill /T sull'albero (al
    massimo 5 s). taskkill.exe con il percorso completo (rev. 6): CreateProcess cerca prima nella cartella corrente."""
    pid = getattr(proc, "pid", None)   # un Popen vero ha sempre pid; senza (o non valido) niente taskkill
    if sys.platform == "win32" and isinstance(pid, int) and not isinstance(pid, bool) and pid > 0:
        taskkill = ntpath.join(os.environ.get("SystemRoot") or r"C:\Windows", "System32", "taskkill.exe")
        try:
            subprocess.run([taskkill, "/T", "/F", "/PID", str(pid)], stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000))
        except (OSError, subprocess.SubprocessError):
            pass
    try:
        proc.kill()
    except Exception:
        pass


# Funzioni chiamate con (url, testo) a ogni risposta 200 (es. il salvataggio delle risposte nuove).
OSSERVATORI: list = []
# Funzioni chiamate con (url, status, testo) a ogni risposta, anche di errore (mod. 41, registro
# diagnostico). status 0 = errore di rete, e allora il testo è solo il nome dell'errore.
DIAGNOSI: list = []


def _diagnosi(url: str, status: int, text: str) -> None:
    for scrivi in list(DIAGNOSI):
        try:
            scrivi(url, status, text)
        except Exception:   # il registro non deve mai fermare il controllo
            pass


def request(http, url: str, headers: dict, auth_codes=(401, 403)):
    """GET con gestione errori comune. Restituisce (status, testo)."""
    try:
        r = http.get(url, headers=headers, timeout=20)
    except Exception as e:
        _diagnosi(url, 0, type(e).__name__)
        raise ApiError(f"Rete non raggiungibile: {e}") from e
    status = getattr(r, "status_code", 0)
    text = getattr(r, "text", "") or ""
    _diagnosi(url, status, text)
    if status in auth_codes:
        raise AuthError("Accesso scaduto o non valido: aggiorna la credenziale nelle impostazioni.")
    if status == 429:
        raise ApiError("Troppe richieste (HTTP 429): riprovo al prossimo controllo.", status, text)
    if status >= 500:
        raise ApiError(f"Servizio non disponibile (HTTP {status}).", status, text)
    if status != 200:
        raise ApiError(f"Risposta inattesa (HTTP {status}).", status, text)
    for osserva in list(OSSERVATORI):
        try:
            osserva(url, text)
        except Exception:   # un problema di salvataggio non deve mai fermare il controllo
            pass
    return status, text


def post(http, url: str, headers: dict, body: bytes | str, auth_codes=(401, 403), binary: bool = False):
    """POST con la stessa gestione degli errori di request(). Restituisce (status, testo) o (status, byte).

    Con binary=True (protobuf, mod. 18) la risposta resta in byte: agli osservatori non va niente (le risposte
    binarie non si salvano) e alla diagnosi solo «(binario, N byte)», mai i byte.
    """
    try:
        r = http.post(url, headers=headers, data=body, timeout=20)
    except Exception as e:
        _diagnosi(url, 0, type(e).__name__)
        raise ApiError(f"Rete non raggiungibile: {e}") from e
    status = getattr(r, "status_code", 0)
    if binary:
        payload = getattr(r, "content", b"") or b""
        text = ""
        _diagnosi(url, status, f"(binario, {len(payload)} byte)")
    else:
        payload = text = getattr(r, "text", "") or ""
        _diagnosi(url, status, text)
    if status in auth_codes:
        raise AuthError("Accesso scaduto o non valido: aggiorna la credenziale nelle impostazioni.")
    if status == 429:
        raise ApiError("Troppe richieste (HTTP 429): riprovo al prossimo controllo.", status, text)
    if status >= 500:
        raise ApiError(f"Servizio non disponibile (HTTP {status}).", status, text)
    if status != 200:
        raise ApiError(f"Risposta inattesa (HTTP {status}).", status, text)
    if not binary:
        for osserva in list(OSSERVATORI):
            try:
                osserva(url, text)
            except Exception:   # un problema di salvataggio non deve mai fermare il controllo
                pass
    return status, payload


def parse_json(text: str):
    t = text.strip()
    if t.startswith("<"):
        raise ApiError("Il servizio ha risposto con una pagina web invece che con i dati "
                       "(probabile blocco anti-bot o accesso scaduto).")
    try:
        return json.loads(t)
    except ValueError as e:
        raise ApiError("Risposta non leggibile: il servizio potrebbe aver cambiato formato.") from e


def number(value) -> float | None:
    """Unico punto di lettura dei numeri: booleani, NaN e ±Infinity (anche come stringhe) e le stringhe con «_»
    vengono scartati."""
    if isinstance(value, bool):
        return None
    n = None
    if isinstance(value, (int, float)):
        try:
            n = float(value)            # un intero enorme non sta in un float
        except OverflowError:
            return None
    elif isinstance(value, str):
        if "_" in value:   # rev. 6, S10: float("1_000") di Python vale 1000, toDoubleOrNull di Kotlin no
            return None
        try:
            n = float(value)
        except (ValueError, OverflowError):
            return None
    return n if n is not None and math.isfinite(n) else None


MAX_EPOCH = 32_503_680_000   # 1/1/3000: oltre non è un'ora vera (come opencode.py e windsurf.py)
def from_epoch(value) -> datetime | None:
    n = number(value)
    if n is None or n <= 0:
        return None
    if n > 1e12:          # millisecondi
        n /= 1000
    if n > MAX_EPOCH:
        return None
    try:
        return datetime.fromtimestamp(n, tz=timezone.utc)
    except (OverflowError, OSError, ValueError):
        return None


def safe_seconds(value) -> float | None:
    """Durata in secondi letta da un servizio (D10): None se manca, non è finita, non è positiva o supera MAX_EPOCH
    (più di mille anni non è una durata vera). Mai un'eccezione. Come safeDurationSeconds in EpocaLogic.kt."""
    n = number(value)
    return n if n is not None and 0 < n <= MAX_EPOCH else None


def safe_duration(value) -> timedelta | None:
    """timedelta da secondi letti da un servizio; None come in safe_seconds()."""
    s = safe_seconds(value)
    return timedelta(seconds=s) if s is not None else None


def after_seconds(now: datetime, value) -> datetime | None:
    """now + secondi letti da un servizio; None se i secondi mancano, non sono finiti o positivi, o portano oltre
    l'anno 3000 (come opencode._reset_in e safePlusSeconds in EpocaLogic.kt). Mai un'eccezione."""
    s = safe_seconds(value)
    if s is None or now.timestamp() + s > MAX_EPOCH:
        return None
    return now + timedelta(seconds=s)


def cookie_header(credential: str, default_name: str) -> str:
    """Accetta un header Cookie completo oppure il solo valore del cookie principale."""
    c = credential.strip()
    if c.lower().startswith("cookie:"):
        c = c[7:].strip()
    return c if "=" in c else f"{default_name}={c}"


def has_control_chars(s: str) -> bool:
    """Come Character.isISOControl in Kotlin: U+0000-U+001F e U+007F-U+009F."""
    return any(ord(c) < 0x20 or 0x7F <= ord(c) <= 0x9F for c in s)


def bearer_token(credential: str, what: str) -> str:
    """Token per «Authorization: Bearer», senza spazi ai lati. Con caratteri di controllo (a capo, tabulazioni…)
    lo rifiuto prima della richiesta: l'errore della libreria HTTP conterrebbe il valore. Il messaggio non lo
    ripete."""
    token = (credential or "").strip()
    if has_control_chars(token):
        raise AuthError(f"{what} contiene caratteri non validi (a capo, tabulazioni o simili): incollalo di nuovo.")
    return token


def _same_dir(a: str, b: str) -> bool:
    return os.path.normcase(os.path.realpath(a)) == os.path.normcase(os.path.realpath(b))


def path_executable(stem: str) -> str | None:
    """Un programma («amp», «codex») nelle sole cartelle assolute di PATH, mai nella cartella corrente. Non usa
    shutil.which: su Windows which() guarda sempre prima la cartella corrente, anche con path=, quindi un «.cmd»
    lasciato lì (per esempio in Download) verrebbe eseguito o nasconderebbe quello vero."""
    if sys.platform == "win32":
        exts = [e.strip().lower() for e in os.environ.get("PATHEXT", ".COM;.EXE;.BAT;.CMD").split(";") if e.strip()]
        names = [stem + e for e in (".exe", ".cmd", ".bat", ".com") if not exts or e in exts]
    else:
        names = [stem]
    cwd = os.getcwd()
    for folder in os.environ.get("PATH", "").split(os.pathsep):
        folder = folder.strip().strip('"')
        if not folder or not os.path.isabs(folder) or _same_dir(folder, cwd):
            continue
        for name in names:
            found = os.path.join(folder, name)
            if os.path.isfile(found) and (sys.platform == "win32" or os.access(found, os.X_OK)):
                return found
    return None
