"""Terza revisione di B1 (sesta tornata, integrazione): avviso di Copilot «oltre i crediti compresi» sull'app vera
(UsageApp, con_account, on_save). Scenari presi dalla revisione (/tmp/revb1fix2/scen/test_scenari_rev2.py)."""
from __future__ import annotations

from usageai import saldi
from usageai.core import Settings

from test_app import FakeProvider
from test_conti_revisione import _app, _save
from test_revisione6_servizi import _copilot

LAVORO = {"service": "copilot", "n": 2, "name": "Lavoro"}
CASA = {"service": "copilot", "n": 2, "name": "Casa"}


def _ov(a):
    """Chiavi degli avvisi «oltre i crediti» di un controllo."""
    return [k for k in (x.key for x in a.check_once()) if k.endswith(":overage")]


def _notif(a):
    return a.caches.get("saldi", {}).get("copilot_overage_notified")


# --- Problema 1: account tolto e riaggiunto senza un controllo in mezzo -------------------------------------------------

def test_dimentica_copilot_toglie_solo_gli_id_dati():
    caches = {"saldi": {"copilot_overage_notified": ["copilot", "copilot:@2", "copilot:@3"]}}
    assert saldi.dimentica_copilot(caches, {"copilot:@2"}) is True
    assert caches["saldi"]["copilot_overage_notified"] == ["copilot", "copilot:@3"]
    assert saldi.dimentica_copilot(caches, {"copilot:@2"}) is False   # già tolto: niente da salvare
    # valori strani o assenti: non si tocca niente
    for strano in ({}, {"saldi": "x"}, {"saldi": {"copilot_overage_notified": "rotto"}}):
        assert saldi.dimentica_copilot(strano, {"copilot"}) is False


def test_togli_e_aggiungi_nello_stesso_salva(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t", "copilot:@2": "t2"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [LAVORO])
    assert _ov(a) == ["copilot:overage", "copilot:@2:overage"]
    creds["copilot:@2"] = "t-casa"
    # un solo «Salva»: Lavoro tolto, Casa aggiunto (prende il numero 2), già oltre i compresi
    _save(a, monkeypatch, Settings(accounts=[CASA]), {"copilot:@2": "t-casa"})
    assert _notif(a) == ["copilot"]
    assert _ov(a) == ["copilot:@2:overage"]
    assert _notif(a) == ["copilot", "copilot:@2"]
    assert _ov(a) == []   # poi una volta sola


def test_forget_account_toglie_l_account_e_salva(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    a = _app(tmp_path, monkeypatch, [cop], {"copilot": "t", "copilot:@2": "t2"}, [LAVORO])
    _ov(a)
    a.forget_account("copilot:@2")
    assert _notif(a) == ["copilot"]
    from usageai import storage
    _, caches = storage.load_state()
    assert caches["saldi"]["copilot_overage_notified"] == ["copilot"]   # salvato subito in state.json
    a.forget_account("copilot")   # non è un account in più: niente
    assert _notif(a) == ["copilot"]
