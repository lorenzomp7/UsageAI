"""Gemini CLI (mod. 10, solo Windows): quote per modello della CLI di Gemini, come servizio a parte («Gemini CLI»).

È un conteggio diverso da quello dell'app web («Gemini»), e può essere un altro account: i due non si mescolano
mai (D21). Fonte: CodexBar docs/gemini.md («OAuth credentials», «API endpoints», «Parsing + mapping»,
«Consumer-tier migration (June 2026)»), MIT, senza codice copiato:

- login della CLI in %USERPROFILE%\\.gemini\\oauth_creds.json: access_token, expiry_date (ms), id_token;
- POST cloudcode-pa.googleapis.com/v1internal:loadCodeAssist con {"metadata": {"ideType": "GEMINI_CLI",
  "pluginType": "GEMINI"}} → cloudaicompanionProject, currentTier, paidTier.name, ineligibleTiers[].reasonCode;
- POST …/v1internal:retrieveUserQuota con {"project": "<id>"} (o {}) → buckets[] con modelId,
  remainingFraction e resetTime; per modello vince la frazione più bassa; gruppi Pro, Flash e Flash Lite.

Il token **non si rinnova** qui (servirebbe il client secret estratto dall'installazione della CLI): se è scaduto
si chiede di aprire Gemini CLI, come errore normale (ApiError): niente notifica «accesso scaduto», perché il token
della CLI scade ogni ora e si rinnova solo usando la CLI.

Non si attiva da solo (decisione della revisione): solo con la spunta «Usa il login di Gemini CLI di questo PC»
nella scheda Gemini CLI delle Impostazioni (spenta di default), che salva la credenziale AUTO. Una credenziale già
salvata prima resta valida.

Dal 18/06/2026 Google non dà più queste quote agli account personali, AI Pro e Ultra: loadCodeAssist risponde
200 con ineligibleTiers[].reasonCode = UNSUPPORTED_CLIENT e retrieveUserQuota 403 (SUBSCRIPTION_REQUIRED);
restano gli account Standard, Enterprise e Workspace.

Privacy: il token si legge al momento e non si copia; la risposta di loadCodeAssist (contiene l'id del progetto)
non va nelle risposte salvate.
"""
from __future__ import annotations

import base64
import json
from datetime import datetime, timezone
from pathlib import Path

from ..core import Window, parse_datetime
from . import base
from .base import ApiError, Provider, number, parse_json

AUTO = "auto:gemini-cli"
LOAD_URL = "https://cloudcode-pa.googleapis.com/v1internal:loadCodeAssist"
QUOTA_URL = "https://cloudcode-pa.googleapis.com/v1internal:retrieveUserQuota"
LOAD_BODY = {"metadata": {"ideType": "GEMINI_CLI", "pluginType": "GEMINI"}}

NON_COLLEGATA = "Gemini CLI non è collegata su questo PC."
SCADUTO = "Accesso di Gemini CLI scaduto: apri Gemini CLI (comando «gemini») per rinnovarlo."
FUORI_DA_GOOGLE = ("Google non dà più le quote di Gemini CLI agli account personali, AI Pro e Ultra (dal "
                   "18/06/2026): usa la scheda «Gemini».")
_SEGNALI = ("UNSUPPORTED_CLIENT", "IneligibleTierError")
# (gruppo, etichetta) nell'ordine di CodexBar: Pro, Flash, Flash Lite
GRUPPI = (("pro", "Modelli Pro"), ("flash", "Modelli Flash"), ("flash-lite", "Modelli Flash Lite"))


def creds_file(home=None) -> Path:
    """Il login della CLI: <home>\\.gemini\\oauth_creds.json (home = %USERPROFILE%)."""
    return (Path(home) if home else Path.home()) / ".gemini" / "oauth_creds.json"


def _leggi(path: Path) -> dict | None:
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return data if isinstance(data, dict) else None


def leggi_token(path, now: datetime) -> str:
    """access_token del login della CLI. ApiError se il file o il token mancano, o se il token è scaduto
    (expiry_date in millisecondi): niente rinnovo qui, e niente AuthError (nessuna notifica «accesso scaduto»)."""
    data = _leggi(Path(path))
    token = data.get("access_token") if data else None
    if not isinstance(token, str) or not token.strip():
        raise ApiError(NON_COLLEGATA)
    exp = number(data.get("expiry_date"))
    if exp is not None and exp > 0:
        if exp > 1e12:
            exp /= 1000
        if exp <= now.timestamp():
            raise ApiError(SCADUTO)
    return token.strip()


