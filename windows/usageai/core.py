"""Logica pura comune a tutti i servizi: finestre di consumo, soglie, ritmo.

Niente rete, niente interfaccia: tutto qui è testabile da solo.
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass, field, replace
from datetime import datetime, timedelta, timezone

from .workdays import work_millis

# Finestre fino a 12 ore sono "brevi" (sessioni), le altre "lunghe" (settimana, mese).
SHORT_WINDOW_MAX = timedelta(hours=12)
# Se l'orario di reset si sposta di più di così, è iniziata una finestra nuova.
NEW_WINDOW_TOLERANCE = timedelta(minutes=30)
# Sotto questa percentuale l'avviso sul ritmo non scatta (a inizio periodo è rumore).
PACE_MIN_UTILIZATION = 20.0
# Avviso di reset (mod. 4): il reset è confermato se prima la finestra era almeno all'80%
# e ora è scesa di almeno 30 punti.
RESET_ALERT_MIN_BEFORE = 80.0
RESET_ALERT_MIN_DROP = 30.0
# Un calo più di 5 minuti prima del vecchio reset non è un reset (cambio account, risposta difettosa);
# oltre 12 ore dopo il vecchio reset l'avviso non serve più (PC spento, servizio disattivato a lungo).
RESET_ALERT_EARLY = timedelta(minutes=5)
RESET_ALERT_MAX_LATE = timedelta(hours=12)
# Calo sospetto nella stessa finestra prima del reset: se dura più di 60 minuti è vero (cambio di piano a metà
# periodo, limiti azzerati dal servizio) e si accetta; nell'ultima ora prima del reset invece no (il servizio
# azzera il consumo prima di aggiornare l'ora: deve restare l'avviso di reset).
DROP_ACCEPT_AFTER = timedelta(minutes=60)
DROP_HOLD_BEFORE_RESET = timedelta(hours=1)
# Se tra due letture sospette passano più di 30 minuti (PC spento, telefono in Doze) il calo non si può dire
# continuo: si riparte a contare da capo.
DROP_MAX_GAP = timedelta(minutes=30)
# Controllo all'ora del reset (mod. 57): un minuto dopo il reset; se il reset è passato da poco
# (al massimo 10 minuti) si riprova dopo 2 minuti.
RESET_ALARM_DELAY = timedelta(minutes=1)
RESET_ALARM_RETRY = timedelta(minutes=2)
RESET_ALARM_GRACE = timedelta(minutes=10)

PROVIDER_NAMES = {
    "claude": "Claude",
    "codex": "ChatGPT/Codex",
    "gemini": "Gemini",
    "geminicli": "Gemini CLI",   # mod. 10: quote della CLI (solo Windows), mai mescolate con l'app web
    "antigravity": "Antigravity",   # mod. 19: quote dell'app aperta (solo Windows)
    "cursor": "Cursor",
    "copilot": "Copilot",
    "opencode": "OpenCode",
    "amp": "Amp",
    "windsurf": "Windsurf",
    "perplexity": "Perplexity",
    "grok": "Grok",
    "mistral": "Mistral",
    "openrouter": "OpenRouter",
    "kimi": "Kimi Code",
    "zai": "z.ai",
    "deepseek": "DeepSeek",
    "moonshot": "Moonshot (API)",   # mod. 47: saldi prepagati delle API
    "xai": "xAI (API)",
    "deepinfra": "DeepInfra",
    "fal": "fal",
}


@dataclass(frozen=True)
class Window:
    provider: str             # "claude", "codex", ...
    key: str                  # unico per tutti i servizi, es. "claude:five_hour"
    label: str                # es. "Sessione 5 ore"
    utilization: float        # 0-100
    resets_at: datetime | None
    length: timedelta | None  # durata della finestra, se nota
    # Riga solo informativa (es. crediti rimasti, reset disponibili): niente percentuale,
    # niente avvisi, non conta per il numero sull'icona. Il testo da mostrare è qui.
    note: str | None = None
    # Mod. 56: previsione del servizio (oggi solo Claude, campo «pace»). Non viene salvata su disco.
    vendor_at_reset: float | None = None
    vendor_runs_out_at: datetime | None = None
    vendor_text: str | None = None
    recent_per_hour: float | None = None   # mod. 54: ritmo recente (punti all'ora), calcolato dall'app
    recent_hours: float | None = None      # mod. 54: ore vere coperte dal ritmo recente (per la frase)
    work_days: int = 7                     # mod. 3: giorni di uso a settimana (solo periodi lunghi)
    amount: float | None = None            # mod. 14: saldo prepagato (numero), solo righe informative
    expires_at: datetime | None = None     # mod. 52: scadenza dei crediti, solo righe informative
    fetched_at: datetime | None = None     # mod. 7: ora della lettura (non viene salvata su disco)

    @property
    def is_info(self) -> bool:
        return self.note is not None

    @property
    def is_long(self) -> bool:
        return self.length is None or self.length > SHORT_WINDOW_MAX

    @property
    def full_label(self) -> str:
        return f"{PROVIDER_NAMES.get(self.provider, self.provider)} · {self.label}"


@dataclass
class Settings:
    """Ogni avviso e ogni servizio si può accendere e spegnere singolarmente."""
    notifications_enabled: bool = True   # interruttore generale delle notifiche
    short_enabled: bool = True           # soglie delle sessioni brevi
    thresholds_short: list[int] = field(default_factory=lambda: [80])
    long_enabled: bool = True            # soglie di settimana / mese
    thresholds_long: list[int] = field(default_factory=lambda: [50, 75, 90])
    pace_enabled: bool = True
    pace_margin: int = 10      # punti percentuali oltre il ritmo "giusto"
    work_days: int = 7   # mod. 3: 7, 6 (lun-sab), 5 (lun-ven), 4 (lun-gio)
    daily_enabled: bool = True  # quota giornaliera: 100% / giorni del periodo
    forecast_enabled: bool = True        # mod. 1: avviso «finisci prima del reset»
    reset_alerts_enabled: bool = False   # mod. 4: avviso di reset avvenuto (spento di default)
    auth_alerts_enabled: bool = True     # avviso quando l'accesso a un servizio scade
    expiry_alerts_enabled: bool = False   # mod. 52: avviso 3 giorni prima della scadenza dei crediti
    balance_low: float = 5.0             # mod. 14: sotto questa cifra il saldo è «basso»
    reserve_pct: int = 0                 # mod. 43: riserva dei periodi lunghi (0, 10, 20 o 30)
    roomy_alerts_enabled: bool = False   # mod. 58: «molto spazio nella sessione» (spento di default)
    weekly_summary_enabled: bool = True  # mod. 44: riepilogo del lunedì (acceso di default)
    unused_alerts_enabled: bool = False  # mod. 5: avviso di quota non usata (spento di default)
    unused_long_hours: int = 12
    unused_long_pct: int = 40
    unused_short_minutes: int = 60
    unused_short_pct: int = 50
    quiet_enabled: bool = False          # mod. 38: ore di silenzio (spente di default)
    quiet_start: int = 23
    quiet_end: int = 7
    status_enabled: bool = True          # mod. 8: pallino dello stato dei servizi (acceso di default)
    status_alerts_enabled: bool = False  # mod. 8: notifica quando inizia un disservizio grave (spenta)
    disabled_providers: list[str] = field(default_factory=list)   # servizi spenti (credenziale tenuta)
    interval_min: int = 5      # solo Windows
    interval_adaptive: bool = False   # mod. 32: controllo adattivo da 2 a 30 minuti (solo Windows)
    server_enabled: bool = False      # mod. 33: valori in JSON su http://127.0.0.1:<porta>/usage (solo Windows)
    server_port: int = 8787
    hud_enabled: bool = False         # mod. 48: riquadro sempre in primo piano (solo Windows)
    hud_x: int | None = None          # mod. 48: posizione del riquadro (None = in alto a destra)
    hud_y: int | None = None
    record_responses: bool = True   # solo Windows: salva (pulite) le risposte con campi nuovi
    icon_style: str = "numero"   # mod. 31: "numero" o "barrette" (solo Windows)
    cost_enabled: bool = True   # mod. 12: costo stimato dai log locali di Claude Code e Codex (solo Windows)
    eur_per_usd: float = 0.92   # mod. 12: cambio 1 $ = … €; 0,92 è un'approssimazione, si cambia nelle Impostazioni
    accounts: list[dict] = field(default_factory=list)   # mod. 20 e 60: account in più {service, n, name} (D14)


@dataclass
class WindowState:
    resets_at: str | None = None          # ISO, per riconoscere la finestra
    notified: list[int] = field(default_factory=list)
    pace_notified: bool = False
    # Quota giornaliera: giorno di calendario (locale) e valore all'inizio di quel giorno.
    day: str | None = None
    day_start: float | None = None
    day_notified: bool = False
    last_util: float | None = None
    forecast_notified: bool = False      # mod. 1: avviso di previsione già dato in questa finestra
    pace_early: bool = False             # mod. 1: il ritmo ha avvisato quando la previsione non era calcolabile
    samples: list = field(default_factory=list)   # mod. 54: [[t_ms, %], ...]
    reset_alerted: str | None = None     # mod. 4: resets_at della finestra il cui reset è già stato avvisato
    unused_notified: bool = False        # mod. 5: avviso di quota non usata già dato in questa finestra
    drop_since: str | None = None        # ISO: da quando dura un calo sospetto prima del reset (None = nessuno)
    drop_last: str | None = None         # ISO: ultima lettura sospetta del calo (per i buchi oltre DROP_MAX_GAP)


@dataclass(frozen=True)
class Alert:
    key: str
    title: str
    text: str
    critical: bool = False   # mod. 38: passa anche nelle ore di silenzio


# Rev. 6 (revisione di B1, punto 3): la stessa grammatica di parseInstant in UsageLogic.kt, per avere lo stesso
# risultato sulle due app. fromisoformat di Python accettava molto di più (20261205, 2026-W49-1, «,5», più di 9
# decimali…), Java molto di meno («+0000», «2026-12-05Z»). Data AAAA-MM-GG; poi, facoltative, l'ora («T» o spazio,
# HH:MM, :SS, da 1 a 9 decimali, tenuti fino ai microsecondi) e il fuso («Z», ±HH, ±HHMM, ±HH:MM fino a ±18:00).
_DATA_ORA = re.compile(r"([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[T ]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\.([0-9]{1,9}))?)?)?"
                       r"(Z|[+-][0-9]{2}(?::?[0-9]{2})?)?")


def parse_datetime(value) -> datetime | None:
    """Data e ora ISO 8601 (grammatica sopra); senza fuso = UTC, solo il giorno = mezzanotte. None se non lo è."""
    if not value or not isinstance(value, str):
        return None
    m = _DATA_ORA.fullmatch(value.strip())
    if m is None:
        return None
    y, mo, d, h, mi, se, frac, zona = m.groups()
    tz = timezone.utc
    if zona and zona != "Z":
        minuti = int(zona[1:3]) * 60 + (int(zona[-2:]) if len(zona) > 3 else 0)
        if (len(zona) > 3 and int(zona[-2:]) > 59) or minuti > 18 * 60:
            return None
        tz = timezone((-1 if zona[0] == "-" else 1) * timedelta(minutes=minuti))
    try:
        return datetime(int(y), int(mo), int(d), int(h or 0), int(mi or 0), int(se or 0),
                        int(((frac or "") + "000000")[:6]), tzinfo=tz)
    except ValueError:   # 30 febbraio, 24:00, anno 0…
        return None


# ---------- numeri e articoli (come Forecast.kt) ----------

def round_pct(v: float) -> int:
    """Intero più vicino, .5 per eccesso (come roundPct in Forecast.kt; round() di Python arrotonda al pari).

    Valori non finiti come Double.toInt() di Kotlin: NaN → 0, ±infinito → limiti di Int.
    """
    if not math.isfinite(v):
        return 0 if math.isnan(v) else (2**31 - 1 if v > 0 else -(2**31))
    return math.floor(v + 0.5)


def _reads_with_vowel(n: int) -> bool:
    """Vero se il numero, letto in italiano, comincia per vocale: uno, otto, undici, ottanta…, ottocento…"""
    if n >= 1000:
        return n // 1000 != 1 and _reads_with_vowel(n // 1000)   # mille: consonante; ottomila: vocale
    if n >= 100:
        return n // 100 == 8                                       # cento, duecento…: consonante; ottocento: vocale
    return n in (1, 8, 11) or 80 <= n <= 89


def pct_articolo(n: int) -> str:
    """Percentuale con l'articolo: «lo 0%», «l'8%», «l'11%», «l'80%», «il 23%». Come pctArticolo in Forecast.kt."""
    if n == 0:
        return "lo 0%"
    return f"l'{n}%" if n > 0 and _reads_with_vowel(n) else f"il {n}%"


def pct_al(n: int) -> str:
    """Percentuale con la preposizione «a»: «allo 0%», «all'80%», «al 23%». Come pctAl in Forecast.kt."""
    if n == 0:
        return "allo 0%"
    return f"all'{n}%" if n > 0 and _reads_with_vowel(n) else f"al {n}%"


