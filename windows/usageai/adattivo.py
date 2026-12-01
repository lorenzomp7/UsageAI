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
massimo 200 voci per controllo.
"""
from __future__ import annotations

import logging
import sys
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

log = logging.getLogger("usageai")

MINIMO_MIN = 2
MASSIMO_MIN = 30
INATTIVO_S = 3600            # PC inattivo da più di 1 ora: come a batteria
ATTIVITA_RECENTE = timedelta(minutes=5)
VOCI_MAX = 200               # voci delle cartelle dei log guardate al massimo per controllo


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


def _mtime(p: Path) -> float | None:
    try:
        st = p.stat()
    except OSError:
        return None
    return st.st_mtime


def _cartelle_del_giorno(sessions: Path, giorni: list[date]) -> list[Path]:
    """Codex scrive in sessions/AAAA/MM/GG: solo le cartelle di oggi e di ieri."""
    return [sessions / f"{g.year:04d}" / f"{g.month:02d}" / f"{g.day:02d}" for g in giorni]


def attivita_locale(now: datetime, cartelle_c, cartelle_x, limite: int = VOCI_MAX, tz=None) -> datetime | None:
    """Data di modifica più recente dei log *.jsonl di Claude Code e Codex di oggi e ieri, o None.

    Solo nomi e date dei file (nessun contenuto letto), al massimo `limite` voci in tutto. Claude Code: le cartelle
    dei progetti dalla modificata più di recente, poi i loro file. Codex: le cartelle sessions/AAAA/MM/GG di oggi e
    di ieri. Un file modificato prima di ieri non conta.
    """
    oggi = now.astimezone(tz).date()
    giorni = [oggi, oggi - timedelta(days=1)]
    inizio = datetime.combine(giorni[-1], datetime.min.time(), tzinfo=now.astimezone(tz).tzinfo).timestamp()
    resto = [max(0, limite)]
    migliore: list[float] = []

    def guarda(p: Path) -> None:
        if resto[0] <= 0:
            return
        resto[0] -= 1
        if p.suffix != ".jsonl":
            return
        m = _mtime(p)
        if m is not None and m >= inizio:
            migliore.append(m)

    def figli(d: Path):
        """Voci della cartella una alla volta (si smette di leggere appena finisce il limite)."""
        try:
            if d.is_dir():
                for p in d.iterdir():
                    if resto[0] <= 0:
                        return
                    yield p
        except OSError:
            return

    for base in cartelle_c:
        progetti = []
        for d in figli(Path(base)):
            resto[0] -= 1
            m = _mtime(d)
            if m is not None and d.is_dir():
                progetti.append((m, d))
        for _, d in sorted(progetti, key=lambda x: -x[0]):
            for f in figli(d):
                guarda(f)
    for base in cartelle_x:
        for d in _cartelle_del_giorno(Path(base) / "sessions", giorni):
            for f in figli(d):
                guarda(f)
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
