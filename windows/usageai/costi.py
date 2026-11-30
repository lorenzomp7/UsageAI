"""Costo stimato in € dai log locali di Claude Code e Codex (mod. 12, solo Windows).

Privacy: si leggono solo i file *.jsonl delle cartelle dei log (mai credenziali, token o impostazioni della
CLI), in sola lettura; delle righe si tengono solo i contatori dei token, il modello e l'ora. Niente esce
dal PC. Lo stato sta in %APPDATA%\\UsageAI\\costi.json.

DA CONFERMARE con una riga vera: i nomi dei campi non sono nella documentazione. Sono quelli dei log di
Claude Code e Codex descritti da CodexBar (docs/claude.md, docs/codex.md):
- Claude Code: righe con ``type: "assistant"`` e ``message.usage`` (``input_tokens``,
  ``cache_creation_input_tokens``, ``cache_read_input_tokens``, ``output_tokens``), ``message.model``,
  ``message.id``, ``requestId``, ``sessionId``, ``timestamp``, ``message.stop_reason``.
- Codex: ``turn_context`` (``payload.model``) ed ``event_msg`` con ``payload.type: "token_count"``
  (``payload.info.total_token_usage`` e ``last_token_usage`` con ``input_tokens``, ``cached_input_tokens``,
  ``output_tokens``).
Il lettore è tollerante: un campo mancante vale 0 e una riga non leggibile si salta. Se i totali restano a 0
con log veri, i nomi sono diversi: serve una riga di log ripulita.

Lettura incrementale: per ogni file si salva fin dove è stato letto (offset); si legge in binario a blocchi,
si scartano prima del json le righe senza i marcatori, una riga finale senza a capo non si legge finché non è
completa, un file più corto riparte da zero. Al massimo 50 MB per passata; aggregati di 60 giorni.
"""
from __future__ import annotations

import copy
import json
import logging
import math
import os
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from .core import parse_datetime
from .prezzi import prezzo

log = logging.getLogger("usageai")

FILE_NAME = "costi.json"
BUDGET = 50_000_000          # byte letti al massimo per passata
GIORNI_TENUTI = 60
SEEN_MAX = 500               # chiavi dei doppioni di Claude tenute per file
LUNGO_CODEX = 272_000        # oltre questi token in ingresso: ingresso ×2 e uscita ×1,5
MARCATORI = (b'"usage"', b"token_count", b"turn_context")
_BLOCCO = 1 << 20
_SCONOSCIUTO = "(modello sconosciuto)"
_DAYS_IT = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]

# Ordine dei contatori di ogni aggregato.
IN, CACHE_READ, CACHE_WRITE, OUT, IN_LUNGO, CACHE_READ_LUNGO, OUT_LUNGO = range(7)


# ---------- cartelle ----------

def cartelle_claude(env=os.environ, home: Path | None = None) -> list[Path]:
    """Cartelle «projects» di Claude Code: CLAUDE_CONFIG_DIR (anche più d'una, separate da virgola),
    ~/.config/claude e ~/.claude. Quelle che non esistono si saltano alla lettura."""
    home = home or Path.home()
    out: list[Path] = []
    for d in (env.get("CLAUDE_CONFIG_DIR") or "").split(","):
        if d.strip():
            out.append(Path(d.strip()) / "projects")
    out += [home / ".config" / "claude" / "projects", home / ".claude" / "projects"]
    seen, uniq = set(), []
    for p in out:
        if str(p) not in seen:
            seen.add(str(p))
            uniq.append(p)
    return uniq


def cartelle_codex(env=os.environ, home: Path | None = None) -> list[Path]:
    """Cartella di Codex: CODEX_HOME oppure ~/.codex (dentro: sessions/ e archived_sessions/)."""
    home = home or Path.home()
    base = env.get("CODEX_HOME")
    return [Path(base) if base and base.strip() else home / ".codex"]


# ---------- righe ----------

def _n(v) -> int:
    """Contatore tollerante: un numero finito ≥ 0, altrimenti 0."""
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return 0
    if isinstance(v, float) and not math.isfinite(v):
        return 0
    return max(0, int(v))