def window_label(length: timedelta | None) -> str:
    if length is None:
        return "Periodo"
    hours = length.total_seconds() / 3600
    if abs(hours - 5) < 0.1:
        return "Sessione 5 ore"
    if abs(hours - 24 * 7) < 1:
        return "Settimana"
    if 27 * 24 <= hours <= 32 * 24:
        return "Mese"
    if hours < 48:
        return f"Finestra {round_pct(hours)} ore"
    return f"Finestra {round_pct(hours / 24)} giorni"


def month_before(end: datetime) -> datetime:
    """Stesso giorno del mese precedente (per stimare l'inizio di un periodo mensile)."""
    year, month = (end.year, end.month - 1) if end.month > 1 else (end.year - 1, 12)
    for day in (end.day, 30, 29, 28):
        try:
            return end.replace(year=year, month=month, day=day)
        except ValueError:
            continue
    return end


def expected_utilization(window: Window, now: datetime, tz=None) -> float | None:
    """Percentuale che avresti consumato andando a ritmo costante fino al reset.

    Con meno di 7 giorni di uso (periodi lunghi) conta solo il tempo dei giorni di uso: tempo di uso passato /
    tempo di uso del periodo (mod. 3). tz None = fuso del PC.
    """
    if window.resets_at is None or not window.length:
        return None
    if window.is_long and window.work_days < 7:
        start = window.resets_at - window.length
        total = work_millis(start, window.resets_at, window.work_days, tz)
        if total <= 0:
            return None
        done = work_millis(start, now, window.work_days, tz)
        return min(1.0, max(0.0, done / total)) * 100.0
    remaining = window.resets_at - now
    elapsed = 1.0 - remaining / window.length
    return min(1.0, max(0.0, elapsed)) * 100.0


