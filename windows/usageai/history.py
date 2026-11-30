"""Storico breve di ogni finestra (mod. 54) e finestre «arricchite» con ritmo recente e giorni di uso (mod. 3).

Logica pura, come android/.../History.kt.

- Si tengono le ultime 26 ore (periodi lunghi) o l'ultima ora (sessioni), più l'ultimo campione più vecchio:
  così, dopo un buco (PC spento la notte o nel fine settimana), il ritmo copre anche il buco. Al massimo 400.
- L'ultimo campione è sempre la lettura più recente; quelli prima restano ad almeno 10 minuti l'uno dall'altro.
- Ritmo recente: dall'ultimo campione di almeno 24 h fa (sessioni: 30 min fa) all'ultima lettura; se non c'è,
  dal campione più vecchio. In ogni caso servono almeno 20 h di tempo vero (sessioni: 20 min).
- Con meno di 7 giorni di uso contano solo gli aumenti nei giorni di uso, divisi per il tempo di uso
  (almeno 20 h di uso: dopo il fine settimana il lunedì non basta da solo).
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
_MIN_GAP_MS = 10 * 60_000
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
    valid = [[s[0], s[1]] for s in samples if s[0] <= t]
    older = [s for s in valid if s[0] < t - keep_ms][-1:]   # l'ultimo prima del limite resta
    out = older + [s for s in valid if s[0] >= t - keep_ms]
    if not math.isfinite(util):
        return out
    # L'ultimo campione a meno di 10 minuti dal penultimo era provvisorio: lo sostituisce quello nuovo.
    if len(out) >= 2 and out[-1][0] - out[-2][0] < _MIN_GAP_MS:
        out.pop()
    out.append([t, float(util)])
    return out[-MAX_SAMPLES:]


def _recent_rate(samples: list, now: datetime, is_long: bool, work_days: int, tz) -> tuple[float, int] | None:
    """Ritmo recente: (punti all'ora, millisecondi veri coperti), oppure None se i dati non bastano.

    Con work_days < 7 (periodi lunghi) i punti all'ora sono per ora di uso.
    """
    if not samples:
        return None
    last = samples[-1]
    back_ms = 24 * _HOUR_MS if is_long else 30 * 60_000
    min_true_ms = 20 * _HOUR_MS if is_long else 20 * 60_000
    limit = to_ms(now) - back_ms
    i = next((k for k in range(len(samples) - 1, -1, -1) if samples[k][0] <= limit and samples[k][0] < last[0]), -1)
    if i < 0:
        i = 0   # nessun campione di 24 h (30 min) fa: dal più vecchio, se copre abbastanza tempo
    ref = samples[i]
    true_ms = last[0] - ref[0]
    if true_ms < min_true_ms:
        return None
    wd = work_days if is_long and work_days < 7 else 7
    if wd < 7:
        # Solo gli aumenti nei giorni di uso: ogni tratto conta per la sua parte di tempo di uso.
        rise = 0.0
        for a, b in zip(samples[i:-1], samples[i + 1:]):
            span = b[0] - a[0]
            if span <= 0:
                continue
            rise += (b[1] - a[1]) * work_millis(_from_ms(a[0]), _from_ms(b[0]), wd, tz) / span
        span_ms = work_millis(_from_ms(ref[0]), _from_ms(last[0]), wd, tz)
        if span_ms < min_true_ms:
            return None
    else:
        rise = last[1] - ref[1]
        span_ms = true_ms
    rate = max(0.0, rise) / (span_ms / _HOUR_MS)
    return (rate, true_ms) if math.isfinite(rate) else None


def recent_per_hour(samples: list, now: datetime, is_long: bool, work_days: int = 7, tz=None) -> float | None:
    """Punti all'ora (di uso) del ritmo recente, oppure None se i dati non bastano. tz None = fuso del PC."""
    r = _recent_rate(samples, now, is_long, work_days, tz)
    return r[0] if r else None


def enrich(w: Window, ws: WindowState | None, work_days: int, now: datetime, tz=None) -> Window:
    """La finestra con il ritmo recente e i giorni di uso (solo per i periodi lunghi; le sessioni restano a 7).

    Senza durata nota (es. crediti di Perplexity, Grok senza inizio periodo) niente ritmo recente (mod. 54).
    """
    if w.is_info:
        return w
    wd = work_days if w.is_long and 4 <= work_days <= 6 else 7
    r = _recent_rate(ws.samples, now, w.is_long, wd, tz) if ws is not None and w.length is not None else None
    return replace(w, recent_per_hour=r[0] if r else None, recent_hours=r[1] / _HOUR_MS if r else None,
                   work_days=wd)


def enrich_all(windows: list[Window], state: dict, work_days: int, now: datetime, tz=None) -> list[Window]:
    return [enrich(w, state.get(w.key), work_days, now, tz) for w in windows]
