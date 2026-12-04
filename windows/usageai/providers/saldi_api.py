"""Saldi prepagati delle API (mod. 47): Moonshot, xAI, DeepInfra e fal. Come SaldiApiLogic.kt in Android.

Una riga informativa «Saldo» per servizio, come DeepSeek: chiave «<id>:balance», testo in Window.note e il numero
disponibile in Window.amount (così vale la soglia «Saldo prepagato basso», nella valuta del saldo). Una sola
chiamata per servizio (D22). API documentate; nomi dei campi e passi dai plugin e dalla documentazione di
CodexBar (Sources/CodexBarCore/Resources/Plugins/{moonshot.ts,xai.js,deepinfra.js,fal.js}, docs/*.md; MIT), senza
codice copiato:

- Moonshot: GET api.moonshot.ai/v1/users/me/balance (Cina: api.moonshot.cn, con «cn:» davanti alla chiave),
  Bearer; {code: 0, scode, status: true, data: {available_balance, voucher_balance, cash_balance}}; valuta USD
  (.ai) o CNY (.cn); cash_balance negativo = debito.
- xAI: chiave di gestione (non quella delle API) e team ID; GET management-api.x.ai/v1/billing/teams/<team>/
  prepaid/balance, Bearer; total.val è una stringa di centesimi con il segno invertito (10 $ = «-1000»).
- DeepInfra: GET api.deepinfra.com/payment/checklist?compute_owed=true, Bearer; stripe_balance (negativo =
  credito) + recent; disponibile = max(0, −(stripe_balance + recent)), positivo = da pagare; suspended e
  suspend_reason facoltativi.
- fal: GET api.fal.ai/v1/account/billing?expand=credits, «Authorization: Key <chiave>»; credits.current_balance
  (numero o stringa numerica) in credits.currency (3 lettere, altrimenti USD); 403 = alla chiave manca il permesso
  billing:usage:read; 200 senza credits = saldo non disponibile (errore, mai 0).

Le risposte d'esempio in fixtures/{moonshot,xai,deepinfra,fal}/ sono costruite sulla forma dei plugin: da
confermare con una registrazione vera.
"""
from __future__ import annotations

import math
import re
from urllib.parse import quote

from ..core import PROVIDER_NAMES, Window
from ..saldi import money_text
from .base import ApiError, AuthError, Provider, parse_json, request

MOONSHOT_PATH = "/v1/users/me/balance"
XAI_URL = "https://management-api.x.ai/v1/billing/teams/{team}/prepaid/balance"
DEEPINFRA_URL = "https://api.deepinfra.com/payment/checklist?compute_owed=true"
FAL_URL = "https://api.fal.ai/v1/account/billing?expand=credits"

_CENTESIMI = re.compile(r"^-?\d+(\.\d+)?$")
_NUMERO_TESTO = re.compile(r"^\s*-?\d+(?:\.\d+)?\s*$")
_VALUTA = re.compile(r"^[A-Z]{3}$")


def _nome(pid: str) -> str:
    return PROVIDER_NAMES.get(pid, pid)


def _cambiata(pid: str) -> ApiError:
    return ApiError(f"Risposta di {_nome(pid)} cambiata.")


def _finito(v) -> float | None:
    """Solo numeri JSON veri (niente stringhe né booleani), finiti."""
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    try:
        f = float(v)
    except OverflowError:
        return None
    return f if math.isfinite(f) else None


def _riga(pid: str, note: str, amount: float) -> Window:
    return Window(pid, f"{pid}:balance", "Saldo", 0.0, None, None, note=note, amount=amount)


def _ricarica(testo: str, disponibile: float) -> str:
    return f"{testo}: ricarica il credito" if disponibile <= 0 else testo


# ---------- Moonshot ----------

def moonshot_target(credential: str) -> tuple[str, str]:
    """(url completo, chiave). «cn:» davanti alla chiave: api.moonshot.cn (come z.ai)."""
    c = credential.strip()
    if c.lower().startswith("cn:"):
        return "https://api.moonshot.cn" + MOONSHOT_PATH, c[3:].strip()
    return "https://api.moonshot.ai" + MOONSHOT_PATH, c


def moonshot_currency(url: str) -> str:
    return "CNY" if "api.moonshot.cn" in url else "USD"


def moonshot_balance(data, currency: str) -> Window:
    if not isinstance(data, dict) or not isinstance(data.get("data"), dict):
        raise _cambiata("moonshot")
    code, status = data.get("code"), data.get("status")
    if isinstance(code, bool) or not isinstance(code, int) or not isinstance(status, bool):
        raise _cambiata("moonshot")
    d = data["data"]
    disp, cash, buoni = (_finito(d.get(k)) for k in ("available_balance", "cash_balance", "voucher_balance"))
    if disp is None or cash is None or buoni is None:
        raise _cambiata("moonshot")
    if code != 0 or not status:
        raise ApiError(f"{_nome('moonshot')} non ha dato il saldo questa volta.")
    note = _ricarica(money_text(disp, currency), disp)
    if cash < 0:
        note += f" · debito {money_text(-cash, currency)}"
    elif buoni > 0:
        note += f" (contanti {money_text(cash, currency)} · buoni {money_text(buoni, currency)})"
    return _riga("moonshot", note, disp)


# ---------- xAI ----------

_SEPARATORI_XAI = re.compile("[ \t\r\n\f\u000b\u00a0]+")   # spazio, a capo, tabulazioni, NBSP


