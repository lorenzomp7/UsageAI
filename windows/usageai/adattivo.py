"""Controllo adattivo (mod. 32, solo Windows): ogni quanto controllare, da 2 a 30 minuti secondo l'uso.

Tabella da CodexBar (docs/refresh-loop.md, «Adaptive mode»: vale la prima riga che corrisponde), adattata a
Windows (D19):

| Condizione                                                         | Minuti |
|--------------------------------------------------------------------|--------|
| PC a batteria, o inattivo (niente tastiera né mouse) da più di 1 h  | 30     |
| Interazione con UsageAI da al massimo 5 minuti (anche nel futuro)   | 2      |
| Interazione da al massimo 1 ora                                     | 5      |
| Claude Code o Codex hanno scritto un log meno di 5 minuti fa        | 5      |
| Interazione da 1 a 4 ore                                            | 15     |
| Nessuna interazione, o da più di 4 ore                              | 30     |

«Interazione» = clic sull'icona (la voce predefinita è «Aggiorna ora»), «Aggiorna ora» dal menu o salvataggio
delle Impostazioni: pystray non segnala l'apertura del menu.

Privacy: dei log di Claude Code e Codex si leggono solo i nomi e le date dei file (stat), mai il contenuto, al
massimo 200 file di Claude Code e 200 di Codex per controllo.
"""
from __future__ import annotations

import logging
import os
import sys
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

log = logging.getLogger("usageai")

MINIMO_MIN = 2
MASSIMO_MIN = 30
INATTIVO_S = 3600            # PC inattivo da più di 1 ora: come a batteria
ATTIVITA_RECENTE = timedelta(minutes=5)
VOCI_MAX = 200               # voci delle cartelle dei log guardate al massimo per controllo, per Claude e per Codex


def ritardo_min(now: datetime, ultima_interazione: datetime | None, ultima_attivita: datetime | None,
                a_batteria: bool, inattivo_s: float | None) -> int:
    """Minuti fino al prossimo controllo: la prima riga della tabella che vale. Sempre fra 2 e 30."""
    if a_batteria or (inattivo_s is not None and inattivo_s > INATTIVO_S):
        return MASSIMO_MIN
    trascorso = (now - ultima_interazione) if ultima_interazione is not None else None
    if trascorso is not None and trascorso <= timedelta(minutes=5):   # anche nel futuro (orologio spostato)
        return MINIMO_MIN
    if trascorso is not None and trascorso <= timedelta(hours=1):
        return 5
    if ultima_attivita is not None and now - ultima_attivita < ATTIVITA_RECENTE:
        return 5
    if trascorso is not None and trascorso <= timedelta(hours=4):
        return 15
    return MASSIMO_MIN


def _cartelle_del_giorno(sessions: Path, giorni: list[date]) -> list[Path]:
    """Codex scrive in sessions/AAAA/MM/GG: solo le cartelle di oggi e di ieri."""
    return [sessions / f"{g.year:04d}" / f"{g.month:02d}" / f"{g.day:02d}" for g in giorni]


def _voci(d: Path, resto: list[int] | None = None):
    """(percorso, è una cartella, data di modifica) delle voci di d, una alla volta, solo nomi e date (os.scandir:
    su Windows la data arriva con l'elenco). Con `resto` ogni voce costa 1 e ci si ferma a 0."""
    try:
        with os.scandir(d) as it:
            for e in it:
                if resto is not None:
                    if resto[0] <= 0:
                        return
                    resto[0] -= 1
                try:
                    yield Path(e.path), e.is_dir(), e.stat().st_mtime
                except OSError:
                    continue
    except OSError:
        return


PROGETTI_MAX = 2000          # cartelle dei progetti di Claude Code elencate al massimo (solo nomi e date)
_RECENTI: dict[str, float] = {}   # progetto di Claude Code → data del suo .jsonl più recente all'ultimo controllo


