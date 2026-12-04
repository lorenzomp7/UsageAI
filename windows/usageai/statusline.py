"""Limiti di Claude dalla barra di stato di Claude Code (mod. 9, solo Windows).

Claude Code, a ogni messaggio, passa al comando della sua barra di stato un JSON su stdin con
`rate_limits.five_hour` e `rate_limits.seven_day` (`used_percentage` 0-100, `resets_at` in secondi Unix).
«Collega a Claude Code» (Impostazioni → Claude) copia in %APPDATA%\\UsageAI un piccolo exe solo per la
barra (usageai-barra.exe, senza interfaccia: parte in pochi decimi di secondo) e lo registra come comando
della barra in ~/.claude/settings.json, con una copia di sicurezza e il comando di prima salvato a parte.
A ogni chiamata salva solo le percentuali e gli orari di reset, poi esegue il comando di prima e ne stampa
l'output, così la barra resta quella di prima. «Scollega» rimette tutto com'era.

Non legge mai il login di Claude Code (~/.claude/.credentials.json) né alcun token OAuth.

Importa solo la libreria standard, `core` e `storage`: il ramo --statusline deve partire veloce,
senza pystray, PIL o curl_cffi.
"""
from __future__ import annotations

import contextlib
import json
import logging
import math
import os
import re
import shutil
import subprocess
import sys
import threading
import time
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from pathlib import Path

from . import storage
from .core import NEW_WINDOW_TOLERANCE, Window, parse_datetime

RECORD_FILE = "claude-statusline.jsonl"      # in %APPDATA%\UsageAI
ORIGINAL_FILE = "statusline-originale.json"  # la barra di stato di prima, per «Scollega»
MAX_LINES = 200          # righe tenute dopo la rotazione (che scatta oltre il doppio)
RUN_TIMEOUT = 8          # secondi concessi al comando originale
MIN_REFRESH = 30         # secondi: minimo per un refreshInterval ereditato dalla barra di prima
FLAG = "--statusline"
DEPTH_ENV = "USAGEAI_STATUSLINE_DEPTH"       # impedisce che la barra esegua sé stessa all'infinito
BAR_EXE = "usageai-barra.exe"                # exe piccolo solo per la barra
BAR_BUNDLE = "barra"                         # cartella dell'exe piccolo dentro UsageAI.exe
SAFE_PATH = re.compile(r"^[A-Za-z0-9:/._~-]+$")   # funziona senza virgolette in Git Bash e PowerShell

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
MSG_ALREADY = "Già collegato: la barra di stato di Claude Code passa i limiti a UsageAI."
MSG_UNLINKED = "Scollegato: la barra di stato di Claude Code è tornata com'era."
MSG_NOT_LINKED = "Non era collegato: niente da cambiare."
ERR_NO_CLAUDE = "Claude Code non trovato: manca la cartella {folder}."
ERR_BAD_JSON = "settings.json non è un JSON valido: non lo tocco."
ERR_NOT_OURS = "La barra di stato attuale non è quella di UsageAI: non la tocco."
ERR_PATH = ("Il percorso di UsageAI contiene spazi o caratteri speciali e Windows non fornisce un nome corto: "
            "spostalo in una cartella con un percorso semplice (es. C:/UsageAI) e riprova.")
ERR_NO_ORIGINAL = ("Non trovo la barra di stato salvata da UsageAI ({file}): non tocco settings.json. "
                   "Per tornare a com'era prima, ripristina a mano la copia di sicurezza {backup}.")

log = logging.getLogger("usageai")


class LinkError(Exception):
    """Collega/Scollega rifiutato: il messaggio è per l'utente e settings.json non è stato toccato."""


# ---------- dati della barra ----------

def claude_dir(env=os.environ, home: Path | None = None) -> Path:
    """Cartella di configurazione di Claude Code: CLAUDE_CONFIG_DIR se impostata, altrimenti ~/.claude.
    Con più cartelle separate da virgola (come per ccusage) vale la prima (rev. 6, D11); il costo stimato
    (costi.py) le legge tutte."""
    for d in (env.get("CLAUDE_CONFIG_DIR") or "").split(","):
        if d.strip():
            return Path(d.strip()).expanduser()
    return (home or Path.home()) / ".claude"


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
    """Aggiunge una riga al jsonl (una sola scrittura). Oltre 2 × max_lines righe tiene le ultime max_lines.

    Non lancia mai: più sessioni di Claude Code possono scrivere insieme.
    """
    try:
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / RECORD_FILE
        line = (json.dumps(rec, separators=(",", ":"), ensure_ascii=True) + "\n").encode("utf-8")
        with open(path, "ab") as f:
            f.write(line)
        if path.stat().st_size < max_lines * 2 * 60:     # righe da ~120 byte: di sicuro sotto la soglia
            return
        lines = path.read_bytes().splitlines(keepends=True)
        if len(lines) > 2 * max_lines:
            _remove_stale_tmp(folder)
            tmp = folder / f".{RECORD_FILE}.{os.getpid()}.tmp"
            tmp.write_bytes(b"".join(lines[-max_lines:]))
            os.replace(tmp, path)
    except Exception:
        pass