def pace_text(window: Window, now: datetime, tz=None) -> str | None:
    """Riserva o deficit sul ritmo costante (mod. 2): «in deficit di 20% (ideale 50%)»."""
    exp = expected_utilization(window, now, tz)
    if exp is None:
        return None
    diff = window.utilization - exp
    if diff > 2:
        return f"in deficit di {round_pct(diff)}% (ideale {round_pct(exp)}%)"
    if diff < -2:
        return f"in riserva di {round_pct(-diff)}% (ideale {round_pct(exp)}%)"
    return f"in linea (ideale {round_pct(exp)}%)"


def _same_window(old_iso: str | None, new: datetime | None) -> bool:
    old = parse_datetime(old_iso)
    if old is None or new is None:
        return old is None and new is None
    return abs(old - new) <= NEW_WINDOW_TOLERANCE


def format_reset(resets_at: datetime | None, now: datetime, tz=None) -> str:
    if resets_at is None:
        return "nessuna finestra attiva"
    delta = resets_at - now
    if int(delta.total_seconds()) <= 0:     # meno di 1 secondo: come formatReset di Android
        return "reset in corso"
    hours, rem = divmod(int(delta.total_seconds()), 3600)
    minutes = rem // 60
    local = resets_at.astimezone(tz)
    days_it = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]
    when = f"{days_it[local.weekday()]} {local.day:02d}/{local.month:02d} {local:%H:%M}" if hours >= 24 * 6 \
        else f"{days_it[local.weekday()]} {local:%H:%M}"
    if hours >= 24:
        return f"reset {when} (tra {hours // 24} g {hours % 24} h)"
    return f"reset {when} (tra {hours} h {minutes} min)"


