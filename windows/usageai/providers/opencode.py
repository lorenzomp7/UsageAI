"""OpenCode (anche OpenCode Go): abbonamento Go dalla chiave API o dalla console, saldo Zen (mod. 16 del Piano).

Una credenziale sola, riconosciuta dalla forma (D4):
- chiave API di OpenCode Go (senza «=») → GET opencode.ai/zen/go/v1/usage con «Authorization: Bearer»:
  usage.rolling (5 ore), usage.weekly e usage.monthly (facoltative), renewAt; la % è già 0-100;
- cookie di opencode.ai (con «=») → console: GET /console/api/orgs (senza intestazione di workspace) → primo id
  «wrk_…» o «org_…»; poi /console/api/go/status e /console/api/billing/status con «x-org-id» (senza: HTTP 400).
  access.meters.fiveHour/week/month con usedMicroCents e limitMicroCents; il mese senza resetsAt usa
  access.endsAt; risposta null o access null = nessun abbonamento Go. Saldo Zen solo con billingMode «prepaid» e
  mode «pay-as-you-go»: balanceMicroCents (stringa) / 100 000 000 = USD.
Indirizzi e campi da CodexBar (OpenCodeGo/OpenCodeGoUsageFetcher.swift, OpenCodeGoZenBalanceParser.swift,
Shared/OpenCodeWebParsing.swift, MIT, commit a26ca57), non documentati da OpenCode. Il login della CLI di
OpenCode (SQLite) non si legge. Come openCode* in ServiziCodingLogic.kt.
"""
from __future__ import annotations

import re
from datetime import datetime, timedelta, timezone

from ..core import Window, month_before, parse_datetime, window_label
from ..saldi import money_text
from .base import ApiError, AuthError, Provider, bearer_token, cookie_header, number, parse_json, request

API_URL = "https://opencode.ai/zen/go/v1/usage"
CONSOLE = "https://opencode.ai/console/api"
CAMBIATA = "Risposta di OpenCode cambiata."
NO_GO = "Nessun abbonamento OpenCode Go su questo account."
SCADUTO = "Accesso a opencode.ai scaduto: incolla di nuovo il cookie."

PERCENT_KEYS = ("usagePercent", "usedPercent", "percentUsed", "percent", "usage_percent", "used_percent",
                "utilization", "utilizationPercent", "utilization_percent", "usage")
RESET_IN_KEYS = ("resetInSec", "resetInSeconds", "resetSeconds", "reset_sec", "reset_in_sec", "resetsInSec",
                 "resetsInSeconds", "resetIn", "resetSec")
RESET_AT_KEYS = ("resetAt", "resetsAt", "reset_at", "resets_at", "nextReset", "next_reset", "renewAt", "renew_at")
_WORKSPACE = re.compile(r"^(wrk_|org_)[A-Za-z0-9_-]+$")
_MAX_EPOCH = 32_503_680_000   # anno 3000, come Windsurf: oltre il reset è ignoto (mai un'eccezione)


def is_cookie(credential: str) -> bool:
    """Un header Cookie (con «=») va alla console, una chiave API di OpenCode Go all'API."""
    c = (credential or "").strip()
    if c.lower().startswith("cookie:"):
        c = c[7:].strip()
    return "=" in c


def _num(v) -> float | None:
    return number(v.strip()) if isinstance(v, str) else number(v)


def _date(v) -> datetime | None:
    """Data in secondi, millisecondi o ISO (come OpenCodeWebParsing.dateValue); oltre l'anno 3000 → None."""
    n = _num(v)
    if n is not None:
        secs = n / 1000 if n > 1e12 else n if n > 1e9 else None
        return datetime.fromtimestamp(secs, tz=timezone.utc) if secs is not None and secs <= _MAX_EPOCH else None
    d = parse_datetime(v) if isinstance(v, str) else None
    return d if d is not None and d.timestamp() <= _MAX_EPOCH else None


