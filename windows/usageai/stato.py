"""Stato dei servizi (mod. 8): pallino e voci nel menu quando un servizio AI ha problemi in corso.

È la stessa logica di StatusLogic.kt dell'app Android. Fonti (documentazione di CodexBar, docs/status.md):
- Statuspage.io, api/v2/status.json: {"status": {"indicator": "none|minor|major|critical", "description": "…"}};
  «maintenance» vale come un problema lieve, un valore sconosciuto come UNKNOWN;
- Gemini: il feed degli incidenti di Google Workspace (incidents.json), un array di incidenti con begin, end,
  external_desc, status_impact, severity, service_name e affected_products[{title, id}].

Le pagine di stato sono pubbliche: si leggono senza credenziali né cookie, in parallelo, con un client a parte
(urllib, libreria standard), indipendente dai controlli dei consumi. Lo stato resta in stato-servizi.json.
"""
from __future__ import annotations

import json
import logging
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, replace
from datetime import datetime, timedelta

from .core import PROVIDER_NAMES, parse_datetime

log = logging.getLogger("usageai")

NONE, MINOR, MAJOR, UNKNOWN = "NONE", "MINOR", "MAJOR", "UNKNOWN"
GEMINI_PRODUCT_ID = "npdyhgECDJ6tB66MxXyo"
FILE = "stato-servizi.json"
STALE = timedelta(minutes=60)        # più vecchio di così: stato sconosciuto, niente pallino
GOOGLE_EVERY = timedelta(minutes=30)  # il feed di Google pesa circa 280 KB


@dataclass(frozen=True)
class Source:
    provider: str
    api_url: str
    page_url: str
    google: bool = False


SOURCES = (
    Source("claude", "https://status.claude.com/api/v2/status.json", "https://status.claude.com"),
    Source("codex", "https://status.openai.com/api/v2/status.json", "https://status.openai.com"),
    Source("cursor", "https://status.cursor.com/api/v2/status.json", "https://status.cursor.com"),
    Source("copilot", "https://www.githubstatus.com/api/v2/status.json", "https://www.githubstatus.com"),
    Source("gemini", "https://www.google.com/appsstatus/dashboard/incidents.json",
           "https://www.google.com/appsstatus/dashboard/", google=True),
)


@dataclass(frozen=True)
class ServiceStatus:
    level: str
    text: str
    page: str
    checked_at: datetime
    since: datetime | None = None


class StatusError(Exception):
    """Pagina di stato non leggibile: resta lo stato di prima."""


def _str(v) -> str | None:
    return v if isinstance(v, str) else None


def parse_statuspage(text: str) -> tuple[str, str]:
    try:
        data = json.loads(text)
    except ValueError as e:
        raise StatusError("Pagina di stato non leggibile.") from e
    status = data.get("status") if isinstance(data, dict) else None
    if not isinstance(status, dict):
        raise StatusError("Pagina di stato non leggibile.")
    indicator = (_str(status.get("indicator")) or "").strip().lower()
    level = {"none": NONE, "minor": MINOR, "maintenance": MINOR, "major": MAJOR, "critical": MAJOR}.get(
        indicator, UNKNOWN)
    return level, (_str(status.get("description")) or "").strip()


def parse_google_incidents(text: str, now: datetime) -> tuple[str, str]:
    """L'incidente attivo più grave che riguarda Gemini (attivo: «end» assente, vuoto o nel futuro)."""
    try:
        data = json.loads(text)
    except ValueError as e:
        raise StatusError("Feed degli incidenti di Google non leggibile.") from e
    if not isinstance(data, list):
        raise StatusError("Feed degli incidenti di Google non leggibile.")
    best: tuple[str, str] | None = None
    for o in data:
        if not isinstance(o, dict):
            continue
        end = _str(o.get("end"))
        if end and end.strip():
            at = parse_datetime(end)
            if at is None or at <= now:
                continue
        products = [p for p in (o.get("affected_products") or []) if isinstance(p, dict)] \
            if isinstance(o.get("affected_products"), list) else []
        gemini = any(_str(p.get("id")) == GEMINI_PRODUCT_ID or (_str(p.get("title")) or "").strip() == "Gemini"
                     for p in products) or (_str(o.get("service_name")) or "").strip() == "Gemini"
        if not gemini:
            continue
        major = _str(o.get("status_impact")) == "SERVICE_OUTAGE" or (_str(o.get("severity")) or "").lower() == "high"
        level = MAJOR if major else MINOR
        first = next((line.strip() for line in (_str(o.get("external_desc")) or "").strip().splitlines()
                      if line.strip()), "")
        if len(first) > 120:
            first = first[:119].rstrip() + "…"
        if best is None or (level == MAJOR and best[0] != MAJOR):
            best = (level, first)
    return best or (NONE, "")