MIN_DAYS_FOR_DAILY_QUOTA = 2


def daily_quota(window: Window, tz=None) -> float | None:
    """Percentuale utilizzabile al giorno: 100% / giorni del periodo (settimana = 14,29%).

    Con meno di 7 giorni di uso (mod. 3) i giorni sono quelli di uso contati sul calendario del periodo
    (tempo di uso / 1 giorno): settimana lun-ven = 20%, un mese con 22 giorni feriali = 4,55%.
    """
    if not window.is_long or not window.length:
        return None
    if window.work_days < 7 and window.resets_at is not None:
        start = window.resets_at - window.length
        days = work_millis(start, window.resets_at, window.work_days, tz) / 86_400_000
    else:
        days = window.length / timedelta(days=1) * window.work_days / 7.0
    return 100.0 / days if days >= MIN_DAYS_FOR_DAILY_QUOTA else None


def used_today(window: Window, ws: WindowState | None) -> float | None:
    if ws is None or ws.day_start is None:
        return None
    return max(0.0, window.utilization - ws.day_start)


def fmt_pct(v: float) -> str:
    """Un decimale con la virgola, .5 per eccesso sui decimi (come fmtPct in UsageLogic.kt)."""
    if not math.isfinite(v):
        return "0,0"
    t = math.floor(v * 10 + 0.5)
    a = abs(t)
    return f"{'-' if t < 0 else ''}{a // 10},{a % 10}"


