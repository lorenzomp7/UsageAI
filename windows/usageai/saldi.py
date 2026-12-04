"""Saldi prepagati (mod. 14), crediti in scadenza (mod. 52) e Copilot oltre i compresi (mod. 50): logica pura.

È la stessa dell'app Android: SaldiLogic.kt (stessi nomi in snake_case).
"""
from __future__ import annotations

import math
from datetime import datetime, timedelta
from decimal import ROUND_HALF_UP, Context, Decimal

from .core import PROVIDER_NAMES, Alert, Window


def money_text(v: float, currency: str) -> str:
    """«4,20 $» per USD, altrimenti la sigla della valuta: «30,00 CNY».

    Rev. 6, S6: centesimi arrotondati mezzo per eccesso sul numero decimale (la forma breve del float, come
    BigDecimal in moneyText su Android): 0,125 → 0,13; 1,005 → 1,01; −0,125 → −0,13; mai «-0,00»."""
    if math.isfinite(v):
        # precisione per tutte le cifre di un double (fino a ~1,8e308): quella predefinita (28) lancia sui grandi
        d = Decimal(repr(float(v))).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP, context=Context(prec=330))
        n = f"{abs(d) if d == 0 else d:.2f}".replace(".", ",")
    else:
        n = f"{v:.2f}".replace(".", ",")
    c = (currency or "").strip().upper()
    return f"{n} $" if c in ("USD", "") else f"{n} {c}"


def is_low_balance(w: Window, threshold: float) -> bool:
    """Saldo sotto la soglia (nella valuta del saldo): nel menu la riga ha «⚠»."""
    return w.amount is not None and w.amount < threshold


