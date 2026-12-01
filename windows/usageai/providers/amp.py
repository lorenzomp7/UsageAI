"""Amp: Amp Free, piano e crediti dal token o dalla CLI (mod. 17 del Piano).

Due modi (D5):
- se la CLI di Amp è nel PATH, «amp usage» (argomenti fissi, finestra nascosta, uscita massima 256 KB), come
  «codex app-server» per Codex: il token resta alla CLI;
- altrimenti il token di accesso: POST ampcode.com/api/internal?userDisplayBalanceInfo con
  {"method":"userDisplayBalanceInfo","params":{}} → {"ok": true, "result": {"displayText": "…"}}; ok false con
  error.code «auth-required» = token non valido.
In tutti e due i casi arriva lo stesso testo («Amp Free: $6/$10 remaining (replenishes +$0.5/hour)», «Amp Free:
80% remaining today (resets daily)», «Amp <piano> Tier: agent usage $X of $Y remaining … resets upon renewal in N
days», le frasi più vecchie «Subscription <piano>: X% other usage and Y% orb usage remaining - resets upon renewal
in N days» e «Amp <piano> Subscription: …», «Individual credits: $X remaining», «Workspace <nome>: $X remaining» o
«… usage paid by your enterprise»).
Indirizzo, frasi e azzeramento alle 20:00 di New York da CodexBar (Amp/AmpUsageFetcher.swift, AmpCLIProbe.swift,
AmpUsageParser.swift e i suoi test, docs/amp.md; MIT, commit a26ca57), non documentati da Amp. Le righe del piano
a pagamento vanno confermate con un testo vero. Niente cookie di ampcode.com. Come amp* in ServiziCodingLogic.kt.
"""
from __future__ import annotations

import calendar
import json
import os
import re
import subprocess
import sys
import threading
import time
from datetime import date, datetime, timedelta, timezone

from ..core import Window
from ..saldi import money_text
from .base import ApiError, AuthError, Provider, bearer_token, parse_json, post

AUTO = "auto:amp-cli"
URL = "https://ampcode.com/api/internal?userDisplayBalanceInfo"
BODY = json.dumps({"method": "userDisplayBalanceInfo", "params": {}}, separators=(",", ":"))
CLI_TIMEOUT = 20
MAX_OUTPUT = 256 * 1024
CAMBIATA = "Risposta di Amp cambiata."
SCADUTO = "Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo."

_ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
_AMT = r"([0-9][0-9,]*(?:\.[0-9]+)?)"
_SIGNED_IN = re.compile(r"^\s*Signed in as\s+\S", re.I | re.M)
_FREE = re.compile(r"^\s*Amp Free:\s*\$?" + _AMT + r"\s*/\s*\$?" + _AMT
                   + r"\s+remaining(?:\s*\(replenishes\s*\+\$?" + _AMT + r"\s*/\s*hour\))?", re.I | re.M)
_FREE_PCT = re.compile(r"^\s*Amp Free:\s*" + _AMT + r"\s*%\s+remaining(\s+today)?(?:\s*(\(resets\s+daily\)))?",
                       re.I | re.M)
_TIER = re.compile(r"^\s*Amp\s+([^\r\n]+?)\s+Tier:\s*agent\s+usage\s+\$" + _AMT + r"\s+of\s+\$" + _AMT
                   + r"\s+remaining\b([^\r\n]*?)resets\s+upon\s+renewal\s+in\s+([0-9][0-9,]*)\s+(days?|months?)\b",
                   re.I | re.M)
# Frasi più vecchie (CodexBar, AmpUsageParser.swift): solo percentuali; conta «other usage», non «orb usage».
_SUB_SUFFIX = (r"\s*" + _AMT + r"\s*%\s+other\s+usage\s+and\s+" + _AMT
               + r"\s*%\s+orb\s+usage\s+remaining\s*-\s*resets\s+upon\s+renewal\s+in\s+"
               r"([0-9][0-9,]*)\s+(days?|months?)(?:\s+-\s+https?://\S+)?\s*$")
_SUBSCRIPTION = (re.compile(r"^\s*Subscription\s+(.+?):" + _SUB_SUFFIX, re.I | re.M),
                 re.compile(r"^\s*Amp\s+(.+?)\s+Subscription:" + _SUB_SUFFIX, re.I | re.M))
