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

import re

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
    """
    m = normalizza(modello)
    if m in PREZZI:
        return PREZZI[m]
    best = None
    for k in PREZZI:
        if not m.startswith(k + "-"):
            continue
        resto = m[len(k) + 1:]
        if not resto or resto[0].isdigit() or any(t in resto.split("-") for t in _TAGLIE):
            continue
        if best is None or len(k) > len(best):
            best = k
    return PREZZI[best] if best else None
