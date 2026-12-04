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


# --- Problema 2: i proprietari configurati vengono dalle impostazioni, non dal Gestore credenziali ---------------------

def test_copilot_attivi_dalle_impostazioni(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    claude = FakeProvider("claude", "Claude", [])
    # anche senza nessuna credenziale leggibile: conta la configurazione
    a = _app(tmp_path, monkeypatch, [claude, cop], {}, [LAVORO])
    assert saldi._copilot_attivi(a) == {"copilot", "copilot:@2"}
    a.settings.disabled_providers = ["copilot:@2"]          # solo l'account spento
    assert saldi._copilot_attivi(a) == {"copilot"}
    a.settings.disabled_providers = ["copilot"]             # servizio spento: fermi anche gli account, come con_account
    assert saldi._copilot_attivi(a) == set()


def test_credenziale_account_non_leggibile_per_un_giro(tmp_path, monkeypatch):
    """get_credential inghiotte gli errori del Gestore credenziali e dà None: un giro così non è «tolto»."""
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t", "copilot:@2": "t2"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [LAVORO])
    assert _ov(a) == ["copilot:overage", "copilot:@2:overage"]
    vera = dict(creds)
    creds.pop("copilot:@2")                 # lettura del Gestore credenziali fallita per @2
    assert _ov(a) == []
    assert _notif(a) == ["copilot", "copilot:@2"]
    creds.update(vera)                      # si legge di nuovo: stesso account, stesso mese
    assert _ov(a) == []


def test_gestore_credenziali_giu_con_barra_claude(tmp_path, monkeypatch):
    """Il Gestore credenziali non risponde ma la barra di Claude Code ha dati: il controllo va avanti, Copilot resta."""
    from usageai import statusline
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [])
    assert _ov(a) == ["copilot:overage"]
    monkeypatch.setattr(statusline, "has_data", lambda app: True)
    creds.clear()
    assert _ov(a) == []
    assert _notif(a) == ["copilot"]
    creds["copilot"] = "t"
    assert _ov(a) == []


def test_credenziale_principale_cambiata_avvisa_di_nuovo(tmp_path, monkeypatch):
    """forget_provider("copilot") (credenziale tolta o cambiata nelle Impostazioni): forse un altro account."""
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [])
    assert _ov(a) == ["copilot:overage"]
    creds["copilot"] = "t-altro"
    _save(a, monkeypatch, Settings(), {"copilot": "t-altro"})
    assert _notif(a) == []
    assert _ov(a) == ["copilot:overage"]
    # Una credenziale di un altro servizio non tocca Copilot.
    _save(a, monkeypatch, Settings(), {"claude": "k"})
    assert _notif(a) == ["copilot"]


# --- Problema 3: Copilot unico servizio, spento e riacceso già oltre i crediti ------------------------------------------

def test_unico_servizio_spento_e_riacceso(tmp_path, monkeypatch):
    from usageai import app as app_mod
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    a = _app(tmp_path, monkeypatch, [cop], {"copilot": "t"}, [])
    assert _ov(a) == ["copilot:overage"]
    _save(a, monkeypatch, Settings(disabled_providers=["copilot"]), {})
    assert a.check_once() == [] and a.general_error   # «Nessun servizio attivo»: esce prima degli avvisi
    assert _notif(a) == []
    # anche dopo un riavvio con Copilot ancora spento: l'insieme vuoto è su disco
    b = app_mod.UsageApp(http=object())
    assert _notif(b) == []
    _save(b, monkeypatch, Settings(), {})   # riacceso, già oltre i compresi
    assert _ov(b) == ["copilot:overage"]
    assert _ov(b) == []


def test_pota_copilot_tiene_i_configurati(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    a = _app(tmp_path, monkeypatch, [cop], {"copilot": "t", "copilot:@2": "t2"}, [LAVORO])
    _ov(a)
    assert saldi.pota_copilot(a) is False and _notif(a) == ["copilot", "copilot:@2"]
    a.settings.disabled_providers = ["copilot:@2"]
    assert saldi.pota_copilot(a) is True and _notif(a) == ["copilot"]
    del a.settings   # elenco sconosciuto: non si toglie niente
    assert saldi.pota_copilot(a) is False