def _giorno(ts, tz) -> str | None:
    dt = parse_datetime(ts)
    return None if dt is None else dt.astimezone(tz).date().isoformat()


def leggi_claude(riga: dict, tz=None) -> tuple[str, str, str, list] | None:
    """(chiave dei doppioni, giorno locale, modello, contatori) di una risposta di Claude, oppure None.

    Si saltano le righe senza ``message.usage``, il modello ``<synthetic>`` e le richieste incomplete
    (``stop_reason`` esplicitamente null, ingresso > 0, uscita 0 e nessun contatore di cache).
    Chiave: message.id + requestId, altrimenti sessionId + message.id; vuota se manca message.id.
    """
    if not isinstance(riga, dict) or riga.get("type") != "assistant":
        return None
    msg = riga.get("message")
    if not isinstance(msg, dict) or not isinstance(msg.get("usage"), dict):
        return None
    usage = msg["usage"]
    modello = msg.get("model") if isinstance(msg.get("model"), str) and msg.get("model") else _SCONOSCIUTO
    if modello == "<synthetic>":
        return None
    inp, out = _n(usage.get("input_tokens")), _n(usage.get("output_tokens"))
    cw, cr = _n(usage.get("cache_creation_input_tokens")), _n(usage.get("cache_read_input_tokens"))
    if "stop_reason" in msg and msg["stop_reason"] is None and inp > 0 and out == 0 and cw == 0 and cr == 0:
        return None
    giorno = _giorno(riga.get("timestamp"), tz)
    if giorno is None:
        return None
    mid, rid, sid = msg.get("id"), riga.get("requestId"), riga.get("sessionId")
    chiave = ""
    if isinstance(mid, str) and mid:
        if isinstance(rid, str) and rid:
            chiave = f"{mid}|{rid}"
        elif isinstance(sid, str) and sid:
            chiave = f"{sid}|{mid}"
        else:
            chiave = mid
    return chiave, giorno, modello, [inp, cr, cw, out, 0, 0, 0]


def leggi_codex(riga: dict, stato_file: dict, tz=None) -> tuple[str, str, list] | None:
    """(giorno locale, modello, contatori) di un evento token_count di Codex, oppure None.

    ``turn_context`` aggiorna solo il modello del file. I token sono la differenza dal totale precedente dello
    stesso file (un totale che scende riparte da sé stesso); la parte non in cache è ingresso − cache. Se
    l'ultima richiesta supera 272K token in ingresso, i token vanno nei contatori «lungo contesto».
    """
    if not isinstance(riga, dict) or not isinstance(riga.get("payload"), dict):
        return None
    payload = riga["payload"]
    if riga.get("type") == "turn_context":
        m = payload.get("model")
        if isinstance(m, str) and m:
            stato_file["model"] = m
        return None
    if riga.get("type") != "event_msg" or payload.get("type") != "token_count":
        return None
    info = payload.get("info")
    if not isinstance(info, dict) or not isinstance(info.get("total_token_usage"), dict):
        return None
    tot = info["total_token_usage"]
    cur = [_n(tot.get("input_tokens")), _n(tot.get("cached_input_tokens")), _n(tot.get("output_tokens"))]
    prev = stato_file.get("last_total")
    if not (isinstance(prev, list) and len(prev) == 3 and all(isinstance(x, int) for x in prev)):
        prev = [0, 0, 0]
    if any(c < p for c, p in zip(cur, prev)):
        prev = [0, 0, 0]
    stato_file["last_total"] = cur
    d_in, d_cached, d_out = (c - p for c, p in zip(cur, prev))
    if d_in == 0 and d_cached == 0 and d_out == 0:
        return None
    giorno = _giorno(riga.get("timestamp"), tz)
    if giorno is None:
        return None
    cached = min(d_cached, d_in)
    nuovo = d_in - cached
    last = info.get("last_token_usage")
    lungo = isinstance(last, dict) and _n(last.get("input_tokens")) > LUNGO_CODEX
    tok = [0, 0, 0, 0, nuovo, cached, d_out] if lungo else [nuovo, cached, 0, d_out, 0, 0, 0]
    modello = stato_file.get("model") if isinstance(stato_file.get("model"), str) else _SCONOSCIUTO
    return giorno, modello or _SCONOSCIUTO, tok