def next_status(old: ServiceStatus | None, level: str, text: str, page: str, now: datetime) -> ServiceStatus:
    """Stato dopo una lettura riuscita: since resta finché il livello non torna NONE."""
    since = None if level == NONE else (old.since if old and old.since else now)
    return ServiceStatus(level, text, page, now, since)


def stale_status(s: ServiceStatus, now: datetime) -> ServiceStatus:
    return replace(s, level=UNKNOWN) if now - s.checked_at > STALE else s


def should_alert_status(old: ServiceStatus | None, new: ServiceStatus) -> bool:
    return new.level == MAJOR and (old is None or old.level != MAJOR)


def status_alert_after_quiet(provider: str, notify: bool, level: str, quiet: bool,
                             pending: set) -> tuple[bool, set]:
    """Nel silenzio il disservizio aspetta; dopo, arriva solo se è ancora grave (rev. 6, come statusAlertAfterQuiet).

    Restituisce (notificare adesso?, servizi in attesa)."""
    if quiet:
        if notify:
            return False, pending | {provider}
        if level != MAJOR:
            return False, pending - {provider}
        return False, set(pending)
    return notify or (provider in pending and level == MAJOR), pending - {provider}


def status_line(s: ServiceStatus | None) -> str | None:
    if s is None or s.level not in (MINOR, MAJOR):
        return None
    head = "● Problemi lievi in corso" if s.level == MINOR else "● Disservizio in corso"
    return f"{head}: {s.text}" if s.text.strip() else head


def apply_read(saved: ServiceStatus | None, level: str, text: str, page: str,
               now: datetime) -> tuple[ServiceStatus, bool]:
    """Lettura riuscita: (stato nuovo, notificare?). Il confronto usa il livello salvato senza scadenza: dopo più
    di 60 minuti senza controlli (sospensione) lo stesso disservizio non si notifica di nuovo. since resta."""
    new = next_status(saved, level, text, page, now)
    return new, should_alert_status(saved, new)


def voce_menu(name: str, s: ServiceStatus | None) -> str | None:
    """«Stato di Claude: <descrizione>» per il menu; senza descrizione il tipo di problema. None se va tutto bene."""
    if s is None or s.level not in (MINOR, MAJOR):
        return None
    desc = s.text.strip() or ("Problemi lievi in corso" if s.level == MINOR else "Disservizio in corso")
    text = f"Stato di {name}: {desc}"
    return text if len(text) <= 100 else text[:99] + "…"


def google_due(last: datetime | None, now: datetime) -> bool:
    return last is None or now - last >= GOOGLE_EVERY


def suffisso(s: ServiceStatus | None) -> str:
    """Testo dopo il nome del servizio nel menu."""
    if s is None or s.level not in (MINOR, MAJOR):
        return ""
    return " · ● problemi lievi in corso" if s.level == MINOR else " · ● disservizio in corso"


def to_json(statuses: dict, google_at: datetime | None) -> dict:
    return {
        "google_at": google_at.isoformat() if google_at else None,
        "servizi": {pid: {"level": s.level, "text": s.text, "page": s.page, "checked_at": s.checked_at.isoformat(),
                          "since": s.since.isoformat() if s.since else None}
                    for pid, s in statuses.items()},
    }


def from_json(data) -> tuple[dict, datetime | None]:
    """Lettura tollerante: le voci rotte si saltano."""
    if not isinstance(data, dict):
        return {}, None
    out = {}
    servizi = data.get("servizi")
    for pid, v in (servizi.items() if isinstance(servizi, dict) else ()):
        if not isinstance(v, dict) or v.get("level") not in (NONE, MINOR, MAJOR, UNKNOWN):
            continue
        checked = parse_datetime(v.get("checked_at"))
        if checked is None:
            continue
        out[pid] = ServiceStatus(v["level"], _str(v.get("text")) or "", _str(v.get("page")) or "", checked,
                                 parse_datetime(v.get("since")))
    return out, parse_datetime(data.get("google_at"))


# ---------- lettura (con effetti) ----------

