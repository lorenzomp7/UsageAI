"""Grok (SuperGrok): crediti del periodo (cli-chat-proxy.grok.com/v1/billing?format=credits).

Usa il login della CLI ufficiale di Grok (%USERPROFILE%\\.grok\\auth.json), letto da solo se c'è,
oppure il token incollato a mano (il valore «key» dello stesso file).

Mod. 53, parte B: dalla stessa risposta anche l'uso per prodotto e il saldo acquistato; da grok.com, con lo stesso
token (mai cookie), i reset dei limiti disponibili (GetRemainingResets, in sola lettura: UsageAI non riscatta mai un
reset) e, solo se i crediti hanno il periodo ma non la percentuale, la percentuale (GetGrokCreditsConfig).
Fonti: CodexBar (MIT, commit a26ca57), GrokRemainingResetsFetcher.swift, GrokWebBillingFetcher.swift,
GrokCreditsProxyFetcher.swift, docs/grok.md e i loro test; solo indirizzi, intestazioni e numeri dei campi.
È la stessa logica dell'app Android: GrokWebLogic.kt (stessi nomi in camelCase).
"""
from __future__ import annotations

import json
import math
import os
import struct
from datetime import datetime, timezone, tzinfo
from pathlib import Path

from .. import grpcweb
from ..core import Window, fmt_pct, parse_datetime, round_pct, window_label
from ..saldi import money_text
from . import base
from .base import ApiError, AuthError, Provider, number, parse_json, request

URL = "https://cli-chat-proxy.grok.com/v1/billing?format=credits"
AUTO = "auto:grok-cli"

RESETS_URL = "https://grok.com/prod_mc_billing.ConsumerUiSvc/GetRemainingResets"
CREDITS_CONFIG_URL = "https://grok.com/grok_api_v2.GrokBuildBilling/GetGrokCreditsConfig"
RESETS_BODY = bytes([0, 0, 0, 0, 0])                             # frame vuoto: nessun parametro
CREDITS_CONFIG_BODY = bytes([0, 0, 0, 0, 2, 0x08, 0x00])         # exclude_legacy_monthly_usage = false
ERRORE = "Risposta di Grok non leggibile."


def _amount(v):
    return number(v.get("val")) if isinstance(v, dict) else number(v)


def _percent(config: dict) -> float | None:
    percent = number(config.get("creditUsagePercent"))
    if percent is None:
        # Senza percentuale: crediti del periodo (monthlyLimit/used), poi il tetto on-demand.
        # Campi confermati dal codice della CLI di Grok (extensions/billing.rs, BillingConfig).
        for cap_key, used_key in (("monthlyLimit", "used"), ("onDemandCap", "onDemandUsed")):
            cap, used = _amount(config.get(cap_key)), _amount(config.get(used_key))
            if cap is not None and cap > 0 and used is not None:   # come Parsers.grok: tetto negativo = niente
                percent = used / cap * 100
                break
    return percent


def parse(data: dict, web_percent: float | None = None) -> list[Window]:
    config = data.get("config") if isinstance(data, dict) else None
    if not isinstance(config, dict):
        raise ApiError("Risposta di Grok cambiata.")
    percent = _percent(config)
    period = config.get("currentPeriod") if isinstance(config.get("currentPeriod"), dict) else {}
    end = parse_datetime(period.get("end"))
    start = parse_datetime(period.get("start")) if end else parse_datetime(config.get("billingPeriodStart"))
    if end is None:
        end = parse_datetime(config.get("billingPeriodEnd"))
    length = (end - start) if start and end and end > start else None
    if percent is None:
        percent = web_percent   # mod. 53: da grok.com
    if percent is None:
        raise ApiError("Grok non riporta la percentuale di consumo per questo periodo.")
    return [Window("grok", "grok:credits", f"Crediti · {window_label(length)}" if length else "Crediti",
                   max(0.0, min(100.0, percent)), end, length)]


# ---------------- mod. 53: grok.com (gRPC-web) e campi in più della risposta dei crediti ----------------

def web_headers(token: str) -> dict:
    """Intestazioni delle chiamate a grok.com (come CodexBar): Bearer della CLI, mai Cookie. Lo User-Agent resta
    quello di UsageAI."""
    return {
        "Authorization": f"Bearer {token}",
        "Origin": "https://grok.com",
        "Referer": "https://grok.com/?_s=usage",
        "Accept": "*/*",
        "Content-Type": "application/grpc-web+proto",
        "x-grpc-web": "1",
        "x-user-agent": "connect-es/2.1.1",
    }


