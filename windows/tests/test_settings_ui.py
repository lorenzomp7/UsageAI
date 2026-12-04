"""Apre e chiude la finestra Impostazioni: gira dove tkinter c'è (Windows, GitHub Actions)."""
import pytest

tk = pytest.importorskip("tkinter")


def test_settings_window_opens_and_closes(monkeypatch):
    finestre = []   # rev. 6 (Q-T3): (titolo, icona di UsageAI già messa) per ogni finestra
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
    from usageai.core import Settings
    from usageai.providers import PROVIDERS
    from usageai.settings_ui import open_settings
    try:
        open_settings(Settings(), PROVIDERS, {"claude": True}, {"codex": True}, autostart=False,
                      on_save=lambda *a: None, _autoclose_ms=300)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    assert ("UsageAI · Impostazioni", True) in finestre