def xai_parts(credential: str) -> tuple[str, str] | None:
    """«<team ID> <chiave di gestione>» (spazio o a capo) → (team, chiave); None se la forma è sbagliata o se il
    team contiene «/» (o è «.» o «..»)."""
    # rev. 6, S10: gli stessi separatori di xaiParts su Android (split() di Python ne accetta molti di più)
    parti = [x for x in _SEPARATORI_XAI.split(credential.strip()) if x]
    if len(parti) != 2:
        return None
    team, chiave = parti
    if "/" in team or team in (".", ".."):
        return None
    return team, chiave


def xai_balance(data) -> Window:
    total = data.get("total") if isinstance(data, dict) else None
    val = total.get("val") if isinstance(total, dict) else None
    if not isinstance(val, str) or not _CENTESIMI.match(val.strip()):
        raise _cambiata("xai")
    saldo = -float(val.strip()) / 100.0
    if not math.isfinite(saldo):   # centinaia di cifre: float diventa infinito
        raise _cambiata("xai")
    saldo = 0.0 if saldo == 0 else saldo   # niente «-0,00 $»
    return _riga("xai", _ricarica(money_text(saldo, "USD"), saldo), saldo)


# ---------- DeepInfra ----------

def deepinfra_balance(data) -> Window:
    if not isinstance(data, dict):
        raise _cambiata("deepinfra")
    stripe, recent = _finito(data.get("stripe_balance")), _finito(data.get("recent"))
    if stripe is None or recent is None:
        raise _cambiata("deepinfra")
    totale = stripe + max(0.0, recent)
    disponibile = max(0.0, -totale)
    note = money_text(disponibile, "USD")
    if totale > 0:
        note += f" · {money_text(totale, 'USD')} da pagare"
    elif disponibile <= 0:
        note += ": ricarica il credito"
    if data.get("suspended") is True:
        motivo = data.get("suspend_reason")
        motivo = motivo.strip() if isinstance(motivo, str) else ""
        note += f" · sospeso: {motivo}" if motivo else " · sospeso"
    return _riga("deepinfra", note, disponibile)


# ---------- fal ----------

def fal_balance(data) -> Window:
    if not isinstance(data, dict):
        raise _cambiata("fal")
    credits = data.get("credits")
    if not isinstance(credits, dict):
        raise ApiError(f"{_nome('fal')} non ha dato il saldo questa volta.")
    raw = credits.get("current_balance")
    saldo = None
    if isinstance(raw, str) and _NUMERO_TESTO.match(raw):
        saldo = float(raw)
    elif not isinstance(raw, str):
        saldo = _finito(raw)
    if saldo is None or not math.isfinite(saldo):   # una stringa di centinaia di cifre diventa infinito
        raise _cambiata("fal")
    cur = credits.get("currency")
    valuta = cur if isinstance(cur, str) and _VALUTA.match(cur) else "USD"
    return _riga("fal", _ricarica(money_text(saldo, valuta), saldo), saldo)


# ---------- servizi ----------

class _SaldoProvider(Provider):
    def _get(self, http, url: str, headers: dict, auth_codes=(401, 403)) -> str:
        try:
            _, text = request(http, url, {**headers, "Accept": "application/json"}, auth_codes=auth_codes)
        except AuthError as e:
            raise AuthError(f"La chiave di {self.name} non è valida.") from e
        return text


class MoonshotProvider(_SaldoProvider):
    id = "moonshot"
    name = "Moonshot (API)"
    credential_label = "Chiave API di Moonshot (piattaforma API)"
    help = ("Crea una chiave API su platform.moonshot.ai (Console → API keys) e incollala. Per la piattaforma cinese "
            "scrivi «cn:» prima della chiave. È diversa dalla chiave di Kimi Code.")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        url, key = moonshot_target(credential)
        text = self._get(http, url, {"Authorization": f"Bearer {key}"})
        return [moonshot_balance(parse_json(text), moonshot_currency(url))]


class XaiProvider(_SaldoProvider):
    id = "xai"
    name = "xAI (API)"
    credential_label = "Team ID e chiave di gestione di xAI"
    help = ("Su console.x.ai → Settings → Management Keys crea una chiave di gestione con la lettura della "
            "fatturazione. Incolla il team ID, uno spazio e la chiave. Le chiavi delle API normali non funzionano.")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        parts = xai_parts(credential)
        if parts is None:
            raise ApiError("xAI: scrivi il team ID, uno spazio e la chiave di gestione.")
        team, key = parts
        try:
            text = self._get(http, XAI_URL.format(team=quote(team, safe="")), {"Authorization": f"Bearer {key}"})
        except ApiError as e:
            if e.status == 404:
                raise ApiError("xAI non trova questo team: controlla il team ID.", 404, e.body) from e
            raise
        return [xai_balance(parse_json(text))]


class DeepInfraProvider(_SaldoProvider):
    id = "deepinfra"
    name = "DeepInfra"
    credential_label = "Chiave API di DeepInfra"
    help = "Crea una chiave API su deepinfra.com/dash e incollala."

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        text = self._get(http, DEEPINFRA_URL, {"Authorization": f"Bearer {credential.strip()}"})
        return [deepinfra_balance(parse_json(text))]


class FalProvider(_SaldoProvider):
    id = "fal"
    name = "fal"
    credential_label = "Chiave API di fal"
    help = ("Su fal.ai/dashboard/keys crea una chiave con il permesso di lettura della fatturazione (preset BILLING o "
            "READONLY) e incollala.")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        try:
            text = self._get(http, FAL_URL, {"Authorization": f"Key {credential.strip()}"}, auth_codes=(401,))
        except ApiError as e:
            if e.status == 403:
                raise ApiError("fal: alla chiave manca il permesso di lettura della fatturazione.", 403, e.body) from e
            raise
        return [fal_balance(parse_json(text))]