def _remove_stale_tmp(folder: Path, older_than: float = 60.0) -> None:
    """Toglie i .tmp di rotazioni interrotte (processo chiuso a metà)."""
    limit = time.time() - older_than
    for tmp in folder.glob(f".{RECORD_FILE}.*.tmp"):
        try:
            if tmp.stat().st_mtime < limit:
                tmp.unlink()
        except OSError:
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


def _same_window(a: datetime | None, b: datetime | None) -> bool:
    if a is None or b is None:
        return a is None and b is None
    return abs(a - b) <= NEW_WINDOW_TOLERANCE


def _without_vendor(w: Window) -> Window:
    """La finestra senza la previsione del servizio (mod. 56): serve quando % o reset vengono dalla barra."""
    return replace(w, vendor_at_reset=None, vendor_runs_out_at=None, vendor_text=None)


def merge(session: list[Window] | None, rec: dict | None, session_time: datetime | None,
          now: datetime) -> list[Window]:
    """Unisce i dati del sessionKey (fonte principale) con l'ultimo record della barra.

    - sessionKey riuscito: nella stessa finestra (stesso reset) vale la % più alta, perché dentro una
      finestra l'uso non scende; se il reset è diverso vince la fonte più recente. Le altre righe restano.
      Quando % o reset vengono dalla barra, la previsione di Claude (mod. 56) si toglie: era per il dato vecchio;
    - sessionKey assente o scaduto: le finestre del record più una riga «Fonte» con la nota.
    """
    if rec is None:
        return list(session or [])
    rec_time = parse_datetime(rec.get("ts"))
    from_rec = windows_from_record(rec, now)
    if session is not None:
        rec_newer = rec_time is not None and session_time is not None and rec_time > session_time
        by_key = {w.key: w for w in from_rec}
        out = []
        for w in session:
            r = by_key.get(w.key)
            if r is None:
                out.append(w)
            elif _same_window(w.resets_at, r.resets_at):
                if r.utilization > w.utilization:
                    # % della barra: la previsione di Claude (mod. 56) era per la % del sessionKey, non vale più
                    out.append(_without_vendor(replace(w, utilization=r.utilization)))
                else:
                    out.append(w)
            elif rec_newer:
                # finestra nuova vista dalla barra: la previsione di Claude era della finestra vecchia
                out.append(_without_vendor(replace(w, utilization=r.utilization, resets_at=r.resets_at)))
            else:
                out.append(w)
        if rec_newer:
            have = {w.key for w in session}
            out += [w for w in from_rec if w.key not in have]
        return sorted(out, key=lambda w: _ORDER.get(w.key, 2))
    if not from_rec or rec_time is None:
        return []
    note = f"barra di stato di Claude Code, solo mentre usi Claude Code (dato {_when(rec_time, now)})"
    return from_rec + [Window("claude", "claude:statusline", "Fonte", 0.0, None, None, note=note)]


# ---------- percorsi e comandi ----------

def _short_path(path: str) -> str:
    """Percorso corto 8.3 di Windows (senza spazi), se il sistema lo fornisce."""
    if sys.platform != "win32":
        return path
    try:
        import ctypes
        buf = ctypes.create_unicode_buffer(32768)
        n = ctypes.windll.kernel32.GetShortPathNameW(path, buf, len(buf))
        return buf.value if 0 < n < len(buf) else path
    except Exception:
        return path


def _long_path(path: str) -> str:
    if sys.platform != "win32" or "~" not in path:
        return path
    try:
        import ctypes
        buf = ctypes.create_unicode_buffer(32768)
        n = ctypes.windll.kernel32.GetLongPathNameW(path, buf, len(buf))
        return buf.value if 0 < n < len(buf) else path
    except Exception:
        return path


