"""Stampa l'albero di una registrazione gRPC-web (mod. 53, parte A).

Uso (dalla cartella della repo):

    python tools/decodifica_grpc.py fixtures/grok/registrate/2026-12-01-GetRateLimits.grpc.json

Il file .grpc.json lo scrive tools/sanifica_registrazione.py per le risposte binarie (per esempio
GetRateLimits e GetRemainingResets di grok.com). Lo script mostra ogni frame della risposta come campi
protobuf senza schema (numero del campo: valore), il trailer (grpc-status, grpc-message) e, se la
registrazione li contiene, il corpo della richiesta e i soli nomi delle intestazioni e dei cookie.
Serve a capire quali numeri di campo portano i limiti, prima di scrivere il parser vero (parte B).
Solo libreria standard: gira con il Python che c'è già.
"""
from __future__ import annotations

import argparse
import base64
import binascii
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "windows"))
from usageai.grpcweb import grpc_trailers, grpc_web_frames, pb_decode, pb_dump  # noqa: E402
from usageai.providers.base import ApiError  # noqa: E402


def _bytes(b64: str, content_type: str) -> bytes:
    raw = base64.b64decode(b64)
    if "grpc-web-text" in content_type.lower():   # variante testuale: il corpo stesso è in base64
        raw = base64.b64decode(b"".join(raw.split()))
    return raw


def descrivi(corpo: bytes, titolo: str) -> list[str]:
    """Righe leggibili per un corpo gRPC-web (risposta o richiesta)."""
    righe = [f"{titolo} ({len(corpo)} byte)"]
    try:
        frames = grpc_web_frames(corpo)
    except ApiError as e:
        return righe + [f"  non è gRPC-web: {e}"]
    for n, (flag, payload) in enumerate(frames, 1):
        if flag & 0x80:
            righe.append(f"Trailer {n}: " + ", ".join(f"{k}={v}" for k, v in grpc_trailers(payload).items()))
            continue
        righe.append(f"Frame {n} (flag {flag:#04x}, {len(payload)} byte):")
        try:
            dump = pb_dump(pb_decode(payload))
        except ApiError as e:
            dump = f"non decodificabile ({e}): {payload.hex()}"
        righe += ["  " + r for r in dump.splitlines()] if dump else ["  (vuoto)"]
    return righe


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("file", type=Path, help="registrazione .grpc.json scritta da sanifica_registrazione.py")
    args = ap.parse_args(argv)
    try:
        dati = json.loads(args.file.read_text(encoding="utf-8"))
        tipo = str(dati.get("content_type") or "")
        righe = descrivi(_bytes(dati["base64"], tipo), f"Risposta {tipo}".strip())
        if dati.get("richiesta_base64"):
            righe += [""] + descrivi(_bytes(dati["richiesta_base64"], tipo), "Richiesta")
    except (OSError, ValueError, KeyError, TypeError, binascii.Error) as e:
        print(f"File non leggibile: {e}")
        return 1
    if dati.get("intestazioni_richiesta"):
        righe += ["", "Intestazioni della richiesta (solo nomi): " + ", ".join(dati["intestazioni_richiesta"])]
    if dati.get("cookie_richiesta"):
        righe += ["Cookie della richiesta (solo nomi): " + ", ".join(dati["cookie_richiesta"])]
    print("\n".join(righe))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
