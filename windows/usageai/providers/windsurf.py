"""Windsurf: piano e quote dalla sessione del sito, con decodifica protobuf (mod. 18 del Piano).

POST windsurf.com/_backend/exa.seat_management_pb.SeatManagementService/GetPlanStatus (Connect, corpo
protobuf) con i 4 valori del localStorage di windsurf.com (o app.devin.ai): devin_session_token,
devin_auth1_token, devin_account_id, devin_primary_org_id. Indirizzo, intestazioni e numeri dei campi da
CodexBar (Windsurf/WindsurfWebFetcher.swift, MIT, commit a26ca57), non documentati da Windsurf:
risposta campo 1 = PlanStatus; dentro, 1 = PlanInfo (2 = nome del piano), 3 = fine del piano (Timestamp,
1 = secondi), 14/15 = % giornaliera/settimanale rimasta, 17/18 = reset in secondi Unix. Usato = 100 − rimasta.
Con il reset presente e la % assente la riga non c'è, come in CodexBar: in protobuf 3 uno zero non viaggia, ma la
% può anche mancare per altri motivi e un 100% inventato farebbe partire gli avvisi. Le durate (1 giorno,
7 giorni) non vengono da Windsurf: da confermare. Le risposte binarie non si salvano.
Come windsurfAuth/windsurfRequest/windsurfWindows in ServiziCodingLogic.kt.
"""
from __future__ import annotations

import json
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone

from .. import grpcweb
from ..core import Window
from .base import ApiError, AuthError, Provider, has_control_chars, post

URL = "https://windsurf.com/_backend/exa.seat_management_pb.SeatManagementService/GetPlanStatus"
ILLEGGIBILE = "Risposta di Windsurf non leggibile."
_MAX_EPOCH = 32_503_680_000   # anno 3000: oltre non è un'ora vera


@dataclass(frozen=True)
class WindsurfAuth:
    session: str
    auth1: str
    account: str
    org: str


def auth(credential: str) -> WindsurfAuth | None:
    """Sessione dal JSON incollato (anche su più righe e nelle varianti camelCase di CodexBar); None se manca
    un valore. Un valore con caratteri di controllo → AuthError (finirebbe in un'intestazione HTTP, e l'errore
    della libreria lo ripeterebbe); il messaggio non lo contiene."""
    text = (credential or "").strip()
    if len(text) >= 2 and text[0] == text[-1] == "'":
        text = text[1:-1].strip()
    try:
        root = json.loads(text)
    except ValueError:
        return None
    if not isinstance(root, dict):
        return None

    def pick(*keys: str) -> str | None:
        for k in keys:
            v = root.get(k)
            if isinstance(v, bool) or v is None or isinstance(v, (dict, list)):
                continue
            s = (v if isinstance(v, str) else json.dumps(v)).strip()
            if s:
                return s
        return None

    values = (pick("devin_session_token", "devinSessionToken", "sessionToken"),
              pick("devin_auth1_token", "devinAuth1Token", "auth1Token"),
              pick("devin_account_id", "devinAccountId", "accountID", "accountId"),
              pick("devin_primary_org_id", "devinPrimaryOrgId", "primaryOrgID", "primaryOrgId"))
    if any(v is None for v in values):
        return None
    if any(has_control_chars(v) for v in values):
        raise AuthError("Sessione di Windsurf non valida: un valore contiene caratteri di controllo (a capo, "
                        "tabulazioni o simili). Copiala di nuovo.")
    return WindsurfAuth(*values)


def request_body(token: str) -> bytes:
    """Corpo di GetPlanStatus: campo 1 = token di sessione, campo 2 = 1."""
    return grpcweb.pb_encode([grpcweb.PbField(1, "bytes", token.encode("utf-8")),
                              grpcweb.PbField(2, "varint", 1)])


def _decode(b: bytes) -> list:
    try:
        return grpcweb.pb_decode(b)
    except ApiError as e:   # pb_decode parla di Grok: qui è Windsurf
        raise ApiError(ILLEGGIBILE) from e


def _last(fields: list, number: int, kind: str):
    return next((f.value for f in reversed(fields) if f.number == number and f.kind == kind), None)


def _epoch(v) -> datetime | None:
    return datetime.fromtimestamp(v, tz=timezone.utc) if isinstance(v, int) and 1 <= v <= _MAX_EPOCH else None


def parse(body: bytes, now: datetime, tz=None) -> list[Window]:
    outer = _last(_decode(body), 1, "bytes")
    if outer is None:
        raise ApiError(ILLEGGIBILE)
    status = _decode(outer)
    out: list[Window] = []
    for pct_field, reset_field, key, label, length in ((14, 17, "windsurf:day", "Giorno", timedelta(days=1)),
                                                       (15, 18, "windsurf:week", "Settimana", timedelta(days=7))):
        reset = _epoch(_last(status, reset_field, "varint"))
        remaining = _last(status, pct_field, "varint")
        if remaining is None:   # anche con il reset: niente falso 100% (vedi sopra)
            continue
        out.append(Window("windsurf", key, label, min(100.0, max(0.0, 100.0 - remaining)), reset, length))
    plan = None
    info = _last(status, 1, "bytes")
    if info is not None:
        try:
            name = _last(grpcweb.pb_decode(info), 2, "bytes")
            if name is not None:
                plan = name.decode("utf-8", errors="replace").strip() or None
        except ApiError:
            plan = None
    end = None
    ts = _last(status, 3, "bytes")
    if ts is not None:
        try:
            end = _epoch(_last(grpcweb.pb_decode(ts), 1, "varint"))
        except ApiError:
            end = None
    until = f"fino al {end.astimezone(tz).strftime('%d/%m')}" if end else None
    note = " · ".join(x for x in (plan, until) if x)
    if note:
        out.append(Window("windsurf", "windsurf:plan", "Piano", 0.0, None, None, note=note))
    if not out:
        raise ApiError(ILLEGGIBILE)
    return out


class WindsurfProvider(Provider):
    id = "windsurf"
    name = "Windsurf"
    credential_label = "Sessione di Windsurf (JSON)"
    help = ("Sul PC apri windsurf.com/profile in Chrome → F12 → Console → incolla il comando del README (legge "
            "4 valori del localStorage e li copia negli appunti) → incolla qui la riga copiata.")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        a = auth(credential)
        if a is None:
            raise AuthError("Sessione di Windsurf non valida: incolla il JSON con i 4 valori.")
        headers = {
            "Content-Type": "application/proto",
            "Connect-Protocol-Version": "1",
            "Origin": "https://windsurf.com",
            "Referer": "https://windsurf.com/profile",
            "x-auth-token": a.session,
            "x-devin-session-token": a.session,
            "x-devin-auth1-token": a.auth1,
            "x-devin-account-id": a.account,
            "x-devin-primary-org-id": a.org,
        }
        try:
            _, body = post(http, URL, headers, request_body(a.session), binary=True)
        except AuthError as e:
            raise AuthError("Accesso a Windsurf scaduto: copia di nuovo la sessione.") from e
        return parse(body, datetime.now(timezone.utc))