def _norm_path(p: str) -> str:
    """Per confrontare percorsi: «/», ~ espansa, nome lungo, minuscole."""
    p = p.replace("\\", "/")
    if p == "~" or p.startswith("~/"):
        p = Path.home().as_posix() + p[1:]
    return _long_path(p).replace("\\", "/").rstrip("/").lower()


def _norm_cmd(command: str) -> list[str]:
    parts = command.split()
    return [_norm_path(p) for p in parts[:-1]] + parts[-1:]


def build_command(exe: str, extra: str = FLAG) -> str:
    """Comando per Git Bash e PowerShell: «/» al posto di «\\», solo caratteri sicuri, niente virgolette."""
    path = exe.replace("\\", "/")
    if not SAFE_PATH.match(path):
        raise ValueError(ERR_PATH)
    return f"{path} {extra}".rstrip()


def command_for_path(path: str, extra: str = FLAG) -> str:
    """Prova il percorso così com'è, poi il nome corto 8.3, poi «~/…» se sta nella cartella dell'utente."""
    candidates = [path, _short_path(path)]
    try:
        rel = Path(path).resolve().relative_to(Path.home().resolve())
        candidates.append("~/" + rel.as_posix())
    except (ValueError, OSError):
        pass
    for c in candidates:
        try:
            return build_command(c, extra)
        except ValueError:
            continue
    raise ValueError(ERR_PATH)


def command_for_this_app() -> str:
    """Il comando dell'app stessa: UsageAI.exe, oppure python.exe + main.py in sviluppo (più lento)."""
    if getattr(sys, "frozen", False):
        return command_for_path(sys.executable)
    main = Path(__file__).resolve().parent.parent / "main.py"
    return f"{command_for_path(sys.executable, '')} {command_for_path(str(main))}"


def _build_id() -> str:
    try:
        from . import _build
        b = getattr(_build, "BUILD", 0)
        if isinstance(b, int) and b > 0:
            return str(b)
    except Exception:
        pass
    return "sviluppo"


def bundled_bar() -> Path | None:
    """La cartella dell'exe piccolo dentro UsageAI.exe (PyInstaller), se c'è."""
    base = getattr(sys, "_MEIPASS", None)
    if not base:
        return None
    folder = Path(base) / BAR_BUNDLE
    return folder if (folder / BAR_EXE).exists() else None


STALE_TMP_AGE = 600           # secondi: cartelle temporanee di copie interrotte da togliere
BAR_DONE = ".copia-completa"     # scritto per ultimo: una cartella senza questo file è rimasta a metà


def install_bar(data_folder: Path, source: Path, build: str) -> Path:
    """Copia l'exe piccolo in %APPDATA%\\UsageAI\\barra-<build> (una volta per build). Restituisce l'exe.

    Toglie le cartelle temporanee di copie interrotte e rifà una copia rimasta a metà.
    """
    data_folder.mkdir(parents=True, exist_ok=True)
    limit = time.time() - STALE_TMP_AGE
    for stale in data_folder.glob(".barra-*.tmp"):
        try:
            if stale.stat().st_mtime < limit:     # una copia in corso adesso non si tocca
                shutil.rmtree(stale, ignore_errors=True)
        except OSError:
            pass
    dest = data_folder / f"barra-{build}"
    exe = dest / BAR_EXE
    if exe.is_file() and (dest / BAR_DONE).is_file():
        return exe
    tmp = data_folder / f".barra-{build}.{os.getpid()}.tmp"
    shutil.copytree(source, tmp)
    (tmp / BAR_DONE).write_text(build, encoding="utf-8")
    shutil.rmtree(dest, ignore_errors=True)
    os.replace(tmp, dest)       # se la copia vecchia è in uso non va: si riprova al prossimo «Collega»
    return exe


def remove_old_bars(data_folder: Path, keep: Path | None) -> None:
    """Dopo un «Collega» riuscito, toglie le copie dell'exe piccolo di build vecchie."""
    for old in data_folder.glob("barra-*"):
        if old.is_dir() and (keep is None or old.resolve() != keep.resolve()):
            shutil.rmtree(old, ignore_errors=True)


def prepare_command(data_folder: Path) -> tuple[str, Path | None]:
    """Il comando da registrare con «Collega» e la cartella dell'exe piccolo (None se non c'è)."""
    source = bundled_bar()
    if source is None:
        return command_for_this_app(), None
    exe = install_bar(data_folder, source, _build_id())
    return command_for_path(str(exe)), exe.parent


