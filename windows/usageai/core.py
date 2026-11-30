"""Logica pura comune a tutti i servizi: finestre di consumo, soglie, ritmo.

Niente rete, niente interfaccia: tutto qui è testabile da solo.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field, replace
from datetime import datetime, timedelta, timezone

from .workdays import work_millis

# Finestre fino a 12 ore sono "brevi" (sessioni), le altre "lunghe" (settimana, mese).
SHORT_WINDOW_MAX = timedelta(hours=12)
# Se l'orario di reset si sposta di più di così, è iniziata una finestra nuova.
NEW_WINDOW_TOLERANCE = timedelta(minutes=30)
# Sotto questa percentuale l'avviso sul ritmo non scatta (a inizio periodo è rumore).
PACE_MIN_UTILIZATION = 20.0

PROVIDER_NAMES = {
    "claude": "Claude",
    "codex": "ChatGPT/Codex",
    "gemini": "Gemini",
    "cursor": "Cursor",
    "copilot": "Copilot",
    "perplexity": "Perplexity",
    "grok": "Grok",
    "mistral": "Mistral",
    "openrouter": "OpenRouter",
    "kimi": "Kimi Code",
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
    disabled_providers: list[str] = field(default_factory=list)   # servizi spenti (credenziale tenuta)
    interval_min: int = 5      # solo Windows
    record_responses: bool = True   # solo Windows: salva (pulite) le risposte con campi nuovi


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


@dataclass(frozen=True)
class Alert:
    key: str
    title: str
    text: str
    critical: bool = False   # mod. 38: passa anche nelle ore di silenzio


def parse_datetime(value) -> datetime | None:
    if not value or not isinstance(value, str):
        return None
    try:
        dt = datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt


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


def format_reset(resets_at: datetime | None, now: datetime) -> str:
    if resets_at is None:
        return "nessuna finestra attiva"
    delta = resets_at - now
    if int(delta.total_seconds()) <= 0:     # meno di 1 secondo: come formatReset di Android
        return "reset in corso"
    hours, rem = divmod(int(delta.total_seconds()), 3600)
    minutes = rem // 60
    local = resets_at.astimezone()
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
        if new_window:
            ws = WindowState(resets_at=w.resets_at.isoformat() if w.resets_at else None)
        else:
            ws = replace(old, notified=list(old.notified))
        from .history import add_sample, enrich   # qui dentro: history.py importa da core
        ws.samples = add_sample(ws.samples, now, w.utilization, w.is_long)   # mod. 54
        wf = enrich(w, ws, settings.work_days, now, tz)                       # mod. 3 e 54
        _update_day(ws, old, new_window, w, today)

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

        new_state[w.key] = ws

    return alerts, new_state


def parse_thresholds(text: str) -> list[int]:
    """'50, 75 90' -> [50, 75, 90]. Solleva ValueError se qualcosa non va."""
    parts = [p for p in text.replace(";", ",").replace(" ", ",").split(",") if p.strip()]
    values = sorted({int(p) for p in parts})
    if any(v < 1 or v > 100 for v in values):
        raise ValueError("Le soglie devono stare tra 1 e 100")
    return values
