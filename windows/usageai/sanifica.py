"""Pulizia delle risposte dei servizi: toglie token, cookie, email e identificativi.

Usata dall'app (salvataggio automatico delle risposte nuove, registra.py) e dallo script
tools/sanifica_registrazione.py (registrazioni di Proxelar). Solo libreria standard.
"""
from __future__ import annotations

import re

# (servizio, nome della fixture, espressione sull'URL)
SERVIZI: list[tuple[str, str, re.Pattern]] = [
    ("claude", "usage", re.compile(r"claude\.ai/api/organizations/[^/]+/usage")),
    ("claude", "organizations", re.compile(r"claude\.ai/api/organizations/?(\?|$)")),
    ("codex", "wham-usage", re.compile(r"chatgpt\.com/backend-api/wham/usage")),
    ("codex", "wham-reset-credits", re.compile(r"chatgpt\.com/backend-api/wham/rate-limit-reset-credits")),
    # mod. 45 parte A: pagina Analytics di Codex (indirizzi dalla descrizione di SessionSense, campi non verificati)
    ("codex", "analytics-token-breakdown", re.compile(r"chatgpt\.com/backend-api/wham/analytics/daily-token-usage-breakdown")),
    ("codex", "analytics-usage-counts", re.compile(r"chatgpt\.com/backend-api/wham/analytics/daily-workspace-usage-counts")),
    ("copilot", "copilot-internal-user", re.compile(r"api\.github\.com/copilot_internal/user")),
    ("opencode", "go-usage", re.compile(r"opencode\.ai/zen/go/v1/usage")),
    ("opencode", "console-go-status", re.compile(r"opencode\.ai/console/api/go/status")),
    ("opencode", "console-billing", re.compile(r"opencode\.ai/console/api/billing/status")),
    ("amp", "balance-info", re.compile(r"ampcode\.com/api/internal\?userDisplayBalanceInfo")),
    ("perplexity", "billing-credits", re.compile(r"perplexity\.ai/rest/billing/credits(\?|$)")),
    ("perplexity", "billing-credits-balance", re.compile(r"perplexity\.ai/rest/billing/credits/balance")),
    ("perplexity", "billing-quota", re.compile(r"perplexity\.ai/rest/billing/quota")),
    ("grok", "cli-billing", re.compile(r"cli-chat-proxy\.grok\.com/v1/billing")),
    ("grok", "GetRateLimits", re.compile(r"grok\.com/.*RateLimits/GetRateLimits")),
    ("grok", "GetRemainingResets", re.compile(r"grok\.com/.*GetRemainingResets")),
    ("grok", "GetGrokCreditsConfig", re.compile(r"grok\.com/.*GetGrokCreditsConfig")),
    ("cursor", "usage-summary", re.compile(r"cursor\.com/api/usage-summary")),
    ("gemini", "usage", re.compile(r"gemini\.google\.com/.*executeQuery")),
    ("kimi", "usages", re.compile(r"api\.kimi\.com/coding/v1/usages")),
    ("zai", "quota-limit", re.compile(r"(api\.z\.ai|open\.bigmodel\.cn)/api/monitor/usage/quota/limit")),
    ("deepseek", "user-balance", re.compile(r"api\.deepseek\.com/user/balance")),
    ("moonshot", "balance", re.compile(r"api\.moonshot\.(ai|cn)/v1/users/me/balance")),   # mod. 47
    ("xai", "prepaid-balance", re.compile(r"management-api\.x\.ai/v1/billing/teams/[^/]+/prepaid/balance")),
    ("deepinfra", "checklist", re.compile(r"api\.deepinfra\.com/payment/checklist")),
    ("fal", "billing", re.compile(r"api\.fal\.ai/v1/account/billing")),
    # mod. 10: solo le quote; loadCodeAssist no (contiene l'id del progetto)
    ("geminicli", "retrieveUserQuota", re.compile(r"cloudcode-pa\.googleapis\.com/v1internal:retrieveUserQuota")),
    ("antigravity", "quota-summary", re.compile(r"127\.0\.0\.1:\d+/exa\.language_server_pb\.LanguageServerService/RetrieveUserQuotaSummary")),
    ("openrouter", "key", re.compile(r"openrouter\.ai/api/v1/key")),
    ("openrouter", "credits", re.compile(r"openrouter\.ai/api/v1/credits")),
]