# ---------- scansione ----------

def _nuovo(tipo: str) -> dict:
    return {"tipo": tipo, "path": "", "size": 0, "mtime": 0.0, "offset": 0, "agg": {}, "seen": {},
            "model": None, "last_total": None}


def _azzera(e: dict) -> None:
    e.update(offset=0, agg={}, seen={}, model=None, last_total=None)


def _aggiungi(e: dict, giorno: str, modello: str, tok: list, segno: int = 1) -> None:
    agg = e.setdefault("agg", {})
    if segno < 0 and modello not in agg.get(giorno, {}):
        return   # giorno già potato: niente da togliere
    cur = agg.setdefault(giorno, {}).setdefault(modello, [0] * 7)
    for i in range(7):
        cur[i] = max(0, cur[i] + segno * tok[i])


def _riga(line: bytes, e: dict, tz) -> None:
    if not any(m in line for m in MARCATORI):
        return
    try:
        obj = json.loads(line)
    except ValueError:      # comprende UnicodeDecodeError
        return
    if not isinstance(obj, dict):
        return
    if e["tipo"] == "codex":
        r = leggi_codex(obj, e, tz)
        if r is not None:
            _aggiungi(e, r[0], r[1], r[2])
        return
    r = leggi_claude(obj, tz)
    if r is None:
        return
    chiave, giorno, modello, tok = r
    if chiave:
        seen = e.setdefault("seen", {})
        old = seen.pop(chiave, None)   # doppione: vince l'ultima riga
        if isinstance(old, list) and len(old) == 3:
            _aggiungi(e, old[0], old[1], old[2], -1)
        seen[chiave] = [giorno, modello, tok]
        while len(seen) > SEEN_MAX:
            seen.pop(next(iter(seen)))
    _aggiungi(e, giorno, modello, tok)


def _leggi_file(path: Path, e: dict, tz, budget: int) -> tuple[int, bool]:
    """Legge dall'offset le righe complete; restituisce (byte letti, budget finito prima della fine)."""
    letti = 0
    with open(path, "rb") as f:
        f.seek(e["offset"])
        pos, buf = e["offset"], b""
        while letti < budget:
            blocco = f.read(min(_BLOCCO, budget - letti))
            if not blocco:
                e["offset"] = pos
                return letti, False
            letti += len(blocco)
            cerca = len(buf)   # nella parte già letta non c'è nessun a capo
            buf += blocco
            start = 0
            while True:
                nl = buf.find(b"\n", max(start, cerca))
                if nl < 0:
                    break
                _riga(buf[start:nl], e, tz)
                start = nl + 1
            pos += start
            buf = buf[start:]
        if pos == e["offset"] and buf:
            # Una sola riga più lunga dell'intero budget: si salta fino al suo a capo, se c'è.
            salto = len(buf)
            while True:
                blocco = f.read(_BLOCCO)
                if not blocco:
                    return letti, False   # riga finale incompleta: offset invariato, si riprova dopo
                nl = blocco.find(b"\n")
                if nl >= 0:
                    e["offset"] = pos + salto + nl + 1
                    return letti, True
                salto += len(blocco)
        e["offset"] = pos
        return letti, f.read(1) != b""


def _elenco(cartelle_c, cartelle_x) -> list[tuple[float, int, Path, str, str]]:
    out = []

    def add(p: Path, chiave: str, tipo: str):
        try:
            st = p.stat()
        except OSError:
            return
        if p.is_file():
            out.append((st.st_mtime, st.st_size, p, chiave, tipo))

    def files(d: Path, ricorsivo: bool):
        try:
            if d.is_dir():
                yield from (d.rglob("*.jsonl") if ricorsivo else d.glob("*.jsonl"))
        except OSError:
            return

    for d in cartelle_c:
        for p in files(Path(d), True):
            add(p, "claude:" + str(p), "claude")
    for d in cartelle_x:
        # La chiave di Codex è il nome del file: un file spostato in archivio non si conta due volte.
        for p in files(Path(d) / "sessions", True):
            add(p, "codex:" + p.name, "codex")
        for p in files(Path(d) / "archived_sessions", False):
            add(p, "codex:" + p.name, "codex")
    out.sort(key=lambda x: -x[0])   # prima i file cambiati da poco: oggi si aggiorna subito
    return out


