"""Ore di silenzio (mod. 38): di notte passano solo gli avvisi critici, gli altri aspettano la fine.

È la stessa logica di DeliveryLogic.kt dell'app Android (isQuiet, routeAlerts, quietSummary).
Pulsanti e gruppi nelle notifiche (mod. 26) qui non ci sono: pystray non ha azioni nelle notifiche.
La coda è salvata in silenzio.json, così sopravvive a un riavvio, e si svuota al primo controllo
dopo la fine del silenzio.
"""
from __future__ import annotations

import json
from datetime import datetime, timedelta
from pathlib import Path

QUEUE_FILE = "silenzio.json"
MAX_AGE = timedelta(hours=24)   # gli avvisi in coda da più di 24 ore si scartano
SUMMARY_LINES = 5


def is_quiet(now: datetime, start: int, end: int, tz=None) -> bool:
    """True se now cade nelle ore di silenzio, in ora locale (tz=None: fuso del computer).

    Con inizio prima della fine vale [inizio, fine); altrimenti il silenzio passa la mezzanotte
    (ora >= inizio oppure ora < fine). Inizio uguale alla fine: mai silenzio.
    """
    if start == end:
        return False
    h = now.astimezone(tz).hour
    if start < end:
        return start <= h < end
    return h >= start or h < end


def _fresh(queue: list[dict], now: datetime) -> list[dict]:
    limit = (now - MAX_AGE).timestamp()
    return [e for e in queue if e["at"] >= limit]


def route(alerts: list, queue: list[dict], now: datetime, settings, tz=None
          ) -> tuple[list, list[dict], list[dict]]:
    """Divide gli avvisi di un controllo: (da mostrare subito, coda da salvare, usciti dalla coda).

    Nelle ore di silenzio passano solo gli avvisi critici; gli altri vanno in coda (stessa chiave:
    vince l'ultimo). Fuori dal silenzio passano tutti e la coda si svuota nel terzo elemento,
    da cui nasce il riassunto. Ogni elemento della coda è {"key", "title", "text", "at"} (secondi).
    """
    kept = _fresh(queue, now)
    if not (settings.quiet_enabled and is_quiet(now, settings.quiet_start, settings.quiet_end, tz)):
        return list(alerts), [], kept
    nxt = kept
    for a in alerts:
        if a.critical:
            continue
        nxt = [e for e in nxt if e["key"] != a.key]
        nxt.append({"key": a.key, "title": a.title, "text": a.text, "at": now.timestamp()})
    return [a for a in alerts if a.critical], nxt, []


def summary(items: list[dict]) -> tuple[str, str] | None:
    """Titolo e testo del riassunto di fine silenzio, o None se la coda era vuota."""
    if not items:
        return None
    n = len(items)
    title = ("UsageAI: 1 avviso durante le ore di silenzio" if n == 1
             else f"UsageAI: {n} avvisi durante le ore di silenzio")
    lines = [e["title"] for e in items[:SUMMARY_LINES]]
    if n > SUMMARY_LINES:
        lines.append(f"…e altri {n - SUMMARY_LINES}")
    return title, "\n".join(lines)


def load_queue(folder: Path) -> list[dict]:
    """Legge la coda; un file mancante o rovinato vale come coda vuota."""
    try:
        raw = json.loads((Path(folder) / QUEUE_FILE).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    out = []
    for e in raw if isinstance(raw, list) else []:
        if not isinstance(e, dict):
            continue
        key, title, at = e.get("key"), e.get("title"), e.get("at")
        if not isinstance(key, str) or not isinstance(title, str):
            continue
        if not isinstance(at, (int, float)) or isinstance(at, bool):
            continue
        text = e.get("text") if isinstance(e.get("text"), str) else ""
        out.append({"key": key, "title": title, "text": text, "at": float(at)})
    return out


def save_queue(folder: Path, queue: list[dict]) -> None:
    path = Path(folder) / QUEUE_FILE
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(queue, indent=2, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)
