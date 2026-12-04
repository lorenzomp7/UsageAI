"""Finestra «UsageAI · Costo stimato» (mod. 12, tkinter): i 30 giorni, i modelli dei 7 giorni e i prezzi mancanti."""
from __future__ import annotations

import tkinter as tk
from tkinter import ttk

from . import costi, prezzi, tkicona

NOTA = ("Solo stima ai prezzi delle API: il costo reale è l'abbonamento. UsageAI legge solo i contatori dei "
        "token nei log, mai il testo, e non manda niente a nessuno.")


def _cambio(v: float) -> str:
    return f"{v:.4f}".rstrip("0").rstrip(".").replace(".", ",")


def open_costi(r: dict, eur_per_usd: float, attivo: bool = True, _autoclose_ms: int | None = None) -> None:
    """Blocca finché la finestra è aperta. r: costi.rapporto(...)."""
    root = tk.Tk()
    tkicona.imposta_icona(root)   # rev. 6: icona di UsageAI, non la piuma di Tk
    if _autoclose_ms:          # solo per il test automatico su GitHub Actions
        root.after(_autoclose_ms, root.destroy)
    root.title("UsageAI · Costo stimato")
    root.resizable(False, False)
    outer = ttk.Frame(root, padding=12)
    outer.grid()
    row = 0

    def label(text, **kw):
        nonlocal row
        ttk.Label(outer, text=text, wraplength=520, justify="left", **kw).grid(row=row, column=0, sticky="w",
                                                                                pady=(6, 0))
        row += 1

    label(f"Oggi ≈ {costi.fmt_euro(r['oggi'])} in API · ultimi 7 giorni ≈ {costi.fmt_euro(r['settimana'])}",
          font=("Segoe UI", 10, "bold"))
    if not attivo:
        label("Il costo stimato è spento nelle Impostazioni: i numeri sono quelli dell'ultima lettura.",
              foreground="#a33")

    box = ttk.Frame(outer)
    box.grid(row=row, column=0, sticky="w", pady=(8, 0))
    days = ttk.Treeview(box, columns=("giorno", "claude", "codex", "totale"), show="headings", height=10)
    for col, title, width in (("giorno", "Giorno", 110), ("claude", "Claude Code", 120), ("codex", "Codex", 120),
                              ("totale", "Totale", 120)):
        days.heading(col, text=title)
        days.column(col, width=width, anchor="w" if col == "giorno" else "e")
    for d in r["giorni"]:
        days.insert("", "end", values=(costi.fmt_giorno(d["giorno"]), costi.fmt_euro(d["claude"]),
                                       costi.fmt_euro(d["codex"]), costi.fmt_euro(d["totale"])))
    days.grid(row=0, column=0)
    bar = ttk.Scrollbar(box, orient="vertical", command=days.yview)
    bar.grid(row=0, column=1, sticky="ns")
    days.configure(yscrollcommand=bar.set)
    row += 1

    label("Per modello (ultimi 7 giorni)", font=("Segoe UI", 9, "bold"))
    models = ttk.Treeview(outer, columns=("modello", "token", "costo"), show="headings",
                          height=min(6, max(1, len(r["per_modello"]))))
    for col, title, width in (("modello", "Modello", 230), ("token", "Token", 120), ("costo", "Costo", 140)):
        models.heading(col, text=title)
        models.column(col, width=width, anchor="w" if col == "modello" else "e")
    for m in r["per_modello"]:
        models.insert("", "end", values=(m["modello"], costi.fmt_token(m["token"]),
                                         "prezzo mancante" if m["eur"] is None else costi.fmt_euro(m["eur"])))
    models.grid(row=row, column=0, sticky="w", pady=(4, 0))
    row += 1

    for modello, n in r["mancanti"]:
        label(f"Prezzo mancante: {modello} ({costi.fmt_token(n)} token)", foreground="#a33")
    label(NOTA, foreground="#444")
    label(f"Prezzi: {prezzi.origine()}; cambio 1 $ = {_cambio(eur_per_usd)} €", foreground="#666")   # mod. 59
    ttk.Button(outer, text="Chiudi", command=root.destroy).grid(row=row, column=0, sticky="e", pady=(10, 0))
    root.mainloop()
