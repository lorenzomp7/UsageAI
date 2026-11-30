"""Limiti di Claude dalla barra di stato di Claude Code (mod. 9, solo Windows).

Claude Code, a ogni messaggio, passa al comando della sua barra di stato un JSON su stdin con
`rate_limits.five_hour` e `rate_limits.seven_day` (`used_percentage` 0-100, `resets_at` in secondi Unix).
«Collega a Claude Code» (Impostazioni → Claude) registra `UsageAI.exe --statusline` come comando della
barra in ~/.claude/settings.json, con una copia di sicurezza e il comando di prima salvato a parte:
UsageAI salva solo le percentuali e gli orari di reset, poi esegue il comando di prima e ne stampa
l'output, così la barra resta quella di prima. «Scollega» rimette tutto com'era.

Non legge mai il login di Claude Code (~/.claude/.credentials.json) né alcun token OAuth.

Importa solo la libreria standard, `core` e `storage`: il ramo --statusline deve partire veloce,
senza pystray, PIL o curl_cffi.
"""
from __future__ import annotations

import json
import logging
import math
import os
import shutil
import subprocess
import sys
import threading
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from pathlib import Path

from . import storage
from .core import Window, parse_datetime

RECORD_FILE = "claude-statusline.jsonl"      # in %APPDATA%\UsageAI, al massimo MAX_LINES righe
ORIGINAL_FILE = "statusline-originale.json"  # la barra di stato di prima, per «Scollega»
MAX_LINES = 200
RUN_TIMEOUT = 8          # secondi concessi al comando originale
FLAG = "--statusline"

FIVE_HOURS = timedelta(hours=5)
WEEK = timedelta(days=7)
# Finestre lette dalla barra: stesse chiavi ed etichette del sessionKey (providers/claude.py).
_WINDOWS = (
    ("five_hour", "claude:five_hour", "Sessione 5 ore", FIVE_HOURS),
    ("seven_day", "claude:seven_day", "Settimana", WEEK),
)
_ORDER = {"claude:five_hour": 0, "claude:seven_day": 1}

MSG_LINKED = ("Collegato. Da ora la barra di stato di Claude Code passa i limiti a UsageAI e continua "
              "a mostrare quella di prima. Copia di sicurezza: {backup}")
MSG_ALREADY = "Già collegato: la barra di stato di Claude Code passa già i limiti a UsageAI."
MSG_UNLINKED = "Scollegato: la barra di stato di Claude Code è tornata com'era."
MSG_NOT_LINKED = "Non era collegato: niente da cambiare."
ERR_NO_CLAUDE = "Claude Code non trovato: manca la cartella {folder}."
ERR_BAD_JSON = "settings.json non è un JSON valido: non lo tocco."
ERR_NOT_OURS = "La barra di stato attuale non è quella di UsageAI: non la tocco."
ERR_SPACES = ("Il percorso di UsageAI.exe contiene spazi: spostalo in una cartella senza spazi "
              "(es. C:/UsageAI) e riprova.")

log = logging.getLogger("usageai")


class LinkError(Exception):
    """Collega/Scollega rifiutato: il messaggio è per l'utente e settings.json non è stato toccato."""


# ---------- dati della barra ----------

def claude_dir() -> Path:
    """Cartella di configurazione di Claude Code: CLAUDE_CONFIG_DIR se impostata, altrimenti ~/.claude."""
    custom = os.environ.get("CLAUDE_CONFIG_DIR")
    return Path(custom).expanduser() if custom else Path.home() / ".claude"


def _number(v) -> float | None:
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    v = float(v)
    return v if math.isfinite(v) else None


def record_from_input(data: dict, now: datetime) -> dict | None:
    """Dal JSON di Claude Code tiene solo % e reset di 5 ore e settimana (niente cwd, sessione, percorsi)."""
    if not isinstance(data, dict):
        return None
    limits = data.get("rate_limits")
    if not isinstance(limits, dict):
        return None
    rec: dict = {"ts": now.astimezone(timezone.utc).isoformat()}
    for name, *_ in _WINDOWS:
        w = limits.get(name)
        if not isinstance(w, dict):
            continue
        pct = _number(w.get("used_percentage"))
        if pct is None:
            continue
        reset = _number(w.get("resets_at"))
        rec[name] = {"used_percentage": max(0.0, pct), "resets_at": int(reset) if reset is not None else None}
    return rec if len(rec) > 1 else None


