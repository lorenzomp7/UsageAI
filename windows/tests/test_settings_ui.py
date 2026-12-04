"""Apre e chiude la finestra Impostazioni: gira dove tkinter c'è (Windows, GitHub Actions)."""
import pytest

tk = pytest.importorskip("tkinter")
from spia_tk import spia_finestre   # noqa: E402


def test_settings_window_opens_and_closes(monkeypatch):
    finestre = spia_finestre(monkeypatch, tk)   # rev. 6 (Q-T3): titolo e icona di ogni finestra
    from usageai.core import Settings
    from usageai.providers import PROVIDERS
    from usageai.settings_ui import open_settings
    try:
        open_settings(Settings(), PROVIDERS, {"claude": True}, {"codex": True}, autostart=False,
                      on_save=lambda *a: None, _autoclose_ms=300)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    assert ("UsageAI · Impostazioni", True) in finestre