def is_ours(command, known=(), data_folder: Path | None = None) -> bool:
    """Il comando è il nostro? Uguale a un comando registrato da UsageAI (`known`), oppure
    `<exe piccolo in %APPDATA%\\UsageAI\\barra-*> --statusline`, oppure questo UsageAI.exe con --statusline.
    Un «…main.py --statusline» di un altro programma non lo è.
    """
    if not isinstance(command, str) or not command.split() or command.split()[-1] != FLAG:
        return False
    norm = _norm_cmd(command)
    if any(isinstance(k, str) and k.split() and _norm_cmd(k) == norm for k in known):
        return True
    if len(norm) != 2:
        return False
    exe = norm[0]
    base = _norm_path(str(data_folder if data_folder is not None else storage.data_dir()))
    if exe.startswith(base + "/barra-") and exe.endswith("/" + BAR_EXE):
        return True
    return bool(getattr(sys, "frozen", False)) and exe == _norm_path(sys.executable)


def _known(data_folder: Path, *extra: str) -> list[str]:
    """I comandi che UsageAI ha registrato o registrerebbe."""
    out = [c for c in extra if c]
    original = read_original(data_folder) or {}
    if isinstance(original.get("our_command"), str):
        out.append(original["our_command"])
    try:
        out.append(command_for_this_app())
    except ValueError:
        pass
    return out


# ---------- collegamento a Claude Code ----------

def settings_file() -> Path:
    return claude_dir() / "settings.json"


def _target(path: Path) -> Path:
    """Se settings.json è un collegamento simbolico si scrive sul file vero."""
    try:
        return path.resolve() if path.is_symlink() else path
    except OSError:
        return path


def _read_settings(path: Path) -> tuple[dict, bool]:
    """settings.json come dizionario ({} se non esiste) e se aveva il BOM UTF-8.

    JSON non valido, UTF-16 o altre codifiche → LinkError, senza scrivere nulla.
    """
    if not path.parent.is_dir():
        raise LinkError(ERR_NO_CLAUDE.format(folder=path.parent))
    try:
        raw = path.read_bytes()
    except FileNotFoundError:
        return {}, False
    except OSError as e:
        raise LinkError(f"settings.json non leggibile: {e}") from e
    if raw.startswith((b"\xff\xfe", b"\xfe\xff")):
        raise LinkError(ERR_BAD_JSON)
    bom = raw.startswith(b"\xef\xbb\xbf")
    try:
        text = raw[3:].decode("utf-8") if bom else raw.decode("utf-8")
        data = json.loads(text) if text.strip() else {}
    except (UnicodeDecodeError, ValueError) as e:
        raise LinkError(ERR_BAD_JSON) from e
    if not isinstance(data, dict):
        raise LinkError(ERR_BAD_JSON)
    return data, bom


