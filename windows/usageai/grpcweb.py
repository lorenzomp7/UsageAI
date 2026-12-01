"""Mod. 53, parte A: decodifica minima delle risposte gRPC-web (binarie) di grok.com.

L'app di Grok chiama /grok_api.RateLimits/GetRateLimits e /prod_mc_billing.ConsumerUiSvc/GetRemainingResets,
ma il formato di quei messaggi non è documentato. Qui c'è solo il livello generico (frame gRPC-web e campi
protobuf senza schema), per leggere le registrazioni vere con tools/decodifica_grpc.py; i numeri dei campi
di Grok si sapranno solo da una registrazione (parte B). Logica pura, solo libreria standard.
È la stessa dell'app Android: GrpcWeb.kt (stessi nomi in snake_case).
"""
from __future__ import annotations

from dataclasses import dataclass

from .providers.base import ApiError

ERRORE = "Risposta di Grok non leggibile."
MAX_DEPTH = 8


@dataclass(frozen=True)
class PbField:
    number: int
    kind: str        # "varint", "fixed64", "fixed32", "bytes"
    value: object    # int (varint e fixed64 con segno a 64 bit, fixed32 con segno a 32 bit) oppure bytes


def _signed(v: int, bits: int) -> int:
    return v - (1 << bits) if v >= 1 << (bits - 1) else v


def grpc_web_frames(body: bytes) -> list[tuple[int, bytes]]:
    """Frame di un corpo gRPC-web: (byte di flag, contenuto). 1 byte di flag, 4 byte di lunghezza big-endian,
    contenuto; il flag 0x80 indica il trailer. Un frame troncato è un errore."""
    out = []
    i = 0
    while i < len(body):
        if len(body) - i < 5:
            raise ApiError(ERRORE)
        flag = body[i]
        n = int.from_bytes(body[i + 1:i + 5], "big")
        if n > len(body) - i - 5:
            raise ApiError(ERRORE)
        out.append((flag, bytes(body[i + 5:i + 5 + n])))
        i += 5 + n
    return out


def grpc_trailers(payload: bytes) -> dict[str, str]:
    """Trailer gRPC-web («grpc-status:0\\r\\ngrpc-message:…»): nomi in minuscolo, valori senza spazi ai lati."""
    out = {}
    for line in payload.decode("utf-8", errors="replace").replace("\r\n", "\n").split("\n"):
        c = line.find(":")
        if c > 0:
            out[line[:c].strip().lower()] = line[c + 1:].strip()
    return out


def pb_decode(data: bytes) -> list[PbField]:
    """Campi protobuf senza schema: tipi di filo 0, 1, 2 e 5. Un varint ha al massimo 10 byte; una lunghezza
    oltre i byte rimasti, un numero di campo 0 o un altro tipo di filo danno ApiError."""
    i = 0

    def varint() -> int:
        nonlocal i
        result = 0
        for n in range(10):
            if i >= len(data):
                raise ApiError(ERRORE)
            b = data[i]
            i += 1
            result |= (b & 0x7F) << (7 * n)
            if not b & 0x80:
                return result & 0xFFFFFFFFFFFFFFFF
        raise ApiError(ERRORE)

    def little(n: int) -> int:
        nonlocal i
        if len(data) - i < n:
            raise ApiError(ERRORE)
        v = int.from_bytes(data[i:i + n], "little")
        i += n
        return v

    out = []
    while i < len(data):
        tag = varint()
        number, wire = tag >> 3, tag & 7
        if not 1 <= number <= 536_870_911:
            raise ApiError(ERRORE)
        if wire == 0:
            out.append(PbField(number, "varint", _signed(varint(), 64)))
        elif wire == 1:
            out.append(PbField(number, "fixed64", _signed(little(8), 64)))
        elif wire == 2:
            n = varint()
            if n > len(data) - i:
                raise ApiError(ERRORE)
            out.append(PbField(number, "bytes", bytes(data[i:i + n])))
            i += n
        elif wire == 5:
            out.append(PbField(number, "fixed32", _signed(little(4), 32)))
        else:
            raise ApiError(ERRORE)
    return out


def _text(b: bytes) -> str | None:
    try:
        s = b.decode("utf-8")
    except UnicodeDecodeError:
        return None
    # come Character.isISOControl in Kotlin: U+0000-U+001F e U+007F-U+009F
    return None if any(ord(c) < 0x20 or 0x7F <= ord(c) <= 0x9F for c in s) else s


def pb_dump(fields: list[PbField], depth: int = 0) -> str:
    """Albero leggibile: byte come testo se UTF-8 senza caratteri di controllo, altrimenti come messaggio
    annidato (fino a profondità 8), altrimenti in esadecimale. Varint con segno, fixed64 e fixed32 senza segno."""
    pad = "  " * depth
    lines = []
    for f in fields:
        if f.kind == "varint":
            lines.append(f"{pad}{f.number}: {f.value}")
        elif f.kind == "fixed64":
            lines.append(f"{pad}{f.number}: fixed64 {f.value & 0xFFFFFFFFFFFFFFFF}")
        elif f.kind == "fixed32":
            lines.append(f"{pad}{f.number}: fixed32 {f.value & 0xFFFFFFFF}")
        else:
            text = _text(f.value)
            nested = None
            if text is None and depth + 1 < MAX_DEPTH:
                try:
                    nested = pb_decode(f.value) or None
                except ApiError:
                    nested = None
            if text is not None:
                escaped = text.replace("\\", "\\\\").replace('"', '\\"')
                lines.append(f'{pad}{f.number}: "{escaped}"')
            elif nested:
                lines.append(f"{pad}{f.number} {{\n{pb_dump(nested, depth + 1)}\n{pad}}}")
            else:
                lines.append(f"{pad}{f.number}: bytes {f.value.hex()}")
    return "\n".join(lines)


def _varint_bytes(v: int) -> bytes:
    v &= 0xFFFFFFFFFFFFFFFF   # come uint64: un numero negativo occupa 10 byte, come in protobuf
    out = bytearray()
    while v > 0x7F:
        out.append((v & 0x7F) | 0x80)
        v >>= 7
    out.append(v)
    return bytes(out)


def pb_encode_field(number: int, kind: str, value) -> bytes:
    """Mod. 18: un campo protobuf in byte (tag varint + valore). kind come in PbField: "varint" (intero a 64 bit),
    "fixed64", "fixed32" (little-endian) o "bytes" (lunghezza davanti; una str va in UTF-8). Come pbEncodeField
    in GrpcWeb.kt."""
    if not 1 <= number <= 536_870_911:
        raise ValueError(f"numero di campo protobuf non valido: {number}")
    wire = {"varint": 0, "fixed64": 1, "bytes": 2, "fixed32": 5}[kind]
    out = _varint_bytes(number << 3 | wire)
    if kind == "varint":
        return out + _varint_bytes(int(value))
    if kind == "fixed64":
        return out + (int(value) & 0xFFFFFFFFFFFFFFFF).to_bytes(8, "little")
    if kind == "fixed32":
        return out + (int(value) & 0xFFFFFFFF).to_bytes(4, "little")
    data = value.encode("utf-8") if isinstance(value, str) else bytes(value)
    return out + _varint_bytes(len(data)) + data


def pb_encode(fields: list[PbField]) -> bytes:
    """Messaggio protobuf: i campi nell'ordine dato. Come pbEncode in GrpcWeb.kt."""
    return b"".join(pb_encode_field(f.number, f.kind, f.value) for f in fields)
