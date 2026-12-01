"""Prossimi reset raggruppati per giorno (mod. 49): sottomenu «Prossimi reset».

È la stessa logica di ProssimiResetLogic.kt dell'app Android (upcomingResets → righe).
"""
from __future__ import annotations

from datetime import datetime, timedelta, timezone

from .core import Window, round_pct

_DAYS = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]
VUOTO = "Nessun reset nei prossimi 7 giorni"


def righe(windows: list[Window], now: datetime, tz=None, days: int = 7,
          max_n: int = 20) -> list[tuple[str, list[tuple[datetime, str]]]]:
    """I reset dei prossimi `days` giorni, in ordine di ora e raggruppati per giorno locale: «Oggi», «Domani»,
    poi «mer 03/12». Solo finestre con la percentuale e con il reset nel futuro; al massimo max_n righe.
    Ogni riga è (ora, «15:00 · Claude · Sessione 5 ore (82%)»)."""
    limit = now + timedelta(days=days)
    rows = sorted(((w, w.resets_at) for w in windows
                   if not w.is_info and w.resets_at is not None and now < w.resets_at <= limit),
                  key=lambda x: x[1])[:max_n]
    today = now.astimezone(tz).date()
    groups: dict[str, list[tuple[datetime, str]]] = {}
    for w, at in rows:
        t = at.astimezone(tz)
        d = t.date()
        if d == today:
            group = "Oggi"
        elif d == today + timedelta(days=1):
            group = "Domani"
        else:
            group = f"{_DAYS[d.weekday()]} {d:%d/%m}"
        groups.setdefault(group, []).append((at, f"{t:%H:%M} · {w.full_label} ({round_pct(w.utilization)}%)"))
    return list(groups.items())


def testi(windows: list[Window], now: datetime, tz=None) -> list[str]:
    """Le voci del sottomenu: i gruppi senza rientro, le righe con tre spazi; vuoto → una voce sola."""
    out: list[str] = []
    for group, rows in righe(windows, now, tz):
        out.append(group)
        out += [f"   {text}" for _, text in rows]
    return out or [VUOTO]


def voci(app, pystray) -> list:
    """Voci non cliccabili del sottomenu «Prossimi reset» (lette ogni volta che si apre il menu)."""
    windows = [w for ws in app.windows.values() for w in ws]
    return [pystray.MenuItem(t, None, enabled=False) for t in testi(windows, datetime.now(timezone.utc))]
