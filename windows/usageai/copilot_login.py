"""Accesso a Copilot con il codice di GitHub (mod. 11): device flow di un'OAuth App, senza GitHub CLI.

È la stessa logica di CopilotLoginLogic.kt dell'app Android. Passi (documentazione GitHub «Authorizing OAuth
apps → Device flow» e CodexBar docs/copilot.md): POST github.com/login/device/code con client_id e
scope=read:user, l'utente inserisce il codice su github.com/login/device, poi POST
github.com/login/oauth/access_token finché arriva il token. GitHub risponde 200 anche con un errore: prima si
guarda «error», poi «access_token». Il token va nel campo della scheda Copilot e si salva cifrato nella Gestione
credenziali con «Salva», come quello incollato.
"""
from __future__ import annotations

import json
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass

# client_id dell'OAuth App «UsageAI» su GitHub (device flow attivo). Non è segreto. Se fosse vuoto, il pulsante
# «Accedi con GitHub» non comparirebbe e resterebbe solo il token incollato.
COPILOT_CLIENT_ID = "Ov23ct4SAz6ANexXR76Q"

DEVICE_CODE_URL = "https://github.com/login/device/code"
TOKEN_URL = "https://github.com/login/oauth/access_token"
GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
_sleep = time.sleep   # sostituibile nei test

PENDING, SLOW_DOWN, TOKEN, FAILED = "pending", "slow_down", "token", "failed"
_SAFE_TOKEN = re.compile(r"[A-Za-z0-9_.-]+")
_USER_CODE = re.compile(r"[A-Z0-9-]+")
_ERRORS = {
    "expired_token": "Il codice è scaduto: riprova.",
    "token_expired": "Il codice è scaduto: riprova.",
    "access_denied": "Accesso negato su GitHub.",
    "device_flow_disabled": "L'accesso con codice non è attivo per l'app UsageAI su GitHub.",
    "incorrect_client_credentials": "Identificativo dell'app GitHub non valido: aggiorna UsageAI.",
}


class LoginError(Exception):
    """Accesso non riuscito: il messaggio è per l'utente."""


@dataclass(frozen=True)
class GithubDeviceCode:
    device_code: str
    user_code: str
    verification_uri: str
    interval: int
    expires_in: int


@dataclass(frozen=True)
class GithubPoll:
    kind: str          # PENDING, SLOW_DOWN, TOKEN o FAILED
    value: str = ""    # il token o il messaggio d'errore


def _obj(text: str):
    try:
        data = json.loads(text)
    except (ValueError, TypeError):
        return None
    return data if isinstance(data, dict) else None


def _num(v) -> int | None:
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    return int(v) if v == v and abs(v) != float("inf") else None


def github_poll(text: str) -> GithubPoll:
    o = _obj(text)
    if o is None:
        return GithubPoll(FAILED, "Risposta di GitHub non leggibile.")
    error = o.get("error")
    if isinstance(error, str):
        if error == "authorization_pending":
            return GithubPoll(PENDING)
        if error == "slow_down":
            return GithubPoll(SLOW_DOWN)
        if error in _ERRORS:
            return GithubPoll(FAILED, _ERRORS[error])
        if len(error) <= 40 and re.fullmatch(r"[a-z_]+", error):
            return GithubPoll(FAILED, f"Accesso a GitHub non riuscito ({error}).")
        return GithubPoll(FAILED, "Accesso a GitHub non riuscito.")
    token = o.get("access_token")
    if not isinstance(token, str) or not _SAFE_TOKEN.fullmatch(token):   # il token va in un'intestazione HTTP
        return GithubPoll(FAILED, "Risposta di GitHub non leggibile.")
    return GithubPoll(TOKEN, token)


def github_http_error(status: int, text: str) -> str | None:
    """Codice HTTP che basta da solo: 429, 5xx o un 4xx senza JSON (pagina d'errore) → «Accesso a GitHub non
    riuscito (HTTP N).»; None se la risposta va letta (GitHub manda i suoi errori in JSON, anche con 200)."""
    if status == 429 or status >= 500 or (400 <= status < 500 and _obj(text) is None):
        return f"Accesso a GitHub non riuscito (HTTP {status})."
    return None


def github_device_code(text: str) -> GithubDeviceCode:
    o = _obj(text)
    if o is None:
        raise LoginError("Risposta di GitHub non leggibile.")
    if isinstance(o.get("error"), str):
        p = github_poll(text)
        raise LoginError(p.value if p.kind == FAILED else "Accesso a GitHub non riuscito.")
    device, user, uri = o.get("device_code"), o.get("user_code"), o.get("verification_uri")
    if not isinstance(device, str) or not device.strip() or not isinstance(user, str) or not user.strip():
        raise LoginError("GitHub non ha dato un codice.")
    if not _USER_CODE.fullmatch(user):
        raise LoginError("Codice di GitHub non valido.")
    if not isinstance(uri, str):
        raise LoginError("GitHub non ha dato l'indirizzo di accesso.")
    if not uri.startswith("https://github.com/"):
        raise LoginError("Indirizzo di accesso di GitHub non sicuro.")
    interval = _num(o.get("interval"))
    expires = _num(o.get("expires_in"))
    from .providers.base import MAX_EPOCH   # qui e non in cima: providers/copilot.py importa questo modulo
    if expires is not None and expires > MAX_EPOCH:   # durata enorme (D10): come assente
        expires = None
    return GithubDeviceCode(device, user, uri, min(30, max(1, 5 if interval is None else interval)),
                            max(60, 900 if expires is None else expires))


def post_form(url: str, data: dict) -> tuple[int, str]:
    """POST di un modulo a GitHub con la libreria standard. Restituisce (codice HTTP, testo)."""
    body = urllib.parse.urlencode(data).encode()
    req = urllib.request.Request(url, data=body, method="POST", headers={
        "Accept": "application/json", "Content-Type": "application/x-www-form-urlencoded", "User-Agent": "UsageAI"})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, (e.read().decode("utf-8", "replace") if e.fp else "")
    except (urllib.error.URLError, OSError) as e:
        raise LoginError("Rete non raggiungibile: riprova.") from e


def login(client_id: str, post=post_form, on_code=None, cancelled=lambda: False,
          sleep=None, clock=None) -> str | None:
    """Accesso completo, bloccante (da un thread). on_code(GithubDeviceCode) mostra il codice all'utente.

    Restituisce il token, None se annullato; un errore lancia LoginError con il testo per l'utente."""
    sleep = sleep or _sleep
    clock = clock or time.monotonic
    if not client_id:
        raise LoginError("Accesso con GitHub non disponibile in questa versione.")
    status, text = post(DEVICE_CODE_URL, {"client_id": client_id, "scope": "read:user"})
    if (err := github_http_error(status, text)) is not None:
        raise LoginError(err)
    code = github_device_code(text)
    if on_code is not None:
        on_code(code)
    interval = code.interval
    deadline = clock() + code.expires_in
    while clock() < deadline:
        waited = 0.0
        while waited < interval:   # attesa a pezzi, così «Annulla» vale subito
            if cancelled():
                return None
            sleep(0.5)
            waited += 0.5
        if cancelled():
            return None
        status, text = post(TOKEN_URL, {"client_id": client_id, "device_code": code.device_code,
                                        "grant_type": GRANT_TYPE})
        if (err := github_http_error(status, text)) is not None:
            raise LoginError(err)
        p = github_poll(text)
        if p.kind == TOKEN:
            return p.value
        if p.kind == SLOW_DOWN:
            interval += 5
        elif p.kind == FAILED:
            raise LoginError(p.value)
    raise LoginError("Il codice è scaduto: riprova.")