def grpc_messages(body: bytes) -> list[bytes]:
    """Messaggi di una risposta gRPC-web come CodexBar: frame con flag 0x00 (dati) e 0x80 (trailer) e lunghezze
    valide; un trailer con grpc-status ≠ 0 → ApiError. Senza frame di dati, se il primo byte è un tag protobuf valido
    (campo > 0, tipo 0/1/2/5) il corpo intero vale come messaggio grezzo; altrimenti ApiError. Un frame di dati vuoto
    resta nella lista (vuoto). Come grokGrpcMessages in GrokWebLogic.kt."""
    try:
        frames = grpcweb.grpc_web_frames(body)
    except ApiError:
        frames = []
    if any(flag not in (0x00, 0x80) for flag, _ in frames):
        frames = []
    for flag, payload in frames:
        if flag != 0x80:
            continue
        raw = grpcweb.grpc_trailers(payload).get("grpc-status")
        try:
            status = int(raw) if raw is not None else None
        except ValueError:
            status = None
        if status is not None and status != 0:
            raise ApiError(f"Grok ha risposto con un errore (gRPC {status}).")
    data = [payload for flag, payload in frames if flag == 0x00]
    if data:
        return data
    if body and body[0] >> 3 > 0 and body[0] & 7 in (0, 1, 2, 5):
        return [bytes(body)]
    raise ApiError(ERRORE)


def _seconds(message: bytes) -> int | None:
    """Secondi di un Timestamp protobuf (campo 1), solo nel campo valido di CodexBar (fra il 2023 e il 2036)."""
    try:
        fields = grpcweb.pb_decode(message)
    except ApiError:
        return None
    v = next((f.value for f in fields if f.number == 1 and f.kind == "varint"), None)
    return v if v is not None and 1_700_000_000 <= v <= 2_100_000_000 else None


def reset_expiries(body: bytes, now: datetime) -> list[datetime]:
    """Scadenze dei reset dei limiti ancora validi (dopo now), in ordine. Ogni messaggio non vuoto deve avere almeno
    un campo 10 (un reset), altrimenti ApiError. Un reset senza id o senza una scadenza leggibile si scarta, come uno
    già scaduto. Gli id non escono mai da qui. Come grokResetExpiries in GrokWebLogic.kt."""
    out = []
    for message in grpc_messages(body):
        if not message:
            continue   # frame di dati vuoto = nessun reset
        records = [f.value for f in grpcweb.pb_decode(message) if f.number == 10 and f.kind == "bytes"]
        if not records:
            raise ApiError(ERRORE)
        for record in records:
            has_id, expires = False, None
            for f in grpcweb.pb_decode(record):
                if f.kind != "bytes":
                    continue
                if f.number == 10:
                    has_id = len(f.value) > 0
                elif f.number == 30:
                    expires = _seconds(f.value)
            if expires is None:
                continue
            exp = datetime.fromtimestamp(expires, tz=timezone.utc)
            if has_id and exp > now:
                out.append(exp)
    return sorted(out)


def resets_window(expiries: list[datetime], tz: tzinfo | None = None) -> Window | None:
    """Riga «Reset dei limiti disponibili: N (il primo scade il gg/mm)», come «codex:resets»: con expires_at entra
    nell'avviso «Crediti in scadenza» (72 ore prima, interruttore esistente). Nessun reset → None.
    tz None = fuso del PC. Come grokResetsWindow in GrokWebLogic.kt."""
    if not expiries:
        return None
    first = min(expiries)
    return Window("grok", "grok:resets", "Reset dei limiti disponibili", 0.0, None, None,
                  note=f"{len(expiries)} (il primo scade il {first.astimezone(tz):%d/%m})", expires_at=first)


def product_label(product: str) -> str:
    """Nome leggibile di un prodotto di Grok; un nome nuovo resta com'è, con uno spazio prima delle maiuscole
    interne (al massimo 20 caratteri). Come grokProductLabel in GrokWebLogic.kt."""
    known = {"GrokChat": "App Grok", "GrokBuild": "Grok Build", "GrokImagine": "Imagine",
             "GrokAppBuilder": "App Builder"}
    if product in known:
        return known[product]
    clean = "".join(c for c in product if not (ord(c) < 0x20 or 0x7F <= ord(c) <= 0x9F)).strip()
    out = ""
    for i, c in enumerate(clean):
        if i > 0 and c.isupper() and clean[i - 1].islower():
            out += " "
        out += c
    return out[:20].strip()


def share_text(v: float) -> str:
    """«4%» se il valore è (quasi) intero, altrimenti con un decimale: «1,2%». Come grokShareText."""
    return f"{round_pct(v)}%" if abs(v - round_pct(v)) < 0.05 else f"{fmt_pct(v)}%"


def _json_number(v) -> float | None:
    """Solo un numero JSON vero (non stringa, non booleano), finito."""
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    try:
        f = float(v)
    except OverflowError:
        return None
    return f if math.isfinite(f) else None


