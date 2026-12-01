"""Prezzi delle API per il costo stimato (mod. 12), in USD per milione di token.

Ogni voce è (ingresso, ingresso letto dalla cache, scrittura nella cache, uscita).
- Anthropic: «Base input», «Cache hits & refreshes», «5m cache writes», «Output».
- OpenAI: «Input», «Cached input», nessuna scrittura (0), «Output»; prezzi fino a 272K token in ingresso.
  Oltre 272K, in costi.py: ingresso (anche quello in cache) ×2 e uscita ×1,5, come nel listino.

Limiti noti (da rivedere se servono):
- Claude Haiku 5.5 costa di più sopra i 100K token di prompt: qui c'è solo il prezzo fino a 100K.
- Claude Sonnet sopra i 200K token in ingresso ha prezzi maggiorati (lungo contesto): non applicati, qui c'è
  solo il prezzo fino a 200K. Per Codex invece il lungo contesto oltre 272K è applicato (vedi sopra).
- Le scritture in cache a 1 ora di Claude costano più di quelle a 5 minuti: qui c'è solo quello a 5 minuti.
- I modelli che non sono nel listino (es. vecchi modelli Codex come gpt-5.1-codex-mini) restano
  «prezzo mancante», mai 0.
"""
from __future__ import annotations

import hashlib
import json
import logging
import math
import re
import threading
from datetime import datetime, timedelta, timezone
from pathlib import Path

log = logging.getLogger("usageai")

FONTE = ("https://platform.claude.com/docs/en/about-claude/pricing e "
         "https://developers.openai.com/api/docs/pricing")
AGGIORNATO = "30/11/2026"

PREZZI: dict[str, tuple[float, float, float, float]] = {
    # Anthropic (claude-<famiglia>-<versione>)
    "claude-fable-5-2": (8.0, 0.20, 10.0, 40.0),
    "claude-opus-5-5": (4.0, 0.20, 5.0, 20.0),
    "claude-sonnet-5-5": (2.0, 0.10, 2.50, 10.0),
    "claude-haiku-5-5": (0.10, 0.01, 0.125, 0.50),
    "claude-mythos-5-2": (8.0, 0.20, 10.0, 40.0),
    "claude-fable-5-1": (10.0, 0.25, 12.50, 50.0),
    "claude-mythos-5-1": (10.0, 0.25, 12.50, 50.0),
    "claude-fable-5": (10.0, 1.0, 12.50, 50.0),
    "claude-mythos-5": (10.0, 1.0, 12.50, 50.0),
    "claude-opus-5": (5.0, 0.50, 6.25, 25.0),
    "claude-opus-4-8": (5.0, 0.50, 6.25, 25.0),
    "claude-opus-4-7": (5.0, 0.50, 6.25, 25.0),
    "claude-opus-4-6": (5.0, 0.50, 6.25, 25.0),
    "claude-opus-4-5": (5.0, 0.50, 6.25, 25.0),
    "claude-opus-4-1": (15.0, 1.50, 18.75, 75.0),
    "claude-opus-4": (15.0, 1.50, 18.75, 75.0),
    "claude-sonnet-5": (2.0, 0.20, 2.50, 10.0),
    "claude-sonnet-4-6": (3.0, 0.30, 3.75, 15.0),
    "claude-sonnet-4-5": (3.0, 0.30, 3.75, 15.0),
    "claude-sonnet-4": (3.0, 0.30, 3.75, 15.0),
    "claude-haiku-4-5": (1.0, 0.10, 1.25, 5.0),
    # OpenAI (modelli usati da Codex e i loro fratelli)
    "gpt-6.2-astra": (8.0, 0.40, 0.0, 40.0),
    "gpt-6.2-sol": (2.0, 0.10, 0.0, 10.0),
    "gpt-6-astra": (10.0, 1.0, 0.0, 50.0),
    "gpt-6.1-sol": (2.0, 0.10, 0.0, 10.0),
    "gpt-6.1-terra": (1.0, 0.05, 0.0, 5.0),
    "gpt-6-luna": (0.10, 0.01, 0.0, 0.50),
    "gpt-6-sol": (2.0, 0.20, 0.0, 10.0),
    "gpt-5.6-sol": (4.0, 0.40, 0.0, 20.0),
    "gpt-5.6-terra": (2.0, 0.20, 0.0, 12.0),
    "gpt-5.6-luna": (0.20, 0.02, 0.0, 1.20),
    "gpt-5.5": (5.0, 0.50, 0.0, 30.0),
    "gpt-5.4": (2.50, 0.25, 0.0, 15.0),
    "gpt-5.4-mini": (0.75, 0.075, 0.0, 4.50),
    "gpt-5.4-nano": (0.20, 0.02, 0.0, 1.25),
    "gpt-5.3-codex": (1.75, 0.175, 0.0, 14.0),
    "gpt-5.2": (1.75, 0.175, 0.0, 14.0),
    "gpt-5.1": (1.25, 0.125, 0.0, 10.0),
    "gpt-5": (1.25, 0.125, 0.0, 10.0),
    "gpt-5-mini": (0.25, 0.025, 0.0, 2.0),
    "gpt-5-nano": (0.05, 0.005, 0.0, 0.40),
    "gpt-4.1": (2.0, 0.50, 0.0, 8.0),
    "gpt-4.1-mini": (0.40, 0.10, 0.0, 1.60),
    "o3": (2.0, 0.50, 0.0, 8.0),
}

