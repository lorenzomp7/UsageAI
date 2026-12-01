"""Account in più per lo stesso servizio (mod. 20 e 60, D13 e D14). Come ContiLogic.kt e Conti.kt su Android.

- Un account in più ha il numero 2 o 3 (MAX_ACCOUNTS compreso il principale) e l'id «servizio:@n», es. «claude:@2».
  È la chiave della sua credenziale nella Gestione credenziali di Windows («cred:claude:@2»), del suo errore, della
  sua cache e del suo stato. Nome e numero stanno in chiaro in config.json (Settings.accounts): non sono segreti.
- Le sue finestre hanno provider = servizio («claude») e chiave «claude:@2:five_hour», etichetta «Lavoro · …».
- L'account principale non cambia.
"""
from __future__ import annotations

from dataclasses import replace

from .core import PROVIDER_NAMES
from .providers.base import AuthError, Provider

MAX_ACCOUNTS = 3   # compreso il principale (mod. 60)
# Servizi letti solo dal login del PC (nessuna credenziale da incollare): un account in più vedrebbe gli stessi dati.
SENZA_ACCOUNT = frozenset({"geminicli", "antigravity"})
FORBIDDEN = ":;,="


def account_id(service: str, n: int) -> str:
    return f"{service}:@{n}"


def is_account_id(pid: str) -> bool:
    """Vero per «servizio:@n» con n da 2 a MAX_ACCOUNTS e un servizio senza «:»."""
    if not isinstance(pid, str):
        return False
    i = pid.find(":@")
    if i <= 0:
        return False
    base, num = pid[:i], pid[i + 2:]
    return ":" not in base and num.isdigit() and str(int(num)) == num and 2 <= int(num) <= MAX_ACCOUNTS


def account_base(pid: str) -> str:
    """«claude:@2» → «claude»; un id di servizio resta com'è."""
    return pid.split(":@", 1)[0] if is_account_id(pid) else pid


def account_window_key(key: str, n: int) -> str:
    """«claude:five_hour» → «claude:@2:five_hour» (una chiave senza «:» diventa «chiave:@2»)."""
    if ":" not in key:
        return f"{key}:@{n}"
    service, rest = key.split(":", 1)
    return f"{service}:@{n}:{rest}"


def account_windows(ws: list, acc: dict) -> list:
    """Finestre lette per un account: chiave dell'account ed etichetta con il nome davanti; il servizio resta."""
    return [replace(w, provider=acc["service"], key=account_window_key(w.key, acc["n"]),
                    label=f"{acc['name']} · {w.label}") for w in ws]


def window_owner(w) -> str:
    """Di chi è una finestra: «claude:@2» per le chiavi di un account, altrimenti il servizio."""
    prefix = w.provider + ":@"
    if not w.key.startswith(prefix):
        return w.provider
    num = w.key[len(prefix):].split(":", 1)[0]
    if not num.isdigit():
        return w.provider
    candidate = account_id(w.provider, int(num))
    return candidate if is_account_id(candidate) and w.key.startswith(candidate + ":") else w.provider


def owns_window(pid: str, w) -> bool:
    return window_owner(w) == pid


def valid_name(name) -> bool:
    """Nome dell'account: da 1 a 20 caratteri (senza spazi ai lati), senza «:» «;» «,» «=» e senza a capo."""
    return (isinstance(name, str) and name == name.strip() and 1 <= len(name) <= 20
            and not any(c in FORBIDDEN or ord(c) < 32 or ord(c) == 127 for c in name))


def parse_accounts(raw) -> list[dict]:
    """Voci di config.json valide (D14): servizio conosciuto, n da 2 a MAX_ACCOUNTS, nome valido; niente doppioni
    (stesso numero, o stesso nome nello stesso servizio): vince la prima. Le altre si scartano."""
    out: list[dict] = []
    if not isinstance(raw, list):
        return out
    for x in raw:
        if not isinstance(x, dict):
            continue
        service, n, name = x.get("service"), x.get("n"), x.get("name")
        if service not in PROVIDER_NAMES or service in SENZA_ACCOUNT or isinstance(n, bool) or not isinstance(n, int):
            continue
        if not 2 <= n <= MAX_ACCOUNTS or not valid_name(name):
            continue
        if any(a["service"] == service and (a["n"] == n or a["name"].lower() == name.lower()) for a in out):
            continue
        out.append({"service": service, "n": n, "name": name})
    return out