def scansiona(stato: dict, cartelle_c, cartelle_x, tz=None, budget_byte: int = BUDGET,
              now: datetime | None = None) -> dict:
    """Legge le righe nuove di tutti i log (al massimo budget_byte byte) e aggiorna stato, che restituisce.

    I file spariti restano (Claude Code cancella i log vecchi); gli aggregati di oltre 60 giorni si tolgono.
    ``stato["da_leggere"]`` è vero se il budget è finito prima di leggere tutto.
    """
    now = now or datetime.now(timezone.utc)
    files = stato.setdefault("file", {})
    budget, resto, visti = budget_byte, False, set()
    for mtime, size, path, chiave, tipo in _elenco(cartelle_c, cartelle_x):
        if chiave in visti:      # stesso file Codex in sessions/ e in archived_sessions/
            continue
        visti.add(chiave)
        e = files.get(chiave)
        if not isinstance(e, dict) or e.get("tipo") != tipo or not isinstance(e.get("offset"), int):
            e = files[chiave] = _nuovo(tipo)
        e["path"] = str(path)
        if size < e["offset"]:
            _azzera(e)           # file accorciato o riscritto: si rilegge da zero, senza doppioni
        e["size"], e["mtime"] = size, mtime
        if size == e["offset"]:
            continue
        if budget <= 0:
            resto = True
            continue
        try:
            letti, finito_budget = _leggi_file(path, e, tz, budget)
        except OSError:
            log.info("costo stimato: file non leggibile")
            continue
        budget -= letti
        resto = resto or finito_budget
    _pota(stato, now, tz)
    stato["da_leggere"] = resto
    return stato


def _pota(stato: dict, now: datetime, tz) -> None:
    limite = (now.astimezone(tz).date() - timedelta(days=GIORNI_TENUTI)).isoformat()
    for e in stato.get("file", {}).values():
        agg = e.get("agg") or {}
        for g in [g for g in agg if g < limite]:
            del agg[g]
        seen = e.get("seen") or {}
        for k in [k for k, v in seen.items() if not isinstance(v, list) or not v or v[0] < limite]:
            del seen[k]


