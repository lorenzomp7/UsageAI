"""La finestra più critica (mod. 6), come android/.../Critical.kt.

Ordine: prima le finestre esaurite (% più alta prima), poi quelle che al ritmo attuale finiscono
prima del reset (la più vicina prima), poi le altre (% più alta prima). A parità, l'ordine dei
servizi (quelli sconosciuti in fondo) e poi l'ordine originale.
"""
from __future__ import annotations

from datetime import datetime

from .core import PROVIDER_NAMES, Window
from .forecast import forecast

_ORDER = list(PROVIDER_NAMES)


def _pos(provider: str) -> int:
    return _ORDER.index(provider) if provider in _ORDER else len(_ORDER)


def critical_first(windows: list[Window], now: datetime) -> list[Window]:
    def key(w: Window):
        if w.utilization >= 100:
            return 0, -w.utilization, _pos(w.provider)
        f = forecast(w, now)
        if f is not None and f.runs_out_at is not None:
            return 1, f.runs_out_at.timestamp(), _pos(w.provider)
        return 2, -w.utilization, _pos(w.provider)
    return sorted((w for w in windows if not w.is_info), key=key)   # sorted è stabile


def most_critical(windows: list[Window], now: datetime) -> Window | None:
    ordered = critical_first(windows, now)
    return ordered[0] if ordered else None


def critical_reason(w: Window, now: datetime) -> str | None:
    """Motivo breve («esaurita», «finisce prima del reset») o None."""
    if w.utilization >= 100:
        return "esaurita"
    f = forecast(w, now)
    if f is not None and f.runs_out_at is not None:
        return "finisce prima del reset"
    return None
