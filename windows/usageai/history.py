"""Storico breve di ogni finestra (mod. 54) e finestre «arricchite» con ritmo recente e giorni di uso (mod. 3).

Logica pura, come android/.../History.kt.

- Si tengono le ultime 26 ore (periodi lunghi) o l'ultima ora (sessioni), al massimo 400 campioni.
- L'ultimo campione è sempre la lettura più recente; quelli prima restano ad almeno 4 minuti l'uno dall'altro.
- Ritmo recente: periodi lunghi sulle ultime 24 h (servono almeno 6 h di dati), sessioni sugli ultimi
  30 min (almeno 15 min di dati).
- Un campione è una lista [t_ms, %] (così va e torna da state.json senza conversioni).
"""
from __future__ import annotations

import math
from dataclasses import replace
from datetime import datetime, timedelta, timezone

from .core import Window, WindowState
from .workdays import work_millis

MAX_SAMPLES = 400
_HOUR_MS = 3_600_000
_MIN_GAP_MS = 4 * 60_000
_EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
_MS = timedelta(milliseconds=1)


def to_ms(t: datetime) -> int:
    """Millisecondi dal 1970 (interi, come Instant.toEpochMilli)."""
    return (t - _EPOCH) // _MS


def _from_ms(ms: int) -> datetime:
    return _EPOCH + timedelta(milliseconds=ms)


def add_sample(samples: list, now: datetime, util: float, is_long: bool) -> list:
    """Aggiunge la lettura util di now e toglie i campioni troppo vecchi. Restituisce una lista nuova."""
    keep_ms = 26 * _HOUR_MS if is_long else _HOUR_MS
    t = to_ms(now)
    out = [[s[0], s[1]] for s in samples if t - keep_ms <= s[0] <= t]
    if not math.isfinite(util):
        return out
    # L'ultimo campione a meno di 4 minuti dal penultimo era provvisorio: lo sostituisce quello nuovo.
    if len(out) >= 2 and out[-1][0] - out[-2][0] < _MIN_GAP_MS:
        out.pop()
    out.append([t, float(util)])
    return out[-MAX_SAMPLES:]


def recent_per_hour(samples: list, now: datetime, is_long: bool, work_days: int = 7, tz=None) -> float | None:
    """Punti all'ora nelle ultime 24 h (o 30 min), oppure None se i dati non bastano. tz None = fuso del PC."""
    if not samples:
        return None
    last = samples[-1]
    back_ms = 24 * _HOUR_MS if is_long else 30 * 60_000
    min_span_ms = 6 * _HOUR_MS if is_long else 15 * 60_000
    start = to_ms(now) - back_ms
    ref = next((s for s in samples if start <= s[0] < last[0]), None)
    if ref is None:
        return None
    if is_long and work_days < 7:
        span_ms = work_millis(_from_ms(ref[0]), _from_ms(last[0]), work_days, tz)
    else:
        span_ms = last[0] - ref[0]
    if span_ms < min_span_ms:
        return None
    rate = max(0.0, last[1] - ref[1]) / (span_ms / _HOUR_MS)
    return rate if math.isfinite(rate) else None


def enrich(w: Window, ws: WindowState | None, work_days: int, now: datetime, tz=None) -> Window:
    """La finestra con il ritmo recente e i giorni di uso (solo per i periodi lunghi; le sessioni restano a 7)."""
    if w.is_info:
        return w
    wd = work_days if w.is_long and 4 <= work_days <= 6 else 7
    recent = recent_per_hour(ws.samples, now, w.is_long, wd, tz) if ws is not None else None
    return replace(w, recent_per_hour=recent, work_days=wd)


def enrich_all(windows: list[Window], state: dict, work_days: int, now: datetime, tz=None) -> list[Window]:
    return [enrich(w, state.get(w.key), work_days, now, tz) for w in windows]
