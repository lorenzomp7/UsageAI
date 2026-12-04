"""Avviso di nuova versione dell'exe (mod. 35).

Il workflow build-windows pubblica update-windows.json nella release «ultima-build» dopo l'exe.
L'app lo legge all'avvio e ogni 24 ore: se la build è più nuova mette una voce nel menu dell'icona
(che apre il download) e manda una sola notifica per build. Non scarica né sostituisce nulla da sola.
"""
from __future__ import annotations

import contextlib
import json
import logging
import re
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

from . import storage
from .core import Alert

UPDATE_URL = "https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/update-windows.json"
EXE_PREFIX = "https://github.com/lorenzomp7/UsageAI/releases/download/"
NOTIFIED_FILE = "aggiornamento.json"
CHECK_EVERY = 24 * 3600   # secondi
RETRY_AFTER = 30 * 60     # dopo un errore (rete assente, release in aggiornamento)
_SHA256 = re.compile(r"^[0-9a-f]{64}$")

log = logging.getLogger("usageai")


def current_build() -> int:
    """Numero della build di GitHub Actions scritto in _build.py dal workflow; 0 in sviluppo."""
    try:
        from . import _build
    except Exception:
        return 0
    b = getattr(_build, "BUILD", 0)
    return b if isinstance(b, int) and not isinstance(b, bool) and b > 0 else 0


def parse_update(data) -> dict | None:
    """Controlla update-windows.json: build intera, exe dalla release della repo, sha256 esadecimale."""
    if not isinstance(data, dict):
        return None
    build, exe, sha = data.get("build"), data.get("exe"), data.get("sha256")
    if not isinstance(build, int) or isinstance(build, bool) or build <= 0:
        return None
    if not isinstance(exe, str) or not exe.lower().startswith(EXE_PREFIX.lower()) or ".." in exe:
        return None
    if not isinstance(sha, str) or not _SHA256.match(sha.lower()):
        return None
    notes = data.get("notes")
    return {"build": build, "exe": exe, "sha256": sha.lower(),
            "notes": notes[:300] if isinstance(notes, str) else ""}


def is_newer(info: dict, current: int) -> bool:
    """In sviluppo (build 0) non avvisa mai."""
    return current > 0 and info["build"] > current


def fetch(urlopen=urllib.request.urlopen) -> dict | None:
    with urlopen(UPDATE_URL, timeout=20) as r:
        return parse_update(json.loads(r.read().decode("utf-8")))


def menu_text(info: dict | None) -> str | None:
    return f"Nuova versione disponibile (build {info['build']}): scarica" if info else None


def testo_impronta(info: dict) -> tuple[str, str]:
    """Fumetto dopo «scarica» (rev. 6, D9): l'impronta SHA-256 dell'exe pubblicato e come controllarla."""
    nome = info["exe"].rsplit("/", 1)[-1]   # il file che il browser scarica, es. UsageAI-76.exe
    return ("UsageAI: controlla il file scaricato",
            f"Impronta SHA-256 di {nome}: {info['sha256']}. Per controllarla: certutil -hashfile {nome} SHA256")


def _notified(folder: Path) -> int:
    try:
        v = json.loads((folder / NOTIFIED_FILE).read_text(encoding="utf-8")).get("notified_build", 0)
    except (OSError, ValueError, AttributeError):
        return 0
    return v if isinstance(v, int) and not isinstance(v, bool) else 0


def check(app, folder: Path | None = None, fetch_fn=fetch, current: int | None = None,
          now: datetime | None = None) -> dict | None:
    """Un controllo: se c'è una build più nuova la segna nell'app e notifica una volta sola per build.
    L'avviso passa da app.deliver (rev. 6, D12): nelle ore di silenzio va in coda come gli altri."""
    info = fetch_fn()
    if not info or not is_newer(info, current_build() if current is None else current):
        return None
    folder = folder or storage.data_dir()
    app.update_info = info
    app.refresh_tray()
    if _notified(folder) < info["build"]:
        # La coda delle ore di silenzio la cambia solo chi ha il lock dei controlli (questo è un altro thread).
        with getattr(app, "_check_lock", contextlib.nullcontext()):
            app.deliver([Alert(f"aggiornamento:{info['build']}", "UsageAI: nuova versione",
                               f"Build {info['build']} pronta: dal menu dell'icona scegli «Nuova versione "
                               "disponibile» per scaricarla.")], now or datetime.now(timezone.utc))
        try:
            (folder / NOTIFIED_FILE).write_text(json.dumps({"notified_build": info["build"]}), encoding="utf-8")
        except OSError:
            pass
    return info


def loop(app, wait=None, folder: Path | None = None, fetch_fn=fetch) -> None:
    """Subito e poi ogni 24 ore (dopo un errore tra 30 minuti), finché l'app non si chiude."""
    wait = wait or app._stop.wait
    while not app._stop.is_set():
        try:
            check(app, folder, fetch_fn)
            delay = CHECK_EVERY
        except Exception as e:
            log.info("controllo aggiornamenti non riuscito: %s", e)
            delay = RETRY_AFTER
        if wait(delay):
            break
