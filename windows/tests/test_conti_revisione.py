"""Correzioni della revisione indipendente sui più account (mod. 20 e 60). Stessi casi di ContiRevisioneTest.kt."""
import sys
import types
from datetime import datetime, timezone

from usageai import app as app_mod
from usageai import conti, quiet, storage, storico
from usageai.core import Settings, WindowState, forget_last_util

from test_app import FakeProvider, FakeTray, w

LAVORO = {"service": "claude", "n": 2, "name": "Lavoro"}
CLIENTE = {"service": "claude", "n": 2, "name": "Cliente"}


# ---------- 2. Numero riusato: togliere un account dimentica le sue chiavi ----------

def test_account_keys_belong_only_to_that_account():
    assert conti.is_account_key("claude:@2:five_hour", "claude:@2")
    assert conti.is_account_key("claude:@2:five_hour:pace", "claude:@2")   # chiave di un avviso
    assert conti.is_account_key("claude:@2", "claude:@2")
    assert not conti.is_account_key("claude:five_hour", "claude:@2")
    assert not conti.is_account_key("claude:@3:five_hour", "claude:@2")
    assert not conti.is_account_key("claude:@23:x", "claude:@2")
    assert not conti.is_account_key("codex:@2:primary", "claude:@2")
    assert not conti.is_account_key("claude:five_hour", "claude")   # un servizio non è un account


def test_senza_account():
    state = {"claude:five_hour": WindowState(last_util=40), "claude:@2:five_hour": WindowState(last_util=70),
             "claude:@3:five_hour": WindowState(last_util=20)}
    assert set(conti.senza_account(state, "claude:@2")) == {"claude:five_hour", "claude:@3:five_hour"}
    assert conti.senza_account(state, "claude") == state
    assert conti.senza_account({"claude": "x", "claude:@2": "y"}, "claude:@2") == {"claude": "x"}


def test_account_cambiati():
    casa = {"service": "codex", "n": 2, "name": "Casa"}
    assert conti.account_cambiati([LAVORO, casa], [casa]) == {"claude:@2"}            # tolto
    assert conti.account_cambiati([casa], [casa, LAVORO]) == {"claude:@2"}            # aggiunto
    assert conti.account_cambiati([LAVORO], [CLIENTE]) == {"claude:@2"}               # stesso numero, altro nome
    assert conti.account_cambiati([LAVORO, casa], [LAVORO, casa]) == set()
    assert conti.account_cambiati(None, []) == set()


def test_storico_togli(tmp_path):
    t = int(datetime(2026, 12, 1, 12, tzinfo=timezone.utc).timestamp())
    main = storico.storico_line(storico.Punto(t, "claude:five_hour", 40.0, None))
    acc = storico.storico_line(storico.Punto(t, "claude:@2:five_hour", 70.0, None))
    acc3 = storico.storico_line(storico.Punto(t, "claude:@3:five_hour", 10.0, None))
    path = tmp_path / storico.FILE_NAME
    path.write_text("".join(x + "\n" for x in (main, acc, "rovinata", acc3, acc)), encoding="utf-8")
    assert storico.togli(tmp_path, lambda k: conti.is_account_key(k, "claude:@2")) == 2
    assert path.read_text(encoding="utf-8").splitlines() == [main, "rovinata", acc3]
    assert [p.key for p in storico.punti(tmp_path)] == ["claude:five_hour", "claude:@3:five_hour"]
    assert storico.togli(tmp_path, lambda k: conti.is_account_key(k, "claude:@2")) == 0
    assert storico.togli(tmp_path / "manca", lambda k: True) == 0


def _app(tmp_path, monkeypatch, providers, creds, accounts):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: creds.get(pid))
    monkeypatch.setattr(app_mod, "PROVIDERS", providers)
    storage.save_settings(Settings(accounts=accounts))
    return app_mod.UsageApp(http=object(), tray=FakeTray())


def _save(a, monkeypatch, nuove, creds_changes):
    """on_save vero, con una finestra delle Impostazioni finta che salva subito."""
    monkeypatch.setattr(storage, "set_credential", lambda pid, value: None)
    monkeypatch.setattr(storage, "set_autostart", lambda on: None)
    monkeypatch.setattr(storage, "autostart_enabled", lambda: False)
    fake_ui = types.ModuleType("usageai.settings_ui")
    fake_ui.open_settings = lambda s, providers, configured, auto, autostart, on_save: on_save(
        nuove, creds_changes, False)
    monkeypatch.setitem(sys.modules, "usageai.settings_ui", fake_ui)
    a._settings_thread()