def today_text(window: Window, ws: WindowState | None) -> str | None:
    quota, used = daily_quota(window), used_today(window, ws)
    if quota is None or used is None:
        return None
    left = quota - used
    tail = f"restano {fmt_pct(left)} punti" if left >= 0 else f"oltre di {fmt_pct(-left)} punti"
    return f"oggi +{fmt_pct(used)}% su {fmt_pct(quota)}% al giorno ({tail})"


def _update_day(ws: WindowState, old: WindowState | None, new_window: bool, w: Window, today: str) -> None:
    """Aggiorna il valore di inizio giornata. Base del giorno = ultimo valore visto il giorno prima."""
    if old is None:
        ws.day, ws.day_start, ws.day_notified = today, w.utilization, False
    elif new_window:
        # Il periodo è ricominciato: conta tutto quello usato dal reset.
        ws.day, ws.day_start = today, 0.0
        ws.day_notified = old.day_notified if old.day == today else False
    elif old.day != today:
        base = old.last_util if old.last_util is not None else w.utilization
        ws.day, ws.day_start, ws.day_notified = today, min(base, w.utilization), False
    else:
        ws.day, ws.day_start, ws.day_notified = old.day, old.day_start, old.day_notified
        if ws.day_start is None or w.utilization < ws.day_start:
            ws.day_start = w.utilization
    ws.last_util = w.utilization


def round_half_up(v: float) -> int:
    """Arrotondamento con .5 per eccesso, uguale a roundHalfUp di ResetLogic.kt."""
    return math.floor(v + 0.5)


def reset_alert(w: Window, old: WindowState, now: datetime) -> Alert | None:
    """Avviso «di nuovo disponibile» (mod. 4) quando una finestra quasi esaurita si è azzerata.

    old è lo stato salvato al controllo precedente. Vale sia quando è iniziata una finestra nuova sia
    quando il servizio azzera il consumo prima di aggiornare l'ora di reset (stessa finestra, reset passato).
    Scatta una volta sola per reset: old.reset_alerted ricorda il resets_at già avvisato.
    """
    if w.is_info or old.last_util is None or old.last_util < RESET_ALERT_MIN_BEFORE:
        return None
    if w.utilization > old.last_util - RESET_ALERT_MIN_DROP:
        return None
    old_reset = parse_datetime(old.resets_at)
    if old_reset is None:
        return None
    if now < old_reset - RESET_ALERT_EARLY:          # troppo presto: il vecchio reset non è arrivato
        return None
    if _same_window(old.resets_at, w.resets_at) and now < old_reset:   # stessa finestra, reset non passato
        return None
    if now - old_reset > RESET_ALERT_MAX_LATE:       # troppo tardi
        return None
    if old.reset_alerted is not None and _same_window(old.reset_alerted, old_reset):   # già avvisato
        return None
    text = (f"Il limite si è azzerato (utilizzo: {round_half_up(w.utilization)}%, "
            f"prima {round_half_up(old.last_util)}%).")
    if w.resets_at is not None:
        text += " Prossimo " + format_reset(w.resets_at, now)
    return Alert(key=w.key + ":reset", title=f"{w.full_label}: di nuovo disponibile", text=text)


