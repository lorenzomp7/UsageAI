"""Ottava tornata, modifica 67 «Ritocchi dopo la settima tornata»: punto 3 (N10, D54), registro di Windows quando
silenzio.json non si salva."""
from __future__ import annotations

import logging
from datetime import datetime, timezone
from pathlib import Path

from test_conti_revisione import _app
from test_ritocchi_sesta import _pause, _silenzio, _titoli, _voce

TESTO = "coda delle ore di silenzio"


def _replace_rotto(monkeypatch):
    from usageai import quiet
    monkeypatch.setattr(quiet.os, "replace", lambda s, d: (_ for _ in ()).throw(PermissionError(13, "Access is denied")))


def _righe(caplog, livello):
    return [r for r in caplog.records if r.name == "usageai" and r.levelno == livello and TESTO in r.getMessage()]


def test_registro_salvataggio_casi():
    from usageai import quiet
    assert quiet.registro_salvataggio(0, False) == "errore"
    assert quiet.registro_salvataggio(1, False) == ""
    assert quiet.registro_salvataggio(4, False) == ""
    assert quiet.registro_salvataggio(0, True) == ""
    assert quiet.registro_salvataggio(3, True) == "ripreso"


def test_salvataggio_coda_fallito_di_seguito_una_sola_traccia(tmp_path, monkeypatch, caplog):
    import os

    from usageai import quiet, storage
    from usageai.core import Alert
    caplog.set_level(logging.INFO, logger="usageai")
    a = _app(tmp_path, monkeypatch, [], {}, [])
    now = datetime.now(timezone.utc)
    _pause(monkeypatch)
    _silenzio(a, now)
    vero = os.replace
    _replace_rotto(monkeypatch)
    a.deliver([Alert("claude:Sessione 5 ore:pace", "Nuovo", "")], now)
    a.deliver([], now)
    a.deliver([], now)   # _quiet_da_salvare: si riprova a ogni controllo
    errori = _righe(caplog, logging.ERROR)
    assert len(errori) == 1 and errori[0].exc_info
    assert a._quiet_falliti == 3
    monkeypatch.setattr(quiet.os, "replace", vero)
    a.deliver([], now)
    ripresi = [r for r in _righe(caplog, logging.INFO) if "salvata di nuovo" in r.getMessage()]
    assert len(ripresi) == 1 and "3" in ripresi[0].getMessage()
    assert a._quiet_falliti == 0
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Nuovo"]
    # Un episodio nuovo ha di nuovo la sua traccia.
    _replace_rotto(monkeypatch)
    a.deliver([Alert("codex:Settimana:pace", "Altro", "")], now)
    assert len(_righe(caplog, logging.ERROR)) == 2


def test_forget_account_salvataggio_fallito_stessa_regola(tmp_path, monkeypatch, caplog):
    from usageai import quiet, storage
    from usageai.core import Alert
    caplog.set_level(logging.INFO, logger="usageai")
    a = _app(tmp_path, monkeypatch, [], {}, [{"service": "claude", "n": 2, "name": "Lavoro"}])
    now = datetime.now(timezone.utc)
    quiet.save_queue(storage.data_dir(), [_voce("claude:Sessione 5 ore:pace", "Principale", now.timestamp() - 60)])
    _pause(monkeypatch)
    _silenzio(a, now)
    _replace_rotto(monkeypatch)
    a.deliver([Alert("claude:@2:Sessione 5 ore:pace", "Lavoro", "")], now)
    a.forget_account("claude:@2")   # la coda cambia: risalva, fallisce di nuovo
    assert len(_righe(caplog, logging.ERROR)) == 1
    assert a._quiet_falliti == 2


def test_salvataggio_coda_riuscito_nessuna_riga(tmp_path, monkeypatch, caplog):
    from usageai.core import Alert
    caplog.set_level(logging.INFO, logger="usageai")
    a = _app(tmp_path, monkeypatch, [], {}, [])
    now = datetime.now(timezone.utc)
    _silenzio(a, now)
    a.deliver([Alert("claude:Sessione 5 ore:pace", "Nuovo", "")], now)
    assert [r for r in caplog.records if TESTO in r.getMessage()] == []


def test_save_queue_solo_da_salva_coda_silenzio():
    src = (Path(__file__).resolve().parents[1] / "usageai" / "app.py").read_text(encoding="utf-8")
    assert src.count("quiet.save_queue(") == 1
    i = src.index("    def _salva_coda_silenzio(")
    j = src.index("\n    def ", i + 1)
    assert "quiet.save_queue(" in src[i:j]