# Un modello «mini», «nano» o «pro» non prende mai il prezzo del modello pieno con lo stesso prefisso.
_TAGLIE = ("mini", "nano", "pro")


def normalizza(modello: str) -> str:
    """Il nome base del modello: minuscolo, senza «anthropic/» od «openai/», senza i nomi di Bedrock
    («anthropic.», «us.anthropic.», «eu.anthropic.»… e «-v1:0») e di Vertex («@AAAAMMGG»), senza il suffisso
    di data (-AAAAMMGG o -AAAA-MM-GG)."""
    m = (modello or "").strip().lower()
    for p in ("anthropic/", "openai/"):
        if m.startswith(p):
            m = m[len(p):]
    m = re.sub(r"^(?:[a-z][a-z0-9-]*\.)?anthropic\.", "", m)   # Bedrock, anche con la regione davanti
    m = re.sub(r"@[\w.-]*$", "", m)                              # Vertex: claude-sonnet-4-5@20250929
    m = re.sub(r"-v\d+(?::\d+)?$", "", m)                        # Bedrock: …-v1:0
    return re.sub(r"-(\d{8}|\d{4}-\d{2}-\d{2})$", "", m)


def prezzo(modello: str) -> tuple[float, float, float, float] | None:
    """Prezzo del modello: vince il prefisso più lungo del listino.

    Un prefisso vale solo se dopo viene «-» seguito da una lettera, e non una taglia: così «gpt-5-codex» prende
    il prezzo di gpt-5, ma «claude-opus-4-9» (versione nuova) o «gpt-5.1-codex-mini» restano senza prezzo.
    Mod. 59: il listino è quello dei prezzi personali, poi quello della repo (pricing.json), poi PREZZI; a parità
    di nome vince il primo.
    """
    tabella = _tabella()
    m = normalizza(modello)
    if m in tabella:
        return tabella[m]
    best = None
    for k in tabella:
        if not m.startswith(k + "-"):
            continue
        resto = m[len(k) + 1:]
        if not resto or resto[0].isdigit() or any(t in resto.split("-") for t in _TAGLIE):
            continue
        if best is None or len(k) > len(best):
            best = k
    return tabella[best] if best else None


# ---------- mod. 59: pricing.json della repo e prezzi personali ----------
#
# Idea di Token View: i prezzi stanno in un file della repo (pricing.json, stessi valori di PREZZI), scaricato
# all'avvio e ogni 6 ore; così un prezzo nuovo arriva senza una versione nuova dell'app. Solo numeri convalidati,
# solo HTTPS, al massimo 256 KB; mai codice. I prezzi personali sono un file locale con la stessa forma.

URL_PREZZI = "https://raw.githubusercontent.com/lorenzomp7/UsageAI/main/pricing.json"
FILE_REMOTI = "prezzi.json"                 # copia locale dell'ultimo pricing.json valido
FILE_PERSONALI = "prezzi_personali.json"
OGNI = timedelta(hours=6)
BYTE_MAX = 256 * 1024
TIMEOUT_S = 10
VOCI_MAX = 500
PREZZO_MAX = 10000.0

_lock = threading.Lock()
_remoti: dict[str, tuple[float, float, float, float]] = {}
_remoti_data: str | None = None              # «aggiornato» del pricing.json scaricato
_personali: dict[str, tuple[float, float, float, float]] = {}
_tentativi: dict[str, datetime] = {}         # cartella → ultimo download provato (anche non riuscito)
_segnalati: dict[str, str] = {}              # file dei prezzi personali → impronta del contenuto già segnalato