def _reset_in(secs: float | None, now: datetime) -> datetime | None:
    """now + secondi; nulla se i secondi mancano, non sono positivi o portano oltre l'anno 3000."""
    if secs is None or secs <= 0 or now.timestamp() + secs > _MAX_EPOCH:
        return None
    return now + timedelta(seconds=int(secs))


def _first(o: dict, keys, read):
    for k in keys:
        v = read(o.get(k))
        if v is not None:
            return v
    return None


def _month_length(reset: datetime | None) -> timedelta:
    return reset - month_before(reset) if reset else timedelta(days=30)


def _window(key: str, pct: float, reset: datetime | None, length: timedelta) -> Window:
    return Window("opencode", key, window_label(length), min(100.0, max(0.0, pct)), reset, length)


def parse_usage(data, now: datetime) -> list[Window]:
    """Risposta di zen/go/v1/usage (API con la chiave)."""
    usage = data.get("usage") if isinstance(data, dict) else None
    if not isinstance(usage, dict):
        raise ApiError(CAMBIATA)
    renew = _first(usage, ("renewAt", "renew_at"), _date) or _first(data, ("renewAt", "renew_at"), _date)

    def window(o, key, fallback_reset, length):
        if not isinstance(o, dict):
            return None
        pct = _first(o, PERCENT_KEYS, _num)
        if pct is None:
            used = _first(o, ("used", "usage", "consumed", "count", "usedTokens"), _num)
            limit = _first(o, ("limit", "total", "quota", "max", "cap", "tokenLimit"), _num)
            if used is not None and limit is not None and limit > 0:
                pct = used / limit * 100
        if pct is None:
            return None
        reset = _reset_in(_first(o, RESET_IN_KEYS, _num), now)
        reset = reset or _first(o, RESET_AT_KEYS, _date) or fallback_reset
        return _window(key, pct, reset, length(reset))

    five = window(usage.get("rolling"), "opencode:five_hour", None, lambda r: timedelta(hours=5))
    if five is None:
        raise ApiError(CAMBIATA)
    week = window(usage.get("weekly"), "opencode:week", None, lambda r: timedelta(days=7))
    month = window(usage.get("monthly"), "opencode:month", renew, _month_length)
    return [w for w in (five, week, month) if w is not None]


def org_id(data) -> str | None:
    """Risposta di /console/api/orgs: primo id di un workspace («wrk_…» o «org_…»)."""
    if isinstance(data, dict):   # tollerante: {"data": [...]}
        rows = [r for v in data.values() if isinstance(v, list) for r in v]
    elif isinstance(data, list):
        rows = data
    else:
        rows = []
    for r in rows:
        v = r.get("id") if isinstance(r, dict) else None
        if isinstance(v, str) and _WORKSPACE.match(v):
            return v
    return None


def parse_console(data, now: datetime) -> list[Window]:
    """Risposta di /console/api/go/status. null o access null → nessun abbonamento Go."""
    if data is None:
        raise ApiError(NO_GO)
    if not isinstance(data, dict) or "access" not in data:
        raise ApiError(CAMBIATA)
    access = data["access"]
    if access is None:
        raise ApiError(NO_GO)
    meters = access.get("meters") if isinstance(access, dict) else None
    if not isinstance(meters, dict):
        raise ApiError(CAMBIATA)

    def window(o, key, fallback_reset, length):
        if not isinstance(o, dict):
            return None
        used = _first(o, ("usedMicroCents", "used", "usage", "consumed"), _num)
        limit = _first(o, ("limitMicroCents", "limit", "total", "quota"), _num)
        if used is not None and limit is not None and limit > 0:
            pct = used / limit * 100
        else:
            pct = _first(o, ("usagePercent", "usedPercent", "percentUsed", "percent"), _num)
            if pct is None:
                return None
            if 0 <= pct <= 1:   # frazione
                pct *= 100
        reset = _first(o, ("resetsAt", "resetAt", "reset_at", "resets_at"), _date)
        if reset is None:
            reset = _reset_in(_first(o, ("resetInSec", "resetInSeconds"), _num), now)
        reset = reset or fallback_reset
        return _window(key, pct, reset, length(reset))

    five = window(meters.get("fiveHour"), "opencode:five_hour", None, lambda r: timedelta(hours=5))
    if five is None:
        raise ApiError(CAMBIATA)
    week = window(meters.get("week"), "opencode:week", None, lambda r: timedelta(days=7))
    month = window(meters.get("month"), "opencode:month", _date(access.get("endsAt")), _month_length)
    return [w for w in (five, week, month) if w is not None]


