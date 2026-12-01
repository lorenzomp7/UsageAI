"""Dato fermo (mod. 7): da quando è fermo il dato di un servizio in errore.

È la stessa logica di DatoFermoLogic.kt dell'app Android (staleDataText → testo, windowHasError → ha_errore).
"""
from __future__ import annotations

import re
from dataclasses import replace
from datetime import datetime, timedelta

from .core import Window

# Account in più (B3): la chiave «claude:@2:five_hour» appartiene all'account «claude:@2».
_ACCOUNT = re.compile(r"^([^:]+:@\d+):")


def testo(fetched_at: datetime | None, now: datetime, min_age: timedelta, tz=None) -> str | None:
    """«dato di 45 min fa» sotto un'ora, «dato di 2 h fa» sotto 48 ore (ore per difetto), oltre
    «dato del 28/11 14:05». None se fetched_at manca o se il dato ha meno di min_age."""
    if fetched_at is None:
        return None
    age = now - fetched_at
    if age < min_age or age < timedelta(0):
        return None
    minutes = int(age.total_seconds() // 60)
    if minutes < 60:
        return f"dato di {minutes} min fa"
    if minutes < 48 * 60:
        return f"dato di {minutes // 60} h fa"
    return f"dato del {fetched_at.astimezone(tz):%d/%m %H:%M}"


def ha_errore(w: Window, error_keys) -> bool:
    """Vero se la finestra è di un servizio in errore (per gli account in più conta l'errore dell'account)."""
    m = _ACCOUNT.match(w.key)
    return (m.group(1) if m else w.provider) in error_keys


def timbra(ws: list[Window], now: datetime) -> list[Window]:
    """Le finestre appena lette con l'ora della lettura."""
    return [replace(w, fetched_at=now) for w in ws]


def min_age(interval_min: int) -> timedelta:
    """Oltre 2 controlli, e almeno 10 minuti (D7)."""
    return timedelta(minutes=max(10, 2 * interval_min))
