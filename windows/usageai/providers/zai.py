"""z.ai (GLM Coding Plan): sessione di 5 ore, settimana e strumenti MCP (mod. 13 del Piano).

Credenziale: la chiave API di z.ai. Con «cn:» davanti vale per la piattaforma cinese open.bigmodel.cn,
stesso percorso.

L'indirizzo (api/monitor/usage/quota/limit) non è documentato da z.ai: è quello che usa CodexBar.
Nomi dei campi e passi dal plugin di CodexBar (Sources/CodexBarCore/Resources/Plugins/zai.js, MIT),
senza codice copiato:
- TOKENS_LIMIT e CREDIT_LIMIT sono le finestre del Coding Plan, TIME_LIMIT gli strumenti MCP;
- con «usage» > 0 la % viene da currentValue/remaining, altrimenti da «percentage»;
- durata = number × unità (1 giorno, 3 ora, 5 minuto, 6 settimana); unità ignota → durata ignota;
  unit e number valgono solo se interi (come CodexBar), number solo da 1 a 1.000.000;
  TIME_LIMIT con unità 5 e number 1 è il segnaposto del mese degli strumenti MCP (30 giorni, come CodexBar);
- nextResetTime in millisecondi, solo prima dell'anno 3000 (oltre: reset ignoto); il reset della finestra di
  5 ore oltre 5 h e 1 min da adesso si scarta.
Come Parsers.zai in Android.
"""
from __future__ import annotations

from datetime import datetime, timedelta, timezone

from ..core import Window, window_label
from .base import ApiError, AuthError, Provider, number, parse_json, request

PATH = "/api/monitor/usage/quota/limit"
MINUTES_PER_UNIT = {1: 1440, 3: 60, 5: 1, 6: 10080}
TYPES = ("TOKENS_LIMIT", "CREDIT_LIMIT", "TIME_LIMIT")
NO_PLAN = "z.ai non riporta limiti per questa chiave (serve il GLM Coding Plan)."
FIVE_HOURS = timedelta(hours=5)
MAX_NUMBER = 1_000_000                 # number oltre questo: durata ignota (niente durate assurde né overflow)
MAX_RESET_MS = 32_503_680_000_000      # 3000-01-01T00:00:00Z: oltre, nextResetTime non è un'ora vera


def _integer(value) -> int | None:
    """Un numero intero (anche 5.0 o "5"), altrimenti None: unit e number valgono solo se interi."""
    n = number(value)
    return int(n) if n is not None and n == int(n) else None


def target(credential: str) -> tuple[str, str]:
    """(url completo, chiave). «cn:» davanti alla chiave: open.bigmodel.cn."""
    c = credential.strip()
    if c.lower().startswith("cn:"):
        return "https://open.bigmodel.cn" + PATH, c[3:].strip()
    return "https://api.z.ai" + PATH, c


def _length(item: dict, mcp: bool) -> timedelta | None:
    unit, num = _integer(item.get("unit")), _integer(item.get("number"))
    if mcp and unit == 5 and num == 1:
        return timedelta(days=30)
    if num is None or not 1 <= num <= MAX_NUMBER or unit not in MINUTES_PER_UNIT:
        return None
    return timedelta(minutes=num * MINUTES_PER_UNIT[unit])


def parse(data, now: datetime | None = None) -> list[Window]:
    now = now or datetime.now(timezone.utc)
    if not isinstance(data, dict):
        raise ApiError("Risposta di z.ai cambiata.")
    if data.get("success") is False:
        msg = str(data.get("msg") or "").strip()
        raise ApiError(NO_PLAN + (f" Messaggio di z.ai: «{msg}»." if msg else ""))
    d = data.get("data")
    limits = d.get("limits") if isinstance(d, dict) else None
    if not isinstance(limits, list):
        raise ApiError("Risposta di z.ai cambiata.")
    found = []   # (indice, mcp, %, durata, reset)
    for idx, item in enumerate(limits):
        if not isinstance(item, dict) or item.get("type") not in TYPES:
            continue
        mcp = item["type"] == "TIME_LIMIT"
        usage, current, remaining = (number(item.get(k)) for k in ("usage", "currentValue", "remaining"))
        pct = number(item.get("percentage"))
        if usage is not None and usage > 0:
            if remaining is not None:
                used = max(usage - remaining, current if current is not None else usage - remaining)
            else:
                used = current
            if used is not None:
                pct = max(0.0, min(usage, used)) / usage * 100
        if pct is None:
            continue
        length = _length(item, mcp)
        reset = None
        ms = number(item.get("nextResetTime"))
        if ms is not None and 0 < ms <= MAX_RESET_MS:
            reset = datetime.fromtimestamp(ms / 1000, tz=timezone.utc)
        if not mcp and length == FIVE_HOURS and reset is not None and reset > now + FIVE_HOURS + timedelta(minutes=1):
            reset = None   # un reset di 5 ore non può essere più lontano di 5 ore: niente correzioni di fuso
        found.append((idx, mcp, max(0.0, min(100.0, pct)), length, reset))

    out: list[Window] = []
    for idx, _, pct, length, reset in sorted((f for f in found if not f[1]),
                                             key=lambda f: (f[3] is None, f[3] or timedelta(0))):
        key = f"zai:{int(length.total_seconds())}s" if length else f"zai:limit:{idx}"
        if any(w.key == key for w in out):
            key = f"{key}:{idx}"
        out.append(Window("zai", key, window_label(length) if length else f"Limite {idx + 1}", pct, reset, length))
    mcps = [f for f in found if f[1]]
    if mcps:
        _, _, pct, length, reset = mcps[-1]
        out.append(Window("zai", "zai:mcp", "Strumenti MCP" + (f" · {window_label(length)}" if length else ""),
                          pct, reset, length))
    if not out:
        raise ApiError(NO_PLAN)
    return out


class ZaiProvider(Provider):
    id = "zai"
    name = "z.ai"
    credential_label = "Chiave API di z.ai"
    help = ("Crea una chiave API su z.ai (GLM Coding Plan) e incollala qui. Se il tuo account è sulla piattaforma "
            "cinese (open.bigmodel.cn), scrivi «cn:» prima della chiave, per esempio cn:abc123….")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        url, key = target(credential)
        headers = {"Authorization": f"Bearer {key}", "Accept": "application/json"}
        try:
            _, text = request(http, url, headers)
        except AuthError as e:
            raise AuthError("La chiave di z.ai non è valida o è scaduta.") from e
        return parse(parse_json(text))
