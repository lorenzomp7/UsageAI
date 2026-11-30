"""Giorni di uso a settimana (mod. 3), come android/.../WorkDays.kt.

Con 7 giorni il tempo è quello vero; con 6, 5 o 4 contano solo lun-sab, lun-ven o lun-gio.
I confini dei giorni sono a mezzanotte locale (ora legale compresa). Non importa nulla da core.
"""
from __future__ import annotations

from datetime import date, datetime, timedelta, timezone

WORK_DAY_OPTIONS = [(7, "Tutti i giorni (7)"), (6, "Lun-sab (6)"), (5, "Lun-ven (5)"), (4, "Lun-gio (4)")]
_MS = timedelta(milliseconds=1)


def is_work_day(weekday0: int, work_days: int) -> bool:
    """weekday0: 0 = lunedì … 6 = domenica (come datetime.weekday())."""
    return work_days >= 7 or weekday0 + 1 <= work_days


def _local_date(t: datetime, tz) -> date:
    return t.astimezone(tz).date()


def _midnight(d: date, tz) -> datetime:
    """Mezzanotte locale del giorno d (tz None = fuso del PC), in UTC.

    In UTC perché Python sottrae e confronta «a orologio» due orari con lo stesso fuso: con l'ora legale sbaglierebbe.
    """
    local = datetime(d.year, d.month, d.day).astimezone() if tz is None else datetime(d.year, d.month, d.day, tzinfo=tz)
    return local.astimezone(timezone.utc)


def work_millis(a: datetime, b: datetime, work_days: int, tz=None) -> int:
    """Millisecondi di uso fra a e b: 0 se b non viene dopo a; con 7 giorni i millisecondi veri."""
    a, b = a.astimezone(timezone.utc), b.astimezone(timezone.utc)
    if not b > a:
        return 0
    if work_days >= 7:
        return int((b - a) // _MS)
    total = 0
    day, last = _local_date(a, tz), _local_date(b, tz)
    while day <= last:
        if is_work_day(day.weekday(), work_days):
            start, end = _midnight(day, tz), _midnight(day + timedelta(days=1), tz)
            lo, hi = max(start, a), min(end, b)
            if hi > lo:
                total += int((hi - lo) // _MS)
        day += timedelta(days=1)
    return total


def plus_work_millis(a: datetime, ms: int, work_days: int, tz=None) -> datetime:
    """L'istante che viene ms millisecondi di uso dopo a, saltando i giorni non attivi (al massimo 400 giorni)."""
    if work_days >= 7 or ms <= 0:
        return a + timedelta(milliseconds=max(ms, 0))
    left, cursor, day = ms, a.astimezone(timezone.utc), _local_date(a, tz)
    for _ in range(400):
        end = _midnight(day + timedelta(days=1), tz)
        if is_work_day(day.weekday(), work_days):
            available = int((end - cursor) // _MS)
            if left <= available:
                return cursor + timedelta(milliseconds=left)
            left -= available
        cursor, day = end, day + timedelta(days=1)
    return cursor
