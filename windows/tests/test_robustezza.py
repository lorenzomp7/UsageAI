"""Robustezza (quinta tornata, D10 e D11): date enormi ignorate senza errori; Tk liberato nel thread della finestra.

Le date sono gli stessi casi di android/app/src/test/.../EpocaTest.kt.
"""
import json
import sys
import threading
import types
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import storage
from usageai import copilot_login
from usageai.providers import amp, codex, kimi, perplexity
from usageai.providers.base import MAX_EPOCH, after_seconds, from_epoch, safe_duration, safe_seconds

NOW = datetime(2026, 11, 27, 12, 0, tzinfo=timezone.utc)


# ---------------- Date enormi (D10) ----------------

def test_from_epoch_ignora_i_numeri_enormi():
    for v in (1e300, "1e308", 10 ** 400, 32_503_680_001, float("inf"), float("nan"), "Infinity", 0, -5, None, True):
        assert from_epoch(v) is None, v


def test_from_epoch_legge_fino_al_3000_e_i_millisecondi():
    assert MAX_EPOCH == 32_503_680_000
    assert from_epoch(32_503_680_000) == datetime(3000, 1, 1, tzinfo=timezone.utc)
    assert from_epoch(1_764_583_200_000) == from_epoch(1_764_583_200)
    assert from_epoch(1_764_583_200) == datetime(2025, 12, 1, 10, 0, tzinfo=timezone.utc)


def test_codex_con_reset_enorme_non_lancia():
    ws = codex.parse({"plan_type": "plus", "rate_limit": {
        "primary_window": {"used_percent": 42, "reset_at": 1e20, "limit_window_seconds": 18000}}})
    assert [(w.key, w.utilization, w.resets_at) for w in ws] == [("codex:primary_window", 42.0, None)]


def test_perplexity_con_scadenza_enorme_non_lancia():
    data = {"credit_grants": [{"type": "recurring", "amount_cents": 1000},
                              {"type": "promotional", "amount_cents": 420, "expires_at_ts": 1e300}],
            "total_usage_cents": 100}
    ws = perplexity.parse(data, now=NOW)
    assert [w.key for w in ws] == ["perplexity:recurring", "perplexity:promo"]


# ---------------- Durate e scostamenti enormi (come D10) ----------------

def test_safe_seconds_e_after_seconds_ignorano_i_valori_assurdi():
    for v in (1e20, 1e300, 10 ** 400, MAX_EPOCH + 1, float("inf"), float("nan"), "1e20", 0, -5, -1e20, None, True):
        assert safe_seconds(v) is None and safe_duration(v) is None and after_seconds(NOW, v) is None, v
    assert safe_duration(18000) == timedelta(hours=5) and safe_seconds("60") == 60.0
    assert after_seconds(NOW, 7200) == NOW + timedelta(hours=2)
    assert after_seconds(NOW, MAX_EPOCH - NOW.timestamp()) == datetime(3000, 1, 1, tzinfo=timezone.utc)
    assert after_seconds(NOW, MAX_EPOCH - NOW.timestamp() + 1) is None   # oltre l'anno 3000


def test_codex_con_durata_enorme_usa_quella_solita():
    ws = codex.parse({"plan_type": "plus", "rate_limit": {
        "primary_window": {"used_percent": 42, "reset_at": 1_764_583_200, "limit_window_seconds": 1e20},
        "secondary_window": {"used_percent": 7, "reset_at": 1_764_583_200, "limit_window_seconds": -1e20}}})
    assert [(w.key, w.length, w.label) for w in ws] == [
        ("codex:primary_window", timedelta(hours=5), "Sessione 5 ore"),
        ("codex:secondary_window", timedelta(days=7), "Settimana")]


def test_codex_app_server_con_durata_enorme_usa_quella_solita():
    ws = codex.parse_app_server({"rateLimits": {"limitId": "codex", "primary": {
        "usedPercent": 42, "windowDurationMins": 1e20, "resetsAt": 1_764_583_200}}})
    assert [(w.key, w.length) for w in ws if w.key == "codex:primary_window"] == [
        ("codex:primary_window", timedelta(hours=5))]


def test_kimi_con_reset_e_durata_enormi_non_lancia():
    ws = kimi.parse({"usage": {"used": 1, "limit": 10, "reset_in": 1e20},
                     "limits": [{"detail": {"used": 1, "limit": 4, "resetIn": 1e20},
                                 "window": {"duration": 1e20, "timeUnit": "DAY"}}]}, now=NOW)
    assert [(w.key, w.resets_at, w.length) for w in ws] == [
        ("kimi:weekly", None, timedelta(days=7)), ("kimi:limit:0", None, None)]
    assert ws[1].label == "Limite 1"


def test_amp_con_ritmo_minuscolo_non_lancia():
    w, = amp.parse("Signed in as utente\nAmp Free: $4/$100000000000000000000 remaining "
                   "(replenishes +$0.0000000001/hour)", NOW, timezone.utc)
    assert (w.key, w.resets_at, w.length) == ("amp:free", None, None)
    assert w.utilization == pytest.approx(100.0)


def test_device_code_github_con_scadenza_enorme_vale_come_assente():
    d = copilot_login.github_device_code(json.dumps({
        "device_code": "dev", "user_code": "ABCD-1234", "verification_uri": "https://github.com/login/device",
        "expires_in": 1e20, "interval": 5}))
    assert d.expires_in == 900


# ---------------- Tk liberato nel thread della finestra (D11) ----------------

class _Tray:
    def notify(self, text, title):
        pass

    def update_menu(self):
        pass


@pytest.mark.parametrize("finestra, modulo, funzione", [
    ("settings", "settings_ui", "open_settings"),
    ("storico", "storico_ui", "open_storico"),
    ("costi", "costi_ui", "open_costi"),
])
def test_finestre_tk_raccolgono_i_rifiuti_nel_loro_thread(tmp_path, monkeypatch, finestra, modulo, funzione):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = app_mod.UsageApp(providers=[], http=object(), tray=_Tray())
    lock = getattr(app, f"_{finestra}_open")
    eventi = []

    finta = types.ModuleType(f"usageai.{modulo}")   # niente tkinter: la finestra è una funzione finta
    setattr(finta, funzione, lambda *a, **k: eventi.append(("finestra", threading.current_thread().name)))
    monkeypatch.setitem(sys.modules, f"usageai.{modulo}", finta)
    monkeypatch.setattr(storage, "autostart_enabled", lambda: False)
    monkeypatch.setattr(app_mod.storico, "punti", lambda *_: [])
    monkeypatch.setattr(app_mod.costi, "carica_stato", lambda *_: object())
    monkeypatch.setattr(app_mod.costi, "rapporto", lambda *_: object())
    monkeypatch.setattr(app_mod.gc, "collect",
                        lambda *a: eventi.append(("gc", threading.current_thread().name, lock.locked())) or 0)

    t = threading.Thread(target=getattr(app, f"_{finestra}_thread"), name=f"finestra-{finestra}")
    t.start()
    t.join(10)
    assert not t.is_alive()
    nome = f"finestra-{finestra}"
    assert eventi == [("finestra", nome), ("gc", nome, True)]   # dopo la finestra, nel suo thread, lock ancora preso
    assert not lock.locked()