def next_account_number(accounts: list[dict], service: str) -> int | None:
    """Primo numero libero per un account in più di service, o None se ci sono già MAX_ACCOUNTS account."""
    if service in SENZA_ACCOUNT:
        return None
    used = {a["n"] for a in accounts if a.get("service") == service}
    return next((n for n in range(2, MAX_ACCOUNTS + 1) if n not in used), None)


class AccountProvider(Provider):
    """Un account in più visto come un servizio: id «claude:@2», nome «Claude · Lavoro». La cache è già per id."""

    def __init__(self, base: Provider, acc: dict):
        self.base = base
        self.acc = dict(acc)
        self.id = account_id(acc["service"], acc["n"])
        self.name = f"{base.name} · {acc['name']}"
        self.credential_label = base.credential_label
        self.help = f"{base.help} (account «{acc['name']}»)"

    def auto_credential(self) -> str | None:
        # Il login trovato sul PC (CLI) è quello del principale: un account in più ha sempre la sua credenziale.
        return None

    def fetch(self, credential: str, http, cache: dict) -> list:
        if credential.strip().lower().startswith("auto:"):
            raise AuthError("Per un account in più incolla la sua credenziale.")
        return account_windows(self.base.fetch(credential, http, cache), self.acc)


def con_account(providers: list, settings) -> list:
    """I servizi con, subito dopo ognuno, i suoi account in più (Settings.accounts). Come su Android, un servizio
    spento ferma anche i suoi account (restano nella scheda «Account», con la credenziale)."""
    accounts = parse_accounts(getattr(settings, "accounts", []))
    spenti = set(getattr(settings, "disabled_providers", []) or [])
    out = []
    for p in providers:
        out.append(p)
        if p.id not in spenti:
            out.extend(AccountProvider(p, a) for a in accounts if a["service"] == p.id)
    return out


def applica_scheda(accounts: list[dict], togli: set[str], service: str | None, name: str,
                   credential: str) -> tuple[list[dict], dict]:
    """Scheda «Account» delle Impostazioni: toglie gli id in togli e, se c'è un nome, aggiunge un account a service.
    Restituisce (account nuovi, credenziali da salvare: id → valore, None = da cancellare).
    ValueError con un messaggio per l'utente se i dati non vanno."""
    nuovi = [dict(a) for a in parse_accounts(accounts) if account_id(a["service"], a["n"]) not in togli]
    creds: dict = {pid: None for pid in togli if is_account_id(pid)}
    name = (name or "").strip()
    credential = (credential or "").strip()
    if not name and not credential:
        return nuovi, creds
    if not service or service not in PROVIDER_NAMES:
        raise ValueError("Scegli il servizio dell'account da aggiungere.")
    if not valid_name(name):
        raise ValueError("Nome dell'account: da 1 a 20 caratteri, senza : ; , =")
    if any(a["service"] == service and a["name"].lower() == name.lower() for a in nuovi):
        raise ValueError(f"C'è già un account «{name}» per {PROVIDER_NAMES[service]}.")
    n = next_account_number(nuovi, service)
    if n is None:
        raise ValueError(f"Al massimo {MAX_ACCOUNTS} account per servizio (compreso il principale).")
    if not credential:
        raise ValueError("Credenziale dell'account: incollala per aggiungerlo.")
    nuovi.append({"service": service, "n": n, "name": name})
    creds[account_id(service, n)] = credential
    return nuovi, creds


def is_account_key(key: str, pid: str) -> bool:
    """Vero se key (finestra, stato, avviso, misura dello storico) è dell'account in più pid: «claude:@2» o
    «claude:@2:…». Per un id di servizio sempre falso: togliere un account non tocca mai il principale."""
    return is_account_id(pid) and (key == pid or key.startswith(pid + ":"))


def senza_account(mapping: dict, pid: str) -> dict:
    """mapping senza le chiavi dell'account in più pid (stato, errori): un numero riusato riparte da zero."""
    return {k: v for k, v in mapping.items() if not is_account_key(k, pid)}


def account_cambiati(vecchi, nuovi) -> set[str]:
    """Id degli account tolti, aggiunti o rinominati fra due elenchi di Settings.accounts: i loro dati (stato,
    storico, avvisi in coda) vanno dimenticati, così un account nuovo con il numero di uno tolto non li eredita.
    Limite: tolto e riaggiunto con lo stesso nome nello stesso «Salva» resta lo stesso account."""
    a = {(account_id(x["service"], x["n"]), x["name"]) for x in parse_accounts(vecchi)}
    b = {(account_id(x["service"], x["n"]), x["name"]) for x in parse_accounts(nuovi)}
    return {pid for pid, _ in a ^ b}
