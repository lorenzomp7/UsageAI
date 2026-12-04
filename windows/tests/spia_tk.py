"""Aiuto comune dei test con Tk (rev. 6, Q-T3): per ogni finestra il titolo e se l'icona di UsageAI era già messa."""


def spia_finestre(monkeypatch, tk) -> list[tuple[str, bool]]:
    """Spia su tk.Tk.title e tk.Tk.iconphoto; la lista si riempie con (titolo, icona già messa) a ogni title(...).
    Non tiene riferimenti alle finestre: si cancellano nel thread che le ha create."""
    finestre: list[tuple[str, bool]] = []
    vero_title, vera_icona = tk.Tk.title, tk.Tk.iconphoto

    def spia_title(self, *a):
        if a:
            finestre.append((a[0], getattr(self, "_spia_icona", False)))
        return vero_title(self, *a)

    def spia_icona(self, *a):
        self._spia_icona = True
        return vera_icona(self, *a)
    monkeypatch.setattr(tk.Tk, "title", spia_title)
    monkeypatch.setattr(tk.Tk, "iconphoto", spia_icona)
    return finestre