def drop_before_reset(w: Window, old: WindowState, now: datetime) -> bool:
    """Calo di almeno 30 punti nella stessa finestra, prima dell'ora del reset: è una risposta difettosa
    (es. 0% per un momento), quindi l'ultimo consumo salvato non va abbassato, o l'avviso vero andrebbe perso."""
    if old.last_util is None or w.utilization > old.last_util - RESET_ALERT_MIN_DROP:
        return False
    old_reset = parse_datetime(old.resets_at)
    return old_reset is not None and now < old_reset


def next_reset_check(windows: list[Window], now: datetime,
                     state: dict[str, WindowState] | None = None) -> datetime | None:
    """Quando fare il prossimo controllo per l'avviso di reset (mod. 57), o None.

    Conta solo le finestre quasi esaurite (almeno all'80%) con un orario di reset. Con state vale anche
    l'ultimo consumo salvato (se una risposta difettosa ha mostrato un calo prima del reset).
    """
    best: datetime | None = None
    for w in windows:
        if w.is_info or w.resets_at is None:
            continue
        old = (state or {}).get(w.key)
        util = max(w.utilization, old.last_util if old is not None and old.last_util is not None else 0.0)
        if util < RESET_ALERT_MIN_BEFORE:
            continue
        at = w.resets_at + RESET_ALARM_DELAY
        if at <= now:
            if now - w.resets_at <= RESET_ALARM_GRACE:
                at = now + RESET_ALARM_RETRY
            else:
                continue
        if best is None or at < best:
            best = at
    return best


def forget_last_util(state: dict[str, WindowState], provider: str) -> dict[str, WindowState]:
    """Credenziale cambiata (forse un altro account): dimentica solo l'ultimo consumo delle finestre di provider,
    così il calo verso il nuovo account non sembra un reset. Soglie già avvisate, ritmo e quota di oggi restano:
    con lo stesso account non tornano avvisi già dati."""
    return {k: (replace(v, last_util=None) if k.startswith(provider + ":") and (":@" in provider or not k.startswith(provider + ":@")) else v) for k, v in state.items()}   # il principale non tocca gli account


def accept_drop(ws: WindowState, utilization: float) -> WindowState:
    """Calo vero accettato (dura più di 60 minuti): da qui in poi è come una finestra nuova. Restano avvisate solo
    le soglie fino al valore attuale; previsione, ritmo e quota non usata si riarmano; i campioni del consumo di
    prima si buttano (il ritmo recente non deve vedere il salto). Restano quota di oggi e avviso di reset."""
    return replace(ws, notified=[t for t in ws.notified if t <= utilization], forecast_notified=False,
                   pace_notified=False, pace_early=False, unused_notified=False, samples=[],
                   drop_since=None, drop_last=None)


