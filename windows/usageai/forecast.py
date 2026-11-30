"""Previsione di esaurimento al ritmo attuale (mod. 1) e previsione del servizio (mod. 56).

Proiezione lineare dall'inizio della finestra: ritmo = % usata / tempo passato, quindi
% al reset = utilizzo × durata / tempo passato. «Finisci prima del reset» solo se supera il 100%.
Stessa logica di android/.../Forecast.kt (calcoli in millisecondi, nello stesso ordine).
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta

from .core import PROVIDER_NAMES, Alert, Window

OWN, SERVICE = "own", "service"
# Sotto questa percentuale l'avviso «finisci prima del reset» non scatta.
FORECAST_ALERT_MIN_UTILIZATION = 20.0
# Niente previsione all'inizio della finestra: primo 10% per le lunghe, 15 minuti per le sessioni.
_MIN_SHORT_MS = 15 * 60 * 1000.0
_DAYS = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]
_MS = timedelta(milliseconds=1)


@dataclass(frozen=True)
class Forecast:
    at_reset: float | None          # % prevista al reset; None se il servizio dà solo l'ora di esaurimento
    runs_out_at: datetime | None    # non None = finisce prima del reset (esaurita: = now)
    exhausted: bool = False
    source: str = OWN               # "own" = calcolo dell'app, "service" = previsione del servizio


def forecast(w: Window, now: datetime) -> Forecast | None:
    if w.is_info or w.resets_at is None or not w.resets_at > now:
        return None
    util = w.utilization
    if util >= 100:
        return Forecast(util, now, exhausted=True)
    remaining_ms = (w.resets_at - now) / _MS
    if w.vendor_runs_out_at is not None:
        if w.vendor_runs_out_at < w.resets_at:
            return Forecast(None, max(w.vendor_runs_out_at, now), source=SERVICE)
        return Forecast(None, None, source=SERVICE)
    if w.vendor_at_reset is not None:
        p = w.vendor_at_reset
        runs = None
        if p > 100 and p > util:
            runs = now + timedelta(milliseconds=round((100.0 - util) * remaining_ms / (p - util)))
        return Forecast(p, runs, source=SERVICE)
    if not w.length:
        return None
    length_ms = w.length / _MS
    if length_ms <= 0:
        return None
    elapsed_ms = length_ms - remaining_ms
    minimum = length_ms / 10.0 if w.is_long else _MIN_SHORT_MS
    if elapsed_ms < minimum:
        return None
    at_reset = util * length_ms / elapsed_ms
    runs = None
    if at_reset > 100 and util > 0:
        runs = now + timedelta(milliseconds=round((100.0 - util) * elapsed_ms / util))
    return Forecast(at_reset, runs)


def _day(t: datetime, tz) -> str:
    return _DAYS[t.astimezone(tz).weekday()]


def _hhmm(t: datetime, tz) -> str:
    return f"{t.astimezone(tz):%H:%M}"


def _day_time(t: datetime, tz) -> str:
    return f"{_day(t, tz)} {_hhmm(t, tz)}"


def forecast_text(w: Window, now: datetime, tz=None) -> str | None:
    """Frase intera per l'app e il menu. tz None = fuso del PC."""
    f = forecast(w, now)
    name = PROVIDER_NAMES.get(w.provider, w.provider)
    if (f is None or f.source == OWN) and w.vendor_text:
        return f"Previsione di {name}: {w.vendor_text}"
    if f is None:
        return None
    reset = _day_time(w.resets_at, tz)
    if f.exhausted:
        s = f"Esaurita: torna disponibile al reset di {reset}"
    elif f.runs_out_at is not None:
        s = (f"Al ritmo attuale finisci {_day(f.runs_out_at, tz)} verso le {_hhmm(f.runs_out_at, tz)}, "
             f"prima del reset di {reset}")
    elif f.at_reset is not None:
        s = f"Al ritmo attuale arrivi al reset di {reset} con circa il {f.at_reset:.0f}%: nessun problema"
    else:
        s = f"Al ritmo attuale arrivi al reset di {reset}: nessun problema"
    if f.source == SERVICE:
        s = f"Previsione di {name}: {s[0].lower()}{s[1:]}"
    return s


def forecast_short(w: Window, now: datetime, tz=None) -> str | None:
    """Versione breve (sottotitolo del widget)."""
    f = forecast(w, now)
    if f is None:
        return None
    if f.exhausted:
        return "Esaurita"
    if f.runs_out_at is not None:
        return f"Finisci {_day_time(f.runs_out_at, tz)}, prima del reset"
    if f.at_reset is not None:
        return f"Arrivi al reset con circa il {f.at_reset:.0f}%"
    return "Arrivi al reset"


def forecast_alert(w: Window, now: datetime, tz=None) -> Alert | None:
    """Avviso «finisci prima del reset», o None. Chi lo chiama decide se è già stato dato."""
    f = forecast(w, now)
    if f is None or f.exhausted or f.runs_out_at is None or w.utilization < FORECAST_ALERT_MIN_UTILIZATION:
        return None
    text = forecast_text(w, now, tz)
    if text is None:
        return None
    return Alert(
        key=w.key + ":forecast",
        title=f"{w.full_label}: finisci prima del reset",
        text=f"{text}. Ora sei al {w.utilization:.0f}%.",
    )