def test_removed_account_number_reused_starts_from_zero(tmp_path, monkeypatch):
    claude = FakeProvider("claude", "Claude", [w("claude", "Sessione 5 ore", 40, 5)])
    creds = {"claude": "k", "claude:@2": "k2"}
    a = _app(tmp_path, monkeypatch, [claude], creds, [LAVORO])
    a.check_once()
    acc_key = "claude:@2:Sessione 5 ore"
    assert acc_key in a.state and "claude:Sessione 5 ore" in a.state
    assert {p.key for p in storico.punti(storage.data_dir())} == {"claude:Sessione 5 ore", acc_key}
    a.errors["claude:@2"] = "errore vecchio"
    a.auth_warned.add("claude:@2")
    queue = [{"key": acc_key + ":pace", "title": "Lavoro", "text": "", "at": 1.0, "window": acc_key,
              "resets_at": None, "expires_at": None},
             {"key": "claude:Sessione 5 ore:pace", "title": "Principale", "text": "", "at": 2.0,
              "window": "claude:Sessione 5 ore", "resets_at": None, "expires_at": None}]
    quiet.save_queue(storage.data_dir(), queue)
    a._quiet_queue = None

    # Tolgo «Lavoro».
    del creds["claude:@2"]
    _save(a, monkeypatch, Settings(accounts=[]), {"claude:@2": None})
    assert not any(conti.is_account_key(k, "claude:@2") for k in a.state)
    assert "claude:Sessione 5 ore" in a.state                      # il principale resta
    assert "claude:@2" not in a.errors and "claude:@2" not in a.auth_warned
    assert [p.key for p in storico.punti(storage.data_dir())] == ["claude:Sessione 5 ore"]
    assert [e["title"] for e in quiet.load_queue(storage.data_dir())] == ["Principale"]
    assert [e["title"] for e in a._quiet_queue] == ["Principale"]
    # Lo stato salvato su disco è quello pulito.
    saved_state, _ = storage.load_state()
    assert acc_key not in saved_state


def test_new_account_with_same_number_forgets_leftovers(tmp_path, monkeypatch):
    """Anche un resto rimasto (es. di una versione di prova) non passa a un account nuovo con lo stesso numero."""
    claude = FakeProvider("claude", "Claude", [w("claude", "Sessione 5 ore", 40, 5)])
    creds = {"claude": "k"}
    a = _app(tmp_path, monkeypatch, [claude], creds, [])
    a.state["claude:@2:Sessione 5 ore"] = WindowState(last_util=90, notified=[80])
    a.state["claude:Sessione 5 ore"] = WindowState(last_util=40)
    creds["claude:@2"] = "nuova"
    _save(a, monkeypatch, Settings(accounts=[CLIENTE]), {"claude:@2": "nuova"})
    assert "claude:@2:Sessione 5 ore" not in a.state
    assert a.state["claude:Sessione 5 ore"].last_util == 40


def test_forget_account_ignores_service_ids(tmp_path, monkeypatch):
    claude = FakeProvider("claude", "Claude", [w("claude", "Sessione 5 ore", 40, 5)])
    a = _app(tmp_path, monkeypatch, [claude], {"claude": "k"}, [])
    a.check_once()
    before = dict(a.state)
    a.forget_account("claude")
    assert a.state == before and "claude" in a.windows


# ---------- 4. Credenziale del principale cambiata: gli account restano ----------

def test_forget_last_util_of_the_main_keeps_the_accounts():
    state = {"claude:five_hour": WindowState(last_util=40), "claude:@2:five_hour": WindowState(last_util=70),
             "claude:@3:seven_day": WindowState(last_util=30), "codex:primary": WindowState(last_util=10)}
    after = forget_last_util(state, "claude")
    assert after["claude:five_hour"].last_util is None
    assert after["claude:@2:five_hour"].last_util == 70 and after["claude:@3:seven_day"].last_util == 30
    assert after["codex:primary"].last_util == 10
    acc = forget_last_util(state, "claude:@2")
    assert acc["claude:@2:five_hour"].last_util is None
    assert acc["claude:five_hour"].last_util == 40 and acc["claude:@3:seven_day"].last_util == 30