def unused_alert(w: Window, now: datetime, settings: Settings, tz=None) -> Alert | None:
    """Avviso di quota non usata prima del reset (mod. 5), uguale a unusedAlert di UnusedLogic.kt.

    Settimana o mese: mancano al massimo unused_long_hours ore al reset e resta più del unused_long_pct%.
    Sessioni brevi: mancano al massimo unused_short_minutes minuti e resta più del unused_short_pct%.
    None per le righe informative, senza ora di reset o con il reset già passato. «Una volta per finestra»
    lo decide evaluate con WindowState.unused_notified.
    """
    if w.is_info or w.resets_at is None or w.resets_at <= now:
        return None
    minutes = int((w.resets_at - now).total_seconds() // 60)
    left = 100.0 - w.utilization
    if w.is_long:
        due = minutes <= settings.unused_long_hours * 60 and left > settings.unused_long_pct
    else:
        due = minutes <= settings.unused_short_minutes and left > settings.unused_short_pct
    if not due:
        return None
    r = format_reset(w.resets_at, now, tz)
    return Alert(key=w.key + ":unused", title=f"{w.full_label}: ancora {round_half_up(left)}% da usare",
                 text=r[:1].upper() + r[1:] + ". Quello che non usi prima del reset va perso.")


def _runs_out_before_reset(w: Window, now: datetime, tz=None) -> bool:
    """Vero se la previsione (propria o del servizio) dice che w finisce prima del reset."""
    from .forecast import forecast   # qui dentro: forecast.py importa da core
    f = forecast(w, now, tz)
    return f is not None and f.runs_out_at is not None


def evaluate(windows: list[Window], settings: Settings,
             state: dict[str, WindowState], now: datetime, tz=None
             ) -> tuple[list[Alert], dict[str, WindowState]]:
    """Decide quali notifiche mandare. Ogni soglia scatta una volta sola per finestra.

    Lo stato dei servizi non presenti in `windows` viene conservato (un servizio che oggi
    non risponde non deve far ripartire le sue notifiche quando torna).
    """
    alerts: list[Alert] = []
    new_state: dict[str, WindowState] = dict(state)
    today = now.astimezone(tz).date().isoformat()

    for w in windows:
        if w.is_info:
            continue
        old = state.get(w.key)
        new_window = old is None or not _same_window(old.resets_at, w.resets_at)
        # Calo sospetto nella stessa finestra prima del reset (risposta difettosa, es. 0% per un momento): lo stato
        # resta quello di prima, senza campione, quota di oggi né avvisi. Così il ritmo e la previsione non si
        # riarmano (niente secondo «stai andando troppo veloce» al controllo dopo), la quota di oggi non riparte
        # da 0 e l'ultimo consumo vero resta per riconoscere le letture difettose di seguito (mod. 4 e 5).
        # L'avviso di reset qui non può scattare: stessa finestra e reset non ancora passato.
        # Se il calo dura più di 60 minuti (drop_since) è vero e si accetta, tranne nell'ultima ora prima del reset;
        # un buco di più di 30 minuti tra due letture sospette (drop_last) fa ripartire il conto.
        accepted = False
        if not new_window and drop_before_reset(w, old, now):
            since = parse_datetime(old.drop_since)
            last = parse_datetime(old.drop_last) or since
            if since is None or last is None or now - last > DROP_MAX_GAP:
                new_state[w.key] = replace(old, drop_since=now.isoformat(), drop_last=now.isoformat())
                continue
            if now - since < DROP_ACCEPT_AFTER or parse_datetime(old.resets_at) - now <= DROP_HOLD_BEFORE_RESET:
                new_state[w.key] = replace(old, drop_last=now.isoformat())
                continue
            accepted = True
        if new_window:
            ws = WindowState(resets_at=w.resets_at.isoformat() if w.resets_at else None)
        elif accepted:
            ws = accept_drop(old, w.utilization)   # calo vero: come una finestra nuova
        else:
            ws = replace(old, notified=list(old.notified), drop_since=None, drop_last=None)   # lettura normale
        from .history import add_sample, enrich   # qui dentro: history.py importa da core
        ws.samples = add_sample(ws.samples, now, w.utilization, w.is_long)   # mod. 54
        wf = enrich(w, ws, settings.work_days, now, tz)                       # mod. 3 e 54
        _update_day(ws, old, new_window, w, today)

        # Avviso di reset avvenuto (mod. 4): una volta per reset, anche dopo un riavvio
        if old is not None:
            if new_window:
                ws.reset_alerted = old.reset_alerted
            if settings.reset_alerts_enabled:
                ra = reset_alert(w, old, now)
                if ra is not None:
                    alerts.append(ra)
                    ws.reset_alerted = old.resets_at

        if w.is_long:
            thresholds = settings.thresholds_long if settings.long_enabled else []
        else:
            thresholds = settings.thresholds_short if settings.short_enabled else []
        crossed = sorted(t for t in thresholds if w.utilization >= t and t not in ws.notified)
        if crossed:
            top = crossed[-1]
            alerts.append(Alert(
                key=w.key,
                title=f"{w.full_label}: {round_pct(w.utilization)}% (soglia {top}%)",
                text=format_reset(w.resets_at, now),
            ))
            ws.notified = sorted(set(ws.notified) | set(crossed))

        # Il ritmo aveva già avvisato in questo sforamento (prima di questo controllo) quando la previsione era
        # calcolabile: la previsione non si aggiunge. Se aveva avvisato a inizio periodo (previsione non ancora
        # calcolabile, pace_early), la previsione può ancora arrivare.
        pace_already_notified = settings.pace_enabled and ws.pace_notified and not ws.pace_early
        pace_alert = None
        if w.is_long and settings.pace_enabled:
            exp = expected_utilization(wf, now, tz)
            if exp is not None:
                ahead = w.utilization - exp
                if (ahead > settings.pace_margin and w.utilization >= PACE_MIN_UTILIZATION
                        and not ws.pace_notified):
                    pace_alert = Alert(
                        key=w.key + ":pace",
                        title=f"{w.full_label}: stai andando troppo veloce",
                        text=(f"Hai usato {pct_articolo(round_pct(w.utilization))}, a ritmo costante saresti "
                              f"{pct_al(round_pct(exp))}. {format_reset(w.resets_at, now)}"),
                    )
                    ws.pace_notified = True
                    from .forecast import forecast   # qui dentro: forecast.py importa da core
                    ws.pace_early = forecast(wf, now, tz) is None
                elif ahead <= 0:
                    ws.pace_notified = False   # tornato in linea: l'avviso si riarma
                    ws.pace_early = False

        # Previsione di esaurimento (mod. 1): solo oltre 100% + il margine del ritmo.
        # Quando parte, segna come avvisato anche il ritmo: si riarma quando torni in linea.
        fa = None
        if settings.forecast_enabled and w.is_long and not ws.forecast_notified and not pace_already_notified:
            from .forecast import forecast_alert   # qui dentro: forecast.py importa da core
            fa = forecast_alert(wf, now, tz, settings.pace_margin)
            if fa is not None:
                ws.forecast_notified = True
                ws.pace_notified = True
                ws.pace_early = False
        # Niente doppioni: se scattano insieme, parte solo la previsione.
        if pace_alert is not None and fa is None:
            alerts.append(pace_alert)
        if fa is not None:
            alerts.append(fa)

        quota = daily_quota(wf, tz)
        used = used_today(w, ws)
        if settings.daily_enabled and quota is not None and used is not None \
                and used > quota + 0.05 and not ws.day_notified:
            days = round_pct(100.0 / quota)   # gli stessi giorni del calcolo della quota
            days_text = f"{days} giorni di uso" if wf.work_days < 7 else f"{days} giorni"
            alerts.append(Alert(
                key=w.key + ":day",
                title=f"{w.full_label}: superata la quota di oggi",
                text=(f"Oggi hai usato {fmt_pct(used)} punti, la quota giornaliera è {fmt_pct(quota)}% "
                      f"(100% / {days_text}). Ora sei {pct_al(round_pct(w.utilization))}."),
            ))
            ws.day_notified = True

        # Quota non usata prima del reset (mod. 5): una volta per finestra, in fondo così vede l'avviso di
        # previsione di questo stesso controllo, e mai se al ritmo attuale la finestra finisce prima del reset
        # (previsione propria o del servizio, mod. 1/56). Le letture con un calo sospetto prima del reset non
        # arrivano qui (stato fermo, sopra); un calo che dura più di 60 minuti è vero e vale come gli altri.
        if settings.unused_alerts_enabled and not ws.unused_notified and not ws.forecast_notified \
                and not _runs_out_before_reset(wf, now, tz):
            ua = unused_alert(w, now, settings, tz)
            if ua is not None:
                alerts.append(ua)
                ws.unused_notified = True

        new_state[w.key] = ws

    return alerts, new_state


def parse_thresholds(text: str) -> list[int]:
    """'50, 75 90' -> [50, 75, 90]. Solleva ValueError se qualcosa non va."""
    parts = [p for p in text.replace(";", ",").replace(" ", ",").split(",") if p.strip()]
    values = sorted({int(p) for p in parts})
    if any(v < 1 or v > 100 for v in values):
        raise ValueError("Le soglie devono stare tra 1 e 100")
    return values
