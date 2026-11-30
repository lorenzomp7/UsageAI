"""Riga «Ritmo» dei periodi lunghi (mod. 2): riserva o deficit sul ritmo costante e budget per i giorni
che restano, «puoi usare l'8,6% al giorno fino al reset». Il budget è un testo, non un avviso.

Logica pura, come android/.../Ritmo.kt.
"""
from __future__ import annotations

from datetime import datetime, timedelta

from .core import Window, _reads_with_vowel, fmt_pct, pace_text
from .workdays import work_millis

_DAY_MS = 86_400_000


def pct_articolo1(v: float) -> str:
    """Percentuale con un decimale e l'articolo: «il 14,3%», «l'8,6%», «l'11,2%», «lo 0,5%», «l'80,0%»."""
    s = fmt_pct(v)
    try:
        whole = int(s.split(",")[0])
    except ValueError:
        return f"il {s}%"
    if whole == 0 and not s.startswith("-"):
        return f"lo {s}%"
    if whole > 0 and _reads_with_vowel(whole):
        return f"l'{s}%"
    return f"il {s}%"


def budget_text(w: Window, now: datetime, tz=None) -> str | None:
    """«puoi usare il 14,3% al giorno fino al reset»: quello che resta diviso i giorni (di uso) che restano.

    Con meno di un giorno: «puoi usare il 40,0% fino al reset». None se è esaurita, per le sessioni o senza reset.
    """
    if w.is_info or not w.is_long:
        return None
    if w.resets_at is None or not w.resets_at > now or w.utilization >= 100:
        return None
    left = 100.0 - w.utilization
    if w.work_days < 7:
        left_ms = work_millis(now, w.resets_at, w.work_days, tz)
    else:
        left_ms = (w.resets_at - now) // timedelta(milliseconds=1)
    days = left_ms / _DAY_MS
    if days < 1.0:
        return f"puoi usare {pct_articolo1(left)} fino al reset"
    suffix = "al giorno di uso" if w.work_days < 7 else "al giorno"
    return f"puoi usare {pct_articolo1(left / days)} {suffix} fino al reset"


def pace_line(w: Window, now: datetime, tz=None) -> str | None:
    """«in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset» (il budget solo se c'è)."""
    pace = pace_text(w, now, tz)
    if pace is None:
        return None
    budget = budget_text(w, now, tz)
    return f"{pace} · {budget}" if budget else pace
