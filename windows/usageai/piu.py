"""Avvisi in più della quarta tornata (B2): riserva settimanale (mod. 43), molto spazio nella sessione (mod. 58),
riepilogo del lunedì (mod. 44), intervallo della previsione (mod. 55).

È la stessa logica di AvvisiPiuLogic.kt dell'app Android (stessi nomi in snake_case). Gli insiemi delle chiavi già
avvisate stanno in caches["piu"] (state.json), che l'app salva subito dopo il controllo.
"""
from __future__ import annotations

import logging
import math
from dataclasses import replace
from datetime import datetime, timedelta, timezone

from . import storage, storico
from .core import Alert, Window, daily_quota, format_reset, pct_al, pct_articolo, round_pct
from .quiet import is_quiet
from .saldi import in_text
from .workdays import is_work_day

log = logging.getLogger("usageai")

# ---------- mod. 43: riserva settimanale ----------

# Riserva tenuta da parte sui periodi lunghi (settimana e mese), una sola per tutti i servizi (D11).
RESERVE_OPTIONS = [0, 10, 20, 30]


def _pct_dal(n: int) -> str:
    """«dal 70%», «dall'80%»: la preposizione «da» con l'articolo."""
    return "d" + pct_al(n)


def reserve_line(w: Window, reserve_pct: int) -> str | None:
    """«Riserva 20%: libera fino all'80% (ora 63%)», oppure «Sei nella riserva: 84% (libera fino all'80%)»."""
    if reserve_pct <= 0 or w.is_info or not w.is_long:
        return None
    free = 100 - reserve_pct
    now = round_pct(w.utilization)
    if w.utilization >= free:
        return f"Sei nella riserva: {now}% (libera fino {pct_al(free)})"
    return f"Riserva {reserve_pct}%: libera fino {pct_al(free)} (ora {now}%)"


def _reset_key(w: Window) -> int:
    return int(w.resets_at.timestamp()) if w.resets_at is not None else 0


_SAME_RESET_S = 1800   # stessa finestra se il reset si sposta al massimo di 30 minuti (come lo storico)


def _same_window_key(kept: set[str], prefix: str, reset_s: int, suffix: str = "") -> str:
    """La chiave «<prefix><reset><suffix>» della finestra. I servizi con il reset «adesso + durata» (Gemini dalla
    pagina, Kimi con reset_in) danno a ogni controllo un reset un po' diverso: se in kept c'è già una chiave con lo
    stesso prefisso e un reset a non più di 30 minuti, quella si sposta sul reset nuovo (resta avvisata e non se ne
    accumulano altre)."""
    key = f"{prefix}{reset_s}{suffix}"
    if key in kept or reset_s <= 0:
        return key
    for k in list(kept):
        if not k.startswith(prefix) or not k.endswith(suffix):
            continue
        mid = k[len(prefix):len(k) - len(suffix)]
        if mid.isdigit() and int(mid) > 0 and abs(int(mid) - reset_s) <= _SAME_RESET_S:
            kept.discard(k)
            kept.add(key)
            break
    return key