def dominio(path) -> str | None:
    """Il dominio Google Workspace («hd») dell'id_token della CLI, se c'è (senza verificare la firma: serve solo a
    non mostrare il messaggio del 18/06/2026 agli account Workspace, come CodexBar)."""
    data = _leggi(Path(path))
    tok = data.get("id_token") if data else None
    if not isinstance(tok, str) or tok.count(".") < 2:
        return None
    try:
        parte = tok.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(parte + "=" * (-len(parte) % 4)))
    except (ValueError, TypeError):
        return None
    hd = claims.get("hd") if isinstance(claims, dict) else None
    return hd.strip() if isinstance(hd, str) and hd.strip() else None


def progetto(data) -> str | None:
    """cloudaicompanionProject: stringa, oppure oggetto con «id» o «projectId»."""
    p = data.get("cloudaicompanionProject") if isinstance(data, dict) else None
    if isinstance(p, dict):
        p = p.get("id") if isinstance(p.get("id"), str) else p.get("projectId")
    return p.strip() if isinstance(p, str) and p.strip() else None


def _tier(data) -> str | None:
    t = data.get("currentTier") if isinstance(data, dict) else None
    tid = t.get("id") if isinstance(t, dict) else None
    return tid if isinstance(tid, str) and tid else None


def _nome_pagato(data) -> str | None:
    p = data.get("paidTier") if isinstance(data, dict) else None
    n = p.get("name") if isinstance(p, dict) else None
    return n.strip() if isinstance(n, str) and n.strip() else None


def _segnale(data) -> bool:
    tiers = data.get("ineligibleTiers") if isinstance(data, dict) else None
    if not isinstance(tiers, list):
        return False
    return any(isinstance(t, dict) and any(isinstance(t.get(k), str) and any(s in t[k] for s in _SEGNALI)
                                           for k in ("reasonCode", "reasonMessage"))
               for t in tiers)


def ineleggibile(data, dominio_hd: str | None = None) -> bool:
    """Vero se loadCodeAssist dice che questa CLI non serve più l'account (ineligibleTiers[].reasonCode =
    UNSUPPORTED_CLIENT), tranne con un piano a pagamento con nome (paidTier.name) o un account Workspace (hd)."""
    return _segnale(data) and _nome_pagato(data) is None and dominio_hd is None


def piano(data, dominio_hd: str | None = None) -> str | None:
    """paidTier.name se c'è; altrimenti da currentTier: standard-tier «A pagamento», free-tier «Workspace» (con hd)
    o «Gratuito», legacy-tier «Legacy»."""
    nome = _nome_pagato(data)
    if nome:
        return nome
    tier = _tier(data)
    if tier == "standard-tier":
        return "A pagamento"
    if tier == "free-tier":
        return "Workspace" if dominio_hd else "Gratuito"
    if tier == "legacy-tier":
        return "Legacy"
    return None


def _gruppo(model_id: str) -> str | None:
    m = model_id.lower()
    if "flash-lite" in m:
        return "flash-lite"
    if "flash" in m:
        return "flash"
    if "pro" in m:
        return "pro"
    return None


def parse_quota(data, now: datetime | None = None) -> list[Window]:
    """Finestre «Modelli Pro», «Modelli Flash», «Modelli Flash Lite»: usato = (1 − frazione più bassa) × 100,
    reset dal bucket con la frazione più bassa, durata ignota."""
    buckets = data.get("buckets") if isinstance(data, dict) else None
    if not isinstance(buckets, list):
        raise ApiError("Risposta di Gemini CLI cambiata.")
    per_modello: dict[str, tuple[float, str | None]] = {}
    for b in buckets:
        if not isinstance(b, dict) or not isinstance(b.get("modelId"), str):
            continue
        f = number(b.get("remainingFraction"))
        if f is None:
            continue
        f = min(1.0, max(0.0, f))
        mid = b["modelId"]
        if mid not in per_modello or f < per_modello[mid][0]:
            per_modello[mid] = (f, b.get("resetTime"))
    migliori: dict[str, tuple[float, str | None]] = {}
    for mid, (f, reset) in per_modello.items():
        g = _gruppo(mid)
        if g is not None and (g not in migliori or f < migliori[g][0]):
            migliori[g] = (f, reset)
    out = [Window("geminicli", f"geminicli:{g}", etichetta, round((1.0 - migliori[g][0]) * 100.0, 4),
                  parse_datetime(migliori[g][1]), None)
           for g, etichetta in GRUPPI if g in migliori]
    if not out:
        raise ApiError("Gemini CLI non riporta quote per questo account.")
    return out