def _write_json_atomic(path: Path, data, bom: bool = False) -> None:
    path = _target(path)
    tmp = path.with_name(f".{path.name}.usageai.tmp")
    body = (json.dumps(data, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    tmp.write_bytes((b"\xef\xbb\xbf" if bom else b"") + body)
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


def latest_backup(settings_path: Path) -> Path | None:
    found = sorted(settings_path.parent.glob(f"{settings_path.name}.usageai-*.bak"))   # data e ora nel nome
    return found[-1] if found else None


def read_original(folder: Path) -> dict | None:
    try:
        data = json.loads((folder / ORIGINAL_FILE).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return data if isinstance(data, dict) else None


def is_linked(settings_path: Path, data_folder: Path | None = None) -> bool:
    data_folder = data_folder if data_folder is not None else storage.data_dir()
    try:
        sl = _read_settings(settings_path)[0].get("statusLine")
    except LinkError:
        return False
    return isinstance(sl, dict) and is_ours(sl.get("command"), _known(data_folder), data_folder)


def link_status(settings_path: Path, data_folder: Path | None = None) -> str:
    """Testo di stato per le Impostazioni."""
    if not settings_path.parent.is_dir():
        return "Claude Code non trovato"
    return "Collegato" if is_linked(settings_path, data_folder) else "Non collegato"


def _new_status_line(previous, command: str) -> dict:
    """La barra nuova: tiene padding e le altre chiavi; un refreshInterval ereditato va ad almeno MIN_REFRESH s."""
    extra = {k: v for k, v in previous.items() if k not in ("type", "command")} if isinstance(previous, dict) else {}
    if "refreshInterval" in extra:
        ri = _number(extra["refreshInterval"])
        if ri is None:
            extra.pop("refreshInterval")
        else:
            extra["refreshInterval"] = max(MIN_REFRESH, int(ri))
    return {"type": "command", "command": command, **extra}


def link(settings_path: Path, data_folder: Path, command: str, now: datetime) -> str:
    """Registra UsageAI come barra di stato di Claude Code. Solo su richiesta dell'utente.

    Salva la barra di prima (mai un comando di UsageAI: un secondo «Collega» non la perde), fa una
    copia di sicurezza di settings.json, tiene padding e le altre chiavi e scrive in modo atomico.
    """
    data, bom = _read_settings(settings_path)
    current = data.get("statusLine")
    known = _known(data_folder, command)
    original = read_original(data_folder)
    if isinstance(current, dict) and is_ours(current.get("command"), known, data_folder):
        if current.get("command") == command:
            return MSG_ALREADY
        backup = _backup(settings_path, now)        # UsageAI aggiornato o spostato: cambio solo il comando
        data["statusLine"] = {**current, "command": command}
        _write_json_atomic(settings_path, data, bom)
        if original is not None:
            original["our_command"] = command
            _write_json_atomic(data_folder / ORIGINAL_FILE, original)
        return MSG_LINKED.format(backup=backup or "nessuna (settings.json non c'era)")
    try:
        data_folder.mkdir(parents=True, exist_ok=True)
        _write_json_atomic(data_folder / ORIGINAL_FILE, {
            "saved_at": now.astimezone(timezone.utc).isoformat(),
            "had_status_line": "statusLine" in data,
            "status_line": current if "statusLine" in data else None,
            "our_command": command,
        })
    except OSError as e:
        raise LinkError(f"Non riesco a salvare la barra di stato attuale: {e}") from e
    backup = _backup(settings_path, now)
    data["statusLine"] = _new_status_line(current, command)
    _write_json_atomic(settings_path, data, bom)
    return MSG_LINKED.format(backup=backup or "nessuna (settings.json non c'era)")


def unlink(settings_path: Path, data_folder: Path, now: datetime | None = None) -> str:
    """Rimette la barra di stato di prima, identica (o toglie la chiave se prima non c'era)."""
    data, bom = _read_settings(settings_path)
    if "statusLine" not in data:
        return MSG_NOT_LINKED
    current = data.get("statusLine")
    if not (isinstance(current, dict) and is_ours(current.get("command"), _known(data_folder), data_folder)):
        raise LinkError(ERR_NOT_OURS)
    original = read_original(data_folder)
    if original is None:
        backup = latest_backup(settings_path)
        raise LinkError(ERR_NO_ORIGINAL.format(file=data_folder / ORIGINAL_FILE,
                                               backup=backup or "(nessuna trovata)"))
    _backup(settings_path, now or datetime.now(timezone.utc))
    if original.get("had_status_line"):
        data["statusLine"] = original.get("status_line")
    else:
        data.pop("statusLine", None)
    _write_json_atomic(settings_path, data, bom)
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


def _child_env(env) -> dict:
    """Ambiente per la barra di prima: senza le variabili di PyInstaller, con il contatore di profondità."""
    out = {k: v for k, v in env.items() if not k.startswith(("_PYI_", "_MEIPASS"))}
    try:
        depth = int(env.get(DEPTH_ENV, "0"))
    except ValueError:
        depth = 1
    out[DEPTH_ENV] = str(depth + 1)
    return out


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

    if env.get(DEPTH_ENV, "0") not in ("", "0"):
        return own_line(rec)                  # siamo già dentro una barra lanciata da UsageAI
    original = read_original(data_folder) or {}
    sl = original.get("status_line") if original.get("had_status_line") else None
    cmd = sl.get("command") if isinstance(sl, dict) else None
    if isinstance(cmd, str) and cmd.strip() and not is_ours(cmd, _known(data_folder), data_folder):
        kwargs = {}
        if sys.platform == "win32":
            kwargs["creationflags"] = subprocess.CREATE_NO_WINDOW   # niente finestra di console
            if getattr(sys, "frozen", False):
                try:                                               # PyInstaller cambia la ricerca delle DLL
                    import ctypes
                    ctypes.windll.kernel32.SetDllDirectoryW(None)
                except Exception:
                    pass
        try:
            result = runner(_shell_args(cmd, env), input=stdin_bytes, capture_output=True,
                            timeout=RUN_TIMEOUT, env=_child_env(env), **kwargs)
            return result.stdout or b""
        except Exception:
            pass
    return own_line(rec)


def _std_streams():
    """stdin e stdout binari; con un exe --windowed di PyInstaller possono essere None."""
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
    """`usageai-barra.exe` / `UsageAI.exe --statusline`: legge tutto stdin, scrive stdout, esce sempre con 0."""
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

def has_data(app) -> bool:
    """C'è un dato della barra utilizzabile (e Claude non è spento)?"""
    return "claude" not in app.settings.disabled_providers and read_latest(storage.data_dir()) is not None


SESSION_MAX_AGE_CHECKS = 3     # dopo un errore i dati del sessionKey valgono per 3 intervalli di controllo


def forget_session(app) -> None:
    """Dimentica gli ultimi dati del sessionKey (scaduto, cambiato o cancellato)."""
    app.claude_session_ok = False
    app.claude_session_windows = None
    app.claude_session_time = None


def _claude_view(app, now: datetime) -> list[Window]:
    """Le righe di Claude da mostrare, scegliendo la fonte.

    - ultimo controllo col sessionKey riuscito: sessionKey, unito al record della barra;
    - altri errori (rete, risposta cambiata): gli ultimi dati del sessionKey, se non più vecchi di 3
      intervalli di controllo e senza le finestre già resettate, uniti al record della barra (vince il
      dato più recente; nella stessa finestra la % più alta), così le righe del solo sessionKey restano;
    - sessionKey mancante o scaduto (AuthError) o dati troppo vecchi: la barra, con la nota
      «solo mentre usi Claude Code».
    """
    rec = read_latest(storage.data_dir())
    session = getattr(app, "claude_session_windows", None)
    session_time = getattr(app, "claude_session_time", None)
    if getattr(app, "claude_session_ok", False):
        return merge(session, rec, session_time, now)
    max_age = timedelta(minutes=SESSION_MAX_AGE_CHECKS * app.settings.interval_min)
    transient = ("claude" in app.errors and "claude" not in getattr(app, "auth_warned", set())
                 and session is not None and session_time is not None and now - session_time <= max_age)
    if transient:
        alive = [w for w in session if w.resets_at is None or w.resets_at > now]
        if any(not w.is_info for w in alive):
            return merge(alive, rec, session_time, now)
    return merge(None, rec, None, now)


def merge_into_app(app, fresh: list[Window], now: datetime) -> list[Window]:
    """Dopo il controllo: unisce sessionKey e barra di stato per Claude. Restituisce le finestre da valutare.
    La barra di Claude Code è dell'account principale: le righe degli account in più (mod. 20) non si toccano."""
    from . import conti
    if "claude" in app.settings.disabled_providers:
        app.claude_session_ok = False
        return fresh
    session_ok = "claude" in app.windows and "claude" not in app.errors
    app.claude_session_ok = session_ok
    if session_ok:                  # gli ultimi dati buoni del sessionKey restano dopo un errore di rete
        app.claude_session_windows = [w for w in fresh if conti.window_owner(w) == "claude"]
        app.claude_session_time = now
    elif "claude" in getattr(app, "auth_warned", set()) or "claude" not in app.errors:
        forget_session(app)         # sessionKey scaduto o tolto
    merged = _claude_view(app, now)
    if merged:
        app.windows["claude"] = merged
    return [w for w in fresh if conti.window_owner(w) != "claude"] + merged   # mod. 20: gli account di Claude restano


def apply_live(app, now: datetime | None = None) -> None:
    """Record nuovo dalla barra: aggiorna solo quello che si vede (menu, icona), senza notifiche.

    Prende lo stesso lock dei controlli: così non si mescola a un controllo in corso né a un cambio di credenziale
    (che dimentica i dati del sessionKey vecchio sotto lo stesso lock). now None = adesso, letto dentro il lock
    (dopo un'attesa per il lock l'ora giusta è quella di quando si legge il record).
    """
    lock = getattr(app, "_check_lock", None) or contextlib.nullcontext()
    with lock:
        if now is None:
            now = datetime.now(timezone.utc)
        if "claude" in app.settings.disabled_providers:
            return
        merged = _claude_view(app, now)
        if not merged:
            return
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
                apply_live(app)
            except Exception:
                log.exception("barra di stato: aggiornamento non riuscito")
