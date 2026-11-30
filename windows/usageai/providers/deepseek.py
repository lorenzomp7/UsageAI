"""DeepSeek: saldo prepagato con la chiave API (mod. 14 del Piano).

API ufficiale e documentata (api-docs.deepseek.com, «Get User Balance»): GET api.deepseek.com/user/balance
→ is_available e balance_infos[] con currency (CNY o USD), total_balance, granted_balance e
topped_up_balance (stringhe). Come CodexBar: con più valute si sceglie USD; ricaricato e omaggio restano
separati; con is_available = false e saldo maggiore di zero il saldo «non è utilizzabile per le API».
Una sola riga informativa «Saldo», con il numero in Window.amount per la soglia del saldo basso.
Come Parsers.deepseek in Android.
"""
from __future__ import annotations

from ..core import Window
from ..saldi import money_text
from .base import ApiError, AuthError, Provider, number, parse_json, request

URL = "https://api.deepseek.com/user/balance"


def parse(data) -> list[Window]:
    infos = data.get("balance_infos") if isinstance(data, dict) else None
    if not isinstance(infos, list):
        raise ApiError("Risposta di DeepSeek cambiata.")
    balances = []   # (valuta, totale, ricaricato, omaggio)
    for o in infos:
        if not isinstance(o, dict):
            continue
        currency = str(o.get("currency") or "").strip().upper()
        if not currency:
            continue
        topped, granted = number(o.get("topped_up_balance")), number(o.get("granted_balance"))
        total = number(o.get("total_balance"))
        if total is None:
            if topped is None and granted is None:
                continue
            total = (topped or 0.0) + (granted or 0.0)
        balances.append((currency, total, topped, granted))
    if not balances:
        raise ApiError("DeepSeek non riporta un saldo per questa chiave.")
    currency, total, topped, granted = next((b for b in balances if b[0] == "USD"), balances[0])
    if total <= 0:
        note = f"{money_text(total, currency)}: ricarica il credito"
    else:
        note = money_text(total, currency)
        if granted is not None and granted > 0:
            t = topped if topped is not None else total - granted
            note += f" (ricaricati {money_text(t, currency)} · omaggio {money_text(granted, currency)})"
        if data.get("is_available") is False:
            note += " · non utilizzabile per le API"
    return [Window("deepseek", "deepseek:balance", "Saldo", 0.0, None, None, note=note, amount=total)]


class DeepSeekProvider(Provider):
    id = "deepseek"
    name = "DeepSeek"
    credential_label = "Chiave API di DeepSeek"
    help = ("Crea una chiave su platform.deepseek.com → API keys (inizia con «sk-») e incollala qui. "
            "UsageAI legge solo il saldo prepagato.")

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        headers = {"Authorization": f"Bearer {credential.strip()}", "Accept": "application/json"}
        try:
            _, text = request(http, URL, headers)
        except AuthError as e:
            raise AuthError("La chiave di DeepSeek non è valida.") from e
        return parse(parse_json(text))