def append_record(folder: Path, rec: dict, max_lines: int = MAX_LINES) -> None:
    """Aggiunge una riga al jsonl (una sola scrittura) e lo accorcia a max_lines. Non lancia mai."""
    try:
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / RECORD_FILE
        line = (json.dumps(rec, separators=(",", ":"), ensure_ascii=True) + "\n").encode("utf-8")
        with open(path, "ab") as f:
            f.write(line)
        lines = path.read_bytes().splitlines(keepends=True)
        if len(lines) > max_lines:
            tmp = folder / f".{RECORD_FILE}.{os.getpid()}.tmp"
            tmp.write_bytes(b"".join(lines[-max_lines:]))
            os.replace(tmp, path)
    except Exception:
        pass


def _valid_record(rec) -> bool:
    return isinstance(rec, dict) and parse_datetime(rec.get("ts")) is not None \
        and any(isinstance(rec.get(name), dict) for name, *_ in _WINDOWS)


def read_latest(folder: Path) -> dict | None:
    """L'ultima riga valida del jsonl (le righe rotte, es. scritture a metà, si saltano)."""
    try:
        raw = (folder / RECORD_FILE).read_bytes()
    except OSError:
        return None
    for line in reversed(raw.splitlines()):
        try:
            rec = json.loads(line.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            continue
        if _valid_record(rec):
            return rec
    return None


def windows_from_record(rec: dict, now: datetime) -> list[Window]:
    """Le finestre del record, con le chiavi del sessionKey; quelle con il reset già passato si scartano."""
    out = []
    for name, key, label, length in _WINDOWS:
        w = rec.get(name) if isinstance(rec, dict) else None
        if not isinstance(w, dict):
            continue
        pct = _number(w.get("used_percentage"))
        if pct is None:
            continue
        ts = _number(w.get("resets_at"))
        try:
            reset = datetime.fromtimestamp(ts, tz=timezone.utc) if ts is not None else None
        except (OverflowError, OSError, ValueError):
            reset = None
        if reset is not None and reset <= now:
            continue
        out.append(Window("claude", key, label, max(0.0, pct), reset, length))
    return out


def _when(ts: datetime, now: datetime) -> str:
    local, today = ts.astimezone(), now.astimezone()
    if local.date() == today.date():
        return f"delle {local:%H:%M}"
    return f"del {local:%d/%m} alle {local:%H:%M}"


def merge(session: list[Window] | None, rec: dict | None, session_time: datetime | None,
          now: datetime) -> list[Window]:
    """Unisce i dati del sessionKey (fonte principale) con l'ultimo record della barra.

    - sessionKey riuscito: se il record è più recente, cambia solo % e reset di 5 ore e settimana;
    - sessionKey assente o scaduto: le finestre del record più una riga «Fonte» con la nota.
    """
    if rec is None:
        return list(session or [])
    rec_time = parse_datetime(rec.get("ts"))
    from_rec = windows_from_record(rec, now)
    if session is not None:
        if rec_time is None or session_time is None or rec_time <= session_time or not from_rec:
            return list(session)
        by_key = {w.key: w for w in from_rec}
        out = [replace(w, utilization=by_key[w.key].utilization, resets_at=by_key[w.key].resets_at)
               if w.key in by_key else w for w in session]
        have = {w.key for w in session}
        out += [w for w in from_rec if w.key not in have]
        return sorted(out, key=lambda w: _ORDER.get(w.key, 2))
    if not from_rec or rec_time is None:
        return []
    note = f"barra di stato di Claude Code, solo mentre usi Claude Code (dato {_when(rec_time, now)})"
    return from_rec + [Window("claude", "claude:statusline", "Fonte", 0.0, None, None, note=note)]


# ---------- collegamento a Claude Code ----------

def is_ours(command) -> bool:
    """Il comando è `…UsageAI.exe --statusline` (o `python … main.py --statusline` in sviluppo)?"""
    if not isinstance(command, str):
        return False
    parts = command.replace("\\", "/").split()
    if not parts or parts[-1] != FLAG:
        return False
    names = {p.rsplit("/", 1)[-1].lower() for p in parts[:-1]}
    return "usageai.exe" in names or "main.py" in names


def build_command(exe: str, extra: str = FLAG) -> str:
    """Comando per Git Bash e PowerShell: «/» al posto di «\\», niente virgolette, niente spazi nel percorso."""
    path = exe.replace("\\", "/")
    if not path or any(c.isspace() for c in path) or '"' in path or "'" in path:
        raise ValueError(ERR_SPACES)
    return f"{path} {extra}"


def _short_path(path: str) -> str:
    """Percorso corto 8.3 di Windows (senza spazi), se il sistema lo fornisce."""
    if sys.platform != "win32" or " " not in path:
        return path
    try:
        import ctypes
        buf = ctypes.create_unicode_buffer(32768)
        n = ctypes.windll.kernel32.GetShortPathNameW(path, buf, len(buf))
        return buf.value if 0 < n < len(buf) else path
    except Exception:
        return path


def command_for_this_app() -> str:
    """Il comando da registrare: l'exe di PyInstaller, oppure python.exe + main.py in sviluppo."""
    if getattr(sys, "frozen", False):
        return build_command(_short_path(sys.executable))
    main = Path(__file__).resolve().parent.parent / "main.py"
    python = build_command(_short_path(sys.executable), "").rstrip()
    return f"{python} {build_command(_short_path(str(main)))}"


def settings_file() -> Path:
    return claude_dir() / "settings.json"


def _read_settings(path: Path) -> dict:
    """settings.json come dizionario ({} se non esiste). JSON non valido → LinkError."""
    if not path.parent.is_dir():
        raise LinkError(ERR_NO_CLAUDE.format(folder=path.parent))
    try:
        text = path.read_text(encoding="utf-8-sig")
    except FileNotFoundError:
        return {}
    except OSError as e:
        raise LinkError(f"settings.json non leggibile: {e}") from e
    try:
        data = json.loads(text) if text.strip() else {}
    except ValueError as e:
        raise LinkError(ERR_BAD_JSON) from e
    if not isinstance(data, dict):
        raise LinkError(ERR_BAD_JSON)
    return data


def _write_json_atomic(path: Path, data) -> None:
    tmp = path.with_name(f".{path.name}.usageai.tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    os.replace(tmp, path)


def _backup(path: Path, now: datetime) -> Path | None:
    if not path.exists():
        return None
    stamp = f"{now.astimezone():%Y%m%d-%H%M%S}"
    dest = path.with_name(f"{path.name}.usageai-{stamp}.bak")
    n = 2
    while dest.exists():            # mai sovrascrivere una copia precedente
        dest = path.with_name(f"{path.name}.usageai-{stamp}-{n}.bak")
        n += 1
    shutil.copy2(path, dest)
    return dest


def read_original(folder: Path) -> dict | None:
    try:
        data = json.loads((folder / ORIGINAL_FILE).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return data if isinstance(data, dict) else None


def is_linked(settings_path: Path) -> bool:
    try:
        sl = _read_settings(settings_path).get("statusLine")
    except LinkError:
        return False
    return isinstance(sl, dict) and is_ours(sl.get("command"))


def link_status(settings_path: Path) -> str:
    """Testo di stato per le Impostazioni."""
    if not settings_path.parent.is_dir():
        return "Claude Code non trovato"
    return "Collegato" if is_linked(settings_path) else "Non collegato"


def link(settings_path: Path, data_folder: Path, command: str, now: datetime) -> str:
    """Registra UsageAI come barra di stato di Claude Code. Solo su richiesta dell'utente.

    Salva la barra di prima (una volta sola: un secondo «Collega» non la perde), fa una copia di
    sicurezza di settings.json, tiene padding e le altre chiavi e scrive in modo atomico.
    """
    data = _read_settings(settings_path)
    current = data.get("statusLine")
    if isinstance(current, dict) and is_ours(current.get("command")):
        if current.get("command") == command:
            return MSG_ALREADY
        backup = _backup(settings_path, now)        # UsageAI spostato: aggiorno solo il percorso
        data["statusLine"] = {**current, "command": command}
        _write_json_atomic(settings_path, data)
        return MSG_LINKED.format(backup=backup or "nessuna (settings.json non c'era)")
    try:
        data_folder.mkdir(parents=True, exist_ok=True)
        _write_json_atomic(data_folder / ORIGINAL_FILE, {
            "saved_at": now.astimezone(timezone.utc).isoformat(),
            "had_status_line": "statusLine" in data,
            "status_line": current if "statusLine" in data else None,
        })
    except OSError as e:
        raise LinkError(f"Non riesco a salvare la barra di stato attuale: {e}") from e
    backup = _backup(settings_path, now)
    new = {k: v for k, v in current.items() if k not in ("type", "command")} if isinstance(current, dict) else {}
    data["statusLine"] = {"type": "command", "command": command, **new}
    _write_json_atomic(settings_path, data)
    return MSG_LINKED.format(backup=backup or "nessuna (settings.json non c'era)")


def unlink(settings_path: Path, data_folder: Path, now: datetime | None = None) -> str:
    """Rimette la barra di stato di prima, identica (o toglie la chiave se prima non c'era)."""
    data = _read_settings(settings_path)
    if "statusLine" not in data:
        return MSG_NOT_LINKED
    current = data.get("statusLine")
    if not (isinstance(current, dict) and is_ours(current.get("command"))):
        raise LinkError(ERR_NOT_OURS)
    original = read_original(data_folder) or {}
    _backup(settings_path, now or datetime.now(timezone.utc))
    if original.get("had_status_line"):
        data["statusLine"] = original.get("status_line")
    else:
        data.pop("statusLine", None)
    _write_json_atomic(settings_path, data)
    try:
        (data_folder / ORIGINAL_FILE).unlink()
    except OSError:
        pass
    return MSG_UNLINKED


# ---------- comando --statusline ----------

def _shell_args(cmd: str, env) -> list[str]:
    """La stessa shell di Claude Code: Git Bash se c'è, altrimenti PowerShell."""
    shell = env.get("SHELL") or ""
    if "bash" in os.path.basename(shell).lower():
        found = shutil.which(shell)
        if found:
            return [found, "-c", cmd]
    if env.get("MSYSTEM"):
        found = shutil.which("bash", path=env.get("PATH"))
        if found:
            return [found, "-c", cmd]
    if sys.platform == "win32":
        return ["powershell", "-NoProfile", "-Command", cmd]
    return [shutil.which("bash") or "/bin/sh", "-c", cmd]


def own_line(rec: dict | None) -> bytes:
    """Riga mostrata quando prima non c'era una barra di stato: «UsageAI · 5 ore 23% · settimana 41%»."""
    if not rec:
        return b""
    parts = []
    for name, text in (("five_hour", "5 ore"), ("seven_day", "settimana")):
        w = rec.get(name)
        if isinstance(w, dict) and _number(w.get("used_percentage")) is not None:
            parts.append(f"{text} {w['used_percentage']:.0f}%")
    return ("UsageAI · " + " · ".join(parts)).encode("utf-8") if parts else b""


def run_statusline(stdin_bytes: bytes, data_folder: Path, now: datetime,
                   runner=subprocess.run, env=os.environ) -> bytes:
    """Salva i limiti e restituisce cosa mostrare: l'output della barra di prima, o una riga propria."""
    rec = None
    try:
        data = json.loads(stdin_bytes.decode("utf-8", errors="replace") or "null")
        rec = record_from_input(data, now)
    except ValueError:
        pass
    if rec is not None:
        append_record(data_folder, rec)

    original = read_original(data_folder) or {}
    sl = original.get("status_line") if original.get("had_status_line") else None
    cmd = sl.get("command") if isinstance(sl, dict) else None
    if isinstance(cmd, str) and cmd.strip() and not is_ours(cmd):
        kwargs = {}
        if sys.platform == "win32":
            kwargs["creationflags"] = subprocess.CREATE_NO_WINDOW   # niente finestra di console
        try:
            result = runner(_shell_args(cmd, env), input=stdin_bytes, capture_output=True,
                            timeout=RUN_TIMEOUT, env=dict(env), **kwargs)
            return result.stdout or b""
        except Exception:
            pass
    return own_line(rec)


def _std_streams():
    """stdin e stdout binari; con l'exe --windowed di PyInstaller possono essere None."""
    inp = getattr(sys.stdin, "buffer", None) if sys.stdin is not None else None
    out = getattr(sys.stdout, "buffer", None) if sys.stdout is not None else None
    if (inp is None or out is None) and sys.platform == "win32":
        import ctypes
        import msvcrt
        k32 = ctypes.windll.kernel32
        k32.GetStdHandle.restype = ctypes.c_void_p
        invalid = ctypes.c_void_p(-1).value

        def handle(n, mode):
            h = k32.GetStdHandle(n)
            if not h or h == invalid:
                return None
            fd = msvcrt.open_osfhandle(h, os.O_RDONLY if mode == "rb" else os.O_WRONLY)
            return os.fdopen(fd, mode)
        if inp is None:
            inp = handle(-10, "rb")     # STD_INPUT_HANDLE
        if out is None:
            out = handle(-11, "wb")     # STD_OUTPUT_HANDLE
    return inp, out


def main() -> int:
    """`UsageAI.exe --statusline`: legge tutto stdin, scrive stdout, esce sempre con 0."""
    try:
        inp, out = _std_streams()
        data = inp.read() if inp is not None else b""
        result = run_statusline(data, storage.data_dir(), datetime.now(timezone.utc))
        if out is not None and result:
            out.write(result)
            out.flush()
    except Exception:
        pass
    return 0


# ---------- dentro l'app ----------

def merge_into_app(app, fresh: list[Window], now: datetime) -> list[Window]:
    """Dopo il controllo: unisce sessionKey e barra di stato per Claude. Restituisce le finestre da valutare."""
    if "claude" in app.settings.disabled_providers:
        app.claude_session_ok = False
        return fresh
    session_ok = "claude" in app.windows and "claude" not in app.errors
    session = [w for w in fresh if w.provider == "claude"] if session_ok else None
    app.claude_session_ok = session_ok
    app.claude_session_windows = session
    app.claude_session_time = now if session_ok else None
    merged = merge(session, read_latest(storage.data_dir()), app.claude_session_time, now)
    if merged:
        app.windows["claude"] = merged
    return [w for w in fresh if w.provider != "claude"] + merged


def apply_live(app, now: datetime) -> None:
    """Record nuovo dalla barra: aggiorna solo quello che si vede (menu, icona), senza notifiche."""
    if "claude" in app.settings.disabled_providers:
        return
    session = getattr(app, "claude_session_windows", None) if getattr(app, "claude_session_ok", False) else None
    merged = merge(session, read_latest(storage.data_dir()), getattr(app, "claude_session_time", None), now)
    if merged:
        app.windows["claude"] = merged
        app.refresh_tray()


def watch(app, folder: Path, stop: threading.Event, interval: float = 3.0) -> None:
    """Controlla ogni `interval` secondi se il jsonl è cambiato (st_mtime_ns) e aggiorna il menu."""
    path = folder / RECORD_FILE

    def mtime():
        try:
            return path.stat().st_mtime_ns
        except OSError:
            return None
    last = mtime()
    while not stop.wait(interval):
        current = mtime()
        if current is not None and current != last:
            last = current
            try:
                apply_live(app, datetime.now(timezone.utc))
            except Exception:
                log.exception("barra di stato: aggiornamento non riuscito")