def proxy_extra(data) -> tuple[bool, bool, Window | None, Window | None]:
    """(percent_missing, has_period, products, prepaid) dalla risposta dei crediti della CLI. percent_missing = la
    config c'è ma non si ricava una percentuale con le stesse regole di parse(); has_period = c'è una fine del
    periodo leggibile; products = riga «Uso per prodotto» (D4); prepaid = riga «Saldo acquistato» (D5).
    Mai eccezioni. Come grokProxyExtra in GrokWebLogic.kt."""
    config = data.get("config") if isinstance(data, dict) else None
    if not isinstance(config, dict):
        return False, False, None, None
    period = config.get("currentPeriod")
    has_period = (isinstance(period, dict) and parse_datetime(period.get("end")) is not None) \
        or parse_datetime(config.get("billingPeriodEnd")) is not None

    products = None
    total = number(config.get("creditUsagePercent"))
    items = config.get("productUsage")
    if total is not None and isinstance(items, list) and items:
        shares = []
        for e in items:
            name = e.get("product") if isinstance(e, dict) else None
            p = _json_number(e.get("usagePercent")) if isinstance(e, dict) else None
            if not isinstance(name, str) or not name.strip() or p is None or p < 0:
                shares = None
                break
            shares.append((name.strip(), p))
        if shares and abs(sum(p for _, p in shares) - total) <= 1.0:
            shown = sorted((x for x in shares if x[1] > 0), key=lambda x: -x[1])   # stabile: pari restano in ordine
            if shown:
                products = Window("grok", "grok:prodotti", "Uso per prodotto", 0.0, None, None,
                                  note=" · ".join(f"{product_label(n)} {share_text(p)}" for n, p in shown))

    prepaid = None
    wallet = config.get("prepaidBalance")
    cents = None
    if isinstance(wallet, dict):
        if "val" not in wallet:
            cents = None   # {} = nessun acquisto mai fatto: niente riga (solo un importo scritto la mostra, anche 0)
        else:
            v = wallet["val"]
            if isinstance(v, str):
                cents = int(v) if v and len(v) <= 15 and all("0" <= c <= "9" for c in v) else None
            else:
                f = _json_number(v)
                cents = int(f) if f is not None and 0 <= f <= 1e15 and f == math.floor(f) else None
    if cents is not None:
        usd = cents / 100
        prepaid = Window("grok", "grok:prepaid", "Saldo acquistato", 0.0, None, None,
                         note=money_text(usd, "USD"), amount=usd)
    return _percent(config) is None, has_period, products, prepaid


def _has_fixed32(fields, depth: int = 0) -> bool:
    """C'è un fixed32 nei campi o in un loro sottomessaggio, fino a 4 livelli sotto la config (come la scansione di
    CodexBar). Un campo a lunghezza che non si decodifica come messaggio è una stringa o dei byte: si salta."""
    for f in fields:
        if f.kind == "fixed32":
            return True
        if f.kind == "bytes" and depth < 4 and f.value:
            try:
                nested = grpcweb.pb_decode(f.value)
            except Exception:
                continue
            if _has_fixed32(nested, depth + 1):
                return True
    return False


def credits_config_percent(body: bytes, now: datetime) -> float | None:
    """Percentuale dei crediti da GetGrokCreditsConfig (ripiego, D6), o None. Si adotta solo una percentuale scritta
    nella risposta (campo 1 fixed32 della config, 0-100) o lo «zero implicito» di un periodo corrente attivo (un solo
    messaggio, nessun fixed32 nella config né nei suoi sottomessaggi, campo 8.1 = 1 o 2, 8.2.1 ≤ adesso < 8.3.1).
    Mai eccezioni. Come grokCreditsConfigPercent in GrokWebLogic.kt."""
    try:
        messages = grpc_messages(body)
        message = next((m for m in messages if m), None)
        if message is None:
            return None
        root = grpcweb.pb_decode(message)
        wrapped = next((f for f in root if f.number == 1), None)
        config = grpcweb.pb_decode(wrapped.value) if wrapped is not None and wrapped.kind == "bytes" else root
        field = next((f for f in config if f.number == 1 and f.kind == "fixed32"), None)
        if field is not None:
            v = struct.unpack("<f", struct.pack("<i", field.value))[0]
            return float(v) if math.isfinite(v) and 0 <= v <= 100 else None
        # zero implicito: proto3 non scrive lo zero, ma solo con un periodo corrente attivo
        if len(messages) != 1 or _has_fixed32(config):
            return None
        period_field = next((f for f in config if f.number == 8), None)
        if period_field is None or period_field.kind != "bytes":
            return None
        period = grpcweb.pb_decode(period_field.value)

        def first(n: int):
            return next((f for f in period if f.number == n), None)
        kind, start_f, end_f = first(1), first(2), first(3)
        if kind is None or kind.kind != "varint" or kind.value not in (1, 2):
            return None
        start = _seconds(start_f.value) if start_f is not None and start_f.kind == "bytes" else None
        end = _seconds(end_f.value) if end_f is not None and end_f.kind == "bytes" else None
        if start is None or end is None:
            return None
        t = now.timestamp()
        return 0.0 if start <= t < end else None
    except Exception:
        return None


