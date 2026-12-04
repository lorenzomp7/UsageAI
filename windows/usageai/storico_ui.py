"""Finestra «UsageAI · Storico» (mod. 21, tkinter): lo stesso grafico della schermata Storico di Android.

Una finestra alla volta: linea della % misurata nel periodo attuale, diagonale tratteggiata del ritmo
costante, linea di «adesso», date di inizio e fine in basso.
"""
from __future__ import annotations

from datetime import datetime

import tkinter as tk
from tkinter import ttk

from . import storico, tkicona

WIDTH, HEIGHT, PAD = 640, 320, 34


def _color(u: float) -> str:
    """Come barColor di Android: verde, arancione dal 60%, rosso dall'85%."""
    return "#2ea043" if u < 60 else ("#e68c14" if u < 85 else "#d2322d")


def draw(canvas, w, points, now: datetime, tz=None) -> list:
    """Disegna il grafico di una finestra; restituisce le misure del periodo."""
    canvas.delete("all")
    mine = storico.periodo_punti(points, w, now)
    start, end, _ = storico.intervallo(w, now)

    def xy(t, u):
        return storico.chart_xy(t, u, start, end, WIDTH, HEIGHT, PAD)

    for g in (0, 25, 50, 75, 100):
        _, y = xy(start, g)
        canvas.create_line(PAD, y, WIDTH - PAD, y, fill="#dddddd")
        canvas.create_text(4, y, text=f"{g}%", anchor="w", fill="#666666", font=("Segoe UI", 8))
    now_s = int(now.timestamp())
    if start <= now_s <= end and end > start:
        x, _ = xy(now_s, 0)
        canvas.create_line(x, PAD, x, HEIGHT - PAD, fill="#999999")
    ideal = storico.ideal_curve(w, now, tz=tz)
    if len(ideal) >= 2:
        coords = [c for t, u in ideal for c in xy(t, u)]
        canvas.create_line(*coords, fill="#555555", dash=(6, 4), width=1.5)
    if mine:
        color = _color(mine[-1].u)
        coords = [c for p in mine for c in xy(p.t, p.u)]
        if len(mine) >= 2:
            canvas.create_line(*coords, fill=color, width=2)
        r = 1.5 if len(mine) > 200 else 2.5
        for p in mine:
            x, y = xy(p.t, p.u)
            canvas.create_oval(x - r, y - r, x + r, y + r, fill=color, outline=color)
    base = HEIGHT - PAD + 14
    canvas.create_text(PAD, base, text=storico.giorno(start, tz), anchor="w", fill="#666666", font=("Segoe UI", 8))
    canvas.create_text(WIDTH - PAD, base, text=storico.giorno(end, tz), anchor="e", fill="#666666",
                       font=("Segoe UI", 8))
    return mine


def open_storico(windows: list, points: list, now: datetime, _autoclose_ms: int | None = None) -> None:
    """Blocca finché la finestra è aperta. windows: le finestre con una % (già con giorni di uso)."""
    root = tk.Tk()
    tkicona.imposta_icona(root)   # rev. 6: icona di UsageAI, non la piuma di Tk
    if _autoclose_ms:          # solo per il test automatico su GitHub Actions
        root.after(_autoclose_ms, root.destroy)
    root.title("UsageAI · Storico")
    root.resizable(False, False)
    outer = ttk.Frame(root, padding=12)
    outer.grid()
    if not windows:
        ttk.Label(outer, text="Ancora nessuna finestra: aspetta il primo controllo.").grid(row=0, column=0, sticky="w")
        root.mainloop()
        return
    labels = [w.full_label for w in windows]
    choice = tk.StringVar(master=root, value=labels[0])
    ttk.Combobox(outer, textvariable=choice, values=labels, state="readonly", width=50).grid(
        row=0, column=0, sticky="w")
    header = tk.StringVar(master=root)
    ttk.Label(outer, textvariable=header).grid(row=1, column=0, sticky="w", pady=(8, 4))
    canvas = tk.Canvas(outer, width=WIDTH, height=HEIGHT, background="white", highlightthickness=0)
    canvas.grid(row=2, column=0)
    ttk.Label(outer, text=storico.LEGENDA, foreground="#666").grid(row=3, column=0, sticky="w", pady=(6, 0))
    empty = tk.StringVar(master=root)
    ttk.Label(outer, textvariable=empty, foreground="#444").grid(row=4, column=0, sticky="w", pady=(4, 0))

    def show(*_):
        w = windows[labels.index(choice.get())] if choice.get() in labels else windows[0]
        mine = draw(canvas, w, points, now)
        header.set(storico.intestazione(w, mine, now))
        empty.set("" if mine else storico.VUOTO)

    choice.trace_add("write", show)
    show()
    root.mainloop()
