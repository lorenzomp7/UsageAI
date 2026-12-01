"""Storico di 30 giorni (mod. 21), come android/.../StoricoLogic.kt e Storico.kt.

File %APPDATA%\\UsageAI\\storico.txt, una riga per misura:
``<t_epoch_s>;<chiave>;<u con un decimale e il punto>;<reset_epoch_s o vuoto>``.
Una misura si salva se è la prima della sua chiave, se il valore è cambiato di almeno 0,1, se il reset è
cambiato o se è passata almeno 1 ora dall'ultima. Si tengono 30 giorni e al massimo circa 1 MB.
Un errore dello storico non ferma mai il controllo.
"""
from __future__ import annotations

import logging
import math
import threading
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

from .core import PROVIDER_NAMES, Window, expected_utilization, round_pct
from .workdays import _local_date, _midnight

STORICO_DAYS = 30
STORICO_MAX_BYTES = 1_000_000
STORICO_KEEP_BYTES = 900_000
FILE_NAME = "storico.txt"
_RESET_TOLERANCE_S = 30 * 60   # come _same_window in core.py
_DAYS_IT = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]

log = logging.getLogger("usageai")
_lock = threading.Lock()   # lettore e scrittore: il controllo e la finestra Storico


@dataclass(frozen=True)
class Punto:
    t: int               # istante, secondi
    key: str
    u: float             # % usata
    reset: int | None    # reset della finestra, secondi


def _epoch(d: datetime | None) -> int | None:
    return None if d is None else int(d.timestamp())


def storico_line(p: Punto) -> str:
    key = p.key.replace(";", "_").replace("\n", "_").replace("\r", "_")
    return f"{p.t};{key};{p.u:.1f};{'' if p.reset is None else p.reset}"


def _int(s: str) -> int | None:
    s = s.strip()
    if not s or not (s.isdigit() or (s[0] == "-" and s[1:].isdigit())):
        return None
    return int(s)


def parse_storico_line(s: str) -> Punto | None:
    """Una riga del file; None se è rovinata (campi in più o in meno, numeri non validi, chiave vuota)."""
    parts = s.rstrip("\r\n").split(";")
    if len(parts) != 4:
        return None
    t = _int(parts[0])
    if t is None or not parts[1]:
        return None
    try:
        u = float(parts[2])
    except ValueError:
        return None
    if not math.isfinite(u):
        return None
    if parts[3] == "":
        reset = None
    else:
        reset = _int(parts[3])
        if reset is None:
            return None
    return Punto(t, parts[1], u, reset)


def _stesso_reset(a: int | None, b: int | None) -> bool:
    if a is None or b is None:
        return a is None and b is None
    return abs(a - b) <= _RESET_TOLERANCE_S


def should_store(last: Punto | None, p: Punto) -> bool:
    if last is None:
        return True
    if abs(p.u - last.u) >= 0.1 - 1e-6:   # 1e-6: 50,3 − 50,2 in virgola mobile fa 0,0999…
        return True
    if not _stesso_reset(last.reset, p.reset):
        return True
    return p.t - last.t >= 3600


def prune_storico(lines: list[str], now: datetime, max_bytes: int = STORICO_KEEP_BYTES) -> list[str]:
    """Toglie le righe rovinate e quelle di oltre 30 giorni, poi tiene le più nuove entro max_bytes."""
    limit = int(now.timestamp()) - STORICO_DAYS * 86_400
    valid = []
    for line in lines:
        p = parse_storico_line(line)
        if p is not None and p.t >= limit:
            valid.append(line.rstrip("\r\n"))
    total, start = 0, len(valid)
    while start > 0:
        size = len(valid[start - 1].encode("utf-8")) + 1
        if total + size > max_bytes:
            break
        total += size
        start -= 1
    return valid[start:]


def periodo_punti(points: list[Punto], w: Window, now: datetime) -> list[Punto]:
    """Periodo attuale (da reset − durata, stesso reset entro 30 min) se noti, altrimenti gli ultimi 30 giorni."""
    now_s = int(now.timestamp())
    mine = [p for p in points if p.key == w.key and p.t <= now_s]
    if w.resets_at is None or not w.length or w.length <= timedelta(0):
        limit = now_s - STORICO_DAYS * 86_400
        return [p for p in mine if p.t >= limit]
    start = int((w.resets_at - w.length).timestamp())
    reset = int(w.resets_at.timestamp())
    return [p for p in mine if p.t >= start and _stesso_reset(p.reset, reset)]