_PERIOD = re.compile(r"\bperiod\s+(\d{4}-\d{2}-\d{2})\s+to\s+(\d{4}-\d{2}-\d{2})\b", re.I)
_CREDITS = re.compile(r"^\s*Individual credits:\s*\$?" + _AMT + r"\s+remaining", re.I | re.M)
_WORKSPACE = re.compile(r"^\s*Workspace\s+(.+?):\s*\$?" + _AMT + r"\s+remaining", re.I | re.M)
_ENTERPRISE = re.compile(r"^\s*Workspace\s+(.+?):\s*usage\s+paid\s+by\s+your\s+enterprise\b", re.I | re.M)


def display_text(data) -> str:
    """Testo della risposta di userDisplayBalanceInfo."""
    if not isinstance(data, dict):
        raise ApiError(CAMBIATA)
    ok = data.get("ok")
    if ok is not True:
        error = data.get("error") if isinstance(data.get("error"), dict) else {}
        if error.get("code") == "auth-required":
            raise AuthError(SCADUTO)
        if ok is False:
            msg = str(error.get("message") or "").strip()[:200]
            raise ApiError("Amp ha risposto con un errore" + (f": «{msg}»" if msg else "") + ".")
        raise ApiError(CAMBIATA)
    result = data.get("result")
    text = result.get("displayText") if isinstance(result, dict) else None
    if not isinstance(text, str) or not text.strip():
        raise ApiError(CAMBIATA)
    return text


def _n(s: str) -> float | None:
    try:
        v = float(s.replace(",", ""))
    except ValueError:
        return None
    return v if v == v and abs(v) != float("inf") else None


def _ny_offset(d: date) -> timedelta:
    """Fuso di New York alle 20:00 del giorno d con le regole USA (dalla 2ª domenica di marzo alla 1ª di novembre):
    serve solo se manca il database dei fusi (Windows senza il pacchetto tzdata)."""
    march = date(d.year, 3, 8)
    march += timedelta(days=(6 - march.weekday()) % 7)
    november = date(d.year, 11, 1)
    november += timedelta(days=(6 - november.weekday()) % 7)
    return timedelta(hours=-4) if march <= d < november else timedelta(hours=-5)


def _new_york():
    try:
        from zoneinfo import ZoneInfo
        return ZoneInfo("America/New_York")
    except Exception:   # niente tzdata
        return None


def next_free_reset(now: datetime, zone=None) -> datetime:
    """Prossime 20:00 di America/New_York dopo now: l'azzeramento giornaliero di Amp Free. [zone] solo per i test
    («manuale» = regole USA senza database dei fusi)."""
    ny = _new_york() if zone is None else (None if zone == "manuale" else zone)
    if ny is not None:
        local = now.astimezone(ny)
        t = local.replace(hour=20, minute=0, second=0, microsecond=0)
        if t <= local:
            t = (local + timedelta(days=1)).replace(hour=20, minute=0, second=0, microsecond=0)
        return t.astimezone(timezone.utc)
    start = now.astimezone(timezone.utc).date() - timedelta(days=1)
    for k in range(4):
        d = start + timedelta(days=k)
        t = datetime(d.year, d.month, d.day, 20, tzinfo=timezone.utc) - _ny_offset(d)
        if t > now:
            return t
    return now + timedelta(days=1)


def _add_months(dt: datetime, n: int) -> datetime:
    y, m = divmod(dt.month - 1 + n, 12)
    year, month = dt.year + y, m + 1
    return dt.replace(year=year, month=month, day=min(dt.day, calendar.monthrange(year, month)[1]))