def reserve_alerts(windows: list[Window], reserve_pct: int, notified: set[str], now: datetime,
                   tz=None, suspicious=frozenset()) -> tuple[list[Alert], set[str]]:
    """Avvisi della riserva e nuovo insieme delle chiavi già avvisate (come reserveAlerts in AvvisiPiuLogic.kt).

    «5% prima della riserva» a 100 − R − 5, «sei nella riserva» a 100 − R; una volta per finestra e per riserva
    (chiavi «<finestra>:riserva<R>5:<reset>» e «<finestra>:riserva<R>:<reset>»: cambiare R a metà periodo riarma
    gli avvisi). Chi salta tutte e due le soglie insieme riceve solo «sei nella riserva». Se l'uso torna sotto
    100 − R − 5 con lo stesso reset (un calo vero, già accettato: le finestre in suspicious, con un calo sospetto
    in corso, restano come sono) le chiavi di quella finestra escono e gli avvisi si riarmano. Le chiavi con il
    reset passato (o senza reset e senza più la finestra) escono dall'insieme."""
    keys = {w.key for w in windows}

    def still_valid(k: str) -> bool:
        tail = k.rsplit(":", 1)[-1]
        if not tail.isdigit():
            return False
        reset = int(tail)
        return reset > now.timestamp() if reset > 0 else k.split(":riserva")[0] in keys
    kept = {k for k in notified if isinstance(k, str) and still_valid(k)}
    if not 1 <= reserve_pct <= 99:
        return [], kept
    free = 100 - reserve_pct
    alerts: list[Alert] = []
    for w in windows:
        if w.is_info or not w.is_long:
            continue
        near = _same_window_key(kept, f"{w.key}:riserva{reserve_pct}5:", _reset_key(w))
        inside = _same_window_key(kept, f"{w.key}:riserva{reserve_pct}:", _reset_key(w))
        now_pct = round_pct(w.utilization)
        reset = format_reset(w.resets_at, now, tz)
        if w.utilization >= free:
            if inside not in kept:
                alerts.append(Alert(inside, f"{w.full_label}: sei nella riserva",
                                    f"Sei {pct_al(now_pct)}: oltre questo punto usi il {reserve_pct}% "
                                    f"tenuto per le emergenze. {reset}"))
            kept |= {inside, near}
        elif w.utilization >= free - 5:
            if near not in kept:
                alerts.append(Alert(near, f"{w.full_label}: 5% prima della riserva",
                                    f"Sei {pct_al(now_pct)}: la riserva del {reserve_pct}% parte "
                                    f"{_pct_dal(free)}. {reset}"))
            kept.add(near)
        elif w.key not in suspicious:   # calo vero sotto le due soglie: gli avvisi si riarmano
            kept -= {inside, near}
    return alerts, kept


# ---------- mod. 58: molto spazio nella sessione ----------

ROOMY_MAX_PCT = 15.0   # sotto questa % a metà sessione c'è «molto spazio» (come SessionSense)


def roomy_alerts(windows: list[Window], notified: set[str], now: datetime, settings,
                 tz=None, suspicious=frozenset()) -> tuple[list[Alert], set[str]]:
    """Avvisi «molto spazio» e nuovo insieme delle chiavi già avvisate (come roomyAlerts in AvvisiPiuLogic.kt).

    Solo sessioni brevi con durata e reset: passata metà della durata e uso sotto ROOMY_MAX_PCT, una volta per
    sessione (chiave «<finestra>:<reset>:spazio», che segue il reset se si sposta di non più di 30 minuti). Mai
    nelle ore di silenzio, mai con un calo sospetto in corso (suspicious: lo 0% di una risposta difettosa non è
    spazio vero), e senza coda. Le chiavi con il reset passato escono dall'insieme."""
    def still_valid(k: str) -> bool:
        if not k.endswith(":spazio"):
            return False
        tail = k[:-len(":spazio")].rsplit(":", 1)[-1]
        return tail.isdigit() and int(tail) > now.timestamp()
    kept = {k for k in notified if isinstance(k, str) and still_valid(k)}
    if settings.quiet_enabled and is_quiet(now, settings.quiet_start, settings.quiet_end, tz):
        return [], kept
    alerts: list[Alert] = []
    for w in windows:
        if w.is_info or w.is_long or w.resets_at is None or not w.length or w.length.total_seconds() <= 0:
            continue
        if w.key in suspicious:
            continue
        if w.resets_at <= now or now < w.resets_at - w.length / 2 or w.utilization >= ROOMY_MAX_PCT:
            continue
        key = _same_window_key(kept, f"{w.key}:", int(w.resets_at.timestamp()), ":spazio")
        if key in kept:
            continue
        left = in_text(w.resets_at, now).removeprefix("tra ")
        alerts.append(Alert(key, f"{w.full_label}: molto spazio",
                            f"Solo {pct_articolo(round_pct(w.utilization))} usato e mancano {left} al reset."))
        kept.add(key)
    return alerts, kept


# ---------- mod. 44: riepilogo del lunedì ----------

def _same_reset(a: int | None, b: int | None) -> bool:
    return a is None and b is None if a is None or b is None else abs(a - b) <= 1800


