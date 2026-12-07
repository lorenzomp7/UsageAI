"""Ore di silenzio (mod. 38): di notte passano solo gli avvisi critici, gli altri aspettano la fine.

È la stessa logica di DeliveryLogic.kt dell'app Android (isQuiet, routeAlerts, quietSummary).
Pulsanti e gruppi nelle notifiche (mod. 26) qui non ci sono: pystray non ha azioni nelle notifiche.
La coda è salvata in silenzio.json, così sopravvive a un riavvio, e si svuota al primo controllo
dopo la fine del silenzio.
"""
from __future__ import annotations

import json
import os
import threading
import time
from datetime import datetime, timedelta
from pathlib import Path

from .core import Window, parse_datetime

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


def _window_of(alert_key: str, windows) -> Window | None:
    """La finestra dell'avviso: la chiave più lunga uguale alla chiave dell'avviso o suo prefisso (come windowKeyOf)."""
    best = None
    for w in windows:
        if (alert_key == w.key or alert_key.startswith(w.key + ":")) and (best is None or len(w.key) > len(best.key)):
            best = w
    return best


def route(alerts: list, queue: list[dict], now: datetime, settings, tz=None, windows=()
          ) -> tuple[list, list[dict], list[dict]]:
    """Divide gli avvisi di un controllo: (da mostrare subito, coda da salvare, usciti dalla coda).

    Nelle ore di silenzio passano solo gli avvisi critici; gli altri vanno in coda (stessa chiave:
    vince l'ultimo). Fuori dal silenzio passano tutti e la coda si svuota nel terzo elemento,
    da cui nasce il riassunto. Ogni elemento della coda è {"key", "title", "text", "at" (secondi),
    "window", "resets_at", "expires_at"}: la finestra dell'avviso, il suo reset e la scadenza dei crediti
    (mod. 52), presi da windows (None se non c'è).
    """
    kept = _fresh(queue, now)
    if not (settings.quiet_enabled and is_quiet(now, settings.quiet_start, settings.quiet_end, tz)):
        return list(alerts), [], kept
    nxt = kept
    for a in alerts:
        if a.critical:
            continue
        w = _window_of(a.key, windows)
        nxt = [e for e in nxt if e["key"] != a.key]
        nxt.append({"key": a.key, "title": a.title, "text": a.text, "at": now.timestamp(),
                    "window": w.key if w is not None else None,
                    "resets_at": w.resets_at.isoformat() if w is not None and w.resets_at else None,
                    "expires_at": w.expires_at.isoformat() if w is not None and w.expires_at else None})
    return [a for a in alerts if a.critical], nxt, []


def drop_stale(items: list[dict], now: datetime) -> list[dict]:
    """Gli avvisi usciti dalla coda che valgono ancora: si scartano quelli il cui reset è già passato
    (la finestra è cambiata, l'avviso non è più vero) e i crediti in scadenza già scaduti (mod. 52).
    Su Windows non c'è «Silenzia fino al reset»."""
    out = []
    for e in items:
        reset = parse_datetime(e.get("resets_at"))
        expires = parse_datetime(e.get("expires_at"))
        if (reset is None or reset > now) and (expires is None or expires > now):
            out.append(e)
    return out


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


# Rev. 6 (CI Windows): su Windows un os.replace su silenzio.json mentre un altro thread lo scrive o lo legge dà
# PermissionError; il nome unico del temporaneo non basta. Un lock per letture e scritture della coda.
_coda = threading.Lock()
_TENTATIVI = 5   # letture e replace di silenzio.json ritentati su PermissionError
_PAUSA_S = 0.05


class CodaNonLetta(OSError):
    """Rev. 7 (D49): silenzio.json c'è ma non si legge (aperto da un altro programma anche dopo i tentativi, o un altro
    errore di sistema). Non è una coda vuota: chi la riceve non deve sovrascrivere il file."""


def _leggi_coda(path: Path) -> str | None:
    """Testo di silenzio.json, da chiamare con _coda già preso. File mancante → None; PermissionError (antivirus,
    OneDrive) ritentato _TENTATIVI volte con pause di _PAUSA_S, poi CodaNonLetta; un altro OSError → CodaNonLetta."""
    for tentativo in range(_TENTATIVI):
        try:
            return path.read_text(encoding="utf-8")
        except FileNotFoundError:
            return None
        except PermissionError as e:
            if tentativo == _TENTATIVI - 1:
                raise CodaNonLetta(f"{path.name} non letto: {e}") from e
            time.sleep(_PAUSA_S)
        except OSError as e:
            raise CodaNonLetta(f"{path.name} non letto: {e}") from e
    return None   # non si arriva qui


def load_queue(folder: Path) -> list[dict]:
    """Legge la coda; un file mancante o rovinato vale come coda vuota. Rev. 7 (D49): un file che c'è ma non si
    legge non è vuoto: CodaNonLetta (un OSError)."""
    try:
        with _coda:
            testo = _leggi_coda(Path(folder) / QUEUE_FILE)
    except UnicodeDecodeError:
        return []
    if testo is None:
        return []
    try:
        raw = json.loads(testo)
    except ValueError:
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
        window = e.get("window") if isinstance(e.get("window"), str) else None
        resets_at = e.get("resets_at") if isinstance(e.get("resets_at"), str) else None
        expires_at = e.get("expires_at") if isinstance(e.get("expires_at"), str) else None
        out.append({"key": key, "title": title, "text": text, "at": float(at), "window": window,
                    "resets_at": resets_at, "expires_at": expires_at})
    return out


def save_queue(folder: Path, queue: list[dict]) -> None:
    """Scrittura atomica come storage._write_json: lock, temporaneo con nome unico, replace ritentato fino a 5 volte
    (50 ms) se il file è aperto da un altro programma (antivirus, OneDrive); se fallisce il temporaneo si cancella."""
    path = Path(folder) / QUEUE_FILE
    testo = json.dumps(queue, indent=2, ensure_ascii=False)
    with _coda:
        tmp = path.with_name(f"{path.name}.{os.getpid()}.{threading.get_ident()}.tmp")   # rev. 6: nome unico
        try:
            tmp.write_text(testo, encoding="utf-8")
            for tentativo in range(_TENTATIVI):
                try:
                    os.replace(tmp, path)
                    return
                except PermissionError:
                    if tentativo == _TENTATIVI - 1:
                        raise
                    time.sleep(_PAUSA_S)
        except BaseException:
            tmp.unlink(missing_ok=True)
            raise


def registro_salvataggio(falliti_prima: int, riuscito: bool) -> str:
    """Mod. 67 (N10): cosa scrivere nel registro dopo un salvataggio di silenzio.json, dati i salvataggi di fila già
    falliti. "errore" al primo fallimento (traccia completa), "" ai fallimenti dopo (stesso errore, niente righe
    ripetute), "ripreso" al primo salvataggio riuscito dopo uno o più fallimenti, "" se va tutto bene."""
    if riuscito:
        return "ripreso" if falliti_prima > 0 else ""
    return "errore" if falliti_prima == 0 else ""


def unisci_coda(dal_file: list[dict], in_memoria: list[dict]) -> list[dict]:
    """Rev. 7 (D49): la coda letta finalmente da silenzio.json unita a quella tenuta in memoria mentre non si leggeva:
    prima le voci del file con una chiave che in memoria non c'è, poi quelle in memoria (a parità di chiave vince la
    memoria, più recente)."""
    chiavi = {e["key"] for e in in_memoria}
    return [e for e in dal_file if e["key"] not in chiavi] + list(in_memoria)