def ideal_curve(w: Window, now: datetime, steps: int = 48, tz=None) -> list[tuple[int, float]]:
    """Diagonale del ritmo costante (secondi, %), con le mezzanotti se i giorni di uso sono meno di 7.

    Vuota senza reset o durata; non dipende da now (tenuto come su Android).
    """
    if w.resets_at is None or not w.length or w.length <= timedelta(0) or steps < 1:
        return []
    reset = w.resets_at.astimezone(timezone.utc)
    start = reset - w.length
    len_ms = int(w.length / timedelta(milliseconds=1))
    start_ms = int(start.timestamp() * 1000)
    times = {start_ms + len_ms * i // steps for i in range(steps + 1)}
    if w.is_long and w.work_days < 7:
        day = _local_date(start, tz) + timedelta(days=1)
        while True:
            m = _midnight(day, tz)
            if m >= reset:
                break
            times.add(int(m.timestamp() * 1000))
            day += timedelta(days=1)
    out = []
    for ms in sorted(times):
        v = expected_utilization(w, datetime.fromtimestamp(ms / 1000, timezone.utc), tz)
        if v is not None:
            out.append((ms // 1000, v))
    return out


def chart_xy(t: int, u: float, start: int, end: int, width: float, height: float, pad: float) -> tuple[float, float]:
    """Coordinate nel grafico; la % è limitata a 0..100 e il tempo al periodo mostrato."""
    fx = min(1.0, max(0.0, (t - start) / (end - start))) if end > start else 0.0
    fu = min(100.0, max(0.0, u if math.isfinite(u) else 0.0)) / 100.0
    return pad + fx * (width - 2 * pad), height - pad - fu * (height - 2 * pad)


# ---------- file ----------

def registra(folder: Path, windows: list[Window], now: datetime) -> None:
    """Aggiunge le misure delle finestre lette in questo controllo (non le righe informative). Mai eccezioni."""
    try:
        with _lock:
            _registra(Path(folder) / FILE_NAME, windows, now)
    except Exception:
        log.exception("storico: misura non salvata")


def _read_lines(path: Path) -> list[str]:
    try:
        return path.read_text(encoding="utf-8", errors="replace").splitlines()
    except FileNotFoundError:
        return []


def _serve_a_capo(path: Path) -> bool:
    """Vero se il file non è vuoto e non finisce con un a capo (ultima riga troncata, o NUL dopo uno
    spegnimento improvviso): la riga nuova non deve attaccarsi a quella rovinata."""
    try:
        with path.open("rb") as f:
            f.seek(0, 2)
            if f.tell() == 0:
                return False
            f.seek(-1, 2)
            return f.read(1) != b"\n"
    except FileNotFoundError:
        return False


def _registra(path: Path, windows: list[Window], now: datetime) -> None:
    lines = _read_lines(path)
    last: dict[str, Punto] = {}
    first: Punto | None = None   # la prima riga valida: una prima riga rovinata non ferma la potatura
    for line in lines:
        p = parse_storico_line(line)
        if p is not None:
            last[p.key] = p
            first = first or p
    t = int(now.timestamp())
    nuove = []
    for w in windows:
        if w.is_info or not math.isfinite(w.utilization):
            continue
        line = storico_line(Punto(t, w.key, w.utilization, _epoch(w.resets_at)))
        p = parse_storico_line(line)   # così si confronta la misura come sarà riletta
        if p is None or not should_store(last.get(p.key), p):
            continue
        last[p.key] = p
        nuove.append(line)
    if nuove:
        prima = "\n" if _serve_a_capo(path) else ""
        with path.open("a", encoding="utf-8", newline="\n") as f:
            f.write(prima + "".join(x + "\n" for x in nuove))
    # Si riscrive solo oltre 1 MB o quando la prima riga valida ha più di 31 giorni (un giorno di margine, per
    # non riscrivere il file a ogni controllo); chi legge guarda comunque solo 30 giorni.
    old = first is not None and first.t < t - (STORICO_DAYS + 1) * 86_400
    if old or (path.exists() and path.stat().st_size > STORICO_MAX_BYTES):
        kept = prune_storico(lines + nuove, now, STORICO_KEEP_BYTES)
        tmp = path.with_suffix(".tmp")
        tmp.write_text("".join(x + "\n" for x in kept), encoding="utf-8", newline="\n")
        tmp.replace(path)


def punti(folder: Path) -> list[Punto]:
    """Tutte le misure salvate, in ordine di file (le righe rovinate si saltano)."""
    try:
        with _lock:
            lines = _read_lines(Path(folder) / FILE_NAME)
    except OSError:
        return []
    return [p for p in (parse_storico_line(x) for x in lines) if p is not None]


def togli(folder: Path, drop) -> int:
    """Toglie le misure con drop(chiave) vero (es. un account in più tolto, mod. 20 e 60); le altre righe, anche
    quelle rovinate, restano (le vuote no). Riscrive il file solo se cambia qualcosa. Restituisce le misure tolte.
    Come togliDalloStorico su Android. Mai eccezioni."""
    try:
        with _lock:
            path = Path(folder) / FILE_NAME
            lines = _read_lines(path)
            kept = [x for x in lines if (lambda p: p is None or not drop(p.key))(parse_storico_line(x))]
            removed = len(lines) - len(kept)
            if removed:
                tmp = path.with_suffix(".tmp")
                tmp.write_text("".join(x + "\n" for x in kept if x), encoding="utf-8", newline="\n")
                tmp.replace(path)
            return removed
    except Exception:
        log.exception("storico: misure non tolte")
        return 0


# ---------- testi (uguali su Android) ----------

def _quando(epoch_s: int, tz=None) -> str:
    t = datetime.fromtimestamp(epoch_s, timezone.utc).astimezone(tz)
    return f"{_DAYS_IT[t.weekday()]} {t.day:02d}/{t.month:02d} {t.hour:02d}:{t.minute:02d}"


def giorno(epoch_s: int, tz=None) -> str:
    """«lun 16/11», per le date sotto il grafico."""
    t = datetime.fromtimestamp(epoch_s, timezone.utc).astimezone(tz)
    return f"{_DAYS_IT[t.weekday()]} {t.day:02d}/{t.month:02d}"


def intervallo(w: Window, now: datetime) -> tuple[int, int, bool]:
    """(inizio, fine, periodo noto): il periodo della finestra, oppure gli ultimi 30 giorni."""
    if w.resets_at is not None and w.length and w.length > timedelta(0):
        return int((w.resets_at - w.length).timestamp()), int(w.resets_at.timestamp()), True
    t = int(now.timestamp())
    return t - STORICO_DAYS * 86_400, t, False


def _misure(n: int) -> str:
    return "1 misura" if n == 1 else f"{n} misure"


def intestazione(w: Window, mine: list[Punto], now: datetime, tz=None) -> str:
    """«Dal lun 16/11 09:00 al lun 23/11 09:00 · 42 misure» oppure «Ultimi 30 giorni · N misure»."""
    start, end, periodo = intervallo(w, now)
    if periodo:
        return f"Dal {_quando(start, tz)} al {_quando(end, tz)} · {_misure(len(mine))}"
    return f"Ultimi {STORICO_DAYS} giorni · {_misure(len(mine))}"


def descrizione(w: Window, mine: list[Punto], now: datetime, tz=None) -> str:
    """«Storico di Claude · Settimana: 42 misure, ultima 63%, ritmo costante 57%»."""
    parts = [_misure(len(mine))]
    if mine:
        parts.append(f"ultima {round_pct(mine[-1].u)}%")
    exp = expected_utilization(w, now, tz)
    if exp is not None:
        parts.append(f"ritmo costante {round_pct(exp)}%")
    return f"Storico di {PROVIDER_NAMES.get(w.provider, w.provider)} · {w.label}: {', '.join(parts)}"


VUOTO = "Nessuna misura in questo periodo: i punti si aggiungono a ogni controllo."
LEGENDA = "Linea: consumo misurato · Tratteggio: ritmo costante"
