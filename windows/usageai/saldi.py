"""Saldi prepagati (mod. 14) e crediti in scadenza (mod. 52): logica pura.

È la stessa dell'app Android: SaldiLogic.kt (stessi nomi in snake_case).
"""
from __future__ import annotations

from .core import Window


def money_text(v: float, currency: str) -> str:
    """«4,20 $» per USD, altrimenti la sigla della valuta: «30,00 CNY»."""
    n = f"{v:.2f}".replace(".", ",")
    c = (currency or "").strip().upper()
    return f"{n} $" if c in ("USD", "") else f"{n} {c}"


def is_low_balance(w: Window, threshold: float) -> bool:
    """Saldo sotto la soglia (nella valuta del saldo): nel menu la riga ha «⚠»."""
    return w.amount is not None and w.amount < threshold