def _iso_week(now: datetime, tz=None) -> str:
    y, w, _ = now.astimezone(tz).date().isocalendar()
    return f"{y}-W{w:02d}"


def weekly_summary_due(now: datetime, last_week: str | None, settings, tz=None) -> str | None:
    """La settimana del riepilogo («2026-W49») se è lunedì dalle 8:00 (ora locale), al primo controllo fuori dalle
    ore di silenzio, e il riepilogo di questa settimana non è già partito; altrimenti None (come weeklySummaryDue).
    Rev. 6: fino a fine giornata, così un silenzio che copre le 8 non lo fa perdere."""
    t = now.astimezone(tz)
    if t.weekday() != 0 or t.hour < 8:
        return None
    if settings.quiet_enabled and is_quiet(now, settings.quiet_start, settings.quiet_end, tz):
        return None
    week = _iso_week(now, tz)
    return None if week == last_week else week


def weekly_summary(points: list, windows: list[Window], now: datetime, tz=None) -> Alert | None:
    """Riepilogo della settimana passata (lunedì 00:00 → lunedì 00:00, ora locale): per ogni periodo lungo attuale
    con misure dello storico, picco, ultimo valore e giorni sopra la quota giornaliera (come weeklySummary)."""
    local = now.astimezone(tz)
    this_monday = local.date() - timedelta(days=local.weekday())

    def midnight(d):   # mezzanotte locale (con l'ora legale giusta anche con tz=None)
        return datetime(d.year, d.month, d.day).astimezone() if tz is None else datetime(d.year, d.month, d.day, tzinfo=tz)
    start = int(midnight(this_monday - timedelta(days=7)).timestamp())
    end = int(midnight(this_monday).timestamp())
    parts: list[str] = []
    for w in windows:
        if w.is_info or not w.is_long:
            continue
        mine = sorted((p for p in points if p.key == w.key and p.t < end), key=lambda p: p.t)
        week = [p for p in mine if p.t >= start]
        if not week:
            continue
        peak, last = round_pct(max(p.u for p in week)), round_pct(week[-1].u)
        # Aumento di ogni giorno, al giorno della misura più nuova: quanto l'uso supera il massimo già raggiunto con
        # lo stesso reset (un calo difettoso, 60 → 0 → 60, non conta come 60 punti nuovi).
        per_day: dict = {}
        top = mine[0].u
        for a, b in zip(mine, mine[1:]):
            if not _same_reset(a.reset, b.reset):
                top = b.u
                continue
            rise = max(0.0, b.u - top)
            top = max(top, b.u)
            if b.t < start:
                continue
            day = datetime.fromtimestamp(b.t, timezone.utc).astimezone(tz).date()
            per_day[day] = per_day.get(day, 0.0) + rise
        quota = daily_quota(w, tz)
        tail = ""
        if quota is not None:
            over = sum(1 for v in per_day.values() if v > quota + 1e-9)
            tail = ", " + ("nessun giorno sopra la quota" if over == 0 else
                           "1 giorno sopra la quota" if over == 1 else f"{over} giorni sopra la quota")
        parts.append(f"{w.full_label}: picco {peak}%, fine {last}%{tail}")
    if not parts:
        return None
    return Alert(f"riepilogo:{_iso_week(now, tz)}:riepilogo", "UsageAI: la tua settimana", "; ".join(parts))


# ---------- mod. 55: intervallo della previsione ----------

RANGE_MIN_DAYS = 14        # giorni con dati che servono (D12)
RANGE_MIN_COVER_S = 12 * 3600   # un giorno conta se le misure ne coprono almeno 12 ore
_RANGE_MAX_GAP_S = 2 * 3600


