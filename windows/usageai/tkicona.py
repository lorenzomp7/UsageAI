"""Icona di UsageAI nelle finestre Tk (Impostazioni, Storico, Costo stimato) al posto della piuma di Tk (rev. 6, D14)."""
from __future__ import annotations


def imposta_icona(root) -> None:
    """Mette l'icona di UsageAI sulla finestra root; ogni errore (Pillow o Tk mancanti) si ignora."""
    try:
        from PIL import ImageTk

        from .icon import render
        img = ImageTk.PhotoImage(render(None, size=32), master=root)
        root.iconphoto(True, img)
        root._usageai_icona = img   # il riferimento resta, o tkinter cancella l'immagine
    except Exception:
        pass