def in_text(target: datetime, now: datetime) -> str:
    """Tempo che manca a target: «tra 2 g 5 h», «tra 5 h 10 min», «tra 10 min» (minuti per difetto)."""
    minutes = max(0, int((target - now).total_seconds() // 60))
    d, h, m = minutes // 1440, minutes % 1440 // 60, minutes % 60
    if d > 0:
        return f"tra {d} g {h} h" if h > 0 else f"tra {d} g"
    if h > 0:
        return f"tra {h} h {m} min" if m > 0 else f"tra {h} h"
    return f"tra {m} min"


# Mod. 52: l'avviso dei crediti in scadenza arriva quando mancano al massimo 72 ore (3 giorni).
EXPIRY_ALERT_HOURS = 72


def expiry_alert(w: Window, now: datetime, notified: set[str]) -> Alert | None:
    """Avviso per una riga informativa con una scadenza (oggi i crediti di Perplexity): scadenza nel futuro
    e a EXPIRY_ALERT_HOURS ore o meno, non ancora avvisata. Chiave: «<chiave della riga>:<scadenza in secondi>»."""
    exp = w.expires_at
    if exp is None or not w.is_info or exp <= now or exp > now + timedelta(hours=EXPIRY_ALERT_HOURS):
        return None
    key = f"{w.key}:{int(exp.timestamp())}"
    if key in notified:
        return None
    name = PROVIDER_NAMES.get(w.provider, w.provider)
    label = w.label[:1].lower() + w.label[1:]
    return Alert(key=key, title=f"{name}: {label}", text=f"{w.note} ({in_text(exp, now)}). Usali prima che scadano.")


def expiry_alerts(windows: list[Window], now: datetime, enabled: bool,
                  notified: set[str]) -> tuple[list[Alert], set[str]]:
    """Avvisi di un controllo e nuovo insieme delle chiavi già avvisate. Le chiavi con la scadenza passata
    escono dall'insieme anche con l'avviso spento; spento = nessun avviso."""
    def still_valid(k: str) -> bool:
        tail = k.rsplit(":", 1)[-1]
        return tail.isdigit() and int(tail) > now.timestamp()
    kept = {k for k in notified if isinstance(k, str) and still_valid(k)}
    if not enabled:
        return [], kept
    alerts: list[Alert] = []
    for w in windows:
        a = expiry_alert(w, now, kept)
        if a is not None and all(x.key != a.key for x in alerts):
            alerts.append(a)
    return alerts, kept | {a.key for a in alerts}


def copilot_overage_alerts(windows: list[Window], notified: set[str],
                           configured: set[str] | None = None) -> tuple[list[Alert], set[str]]:
    """Mod. 50: un avviso per proprietario («copilot», «copilot:@2») quando compare la riga «Uso aggiuntivo in
    corso» (chiave «copilot:overage» o «copilot:@N:overage»); si riattiva quando la riga sparisce (mese nuovo).
    Nel nuovo insieme restano i proprietari con la riga adesso e quelli già avvisati senza nessuna riga di Copilot
    in questa lettura (lettura fallita, app appena avviata), ma solo se sono ancora in configured (Copilot e i suoi
    account configurati e attivi): un account tolto o Copilot spento escono, così un account che riprende lo stesso
    numero, o Copilot riacceso, avvisa di nuovo. configured None = elenco non noto, si tengono tutti. Esce anche
    chi ha righe di Copilot ma non la riga «overage». Non critico: nelle ore di silenzio va in coda.
    Come copilotOverageAlerts in SaldiLogic.kt."""
    from .conti import window_owner   # qui: conti → providers → amp → saldi darebbe un import circolare
    alerts: list[Alert] = []
    adesso: set[str] = set()
    letti: set[str] = set()   # proprietari con almeno una riga di Copilot in questa lettura
    for w in windows:
        if w.provider != "copilot":
            continue
        owner = window_owner(w)
        letti.add(owner)
        if w.key != f"{owner}:overage" or owner in adesso:
            continue
        adesso.add(owner)
        if owner in notified:
            continue
        name = PROVIDER_NAMES.get("copilot", "Copilot")
        account = w.label.rsplit(" · ", 1)[0] if owner != "copilot" and " · " in w.label else ""
        title = f"{name} · {account}: oltre i crediti compresi" if account else f"{name}: oltre i crediti compresi"
        nota = (w.note or "Crediti oltre i compresi").strip()
        alerts.append(Alert(key=f"{owner}:overage", title=title, text=f"{nota}. Da qui l'uso in più si paga a parte, se hai un budget su GitHub."))
    return alerts, adesso | {o for o in notified if o not in letti and (configured is None or o in configured)}


# Voce a sé in state.json (dentro «caches», ma non è l'id di un servizio): le chiavi già avvisate sopravvivono al
# cambio della credenziale di Perplexity, che svuota solo caches["perplexity"] (come SaldiPrefs su Android).
SALDI_CACHE = "saldi"


def _copilot_attivi(app) -> set[str] | None:
    """Proprietari Copilot configurati e accesi adesso («copilot», «copilot:@2»…), dalle impostazioni: i servizi
    dell'app (con gli account in più di conti.con_account) meno quelli spenti, e un servizio spento ferma anche i suoi
    account, come in con_account. Non dal Gestore credenziali: get_credential inghiotte ogni errore e dà None, e una
    lettura fallita per un giro non deve valere come «tolto» (seconda revisione di B1, problema 2). None se l'app non
    ha l'elenco (come nei test vecchi): allora non esce nessuno."""
    from .conti import account_base   # qui: conti → providers → amp → saldi darebbe un import circolare
    providers = getattr(app, "providers", None)
    settings = getattr(app, "settings", None)
    if providers is None or settings is None:
        return None
    try:
        spenti = set(getattr(settings, "disabled_providers", None) or [])
        return {p.id for p in providers
                if account_base(p.id) == "copilot" and p.id not in spenti and account_base(p.id) not in spenti}
    except Exception:
        return None


def dimentica_copilot(caches: dict, ids) -> bool:
    """Toglie ids dai proprietari Copilot già avvisati (caches["saldi"], se è una lista); vero se è cambiato.
    Da chiamare sotto _check_lock (forget_account, forget_provider, on_save)."""
    s = caches.get(SALDI_CACHE)
    if not isinstance(s, dict) or not isinstance(s.get("copilot_overage_notified"), list):
        return False
    prima = s["copilot_overage_notified"]
    dopo = [k for k in prima if k not in ids]
    if dopo == prima:
        return False
    s["copilot_overage_notified"] = dopo
    return True


def pota_copilot(app) -> bool:
    """Toglie dai già avvisati i proprietari Copilot non più configurati o spenti (on_save, sotto _check_lock); vero
    se è cambiato. Serve quando Copilot era l'unico servizio e viene spento: _check_once esce prima di avvisi
    («Nessun servizio attivo») e l'insieme non si aggiornerebbe, così alla riaccensione già oltre i crediti non
    arrivava l'avviso (seconda revisione di B1, problema 3)."""
    attivi = _copilot_attivi(app)
    s = app.caches.get(SALDI_CACHE)
    if attivi is None or not isinstance(s, dict) or not isinstance(s.get("copilot_overage_notified"), list):
        return False
    return dimentica_copilot(app.caches, {k for k in s["copilot_overage_notified"] if k not in attivi})


def avvisi(app, now: datetime) -> list[Alert]:
    """Avvisi dei crediti in scadenza e di Copilot oltre i compresi (mod. 50) per l'app Windows. Le chiavi già
    avvisate stanno in caches["saldi"] (state.json), che l'app salva subito dopo; quelle salvate da versioni
    precedenti nella cache di Perplexity si spostano lì."""
    cache = app.caches.setdefault(SALDI_CACHE, {})
    saved = cache.get("expiry_notified")
    notified = {k for k in saved if isinstance(k, str)} if isinstance(saved, list) else set()
    old = app.caches.get("perplexity")
    if isinstance(old, dict) and "expiry_notified" in old:   # versione precedente: chiavi nella cache di Perplexity
        legacy = old.pop("expiry_notified")
        notified |= {k for k in legacy if isinstance(k, str)} if isinstance(legacy, list) else set()
    windows = [w for ws in app.windows.values() for w in ws]
    alerts, new = expiry_alerts(windows, now, app.settings.expiry_alerts_enabled, notified)
    if new or "expiry_notified" in cache:
        cache["expiry_notified"] = sorted(new)
    # Mod. 50: Copilot oltre i crediti compresi (sempre acceso: basta «Notifiche attive»)
    saved = cache.get("copilot_overage_notified")
    copilot_notified = {k for k in saved if isinstance(k, str)} if isinstance(saved, list) else set()
    copilot, copilot_new = copilot_overage_alerts(windows, copilot_notified, _copilot_attivi(app))
    if copilot_new or "copilot_overage_notified" in cache:
        cache["copilot_overage_notified"] = sorted(copilot_new)
    return alerts + copilot