def _post_grpc(http, url: str, headers: dict, body: bytes, timeout: float) -> tuple[int, bytes, str | None] | None:
    """POST gRPC-web a grok.com: (stato HTTP, corpo, grpc-status delle intestazioni) o None se la rete non risponde.
    Alla diagnosi solo «(binario, N byte)»; agli osservatori niente (le risposte binarie non si salvano)."""
    try:
        r = http.post(url, headers=headers, data=body, timeout=timeout)
    except Exception as e:
        base._diagnosi(url, 0, type(e).__name__)
        return None
    status = getattr(r, "status_code", 0)
    content = getattr(r, "content", b"") or b""
    base._diagnosi(url, status, f"(binario, {len(content)} byte)")
    grpc_status = None
    try:
        for k, v in dict(getattr(r, "headers", None) or {}).items():
            if str(k).strip().lower() == "grpc-status":
                grpc_status = str(v).strip()
    except Exception:
        grpc_status = None
    return status, bytes(content), grpc_status


def grok_auth_file() -> Path:
    home = os.environ.get("GROK_HOME")
    return Path(home) / "auth.json" if home else Path.home() / ".grok" / "auth.json"


def token_from_auth_file(path: Path) -> str | None:
    try:
        root = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(root, dict):
        return None
    oidc = legacy = None
    for scope, entry in root.items():
        if not isinstance(entry, dict) or not entry.get("key"):
            continue
        if scope.startswith("https://auth.x.ai::"):
            oidc = entry["key"]
        elif "/sign-in" in scope:
            legacy = entry["key"]
    return oidc or legacy


class GrokProvider(Provider):
    id = "grok"
    name = "Grok"
    credential_label = "Token della CLI di Grok"
    help = ("Se usi la CLI ufficiale di Grok su questo PC («grok login») non serve niente: leggo il suo login "
            "da solo. Altrimenti apri %USERPROFILE%\\.grok\\auth.json e incolla il valore di «key».")

    def auto_credential(self) -> str | None:
        return AUTO if token_from_auth_file(grok_auth_file()) else None

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        token = token_from_auth_file(grok_auth_file()) if credential == AUTO else credential.strip()
        if not token:
            raise AuthError("Il login della CLI di Grok non contiene un token: esegui «grok login».")
        headers = {
            "Authorization": f"Bearer {token}",
            "x-xai-token-auth": "xai-grok-cli",
            "Accept": "application/json",
        }
        try:
            _, text = request(http, URL, headers)
        except AuthError as e:
            raise AuthError("Il login di Grok è scaduto: esegui «grok login».") from e
        # mod. 53: uso per prodotto, saldo acquistato, percentuale da grok.com se manca, reset dei limiti
        data = parse_json(text)
        now = datetime.now(timezone.utc)
        percent_missing, has_period, products, prepaid = proxy_extra(data)
        web = self._web_percent(http, token, now) if percent_missing and has_period else None
        if percent_missing and web is None and prepaid is not None:
            credits = []                  # solo saldo: va bene
        else:
            credits = parse(data, web)    # senza niente: errore di sempre
        return credits + [w for w in (products, prepaid, self._remaining_resets(http, token, now)) if w is not None]

    @staticmethod
    def _web_percent(http, token: str, now: datetime) -> float | None:
        """Ripiego (D6): percentuale da GetGrokCreditsConfig, 6 s. Best-effort: un errore dà None, mai «accesso
        scaduto» (lo decide solo la risposta della CLI)."""
        r = _post_grpc(http, CREDITS_CONFIG_URL, web_headers(token), CREDITS_CONFIG_BODY, 6)
        if r is None or r[0] != 200 or (r[2] is not None and r[2] != "0"):
            return None
        return credits_config_percent(r[1], now)

    @staticmethod
    def _remaining_resets(http, token: str, now: datetime) -> Window | None:
        """Reset dei limiti disponibili (D3) da GetRemainingResets, in sola lettura (RedeemReset non si chiama mai),
        5 s. Best-effort: un errore toglie solo questa riga."""
        r = _post_grpc(http, RESETS_URL, web_headers(token), RESETS_BODY, 5)
        if r is None or r[0] != 200 or (r[2] is not None and r[2] != "0"):
            return None
        try:
            return resets_window(reset_expiries(r[1], now))
        except Exception:
            return None
