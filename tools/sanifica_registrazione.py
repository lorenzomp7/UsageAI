"""Trasforma una registrazione di Proxelar (HAR) in fixture pulite per i test.

Uso (dalla cartella della repo):

    python tools/sanifica_registrazione.py usageai.har            # scrive in fixtures/<servizio>/
    python tools/sanifica_registrazione.py usageai.har --prova    # mostra solo cosa scriverebbe

Tiene solo le risposte dei servizi che interessano a UsageAI (tabella SERVIZI), toglie token,
cookie, email e identificativi e salva una fixture per risposta. Le risposte gRPC-web di grok.com
(binarie) vengono salvate come base64 in un file .json con il tipo di contenuto, il corpo della richiesta
e i soli nomi di intestazioni e cookie (mai i valori); tools/decodifica_grpc.py ne stampa l'albero.
Dopo, «python tools/controlla_fixture.py» verifica che non sia rimasto nessun segreto.
Solo libreria standard: gira con il Python che c'è già.
"""
from __future__ import annotations

import argparse
import base64
import json
import sys
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "fixtures"
sys.path.insert(0, str(ROOT / "windows"))
from usageai.sanifica import (  # noqa: E402  (stessa pulizia usata dall'app)
    CHIAVI_ID, CHIAVI_SEGRETE, SERVIZI, pulisci, pulisci_risposta, pulisci_testo, servizio_di,
)
from usageai.sanifica import FIXTURE_CON_PERSONE, pulisci_persone  # noqa: E402  (mod. 45)

def corpo(entry: dict) -> tuple[str | None, bytes | None, str]:
    content = (entry.get("response") or {}).get("content") or {}
    mime = str(content.get("mimeType") or "")
    text = content.get("text")
    if text is None:
        return None, None, mime
    if content.get("encoding") == "base64":
        raw = base64.b64decode(text)
        try:
            return raw.decode("utf-8"), raw, mime
        except UnicodeDecodeError:
            return None, raw, mime
    return text, text.encode("utf-8"), mime


def richiesta(entry: dict) -> dict:
    """Per le risposte binarie (mod. 53): corpo della richiesta in base64 e soli NOMI delle intestazioni e dei
    cookie, mai i valori. Servono a rifare la chiamata (per esempio GetRateLimits di grok.com) nella parte B."""
    req = entry.get("request") or {}
    out: dict = {}
    post = req.get("postData") or {}
    testo = post.get("text")
    if isinstance(testo, str) and testo:
        if post.get("encoding") == "base64":
            out["richiesta_base64"] = testo
        else:
            out["richiesta_base64"] = base64.b64encode(testo.encode("utf-8", "surrogatepass")).decode("ascii")
    nomi: list[str] = []
    cookie: list[str] = []
    for h in req.get("headers") or []:
        if not isinstance(h, dict):   # voce rovinata (stringa, numero, null): si salta
            continue
        nome = str(h.get("name") or "").strip()
        if nome and nome.lower() not in (n.lower() for n in nomi):
            nomi.append(nome)
        if nome.lower() == "cookie":
            for parte in str(h.get("value") or "").split(";"):
                c = parte.split("=", 1)[0].strip()
                if c and c not in cookie:
                    cookie.append(c)
    for c in req.get("cookies") or []:
        if not isinstance(c, dict):
            continue
        nome = str(c.get("name") or "").strip()
        if nome and nome not in cookie:
            cookie.append(nome)
    if nomi:
        out["intestazioni_richiesta"] = nomi
    if cookie:
        out["cookie_richiesta"] = cookie
    return out


def estrai(har: dict) -> list[tuple[Path, str]]:
    """Elenco (percorso della fixture, contenuto) da scrivere."""
    oggi = date.today().isoformat()
    uscite: list[tuple[Path, str]] = []
    contatori: dict[tuple[str, str], int] = {}
    ids: dict[str, str] = {}
    for entry in (har.get("log") or {}).get("entries") or []:
        url = (entry.get("request") or {}).get("url") or ""
        trovato = servizio_di(url)
        status = (entry.get("response") or {}).get("status")
        if not trovato or status != 200:
            continue
        servizio, nome = trovato
        testo, grezzo, mime = corpo(entry)
        if testo is not None and testo.strip()[:1] in "{[" and nome.startswith(FIXTURE_CON_PERSONE):
            testo = json.dumps(pulisci_persone(nome, json.loads(testo), ids))   # mod. 45: Codex Analytics
        n = contatori.get(trovato, 0) + 1
        contatori[trovato] = n
        base = f"{oggi}-{nome}" + (f"-{n}" if n > 1 else "")
        cartella = FIXTURES / servizio / "registrate"
        if testo is not None and testo.strip()[:1] in "{[":
            dati = pulisci_risposta(servizio, nome, json.loads(testo), ids)
            uscite.append((cartella / f"{base}.json", json.dumps(dati, indent=2, ensure_ascii=False) + "\n"))
        elif testo is not None and testo.lstrip().startswith(")]}'"):
            pulito = pulisci_testo(testo, ids)
            uscite.append((cartella / f"{base}.txt", pulito))
        elif grezzo is not None:
            # gRPC-web e altri formati binari: base64 dentro un .json, con il tipo di contenuto.
            # In più (mod. 53) il corpo della richiesta e i soli nomi di intestazioni e cookie.
            uscite.append((cartella / f"{base}.grpc.json", json.dumps({
                "content_type": mime, "base64": base64.b64encode(grezzo).decode("ascii"),
                **richiesta(entry),
                "nota": "Corpi binari registrati (risposta e richiesta): controllare a mano che non contengano "
                        "email o nomi. Di intestazioni e cookie ci sono solo i nomi. Per leggerli: "
                        "python tools/decodifica_grpc.py <questo file>.",
            }, indent=2) + "\n"))
    return uscite


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("har", type=Path, help="file .har esportato da Proxelar (--export-har)")
    ap.add_argument("--prova", action="store_true", help="non scrive niente, elenca solo i file")
    args = ap.parse_args(argv)
    har = json.loads(args.har.read_text(encoding="utf-8"))
    uscite = estrai(har)
    if not uscite:
        print("Nessuna risposta utile nella registrazione (controlla di aver aperto le pagine dei consumi).")
        return 1
    for percorso, contenuto in uscite:
        print(("prova: " if args.prova else "scrivo ") + str(percorso.relative_to(ROOT)))
        if not args.prova:
            percorso.parent.mkdir(parents=True, exist_ok=True)
            percorso.write_text(contenuto, encoding="utf-8")
    if not args.prova:
        sys.path.insert(0, str(ROOT / "tools"))
        from controlla_fixture import controlla   # noqa: E402
        problemi = controlla(FIXTURES)
        for p in problemi:
            print("ATTENZIONE:", p)
        return 1 if problemi else 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