# Chiavi il cui valore testuale va sempre tolto (confronto sul nome in minuscolo, per sottostringa).
CHIAVI_SEGRETE = ("token", "cookie", "secret", "password", "authorization", "api_key", "apikey",
                  "session_key", "sessionkey", "email", "phone", "refresh", "jwt", "signature")
# Chiavi con identificativi personali: il valore resta ma diventa un segnaposto stabile.
CHIAVI_ID = ("uuid", "user_id", "userid", "account_id", "accountid", "org_id", "organization_id",
             "workspace_id", "customer_id", "customerid", "subscription_id", "stripe", "name", "login", "avatar")

RE_EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
RE_JWT = re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*")
RE_CHIAVE = re.compile(r"\b(sk-ant-[A-Za-z0-9_-]+|sk-or-[A-Za-z0-9_-]+|sk-[A-Za-z0-9]{20,}|"
                       r"gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xai-[A-Za-z0-9]{20,})")
RE_UUID = re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b", re.I)

# Nomi lasciati come sono anche se la chiave contiene «name» (sono etichette, non persone).
NOMI_TECNICI = ("limit_name", "limitname", "display_name", "model", "plan", "pool", "type", "kind",
                "metered_feature", "scope")


def _segnaposto(valore: str, tabella: dict[str, str], prefisso: str) -> str:
    if valore not in tabella:
        tabella[valore] = f"{prefisso}-{len(tabella) + 1}"
    return tabella[valore]


def _uuid_finto(valore: str, tabella: dict[str, str]) -> str:
    """Stesso UUID vero → stesso UUID finto, così i riferimenti tra risposte restano coerenti."""
    if valore not in tabella:
        tabella[valore] = f"00000000-0000-4000-8000-{len(tabella) + 1:012d}"
    return tabella[valore]


def _numero_finto(valore, tabella: dict):
    """Rev. 6 (D13): stesso numero vero → stesso numero finto (900001, 900002…), dello stesso tipo."""
    chiave = f"#{valore}"
    if chiave not in tabella:
        tabella[chiave] = 900000 + sum(1 for k in tabella if k.startswith("#")) + 1
    return type(valore)(tabella[chiave])


CHIAVI_TELEFONO = ("phone", "telefono")


def pulisci_testo(s: str, ids: dict[str, str]) -> str:
    s = RE_JWT.sub("<rimosso>", s)
    s = RE_CHIAVE.sub("<rimosso>", s)
    s = RE_EMAIL.sub("utente@example.com", s)
    s = RE_UUID.sub(lambda m: _uuid_finto(m.group(0).lower(), ids), s)
    return s


def pulisci(obj, ids: dict[str, str], chiave: str = ""):
    """Copia di obj senza segreti. Numeri e booleani restano (sono i dati che servono ai test), tranne i numeri
    sotto chiavi di identificativi (numero finto stabile) e di telefono (rev. 6, D13)."""
    low = chiave.lower()
    if isinstance(obj, dict):
        return {k: pulisci(v, ids, k) for k, v in obj.items()}
    if isinstance(obj, list):
        return [pulisci(v, ids, chiave) for v in obj]
    if isinstance(obj, str):
        if any(k in low for k in CHIAVI_SEGRETE + CHIAVI_TELEFONO):
            return "<rimosso>"
        tecnico = any(t in low for t in NOMI_TECNICI)
        if not tecnico and any(k in low for k in CHIAVI_ID):
            return _segnaposto(obj, ids, "id")
        return pulisci_testo(obj, ids)
    if isinstance(obj, (int, float)) and not isinstance(obj, bool):
        if any(k in low for k in CHIAVI_TELEFONO):
            return "<rimosso>"
        if not any(t in low for t in NOMI_TECNICI) and any(k in low for k in CHIAVI_ID):
            return _numero_finto(obj, ids)
    return obj