def _post_json(http, url: str, headers: dict, body: dict, salva: bool = True) -> tuple[int, str]:
    """POST JSON con il registro diagnostico come base.request (base.py non si tocca: D3). Non lancia per i codici
    HTTP, solo per la rete. Con salva=False la risposta non va agli OSSERVATORI (risposte salvate)."""
    try:
        r = http.post(url, headers={**headers, "Content-Type": "application/json"},
                      data=json.dumps(body, separators=(",", ":")), timeout=20)
    except Exception as e:
        base._diagnosi(url, 0, type(e).__name__)
        raise ApiError(f"Rete non raggiungibile: {e}") from e
    status = getattr(r, "status_code", 0)
    text = getattr(r, "text", "") or ""
    base._diagnosi(url, status, text)
    if status == 200 and salva:
        for osserva in list(base.OSSERVATORI):
            try:
                osserva(url, text)
            except Exception:
                pass
    return status, text


def _errore_http(status: int, text: str) -> ApiError:
    if status == 429:
        return ApiError("Troppe richieste (HTTP 429): riprovo al prossimo controllo.", status, text)
    if status >= 500:
        return ApiError(f"Servizio non disponibile (HTTP {status}).", status, text)
    return ApiError(f"Risposta inattesa (HTTP {status}).", status, text)


class GeminiCliProvider(Provider):
    id = "geminicli"
    name = "Gemini CLI"
    credential_label = "Niente da incollare (si usa il login di Gemini CLI)"
    help = ("Niente da incollare: serve Gemini CLI installata e collegata su questo PC (file "
            "%USERPROFILE%\\.gemini\\oauth_creds.json). È un conteggio diverso da quello dell'app web, e può essere "
            "un altro account.")
    # Solo con la spunta nelle Impostazioni (spenta di default): settings_ui salva questo valore come credenziale.
    su_richiesta = AUTO
    su_richiesta_testo = "Usa il login di Gemini CLI di questo PC"

    def auto_credential(self) -> str | None:
        return None   # mai da solo, anche se Gemini CLI è collegata

    def fetch(self, credential: str, http, cache: dict, now: datetime | None = None,
              path: Path | None = None) -> list[Window]:
        now = now or datetime.now(timezone.utc)
        path = path or creds_file()
        token = leggi_token(path, now)   # il login della CLI, sempre (anche se è stato incollato qualcosa)
        hd = dominio(path)
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}

        status, text = _post_json(http, LOAD_URL, headers, LOAD_BODY, salva=False)   # contiene l'id del progetto
        if status == 401:
            raise ApiError(SCADUTO, status, text)
        lca: dict = {}
        if status == 200:
            try:
                d = json.loads(text)
                lca = d if isinstance(d, dict) else {}
            except ValueError:
                lca = {}
        elif any(s in text for s in _SEGNALI):
            raise ApiError(FUORI_DA_GOOGLE, status, text)
        segnalato = ineleggibile(lca, hd)
        if segnalato and _tier(lca) is None:
            raise ApiError(FUORI_DA_GOOGLE)

        p = progetto(lca)
        status, text = _post_json(http, QUOTA_URL, headers, {"project": p} if p else {})
        if status == 401:
            raise ApiError(SCADUTO, status, text)
        if status != 200:
            if any(s in text for s in _SEGNALI) or (status == 403 and segnalato and _tier(lca) != "standard-tier"):
                raise ApiError(FUORI_DA_GOOGLE, status, text)
            raise _errore_http(status, text)
        out = parse_quota(parse_json(text), now)
        pl = piano(lca, hd)
        if pl:
            out.append(Window("geminicli", "geminicli:plan", "Piano CLI", 0.0, None, None, note=pl))
        return out