def zen_balance(data) -> Window | None:
    """Saldo Zen da /console/api/billing/status: riga informativa «Saldo Zen» con il numero in amount (soglia
    «Saldo prepagato basso»). Solo con billingMode «prepaid» e mode «pay-as-you-go»."""
    if not isinstance(data, dict) or data.get("billingMode") != "prepaid" or data.get("mode") != "pay-as-you-go":
        return None
    raw = data.get("balanceMicroCents")
    raw = str(raw).strip() if isinstance(raw, (str, int)) and not isinstance(raw, bool) else ""
    if not re.fullmatch(r"-?[0-9]{1,30}", raw):
        return None
    v = int(raw) / 100_000_000
    return Window("opencode", "opencode:zen", "Saldo Zen", 0.0, None, None, note=money_text(v, "USD"), amount=v)


class OpenCodeProvider(Provider):
    id = "opencode"
    name = "OpenCode"
    credential_label = "Chiave API di OpenCode Go o cookie di opencode.ai"
    help = ("Più semplice: crea una chiave API di OpenCode Go su opencode.ai (console → API keys) e incollala. "
            "In alternativa apri opencode.ai/console in Chrome → F12 → Network → ricarica → una richiesta a "
            "opencode.ai → Request Headers → copia tutto il valore di «cookie».")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        now = datetime.now(timezone.utc)
        if not is_cookie(credential):
            key = bearer_token(credential, "La chiave di OpenCode Go")
            headers = {"Authorization": f"Bearer {key}", "Accept": "application/json"}
            try:
                _, text = request(http, API_URL, headers)
            except AuthError as e:
                raise AuthError("La chiave di OpenCode Go non è valida.") from e
            return parse_usage(parse_json(text), now)

        headers = {"Accept": "application/json", "Cookie": cookie_header(credential, "__Host-console_session")}

        def console(path: str, org: str | None, auth_codes=(401, 403)) -> str:
            h = dict(headers)
            if org:
                h["x-org-id"] = org
            try:
                return request(http, CONSOLE + path, h, auth_codes=auth_codes)[1]
            except AuthError as e:
                raise AuthError(SCADUTO) from e

        def read_org() -> str:
            org = org_id(parse_json(console("/orgs", None)))
            if not org:
                raise ApiError("Nessun workspace trovato su opencode.ai.")
            cache["org_id"] = org
            return org

        # L'id del workspace resta in cache; se la console lo rifiuta lo dimentico e lo rileggo una volta.
        saved = cache.get("org_id")
        org = saved or read_org()
        try:
            text = console("/go/status", org, auth_codes=(401,) if saved else (401, 403))
        except ApiError as e:
            if not saved or e.status not in (400, 403, 404):
                raise
            cache.pop("org_id", None)
            org = read_org()
            text = console("/go/status", org)
        try:
            windows = parse_console(parse_json(text), now)
        except ApiError as e:
            if str(e) != NO_GO:
                raise
            windows = None   # niente Go: resta il saldo Zen, se c'è
        try:   # saldo Zen facoltativo: un errore qui non toglie le finestre di Go
            zen = zen_balance(parse_json(console("/billing/status", org)))
        except (ApiError, AuthError):
            zen = None
        if windows is None:
            if zen is None:
                raise ApiError(NO_GO)
            return [zen]
        return windows + ([zen] if zen else [])