def hourly_profiles(points: list, key: str, now: datetime, tz=None, work_days: int = 7) -> list[list[float]]:
    """Un profilo di 24 aumenti orari per ogni giorno passato con dati (ultimi 30 giorni, oggi escluso), come
    hourlyProfiles in AvvisiPiuLogic.kt. Fra due misure consecutive con lo stesso reset l'aumento è quanto l'uso
    supera il massimo già raggiunto con quel reset (un calo difettoso non conta due volte). Con le misure a non più
    di 2 ore va nell'ora locale della più nuova; con un buco più lungo (PC spento) si distribuisce sulle ore del buco
    in proporzione al tempo, come il ritmo recente. Contano solo i giorni con almeno 12 ore coperte da misure e, con i
    giorni di uso, solo i giorni di uso."""
    today = now.astimezone(tz).date()
    first = today - timedelta(days=storico.STORICO_DAYS)
    mine = sorted((p for p in points if p.key == key and p.t <= now.timestamp()), key=lambda p: p.t)
    days: dict = {}
    covered: dict = {}

    def counts(day) -> bool:
        return first <= day < today and is_work_day(day.weekday(), work_days)

    def slices(t0: int, t1: int):
        """Pezzi (giorno, ora, secondi) di [t0, t1] divisi alle ore locali."""
        t = datetime.fromtimestamp(t0, timezone.utc)
        end = datetime.fromtimestamp(t1, timezone.utc)
        while t < end:
            z = t.astimezone(tz)
            nxt = min(z.replace(minute=0, second=0, microsecond=0).astimezone(timezone.utc) + timedelta(hours=1), end)
            yield z.date(), z.hour, (nxt - t).total_seconds()
            t = nxt
    local = [datetime.fromtimestamp(p.t, timezone.utc).astimezone(tz) for p in mine]   # una volta per misura
    top = mine[0].u if mine else 0.0
    for i in range(1, len(mine)):
        a, b = mine[i - 1], mine[i]
        if not _same_reset(a.reset, b.reset):
            top = b.u
            continue
        rise = max(0.0, b.u - top)
        top = max(top, b.u)
        span = b.t - a.t
        if span <= 0:
            continue
        za, zb = local[i - 1], local[i]
        if span <= _RANGE_MAX_GAP_S:
            if za.date() == zb.date():   # il caso comune: un pezzo solo, nessuna divisione alle ore
                if counts(zb.date()):
                    covered[zb.date()] = covered.get(zb.date(), 0.0) + span
            else:
                for day, _, sec in slices(a.t, b.t):
                    if counts(day):
                        covered[day] = covered.get(day, 0.0) + sec
                        days.setdefault(day, [0.0] * 24)
            if counts(zb.date()):
                days.setdefault(zb.date(), [0.0] * 24)[zb.hour] += rise
            continue
        for day, hour, sec in slices(a.t, b.t):   # buco lungo: l'aumento si divide sulle ore del buco
            if counts(day):
                covered[day] = covered.get(day, 0.0) + sec
                days.setdefault(day, [0.0] * 24)[hour] += rise * sec / span
    return [days[d] for d in sorted(days) if covered.get(d, 0.0) >= RANGE_MIN_COVER_S]


def _percentile(values: list[float], p: float) -> float:
    if len(values) == 1:
        return values[0]
    pos = p * (len(values) - 1)
    lo = int(pos)
    hi = min(lo + 1, len(values) - 1)
    return values[lo] + (values[hi] - values[lo]) * (pos - lo)


def forecast_range(points: list, w: Window, now: datetime, tz=None) -> tuple[float, float] | None:
    """Intervallo probabile al reset (10° e 90° percentile, limitato a 0..999), come forecastRange: ogni giorno con
    dati è uno scenario, si sommano ora per ora gli aumenti di quel giorno fino al reset. Solo periodi lunghi con
    reset e durata e almeno RANGE_MIN_DAYS giorni con dati."""
    if w.is_info or not w.is_long or w.resets_at is None or not w.length or w.length.total_seconds() <= 0:
        return None
    if w.resets_at <= now:
        return None
    profiles = hourly_profiles(points, w.key, now, tz, w.work_days)
    if len(profiles) < RANGE_MIN_DAYS:
        return None
    weights = [0.0] * 24
    t = now
    while t < w.resets_at:
        z = t.astimezone(tz)
        hour_start = z.replace(minute=0, second=0, microsecond=0)
        nxt = min(hour_start.astimezone(timezone.utc) + timedelta(hours=1), w.resets_at)
        if is_work_day(z.weekday(), w.work_days):
            weights[z.hour] += (nxt - t).total_seconds() / 3600.0
        t = nxt
    values = sorted(w.utilization + sum(p[h] * weights[h] for h in range(24)) for p in profiles)
    return (min(999.0, max(0.0, _percentile(values, 0.10))), min(999.0, max(0.0, _percentile(values, 0.90))))