def parse(text: str, now: datetime, tz=None) -> list[Window]:
    """Righe del testo di Amp (come ampWindows in ServiziCodingLogic.kt). tz serve solo per sommare i mesi."""
    clean = _ANSI.sub("", text or "").replace("**", "")
    low = clean.lower()
    if not _SIGNED_IN.search(clean) and any(k in low for k in ("not logged in", "log in", "login", "sign in")):
        raise AuthError(SCADUTO)
    out: list[Window] = []

    m = _FREE.search(clean)
    remaining, quota = (_n(m.group(1)), _n(m.group(2))) if m else (None, None)
    if remaining is not None and quota is not None and quota > 0:
        used = max(0.0, quota - remaining)
        rate = _n(m.group(3)) if m.group(3) else None
        rate = rate if rate and rate > 0 else None
        length = timedelta(hours=max(1, int(quota / rate + 0.5))) if rate else None
        reset = now + timedelta(seconds=int(used / rate * 3600 + 0.5)) if rate and used > 0 else None
        out.append(Window("amp", "amp:free", "Amp Free", min(100.0, used / quota * 100), reset, length))
    else:
        m = _FREE_PCT.search(clean)
        rem = _n(m.group(1)) if m else None
        if rem is not None:
            daily = bool(m.group(2) or m.group(3))
            out.append(Window("amp", "amp:free", "Amp Free", 100.0 - min(100.0, max(0.0, rem)),
                              next_free_reset(now) if daily else None, timedelta(hours=24)))

    m = _TIER.search(clean)
    if m:
        remaining, limit = _n(m.group(2)), _n(m.group(3))
        count = m.group(5).replace(",", "")
        if remaining is not None and limit and limit > 0 and count.isdigit() and int(count) <= 1200:
            period = None
            p = _PERIOD.search(m.group(4))
            if p:
                try:
                    start, end = date.fromisoformat(p.group(1)), date.fromisoformat(p.group(2))
                    period = (start, end) if end > start else None
                except ValueError:
                    period = None
            if period:
                reset = datetime(period[1].year, period[1].month, period[1].day, tzinfo=timezone.utc)
                length = timedelta(days=(period[1] - period[0]).days)
            else:
                if m.group(6).lower().startswith("month"):
                    local = now.astimezone(tz) if tz else now
                    reset = _add_months(local, int(count)).astimezone(timezone.utc)
                else:
                    reset = now + timedelta(days=int(count))
                length = timedelta(days=30)
            out.append(Window("amp", "amp:agent", f"Agent del piano {m.group(1).strip()}",
                              min(100.0, max(0.0, (limit - remaining) / limit * 100)), reset, length))
    else:
        m = next((x for x in (rx.search(clean) for rx in _SUBSCRIPTION) if x), None)
        other = _n(m.group(2)) if m else None
        count = m.group(4).replace(",", "") if m else ""
        if other is not None and m.group(1).strip() and count.isdigit() and int(count) <= 1200:
            if m.group(5).lower().startswith("month"):
                local = now.astimezone(tz) if tz else now
                reset = _add_months(local, int(count)).astimezone(timezone.utc)
            else:
                reset = now + timedelta(days=int(count))
            out.append(Window("amp", "amp:agent", f"Agent del piano {m.group(1).strip()}",
                              100.0 - min(100.0, max(0.0, other)), reset, timedelta(days=30)))

    m = _CREDITS.search(clean)
    v = _n(m.group(1)) if m else None
    if v is not None:
        out.append(Window("amp", "amp:credits", "Crediti personali", 0.0, None, None,
                          note=money_text(v, "USD"), amount=v))
    for m in _WORKSPACE.finditer(clean):
        name, v = m.group(1).strip(), _n(m.group(2))
        if name and v is not None:
            out.append(Window("amp", f"amp:ws:{name}", f"Crediti workspace {name}", 0.0, None, None,
                              note=money_text(v, "USD")))
    for m in _ENTERPRISE.finditer(clean):
        name = m.group(1).strip()
        if name:
            out.append(Window("amp", f"amp:ent:{name}", f"Workspace {name}", 0.0, None, None,
                              note="pagato dall'azienda"))
    if not out:
        raise ApiError(CAMBIATA)
    seen: set[str] = set()
    return [w for w in out if not (w.key in seen or seen.add(w.key))]


# ---------------- CLI di Amp ----------------

def _same_dir(a: str, b: str) -> bool:
    return os.path.normcase(os.path.realpath(a)) == os.path.normcase(os.path.realpath(b))


def _amp_names() -> list[str]:
    """Nomi da cercare: su Windows solo con le estensioni eseguibili (come PATHEXT), altrove «amp»."""
    if sys.platform == "win32":
        exts = [e.strip().lower() for e in os.environ.get("PATHEXT", ".COM;.EXE;.BAT;.CMD").split(";")]
        return ["amp" + e for e in (".exe", ".cmd", ".bat", ".com") if e in exts or not any(exts)]
    return ["amp"]


def amp_executable() -> str | None:
    """La CLI di Amp nelle sole cartelle (assolute) di PATH, mai nella cartella corrente. Non usa shutil.which:
    su Windows which() guarda sempre prima la cartella corrente, anche con path=, quindi un «amp.cmd» lasciato
    lì (per esempio in Download) nasconderebbe quello vero o verrebbe eseguito."""
    cwd = os.getcwd()
    for folder in os.environ.get("PATH", "").split(os.pathsep):
        folder = folder.strip().strip('"')
        if not folder or not os.path.isabs(folder) or _same_dir(folder, cwd):
            continue
        for name in _amp_names():
            found = os.path.join(folder, name)
            if os.path.isfile(found) and (sys.platform == "win32" or os.access(found, os.X_OK)):
                return found
    return None