def attivita_locale(now: datetime, cartelle_c, cartelle_x, limite: int = VOCI_MAX, tz=None,
                    memoria: dict | None = None) -> datetime | None:
    """Data di modifica più recente dei log *.jsonl di Claude Code e Codex di oggi e ieri, o None.

    Solo nomi e date dei file (nessun contenuto letto). Limite separato: al massimo `limite` file di Claude Code e
    `limite` file di Codex, così tanti progetti di Claude Code non lasciano Codex senza controllo.
    Claude Code: le cartelle dei progetti (al massimo PROGETTI_MAX, solo nomi e date) in ordine di data del loro
    .jsonl più recente visto al controllo prima (un file che cresce non cambia la data della cartella), poi della
    cartella; poi i loro file. Codex: le cartelle sessions/AAAA/MM/GG di oggi e di ieri. Un file modificato prima di
    ieri non conta. `memoria`: le date dei .jsonl per progetto fra un controllo e l'altro (per i test).
    """
    memoria = _RECENTI if memoria is None else memoria
    oggi = now.astimezone(tz).date()
    giorni = [oggi, oggi - timedelta(days=1)]
    inizio = datetime.combine(giorni[-1], datetime.min.time(), tzinfo=now.astimezone(tz).tzinfo).timestamp()
    migliore: list[float] = []

    # Claude Code
    resto = [max(0, limite)]
    progetti: list[tuple[float, Path]] = []
    elencati = [PROGETTI_MAX]
    for base in cartelle_c:
        for d, cartella, m in _voci(Path(base), elencati):
            if cartella:
                progetti.append((max(m, memoria.get(str(d), 0.0)), d))
    visto: dict[str, float] = {}
    for _, d in sorted(progetti, key=lambda x: -x[0]):
        if resto[0] <= 0:
            break
        for f, cartella, m in _voci(d, resto):
            if not cartella and f.suffix == ".jsonl":
                if visto.get(str(d), -1.0) < m:   # il .jsonl più recente del progetto in questo controllo
                    visto[str(d)] = m
                if m >= inizio:
                    migliore.append(m)
    # la memoria tiene solo i progetti che ci sono ancora; quelli non guardati questa volta restano come prima
    nuova = {str(d): memoria[str(d)] for _, d in progetti if str(d) in memoria}
    nuova.update(visto)
    memoria.clear()
    memoria.update(nuova)

    # Codex: limite tutto suo
    resto = [max(0, limite)]
    for base in cartelle_x:
        for d in _cartelle_del_giorno(Path(base) / "sessions", giorni):
            for f, cartella, m in _voci(d, resto):
                if not cartella and f.suffix == ".jsonl" and m >= inizio:
                    migliore.append(m)
    if not migliore:
        return None
    return datetime.fromtimestamp(max(migliore), tz=timezone.utc)


def stato_alimentazione() -> tuple[bool, float | None]:
    """(a batteria, secondi senza tastiera né mouse). Su Windows con GetSystemPowerStatus e GetLastInputInfo;
    altrove, o se le chiamate non riescono, (False, None)."""
    if sys.platform != "win32":
        return False, None
    try:
        import ctypes
        from ctypes import wintypes

        class SYSTEM_POWER_STATUS(ctypes.Structure):
            _fields_ = [("ACLineStatus", ctypes.c_ubyte), ("BatteryFlag", ctypes.c_ubyte),
                        ("BatteryLifePercent", ctypes.c_ubyte), ("SystemStatusFlag", ctypes.c_ubyte),
                        ("BatteryLifeTime", wintypes.DWORD), ("BatteryFullLifeTime", wintypes.DWORD)]

        class LASTINPUTINFO(ctypes.Structure):
            _fields_ = [("cbSize", wintypes.UINT), ("dwTime", wintypes.DWORD)]

        k32, u32 = ctypes.windll.kernel32, ctypes.windll.user32
        ps = SYSTEM_POWER_STATUS()
        batteria = bool(k32.GetSystemPowerStatus(ctypes.byref(ps))) and ps.ACLineStatus == 0
        lii = LASTINPUTINFO()
        lii.cbSize = ctypes.sizeof(LASTINPUTINFO)
        inattivo = None
        if u32.GetLastInputInfo(ctypes.byref(lii)):
            k32.GetTickCount.restype = wintypes.DWORD
            inattivo = ((k32.GetTickCount() - lii.dwTime) & 0xFFFFFFFF) / 1000.0   # il contatore riparte da 0
        return batteria, inattivo
    except Exception:
        return False, None


def attesa_s(app, now: datetime) -> float:
    """Secondi fino al prossimo controllo con l'adattivo acceso (si vede nel registro usageai.log)."""
    from . import costi
    try:
        attivita = attivita_locale(now, costi.cartelle_claude(), costi.cartelle_codex())
    except Exception:
        attivita = None
    batteria, inattivo = stato_alimentazione()
    minuti = ritardo_min(now, getattr(app, "ultima_interazione", None), attivita, batteria, inattivo)
    log.info("controllo adattivo: prossimo controllo fra %d min", minuti)
    return float(minuti * 60)