NOTA_PERSONALI = (
    "Prezzi personali per il costo stimato di UsageAI, in USD per milione di token: [ingresso, ingresso letto "
    "dalla cache, scrittura nella cache, uscita]. Aggiungi i modelli dentro «prezzi» con la forma di «_esempio» "
    "(nome senza data, es. claude-opus-5-5). Valgono prima di quelli della repo e dei predefiniti. Per tornare ai "
    "predefiniti cancella questo file.")


def _tabella() -> dict[str, tuple[float, float, float, float]]:
    with _lock:
        return {**PREZZI, **_remoti, **_personali}


def _numero(v) -> float | None:
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    f = float(v)
    return f if math.isfinite(f) and 0 <= f <= PREZZO_MAX else None


def _voce(k, v) -> tuple[str, tuple[float, float, float, float]] | None:
    """(nome normalizzato, 4 numeri) se la voce va: nome stringa fino a 200 caratteri, 4 numeri finiti fra 0 e
    10000; altrimenti None."""
    if not isinstance(k, str) or not k.strip() or len(k) > 200:
        return None
    if not isinstance(v, list) or len(v) != 4:
        return None
    nums = [_numero(x) for x in v]
    if any(n is None for n in nums):
        return None
    return normalizza(k), tuple(nums)   # type: ignore[return-value]


def valida(data, scarta_voci: bool = False) -> dict | None:
    """Convalida un pricing.json (o i prezzi personali): {"aggiornato": str | None, "prezzi": {nome: 4 numeri}}.

    «prezzi» deve avere al massimo 500 voci, nomi stringa (fino a 200 caratteri) e per ognuno 4 numeri finiti fra 0
    e 10000; altrimenti None (il file intero si scarta). Gli altri campi («fonte», «_nota»…) si ignorano.
    Con scarta_voci (prezzi personali) una voce che non va si scarta da sola e il resto vale; il risultato ha in più
    «scartate» (i nomi scartati).
    """
    if not isinstance(data, dict):
        return None
    prezzi = data.get("prezzi")
    if not isinstance(prezzi, dict) or len(prezzi) > VOCI_MAX:
        return None
    out: dict[str, tuple[float, float, float, float]] = {}
    scartate: list[str] = []
    for k, v in prezzi.items():
        voce = _voce(k, v)
        if voce is None:
            if not scarta_voci:
                return None
            scartate.append(str(k))
            continue
        out[voce[0]] = voce[1]
    agg = data.get("aggiornato")
    agg = agg.strip()[:40] if isinstance(agg, str) and agg.strip() else None
    risultato = {"aggiornato": agg, "prezzi": out}
    if scarta_voci:
        risultato["scartate"] = scartate
    return risultato


def _leggi(path: Path) -> dict | None:
    try:
        return valida(json.loads(path.read_text(encoding="utf-8")))
    except (OSError, ValueError):
        return None