# Amp (balance-info): il testo libero dice chi ha fatto l'accesso («Signed in as email (organizzazione)») e i nomi
# dei workspace («Workspace <nome>: …», anche in grassetto «**Workspace <nome>:**»).
_AMP_ACCESSO = re.compile(r"^([ \t]*(?:\*\*)?[ \t]*Signed in as)\b[^\r\n]*", re.I | re.M)
_AMP_WORKSPACE = re.compile(r"^([ \t]*(?:\*\*)?[ \t]*Workspace[ \t]+)([^\r\n]+?)([ \t]*:)", re.I | re.M)


def _pulisci_amp(obj, ids: dict[str, str]):
    if isinstance(obj, dict):
        return {k: _pulisci_amp(v, ids) for k, v in obj.items()}
    if isinstance(obj, list):
        return [_pulisci_amp(v, ids) for v in obj]
    if isinstance(obj, str):
        s = _AMP_ACCESSO.sub(lambda m: m.group(1) + " utente@example.com", obj)
        return _AMP_WORKSPACE.sub(lambda m: m.group(1) + _segnaposto("ws:" + m.group(2).strip(), ids, "workspace")
                                  + m.group(3), s)
    return obj


# Pulizie in più per una risposta precisa (servizio, nome della fixture), dopo quella generale.
PULITORI = {("amp", "balance-info"): _pulisci_amp}


def pulisci_risposta(servizio: str, nome: str, obj, ids: dict[str, str]):
    """pulisci() più l'eventuale pulitore della risposta (PULITORI)."""
    pulito = pulisci(obj, ids)
    extra = PULITORI.get((servizio, nome))
    return extra(pulito, ids) if extra else pulito


def servizio_di(url: str) -> tuple[str, str] | None:
    for servizio, nome, rx in SERVIZI:
        if rx.search(url):
            return servizio, nome
    return None




def forma(obj, prefisso: str = "", profondita: int = 6) -> set[str]:
    """Insieme dei percorsi dei campi (es. «limits[].scope.model.display_name»), senza i valori.

    Le chiavi che sembrano identificativi o date (uuid, numeri lunghi) sono raggruppate, così una
    risposta con un id diverso non conta come «campo nuovo».
    """
    out: set[str] = set()
    if profondita <= 0:
        return out
    if isinstance(obj, dict):
        for k, v in obj.items():
            nome = "<id>" if RE_UUID.fullmatch(str(k)) or str(k).isdigit() else str(k)
            p = f"{prefisso}.{nome}" if prefisso else nome
            out.add(p)
            out |= forma(v, p, profondita - 1)
    elif isinstance(obj, list):
        for v in obj[:50]:
            out |= forma(v, f"{prefisso}[]", profondita - 1)
    return out


# ---------- mod. 45: persone nelle risposte di Codex Analytics ----------

# Le risposte della pagina Analytics di Codex («analytics-*») possono avere una riga per ogni persona del workspace:
# lì nomi, nomi visibili ed email diventano segnaposto stabili («persona-1»), anche display_name, che altrove è
# un'etichetta tecnica e resta. I nomi vanno comunque controllati a mano (docs/registrare-risposte.md).
FIXTURE_CON_PERSONE = "analytics-"
CHIAVI_PERSONA = ("name", "email", "login", "username", "handle", "avatar", "picture", "phone", "author", "owner")


def pulisci_persone(nome: str, obj, ids: dict[str, str] | None = None, chiave: str = ""):
    """Per le fixture «analytics-*» (nome della fixture da servizio_di): copia di obj con i valori testuali delle chiavi
    che contengono name, display_name, user_display_name, email e simili sostituiti da «persona-N» (stesso valore,
    stesso segnaposto). Le altre fixture restano come sono. Da chiamare prima di pulisci()."""
    if not nome.startswith(FIXTURE_CON_PERSONE):
        return obj
    ids = {} if ids is None else ids
    if isinstance(obj, dict):
        return {k: pulisci_persone(nome, v, ids, k) for k, v in obj.items()}
    if isinstance(obj, list):
        return [pulisci_persone(nome, v, ids, chiave) for v in obj]
    if isinstance(obj, str) and any(k in chiave.lower() for k in CHIAVI_PERSONA):
        return _segnaposto("persona:" + obj, ids, "persona")
    return obj
