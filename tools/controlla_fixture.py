"""Controlla che le fixture non contengano token, cookie, chiavi o email.

Uso: python tools/controlla_fixture.py      (esce con 1 se trova qualcosa)

Nei .json controlla anche il contenuto decodificato dei campi in base64 («base64», «richiesta_base64» e ogni
altro campo che finisce in «base64», mod. 53): un segreto dentro un corpo binario non si vede nel testo del file.
Per lo stesso motivo i .hex (protobuf scritto in esadecimale) si controllano anche decodificati in byte (rev. 6).

Gira anche nei test di Windows (windows/tests/test_fixtures.py), quindi in GitHub Actions.
"""
from __future__ import annotations

import base64
import binascii
import json
import re
import string
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

CONTROLLI: list[tuple[str, re.Pattern]] = [
    ("token JWT", re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.")),
    ("sessionKey di Claude", re.compile(r"sk-ant-[A-Za-z0-9_-]{8,}")),
    ("chiave OpenRouter", re.compile(r"sk-or-[A-Za-z0-9_-]{8,}")),
    ("chiave API", re.compile(r"\bsk-[A-Za-z0-9]{20,}")),
    ("token GitHub", re.compile(r"\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})")),
    ("chiave xAI", re.compile(r"\bxai-[A-Za-z0-9]{20,}")),
    ("header Bearer", re.compile(r"Bearer\s+[A-Za-z0-9._-]{12,}")),
    ("cookie di sessione", re.compile(r"(__Secure-[A-Za-z0-9.-]+|sessionKey|WorkosCursorSessionToken|"
                                      r"ory_session_[A-Za-z0-9]*)\s*[=:]\s*[\"']?[A-Za-z0-9%._-]{12,}")),
    ("email", re.compile(r"[A-Za-z0-9._%+-]+@(?!example\.(com|org|net)\b)[A-Za-z0-9.-]+\.[A-Za-z]{2,}")),
]
ESTENSIONI = {".json", ".txt", ".har", ".html", ".hex"}   # .hex: protobuf scritto in esadecimale (mod. 18)


def campi_base64(dati, percorso: str = "") -> list[tuple[str, str]]:
    """(percorso del campo, testo decodificato) di ogni campo stringa il cui nome finisce in «base64».
    Il testo è UTF-8 con i byte non validi sostituiti: le parti leggibili di un corpo binario restano."""
    out: list[tuple[str, str]] = []
    if isinstance(dati, dict):
        for k, v in dati.items():
            p = f"{percorso}.{k}" if percorso else str(k)
            if isinstance(v, str) and str(k).lower().endswith("base64"):
                try:
                    grezzo = base64.b64decode(v.strip(), validate=False)
                except (binascii.Error, ValueError):
                    continue
                out.append((p, grezzo.decode("utf-8", errors="replace")))
            else:
                out += campi_base64(v, p)
    elif isinstance(dati, list):
        for i, v in enumerate(dati):
            out += campi_base64(v, f"{percorso}[{i}]")
    return out


def decodifica_hex(testo: str) -> str:
    """Testo di una fixture .hex decodificato: righe che cominciano con «#» saltate, cifre esadecimali unite (spazi e
    a capo non contano; un'ultima cifra spaiata si scarta), byte in UTF-8 con quelli non validi sostituiti."""
    cifre = "".join(c for riga in testo.splitlines() if not riga.lstrip().startswith("#")
                    for c in riga if c in string.hexdigits)
    if len(cifre) % 2:
        cifre = cifre[:-1]
    return bytes.fromhex(cifre).decode("utf-8", errors="replace")


def controlla(cartella: Path) -> list[str]:
    problemi = []
    for f in sorted(cartella.rglob("*")):
        if not f.is_file() or f.suffix.lower() not in ESTENSIONI:
            continue
        testo = f.read_text(encoding="utf-8", errors="replace")
        nome_file = f.relative_to(cartella.parent)
        for nome, rx in CONTROLLI:
            m = rx.search(testo)
            if m:
                riga = testo.count("\n", 0, m.start()) + 1
                problemi.append(f"{nome_file}:{riga}: sembra un {nome}")
        if f.suffix.lower() == ".hex":
            decodificato = decodifica_hex(testo)
            for nome, rx in CONTROLLI:
                if rx.search(decodificato):
                    problemi.append(f"{nome_file} (decodificato): sembra un {nome}")
            continue
        if f.suffix.lower() != ".json":
            continue
        try:
            dati = json.loads(testo)
        except ValueError:
            continue
        for campo, decodificato in campi_base64(dati):
            for nome, rx in CONTROLLI:
                if rx.search(decodificato):
                    problemi.append(f"{nome_file}: campo {campo} (decodificato): sembra un {nome}")
    return problemi


def main() -> int:
    problemi = controlla(ROOT / "fixtures")
    for p in problemi:
        print(p)
    if problemi:
        print(f"{len(problemi)} possibili segreti: pulisci i file prima del commit.")
        return 1
    print("Fixture pulite.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