def _leggi_personali(path: Path) -> dict | None:
    """I prezzi personali: le voci che non vanno si scartano (il resto vale). Un file illeggibile o con la forma
    sbagliata vale come vuoto. Ogni problema va nel registro una volta sola per contenuto del file (la lettura si
    ripete a ogni passata del costo stimato)."""
    try:
        grezzo = path.read_bytes()
    except OSError:
        _segnalati.pop(str(path), None)
        return None   # manca: nessun problema
    try:
        data = json.loads(grezzo.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        data = None
    v = valida(data, scarta_voci=True)
    if v is None:
        problema = f"prezzi personali non validi: {FILE_PERSONALI} ignorato"
    elif v["scartate"]:
        n = len(v["scartate"])
        nomi = ", ".join(x[:40] for x in v["scartate"][:3]) + (", …" if n > 3 else "")
        problema = (f"prezzi personali: {n} {'voce non valida ignorata' if n == 1 else 'voci non valide ignorate'}"
                    f" in {FILE_PERSONALI} ({nomi}); servono 4 numeri fra 0 e {PREZZO_MAX:g}")
    else:
        problema = None
    impronta = hashlib.sha256(grezzo).hexdigest()
    if problema is None:
        _segnalati.pop(str(path), None)
    elif _segnalati.get(str(path)) != impronta:
        _segnalati[str(path)] = impronta
        log.warning("%s", problema)
    return v


def carica_locali(folder) -> tuple[dict, dict]:
    """Legge la copia locale di pricing.json e i prezzi personali e li mette in uso: (remoti, personali).
    Un file che manca o non è valido vale come vuoto; dei prezzi personali si scartano solo le voci che non vanno
    (con una riga nel registro, una volta per contenuto)."""
    global _remoti, _remoti_data, _personali
    folder = Path(folder)
    remoti = _leggi(folder / FILE_REMOTI)
    personali = _leggi_personali(folder / FILE_PERSONALI)
    with _lock:
        _remoti = dict(remoti["prezzi"]) if remoti else {}
        _remoti_data = remoti["aggiornato"] if remoti else None
        _personali = dict(personali["prezzi"]) if personali else {}
        return dict(_remoti), dict(_personali)


def _ultimo_download(folder: Path) -> datetime | None:
    """Quando è stato scaricato l'ultimo pricing.json valido (campo «scaricato» della copia locale)."""
    try:
        raw = json.loads((folder / FILE_REMOTI).read_text(encoding="utf-8"))
        t = datetime.fromisoformat(str(raw.get("scaricato")).replace("Z", "+00:00"))
        return t if t.tzinfo else t.replace(tzinfo=timezone.utc)
    except (OSError, ValueError, AttributeError, TypeError):
        return None


def aggiorna(folder, urlopen=None, now: datetime | None = None) -> bool:
    """Scarica pricing.json dalla repo, al massimo ogni 6 ore (anche dopo un tentativo non riuscito).

    Solo HTTPS (anche dopo i redirect), al massimo 256 KB, timeout 10 s. Scrive la copia locale solo se il file è valido e lo mette in uso;
    altrimenti resta quella vecchia. True se ha scritto un file nuovo.
    """
    folder = Path(folder)
    now = now or datetime.now(timezone.utc)
    chiave = str(folder)
    ultimi = [t for t in (_tentativi.get(chiave), _ultimo_download(folder)) if t is not None]
    if ultimi and now - max(ultimi) < OGNI and max(ultimi) <= now:
        return False
    _tentativi[chiave] = now
    if not URL_PREZZI.startswith("https://"):
        return False
    import urllib.request
    urlopen = urlopen or urllib.request.urlopen
    try:
        req = urllib.request.Request(URL_PREZZI, headers={"User-Agent": "UsageAI", "Accept": "application/json"})
        with urlopen(req, timeout=TIMEOUT_S) as r:
            finale = str(getattr(r, "geturl", lambda: "")() or "")
            if not finale.lower().startswith("https://"):   # urllib segue i redirect, anche verso http://
                log.warning("pricing.json: redirect fuori da HTTPS, ignorato")
                return False
            corpo = r.read(BYTE_MAX + 1)
    except Exception as e:
        log.info("pricing.json non scaricato (%s): restano i prezzi di prima", type(e).__name__)
        return False
    if len(corpo) > BYTE_MAX:
        log.warning("pricing.json oltre 256 KB: ignorato")
        return False
    try:
        data = json.loads(corpo.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        data = None
    v = valida(data)
    if v is None:
        log.warning("pricing.json non valido: restano i prezzi di prima")
        return False
    copia = {"aggiornato": v["aggiornato"], "fonte": URL_PREZZI, "scaricato": now.isoformat(),
             "prezzi": {k: list(p) for k, p in v["prezzi"].items()}}
    try:
        tmp = folder / (FILE_REMOTI + ".tmp")
        tmp.write_text(json.dumps(copia, ensure_ascii=False, indent=1), encoding="utf-8")
        tmp.replace(folder / FILE_REMOTI)
    except OSError:
        log.exception("copia locale di pricing.json non salvata")
        return False
    carica_locali(folder)
    return True


def origine() -> str:
    """Da dove vengono i prezzi: «predefiniti del 30/11/2026», «dalla repo, aggiornati al 30/11/2026»,
    con « (+ 2 personali)» se ce ne sono."""
    with _lock:
        n, remoti, data = len(_personali), bool(_remoti), _remoti_data
    testo = f"dalla repo, aggiornati al {data or '?'}" if remoti else f"predefiniti del {AGGIORNATO}"
    if n:
        testo += f" (+ {n} personal{'e' if n == 1 else 'i'})"
    return testo


def crea_personali(folder) -> Path:
    """Il file dei prezzi personali; se non c'è lo crea con la nota e un esempio (che non vale come prezzo)."""
    path = Path(folder) / FILE_PERSONALI
    if not path.exists():
        modello = {"_nota": NOTA_PERSONALI, "_esempio": {"claude-opus-5-5": list(PREZZI["claude-opus-5-5"])},
                   "prezzi": {}}
        path.write_text(json.dumps(modello, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return path


def apri_personali(folder) -> Path:
    """Crea (se serve) il file dei prezzi personali e lo apre nell'editor di testo predefinito."""
    path = crea_personali(folder)
    try:
        import os
        os.startfile(str(path))   # solo Windows
    except (AttributeError, OSError):
        import webbrowser
        webbrowser.open(path.as_uri())
    return path