class _Resp:
    def __init__(self, status_code: int, text: str):
        self.status_code = status_code
        self.text = text


class UrllibHttp:
    """Client minimo senza cookie, con la stessa forma di curl_cffi (get → status_code, text).

    Uno nuovo a ogni lettura: niente stato condiviso fra i thread e nessun cookie dei servizi."""

    def get(self, url: str, headers: dict, timeout: float = 8):
        req = urllib.request.Request(url, headers={"User-Agent": "UsageAI", **headers})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return _Resp(r.status, r.read().decode("utf-8", "replace"))
        except urllib.error.HTTPError as e:
            return _Resp(e.code, e.read().decode("utf-8", "replace") if e.fp else "")


TIMEOUT = 8   # secondi per collegarsi e per ogni lettura, come nell'app Android


def _leggi(http, src: Source, now: datetime) -> tuple[str, str]:
    """Una pagina di stato. Senza base.request: niente registro diagnostico (mod. 41) né salvataggio delle
    risposte, che le letture di stato riempirebbero."""
    r = http.get(src.api_url, headers={"Accept": "application/json"}, timeout=TIMEOUT)
    status = getattr(r, "status_code", 0)
    if status != 200:
        raise StatusError(f"Pagina di stato non disponibile (HTTP {status}).")
    text = getattr(r, "text", "") or ""
    return parse_google_incidents(text, now) if src.google else parse_statuspage(text)


def aggiorna(app, now: datetime, http=None, tz=None) -> dict:
    """Legge le pagine di stato dei servizi configurati e accesi, salva e notifica i disservizi gravi.

    Un errore lascia lo stato di prima, che dopo 60 minuti diventa sconosciuto. Restituisce app.status."""
    from . import conti, quiet, storage

    settings = app.settings
    if not settings.status_enabled:
        app.status = {}
        return app.status
    path = storage.data_dir() / FILE
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        raw = {}
    old, google_at = from_json(raw)
    # rev. 6: disservizi iniziati nelle ore di silenzio, in attesa della fine (lettura tollerante)
    attesa_salvata = raw.get("in_attesa") if isinstance(raw, dict) else None
    in_attesa = {x for x in attesa_salvata if isinstance(x, str)} if isinstance(attesa_salvata, list) else set()
    # rev. 6: anche i servizi configurati solo con un account in più («claude:@2» → claude)
    active = {conti.account_base(p.id) for p, _ in app.active_providers()}
    google_now = google_due(google_at, now)
    sources = [s for s in SOURCES if s.provider in active and (not s.google or google_now)]
    if any(s.google for s in sources):
        google_at = now

    def one(src):
        try:
            return src.provider, _leggi(http or UrllibHttp(), src, now)
        except Exception as e:   # rete, HTTP, formato: resta lo stato di prima
            log.info("stato di %s non letto: %s", src.provider, type(e).__name__)
            return src.provider, None

    results = {}
    if sources:
        with ThreadPoolExecutor(max_workers=len(sources)) as pool:
            results = dict(pool.map(one, sources))

    updated = {pid: s for pid, s in old.items() if pid in active}
    quiet_now = settings.quiet_enabled and quiet.is_quiet(now, settings.quiet_start, settings.quiet_end, tz)
    for src in sources:
        read = results.get(src.provider)
        if read is None:
            continue
        # Confronto con il livello salvato senza scadenza: dopo la sospensione lo stesso disservizio non si ripete.
        new, alert = apply_read(old.get(src.provider), read[0], read[1], src.page_url, now)
        updated[src.provider] = new
        post, in_attesa = status_alert_after_quiet(src.provider, alert, new.level, quiet_now, in_attesa)
        if post and settings.status_alerts_enabled:
            name = PROVIDER_NAMES.get(src.provider, src.provider)
            desc = (new.text or "Disservizio in corso").rstrip(".")
            app.notify(f"{name}: disservizio in corso", f"{desc}. La pagina di stato è nel menu di UsageAI.")
    try:
        tmp = path.with_suffix(".tmp")
        dati = to_json(updated, google_at)
        dati["in_attesa"] = sorted(in_attesa & active)
        tmp.write_text(json.dumps(dati, indent=1, ensure_ascii=False), encoding="utf-8")
        tmp.replace(path)
    except OSError:
        log.exception("stato dei servizi non salvato")
    app.status = {pid: stale_status(s, now) for pid, s in updated.items()}
    return app.status