def _kill_tree(proc) -> None:
    """Ferma «amp usage» e i suoi figli. Su Windows amp.cmd è cmd.exe che lancia node.exe: proc.kill() ferma solo
    cmd.exe e node.exe resta vivo con le pipe aperte, quindi taskkill /T sull'albero (al massimo 5 s)."""
    if sys.platform == "win32":
        try:
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(proc.pid)], stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000))
        except (OSError, subprocess.SubprocessError):
            pass
    try:
        proc.kill()
    except Exception:
        pass


def _reader(stream, sink: list, done: threading.Event) -> None:
    """Thread daemon: legge al massimo MAX_OUTPUT + 1 byte (uno in più = uscita troppo lunga)."""
    try:
        sink.append(stream.read(MAX_OUTPUT + 1) or b"")
    except Exception:
        sink.append(b"")
    finally:
        done.set()


def read_with_cli(exe: str, timeout: float = CLI_TIMEOUT, popen=subprocess.Popen, kill=None) -> str:
    """Esegue «amp usage» (argomenti fissi, senza finestra, NO_COLOR=1) e restituisce il testo (al massimo 256 KB):
    l'uscita normale o, se è vuota, quella di errore, come AmpCLIProbe.swift. Le pipe si leggono in thread daemon
    con una scadenza unica (time.monotonic): niente communicate() senza limite, che su Windows può restare
    bloccato per sempre se un figlio tiene aperte le pipe. Allo scadere fermo l'albero dei processi."""
    kill = kill or _kill_tree
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if sys.platform == "win32" else 0
    env = dict(os.environ)
    env["NO_COLOR"] = "1"
    try:
        proc = popen([exe, "usage"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                     creationflags=flags, env=env)
    except OSError as e:
        raise ApiError(f"Non riesco ad avviare la CLI di Amp: {e}") from e
    deadline = time.monotonic() + timeout
    out_buf: list = []
    err_buf: list = []
    out_done, err_done = threading.Event(), threading.Event()
    threading.Thread(target=_reader, args=(proc.stdout, out_buf, out_done), daemon=True).start()
    threading.Thread(target=_reader, args=(proc.stderr, err_buf, err_done), daemon=True).start()

    def left() -> float:
        return max(0.0, deadline - time.monotonic())

    def too_late() -> ApiError:
        kill(proc)
        return ApiError("La CLI di Amp non ha risposto in tempo.")

    if not out_done.wait(left()):
        raise too_late()
    out_bytes = out_buf[0] if out_buf else b""
    if len(out_bytes) > MAX_OUTPUT:   # uscita troppo lunga: tengo i primi 256 KB e fermo la CLI
        kill(proc)
        return out_bytes[:MAX_OUTPUT].decode("utf-8", errors="replace")
    if not err_done.wait(left()):
        raise too_late()
    try:
        code = proc.wait(timeout=left())
    except subprocess.TimeoutExpired:
        raise too_late() from None
    out = out_bytes.decode("utf-8", errors="replace")
    err = (err_buf[0] if err_buf else b"")[:MAX_OUTPUT].decode("utf-8", errors="replace")
    text = out if out.strip() else err
    if code != 0:
        low = (out + "\n" + err).lower()
        if any(k in low for k in ("not logged in", "log in", "login", "sign in", "unauthorized")):
            raise AuthError(SCADUTO)
        raise ApiError(f"«amp usage» non ha funzionato (codice {code}).")
    return text


class AmpProvider(Provider):
    id = "amp"
    name = "Amp"
    credential_label = "Token di accesso di Amp"
    help = ("Se usi la CLI di Amp su questo PC non serve niente: chiedo i consumi a «amp usage». "
            "Altrimenti crea un access token su ampcode.com → Settings e incollalo qui.")

    def __init__(self, find_exe=None, cli=None):
        # Funzioni sostituibili nei test; di default quelle del modulo (lette a ogni chiamata).
        self._find_exe = find_exe
        self._cli = cli

    def _exe(self) -> str | None:
        return (self._find_exe or amp_executable)()

    def auto_credential(self) -> str | None:
        return AUTO if self._exe() else None

    def fetch(self, credential: str, http, cache: dict) -> list[Window]:
        now = datetime.now(timezone.utc)
        if credential == AUTO:
            exe = self._exe()
            if not exe:
                raise ApiError("Non trovo più la CLI di Amp: reinstallala o incolla un token di ampcode.com.")
            windows = parse((self._cli or read_with_cli)(exe), now)
            cache["source"] = "cli"
            return windows
        token = bearer_token(credential, "Il token di Amp")
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json",
                   "Content-Type": "application/json"}
        try:
            _, text = post(http, URL, headers, BODY)
        except AuthError as e:
            raise AuthError(SCADUTO) from e
        cache["source"] = "token"
        return parse(display_text(parse_json(text)), now)