def carica_stato(folder: Path) -> dict:
    try:
        raw = json.loads((Path(folder) / FILE_NAME).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {"file": {}}
    if not isinstance(raw, dict) or not isinstance(raw.get("file"), dict):
        return {"file": {}}
    return raw


def salva_stato(folder: Path, stato: dict) -> None:
    path = Path(folder) / FILE_NAME
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(stato, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    tmp.replace(path)


# ---------- costi e testi ----------

def costo_usd(modello: str, token: list) -> float | None:
    """Costo in USD dei contatori; None se il modello non ha prezzo (mai 0)."""
    p = prezzo(modello)
    if p is None:
        return None
    pin, pcr, pcw, pout = p
    t = [_n(x) for x in (list(token) + [0] * 7)[:7]]
    usd = (t[IN] * pin + t[CACHE_READ] * pcr + t[CACHE_WRITE] * pcw + t[OUT] * pout
           + 2 * (t[IN_LUNGO] * pin + t[CACHE_READ_LUNGO] * pcr) + 1.5 * t[OUT_LUNGO] * pout)
    return usd / 1_000_000


def rapporto(stato: dict, now: datetime, eur_per_usd: float, tz=None) -> dict:
    """Oggi, ultimi 7 giorni (oggi compreso), i 30 giorni, i modelli dei 7 giorni e i prezzi mancanti, in €."""
    oggi = now.astimezone(tz).date()
    giorni = [(oggi - timedelta(days=i)).isoformat() for i in range(30)]
    sette = set(giorni[:7])
    per_giorno = {g: {"claude": 0.0, "codex": 0.0} for g in giorni}
    modelli: dict[str, dict] = {}
    mancanti: dict[str, int] = {}
    mancanti_7 = False
    for e in (stato.get("file") or {}).values():
        tipo = e.get("tipo") if e.get("tipo") in ("claude", "codex") else "claude"
        for g, per_modello in (e.get("agg") or {}).items():
            if g not in per_giorno or not isinstance(per_modello, dict):
                continue
            for modello, tok in per_modello.items():
                n = sum(_n(x) for x in tok) if isinstance(tok, list) else 0
                if n == 0:
                    continue
                usd = costo_usd(modello, tok)
                if usd is None:
                    mancanti[modello] = mancanti.get(modello, 0) + n
                    mancanti_7 = mancanti_7 or g in sette
                else:
                    per_giorno[g][tipo] += usd * eur_per_usd
                if g in sette:
                    m = modelli.setdefault(modello, {"modello": modello, "token": 0, "eur": 0.0})
                    m["token"] += n
                    if usd is None:
                        m["eur"] = None
                    elif m["eur"] is not None:
                        m["eur"] += usd * eur_per_usd
    righe = [{"giorno": g, "claude": v["claude"], "codex": v["codex"], "totale": v["claude"] + v["codex"]}
             for g, v in ((g, per_giorno[g]) for g in giorni)]
    return {
        "oggi": righe[0]["totale"],
        "settimana": sum(r["totale"] for r in righe[:7]),
        "giorni": righe,
        "per_modello": sorted(modelli.values(), key=lambda m: (m["eur"] is None, -(m["eur"] or 0), m["modello"])),
        "mancanti": sorted(mancanti.items()),
        "mancanti_settimana": mancanti_7,
    }


def fmt_euro(v: float) -> str:
    """Sotto 10 € «4,20 €», da 10 € «18 €» (migliaia con il punto)."""
    if round(v, 2) < 10:
        return f"{v:.2f}".replace(".", ",") + " €"
    return f"{int(math.floor(v + 0.5)):,}".replace(",", ".") + " €"


def fmt_token(n: int) -> str:
    return f"{n:,}".replace(",", ".")


def fmt_giorno(iso: str) -> str:
    """«lun 30/11»."""
    d = date.fromisoformat(iso)
    return f"{_DAYS_IT[d.weekday()]} {d.day:02d}/{d.month:02d}"


def menu_lines(app) -> list[str]:
    """La riga del menu: «Oggi ≈ 4,20 € in API · settimana ≈ 18 €» (+ « (prezzi mancanti)»)."""
    if not getattr(app.settings, "cost_enabled", False):
        return []
    stato = getattr(app, "_costi_stato", None)
    if not stato or not stato.get("file"):
        return []   # nessun log trovato su questo PC
    r = rapporto(stato, datetime.now(timezone.utc), app.settings.eur_per_usd)
    line = f"Oggi ≈ {fmt_euro(r['oggi'])} in API · settimana ≈ {fmt_euro(r['settimana'])}"
    if r["mancanti_settimana"]:
        line += " (prezzi mancanti)"
    return [line]


def loop(app, wait=None, folder: Path | None = None, cartelle=None) -> None:
    """Thread: una scansione a ogni intervallo dei controlli, solo con il costo stimato acceso.

    Al primo avvio i log possono essere centinaia di MB: finché resta da leggere, la passata dopo parte
    fra 10 secondi (sempre al massimo 50 MB per passata).
    """
    from . import storage
    wait = wait or app._stop.wait
    folder = folder or storage.data_dir()
    stato = carica_stato(folder)
    app._costi_stato = stato
    while not app._stop.is_set():
        pausa = max(60, app.settings.interval_min * 60)
        if app.settings.cost_enabled:
            try:
                cc, cx = cartelle if cartelle is not None else (cartelle_claude(), cartelle_codex())
                nuovo = scansiona(copy.deepcopy(stato), cc, cx)   # il menu legge intanto lo stato vecchio
                salva_stato(folder, nuovo)
                stato = nuovo
                app._costi_stato = nuovo
                if nuovo.get("da_leggere"):
                    pausa = 10
                refresh = getattr(app, "refresh_tray", None)
                if refresh:
                    refresh()
            except Exception:
                log.exception("costo stimato: lettura dei log non riuscita")
        if wait(pausa):
            break
