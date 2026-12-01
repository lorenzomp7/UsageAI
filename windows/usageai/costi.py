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

costi.json (formato 2): i file sono indicati dall'impronta sha256 del percorso (Codex: del nome), mai dal
percorso; le chiavi dei doppioni di Claude (message.id + requestId) sono impronte corte, mai gli ID. Le ultime
20.000 chiavi valgono tra tutti i file; le ultime 100 di ogni file tengono anche i token (vince l'ultima riga).
Il file si riscrive solo se qualcosa è cambiato. Uno stato del formato 1 si converte al primo avvio.
"""
from __future__ import annotations

import base64
import copy
import hashlib
import json
import logging
import math
import os
from collections import OrderedDict
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from .core import parse_datetime
from . import prezzi   # mod. 59
from .prezzi import prezzo

log = logging.getLogger("usageai")

FILE_NAME = "costi.json"
BUDGET = 50_000_000          # byte letti al massimo per passata
GIORNI_TENUTI = 60
SEEN_MAX = 100               # chiavi dei doppioni di Claude tenute per file (con i token, per «vince l'ultima»)
CHIAVI_MAX = 20_000          # chiavi globali dei doppioni di Claude, tra tutti i file (FIFO)
FERMO_S = 3600               # un file fermo da oltre 1 ora perde le chiavi per file
VERSIONE = 2                 # formato di costi.json
_TRANSITORI = ("cambiato", "migrato")   # chiavi dello stato che non si salvano
_LEN_H, _LEN_TAG = 8, 6      # caratteri dell'impronta di una chiave e dell'etichetta del file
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


# ---------- stato: chiavi corte, niente percorsi né ID ----------

def _id(testo: str, n: int) -> str:
    """Impronta corta: i primi n byte (multiplo di 3) dello sha256 in base64 url, senza «=»."""
    d = hashlib.sha256(testo.encode("utf-8", "surrogatepass")).digest()[:n]
    return base64.urlsafe_b64encode(d).decode("ascii")


def chiave_file(tipo: str, nome: str) -> str:
    """Chiave di un file nello stato: «claude:» + impronta del percorso, «codex:» + impronta del nome del file.

    In costi.json non resta il percorso, che contiene il nome utente e quelli dei progetti."""
    return f"{tipo}:{_id(nome, 9)}"


def _etichetta(chiave: str) -> str:
    """Etichetta corta del file (6 caratteri) per le chiavi globali dei doppioni."""
    return chiave.split(":", 1)[-1][:_LEN_TAG]


def _impronta(chiave: str) -> str:
    """Impronta (8 caratteri) della chiave message.id + requestId: niente ID di messaggi o sessioni nel file."""
    return _id(chiave, 6)


def _chiavi(v) -> OrderedDict:
    """Chiavi globali dei doppioni di Claude: impronta → etichetta del file, la più vecchia prima.

    In costi.json sono una sola stringa di record da 14 caratteri (8 + 6); si accetta anche un dizionario."""
    out: OrderedDict = OrderedDict()
    if isinstance(v, dict):
        for h, t in v.items():
            if isinstance(h, str) and isinstance(t, str):
                out[h] = t
    elif isinstance(v, str):
        n = _LEN_H + _LEN_TAG
        for i in range(0, len(v) - n + 1, n):
            out[v[i:i + _LEN_H]] = v[i + _LEN_H:i + n]
    while len(out) > CHIAVI_MAX:
        out.popitem(last=False)
    return out


class _Passata:
    """Le chiavi globali durante una passata: si copiano alla prima modifica (il menu intanto legge le vecchie)."""

    def __init__(self, chiavi: OrderedDict):
        self.chiavi = chiavi
        self._copiate = False
        self.cambiato = False

    def _scrivibili(self) -> OrderedDict:
        if not self._copiate:
            self.chiavi = OrderedDict(self.chiavi)
            self._copiate = True
        self.cambiato = True
        return self.chiavi

    def metti(self, h: str, tag: str) -> None:
        ch = self._scrivibili()
        ch.pop(h, None)
        ch[h] = tag
        while len(ch) > CHIAVI_MAX:
            ch.popitem(last=False)   # FIFO: si dimenticano le più vecchie

    def togli_file(self, tag: str) -> None:
        """Un file riscritto si rilegge da zero: le sue chiavi non sono più contate."""
        if tag in self.chiavi.values():
            ch = self._scrivibili()
            for h in [h for h, t in ch.items() if t == tag]:
                del ch[h]


# ---------- scansione ----------

def _nuovo(tipo: str) -> dict:
    return {"tipo": tipo, "size": 0, "mtime": 0.0, "offset": 0, "agg": {}, "seen": {},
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


def _riga(line: bytes, e: dict, tz, passata: _Passata, tag: str) -> None:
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
        h = _impronta(chiave)
        seen = e.setdefault("seen", {})
        old = seen.pop(h, None)
        if isinstance(old, list) and len(old) == 3:
            _aggiungi(e, old[0], old[1], old[2], -1)   # stessa risposta di nuovo nel file: vince l'ultima riga
        elif h in passata.chiavi:
            return   # già contata in un altro file (o in questo, prima delle ultime SEEN_MAX): vince la prima
        seen[h] = [giorno, modello, tok]
        while len(seen) > SEEN_MAX:
            seen.pop(next(iter(seen)))
        passata.metti(h, tag)
    _aggiungi(e, giorno, modello, tok)


def _leggi_file(path: Path, e: dict, tz, budget: int, salta_lunga: bool = True,
                passata: _Passata | None = None, tag: str = "") -> tuple[int, bool]:
    """Legge dall'offset le righe complete; restituisce (byte letti, budget finito prima della fine).

    Se il budget finisce prima della prima riga completa, la riga si salta solo con ``salta_lunga`` (passata
    partita con il budget pieno: la riga è più lunga dell'intero budget); altrimenti l'offset resta fermo e si
    rilegge alla passata dopo, con il budget pieno.
    """
    passata = passata if passata is not None else _Passata(OrderedDict())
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
                _riga(buf[start:nl], e, tz, passata, tag)
                start = nl + 1
            pos += start
            buf = buf[start:]
        if pos == e["offset"] and buf:
            if not salta_lunga:
                return letti, True   # budget già in parte usato da altri file: si riprova alla passata dopo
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
            add(p, chiave_file("claude", str(p)), "claude")
    for d in cartelle_x:
        # La chiave di Codex è il nome del file: un file spostato in archivio non si conta due volte.
        for p in files(Path(d) / "sessions", True):
            add(p, chiave_file("codex", p.name), "codex")
        for p in files(Path(d) / "archived_sessions", False):
            add(p, chiave_file("codex", p.name), "codex")
    out.sort(key=lambda x: -x[0])   # prima i file cambiati da poco: oggi si aggiorna subito
    return out


def scansiona(stato: dict, cartelle_c, cartelle_x, tz=None, budget_byte: int = BUDGET,
              now: datetime | None = None) -> dict:
    """Legge le righe nuove di tutti i log (al massimo budget_byte byte) e restituisce lo stato nuovo.

    ``stato`` non si modifica: si copiano solo le voci dei file che cambiano, così il menu può leggere il vecchio
    intanto. I file spariti restano (Claude Code cancella i log vecchi); gli aggregati di oltre 60 giorni si
    tolgono; i file fermi da oltre 1 ora perdono le chiavi dei doppioni per file (restano quelle globali).
    ``da_leggere`` è vero se il budget è finito prima di leggere tutto; ``cambiato`` (non si salva) è vero se lo
    stato è diverso da quello ricevuto.
    """
    now = now or datetime.now(timezone.utc)
    now_s = now.timestamp()
    vecchi = stato.get("file")
    files: dict = dict(vecchi) if isinstance(vecchi, dict) else {}
    ch = stato.get("claude_chiavi")
    passata = _Passata(ch if isinstance(ch, OrderedDict) else _chiavi(ch))
    copiate: set[str] = set()
    cambiato = stato.get("versione") != VERSIONE

    def mia(chiave: str) -> dict:
        """La voce del file, copiata alla prima modifica di questa passata."""
        if chiave not in copiate:
            files[chiave] = copy.deepcopy(files[chiave])
            copiate.add(chiave)
        return files[chiave]

    budget, resto, visti = budget_byte, False, set()
    for mtime, size, path, chiave, tipo in _elenco(cartelle_c, cartelle_x):
        if chiave in visti:      # stesso file Codex in sessions/ e in archived_sessions/
            continue
        visti.add(chiave)
        e = files.get(chiave)
        if not isinstance(e, dict) or e.get("tipo") != tipo or not isinstance(e.get("offset"), int):
            e = files[chiave] = _nuovo(tipo)
            copiate.add(chiave)
            cambiato = True
        tag = _etichetta(chiave)
        if size < e["offset"]:
            e = mia(chiave)
            _azzera(e)           # file accorciato o riscritto: si rilegge da zero, senza doppioni
            passata.togli_file(tag)
            cambiato = True
        if e.get("size") != size or e.get("mtime") != mtime:
            e = mia(chiave)
            e["size"], e["mtime"] = size, mtime
            cambiato = True
        if size != e["offset"]:
            if budget <= 0:
                resto = True
                continue
            e = mia(chiave)
            prima = e["offset"]
            try:
                letti, finito_budget = _leggi_file(path, e, tz, budget, budget >= budget_byte, passata, tag)
            except OSError:
                log.info("costo stimato: file non leggibile")
                continue
            cambiato = cambiato or e["offset"] != prima
            budget -= letti
            resto = resto or finito_budget
        if size == e["offset"] and e.get("seen") and now_s - mtime > FERMO_S:
            mia(chiave)["seen"] = {}   # file fermo da oltre 1 ora: i doppioni li riconoscono le chiavi globali
            cambiato = True
    cambiato = _pota(files, mia, now, tz) or cambiato
    nuovo = {k: v for k, v in stato.items() if k not in _TRANSITORI}
    nuovo.update(versione=VERSIONE, file=files, claude_chiavi=passata.chiavi, da_leggere=resto,
                 cambiato=cambiato or passata.cambiato)
    return nuovo


def _pota(files: dict, mia, now: datetime, tz) -> bool:
    """Toglie i giorni di oltre 60 giorni (anche dalle chiavi per file); vero se ha tolto qualcosa."""
    limite = (now.astimezone(tz).date() - timedelta(days=GIORNI_TENUTI)).isoformat()
    tolto = False
    for chiave, e in list(files.items()):
        if not isinstance(e, dict):
            continue
        agg = e.get("agg") if isinstance(e.get("agg"), dict) else {}
        seen = e.get("seen") if isinstance(e.get("seen"), dict) else {}
        giorni = [g for g in agg if g < limite]
        chiavi = [k for k, v in seen.items()
                  if not isinstance(v, list) or not v or not isinstance(v[0], str) or v[0] < limite]
        if giorni or chiavi:
            e = mia(chiave)
            for g in giorni:
                del e["agg"][g]
            for k in chiavi:
                del e["seen"][k]
            tolto = True
    return tolto


def _vuoto() -> dict:
    return {"versione": VERSIONE, "file": {}, "claude_chiavi": OrderedDict()}


def _migra(raw: dict) -> dict:
    """Stato della versione 1 (chiavi con il percorso completo, ID dei messaggi in chiaro): stessi offset e
    totali, chiavi con le impronte, niente percorsi. ``migrato`` chiede di riscrivere subito il file."""
    nuovo = _vuoto()
    for k, e in raw["file"].items():
        if not isinstance(k, str) or not isinstance(e, dict):
            continue
        tipo, _, nome = k.partition(":")
        if tipo not in ("claude", "codex") or not nome or e.get("tipo") != tipo:
            continue
        nk = chiave_file(tipo, nome)
        e = {kk: v for kk, v in e.items() if kk != "path"}
        seen = e.get("seen") if isinstance(e.get("seen"), dict) else {}
        e["seen"] = {}
        if tipo == "claude":
            for kk, v in list(seen.items())[-SEEN_MAX:]:
                h = _impronta(str(kk))
                e["seen"][h] = v
                nuovo["claude_chiavi"][h] = _etichetta(nk)
        nuovo["file"][nk] = e
    nuovo["claude_chiavi"] = _chiavi(nuovo["claude_chiavi"])
    nuovo["migrato"] = True
    return nuovo


def carica_stato(folder: Path) -> dict:
    """Lo stato salvato; uno stato vecchio si converte, uno rotto riparte vuoto (i totali si rileggono dai log)."""
    try:
        raw = json.loads((Path(folder) / FILE_NAME).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return _vuoto()
    if not isinstance(raw, dict) or not isinstance(raw.get("file"), dict):
        return _vuoto()
    if raw.get("versione") != VERSIONE:
        return _migra(raw)
    raw["file"] = {k: e for k, e in raw["file"].items() if isinstance(k, str) and isinstance(e, dict)}
    raw["claude_chiavi"] = _chiavi(raw.get("claude_chiavi"))
    return raw


def salva_stato(folder: Path, stato: dict) -> None:
    path = Path(folder) / FILE_NAME
    dati = {k: v for k, v in stato.items() if k not in _TRANSITORI}
    ch = dati.get("claude_chiavi")
    if isinstance(ch, dict):
        dati["claude_chiavi"] = "".join(h + t for h, t in ch.items()
                                        if len(h) == _LEN_H and len(t) == _LEN_TAG)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(dati, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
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
    if stato.pop("migrato", False):
        try:
            salva_stato(folder, stato)   # via subito i percorsi e gli ID del formato vecchio
        except OSError:
            log.info("costo stimato: stato non salvato")
    app._costi_stato = stato
    while not app._stop.is_set():
        pausa = max(60, app.settings.interval_min * 60)
        if app.settings.cost_enabled:
            # Mod. 59: prezzi personali e copia di pricing.json a ogni passata (file piccoli); il download lo fa
            # solo l'app vera (aggiorna_prezzi), al massimo ogni 6 ore, prima della scansione.
            try:
                prezzi.carica_locali(folder)
                scarica = getattr(app, "aggiorna_prezzi", None)
                if scarica is not None:
                    scarica()
            except Exception:
                log.exception("costo stimato: prezzi non aggiornati")
            try:
                cc, cx = cartelle if cartelle is not None else (cartelle_claude(), cartelle_codex())
                nuovo = scansiona(stato, cc, cx)   # non tocca stato: il menu intanto legge quello vecchio
                if nuovo.pop("cambiato", True):
                    salva_stato(folder, nuovo)     # senza novità il file non si riscrive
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