def forecast_range_text(r: tuple[float, float]) -> str:
    """«Intervallo probabile al reset: tra il 70% e il 95%» (come forecastRangeText)."""
    lo, hi = round_pct(r[0]), round_pct(r[1])
    if lo == hi:
        return f"Intervallo probabile al reset: circa {pct_articolo(lo)}"
    return f"Intervallo probabile al reset: tra {pct_articolo(lo)} e {pct_articolo(hi)}"


# ---------- tutto insieme, per l'app ----------

# Voce a sé in state.json (dentro «caches», ma non è l'id di un servizio).
PIU_CACHE = "piu"


def _saved_set(cache: dict, name: str) -> set[str]:
    v = cache.get(name)
    return {k for k in v if isinstance(k, str)} if isinstance(v, list) else set()


def avvisi(app, now: datetime) -> list[Alert]:
    """Avvisi in più di un controllo. Un errore qui non ferma mai il controllo: finisce nel log."""
    cache = app.caches.setdefault(PIU_CACHE, {})
    windows = [w for ws in app.windows.values() for w in ws]
    # Finestre con un calo sospetto in corso (drop_since in app.state, appena aggiornato da evaluate).
    suspicious = {k for k, s in (getattr(app, "state", None) or {}).items() if getattr(s, "drop_since", None)}
    # Giorni di uso (mod. 3) dei periodi lunghi, come le finestre già arricchite dell'app Android.
    wd = app.settings.work_days if 4 <= app.settings.work_days <= 6 else 7
    out: list[Alert] = []
    points: list | None = None

    def punti() -> list:
        """Lo storico (mod. 21), letto al massimo una volta per controllo e solo se serve."""
        nonlocal points
        if points is None:
            points = storico.punti(storage.data_dir())
        return points
    try:   # mod. 43: riserva settimanale
        alerts, new = reserve_alerts(windows, app.settings.reserve_pct, _saved_set(cache, "reserve_notified"), now,
                                    suspicious=suspicious)
        if new or "reserve_notified" in cache:
            cache["reserve_notified"] = sorted(new)
        out += alerts
    except Exception:
        log.exception("avvisi della riserva")
    try:   # mod. 58: molto spazio nella sessione (spento: solo pulizia delle chiavi)
        on = app.settings.roomy_alerts_enabled
        alerts, new = roomy_alerts(windows if on else [], _saved_set(cache, "roomy_notified"), now, app.settings,
                                  suspicious=suspicious)
        if new or "roomy_notified" in cache:
            cache["roomy_notified"] = sorted(new)
        out += alerts
    except Exception:
        log.exception("avviso «molto spazio»")
    try:   # mod. 44: riepilogo del lunedì (senza dati la settimana non si segna)
        if app.settings.weekly_summary_enabled:
            last = cache.get("monday_last") if isinstance(cache.get("monday_last"), str) else None
            week = weekly_summary_due(now, last, app.settings)
            if week is not None:
                a = weekly_summary(punti(), [replace(w, work_days=wd) for w in windows], now)
                if a is not None:
                    cache["monday_last"] = week
                    out.append(a)
    except Exception:
        log.exception("riepilogo del lunedì")
    try:   # mod. 55: intervallo della previsione, letto dal menu in app.intervalli
        long = [replace(w, work_days=wd) for w in windows
                if not w.is_info and w.is_long and w.resets_at is not None and w.length]
        ranges = {}
        for w in long:
            r = forecast_range(punti(), w, now)
            if r is not None and all(math.isfinite(x) for x in r):
                ranges[w.key] = r
        app.intervalli = ranges
    except Exception:
        log.exception("intervallo della previsione")
    return out
