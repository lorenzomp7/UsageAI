"""Più account per lo stesso servizio (mod. 20 e 60, D13 e D14): logica, salvataggio, app e Impostazioni."""
import json
import sys
import types
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import conti, storage
from usageai.core import Settings, Window, WindowState, forget_last_util
from usageai.providers import AuthError

from test_app import FakeProvider, FakeTray, w

LAVORO = {"service": "claude", "n": 2, "name": "Lavoro"}


def test_account_keys_and_owner():
    assert conti.account_id("claude", 2) == "claude:@2"
    assert conti.account_window_key("claude:five_hour", 2) == "claude:@2:five_hour"
    assert conti.account_window_key("codex:primary:extra", 2) == "codex:@2:primary:extra"
    main = w("claude", "five_hour", 40, 5)
    (acc,) = conti.account_windows([main], LAVORO)
    assert acc.key == "claude:@2:five_hour" and acc.label == "Lavoro · five_hour" and acc.provider == "claude"
    assert acc.full_label == "Claude · Lavoro · five_hour"
    assert conti.window_owner(main) == "claude" and conti.window_owner(acc) == "claude:@2"
    assert conti.owns_window("claude", main) and not conti.owns_window("claude", acc)
    assert conti.owns_window("claude:@2", acc) and not conti.owns_window("claude:@2", main)
    odd = Window("claude", "claude:@x:five_hour", "x", 1, None, None)
    assert conti.window_owner(odd) == "claude"
    assert conti.is_account_id("claude:@2") and not conti.is_account_id("claude")
    for bad in ("claude:@1", "claude:@02", ":@2", "a:b:@2", f"claude:@{conti.MAX_ACCOUNTS + 1}", None):
        assert not conti.is_account_id(bad)
    assert conti.account_base("claude:@2") == "claude" and conti.account_base("codex") == "codex"


def test_valid_names_and_parse_accounts():
    assert conti.valid_name("Lavoro 2") and conti.valid_name("x" * 20)
    for bad in ("", " ", " a", "a;b", "a,b", "a=b", "a:b", "a\nb", "x" * 21, None, 3):
        assert not conti.valid_name(bad)
    raw = [LAVORO, {"service": "nessuno", "n": 2, "name": "X"}, {"service": "codex", "n": 4, "name": "Troppi"},
           {"service": "codex", "n": 1, "name": "Uno"}, {"service": "codex", "n": True, "name": "Bool"},
           {"service": "codex", "n": 2, "name": ""}, {"service": "codex", "n": 2, "name": "A:B"},
           {"service": "claude", "n": 2, "name": "Doppione"}, "rotto", {"service": "codex", "n": 2, "name": "Casa"}]
    assert conti.parse_accounts(raw) == [LAVORO, {"service": "codex", "n": 2, "name": "Casa"}]
    assert conti.parse_accounts(None) == [] and conti.parse_accounts({"a": 1}) == []


def test_next_account_number():
    assert conti.next_account_number([], "claude") == 2
    assert conti.next_account_number([{"service": "codex", "n": 2, "name": "C"}], "claude") == 2
    full = [{"service": "claude", "n": n, "name": f"A{n}"} for n in range(2, conti.MAX_ACCOUNTS + 1)]
    assert conti.next_account_number(full, "claude") is None
    assert conti.next_account_number(full[1:], "claude") == 2


def test_up_to_three_accounts_per_service():
    """Mod. 60: fino a 3 account per servizio, compreso il principale."""
    assert conti.MAX_ACCOUNTS == 3
    cliente = {"service": "claude", "n": 3, "name": "Cliente"}
    assert conti.is_account_id("claude:@3") and not conti.is_account_id("claude:@4")
    assert conti.next_account_number([LAVORO], "claude") == 3
    assert conti.next_account_number([LAVORO, cliente], "claude") is None
    nuovi, creds = conti.applica_scheda([LAVORO], set(), "claude", "Cliente", "sk-3")
    assert nuovi == [LAVORO, cliente] and creds == {"claude:@3": "sk-3"}
    assert conti.parse_accounts([LAVORO, cliente, {"service": "claude", "n": 3, "name": "Doppio"}]) == [LAVORO, cliente]
    s = Settings(accounts=[cliente, LAVORO])
    assert [p.id for p in conti.con_account([FakeProvider("claude", "Claude")], s)] == ["claude", "claude:@3", "claude:@2"]


def test_con_account_puts_accounts_after_their_service():
    claude, codex = FakeProvider("claude", "Claude"), FakeProvider("codex", "ChatGPT/Codex")
    s = Settings(accounts=[{"service": "codex", "n": 2, "name": "Casa"}, LAVORO])
    out = conti.con_account([claude, codex], s)
    assert [p.id for p in out] == ["claude", "claude:@2", "codex", "codex:@2"]
    assert [p.name for p in out] == ["Claude", "Claude · Lavoro", "ChatGPT/Codex", "ChatGPT/Codex · Casa"]
    assert out[1].auto_credential() is None
    # Un servizio spento ferma anche i suoi account (come su Android).
    s.disabled_providers = ["claude"]
    assert [p.id for p in conti.con_account([claude, codex], s)] == ["claude", "codex", "codex:@2"]


def test_account_provider_fetch_renames_and_refuses_the_cli_login():
    base = FakeProvider("claude", "Claude", [w("claude", "five_hour", 70, 5)])
    acc = conti.AccountProvider(base, LAVORO)
    assert acc.id == "claude:@2" and acc.name == "Claude · Lavoro"
    (win,) = acc.fetch("sk", object(), {})
    assert win.key == "claude:@2:five_hour" and win.label == "Lavoro · five_hour" and win.utilization == 70
    with pytest.raises(AuthError):
        acc.fetch("auto:codex-cli", object(), {})


def test_storage_keeps_only_valid_accounts(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    folder = storage.data_dir()
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "config.json").write_text(json.dumps({"accounts": [LAVORO, {"service": "x", "n": 2, "name": "y"}]}),
                                        encoding="utf-8")
    assert storage.load_settings().accounts == [LAVORO]
    s = storage.load_settings()
    s.accounts.append({"service": "codex", "n": 2, "name": "Casa"})
    storage.save_settings(s)
    assert storage.load_settings().accounts == [LAVORO, {"service": "codex", "n": 2, "name": "Casa"}]
    (folder / "config.json").write_text(json.dumps({"accounts": "rotto"}), encoding="utf-8")
    assert storage.load_settings().accounts == []


def test_forget_last_util_of_an_account_keeps_the_main():
    state = {"claude:five_hour": WindowState(last_util=40), "claude:@2:five_hour": WindowState(last_util=70)}
    after = forget_last_util(state, "claude:@2")
    assert after["claude:five_hour"].last_util == 40 and after["claude:@2:five_hour"].last_util is None


def test_applica_scheda():
    nuovi, creds = conti.applica_scheda([], set(), "claude", "Lavoro", " sk-2 ")
    assert nuovi == [LAVORO] and creds == {"claude:@2": "sk-2"}
    # niente da aggiungere
    assert conti.applica_scheda([LAVORO], set(), None, "", "") == ([LAVORO], {})
    # togli
    assert conti.applica_scheda([LAVORO], {"claude:@2"}, None, "", "") == ([], {"claude:@2": None})
    # togli e aggiungi nello stesso salvataggio: il numero si riusa e la credenziale nuova vince
    nuovi, creds = conti.applica_scheda([LAVORO], {"claude:@2"}, "claude", "Personale", "sk-3")
    assert nuovi == [{"service": "claude", "n": 2, "name": "Personale"}] and creds == {"claude:@2": "sk-3"}
    errors = [
        (([], set(), None, "Lavoro", "sk"), "servizio"),
        (([], set(), "claude", "A:B", "sk"), "Nome dell'account"),
        (([], set(), "claude", "Lavoro", ""), "Credenziale"),
        (([LAVORO], set(), "claude", "lavoro", "sk"), "C'è già"),
    ]
    cliente = {"service": "claude", "n": 3, "name": "Cliente"}
    errors.append((([LAVORO, cliente], set(), "claude", "Altro", "sk"), "Al massimo 3 account"))
    for args, text in errors:
        with pytest.raises(ValueError, match=text):
            conti.applica_scheda(*args)


def _app(tmp_path, monkeypatch, providers, creds, accounts):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: creds.get(pid))
    monkeypatch.setattr(app_mod, "PROVIDERS", providers)
    storage.save_settings(Settings(accounts=accounts))
    tray = FakeTray()
    return app_mod.UsageApp(http=object(), tray=tray), tray


def test_app_with_two_accounts_shows_two_groups_and_removing_one_keeps_the_other(tmp_path, monkeypatch):
    claude = FakeProvider("claude", "Claude", [w("claude", "Sessione 5 ore", 40, 5)])
    codex = FakeProvider("codex", "ChatGPT/Codex", [w("codex", "Settimana", 30, 168)])
    casa = {"service": "codex", "n": 2, "name": "Casa"}
    creds = {"claude": "k", "claude:@2": "k2", "codex": "c", "codex:@2": "c2"}
    a, tray = _app(tmp_path, monkeypatch, [claude, codex], creds, [LAVORO, casa])
    assert [p.id for p in a.providers] == ["claude", "claude:@2", "codex", "codex:@2"]
    a.check_once()
    lines = a.menu_lines()
    assert "Claude" in lines and "Claude · Lavoro" in lines and "ChatGPT/Codex · Casa" in lines
    assert "   Lavoro · Sessione 5 ore: 40% · " in "\n".join(lines)
    assert set(a.windows) == {"claude", "claude:@2", "codex", "codex:@2"}
    assert "claude:@2:Sessione 5 ore" in a.state
    # Cache separate per account.
    assert {"claude", "claude:@2"} <= set(a.caches)
    # Tolgo «Lavoro» dalle Impostazioni: on_save vero, con una finestra finta che salva subito.
    saved = {}
    monkeypatch.setattr(storage, "set_credential", lambda pid, value: saved.__setitem__(pid, value))
    monkeypatch.setattr(storage, "set_autostart", lambda on: None)
    monkeypatch.setattr(storage, "autostart_enabled", lambda: False)
    nuove = Settings(accounts=[casa])
    fake_ui = types.ModuleType("usageai.settings_ui")
    fake_ui.open_settings = lambda s, providers, configured, auto, autostart, on_save: on_save(
        nuove, {"claude:@2": None}, False)
    monkeypatch.setitem(sys.modules, "usageai.settings_ui", fake_ui)
    del creds["claude:@2"]
    a._settings_thread()
    assert saved == {"claude:@2": None}
    assert [p.id for p in a.providers] == ["claude", "codex", "codex:@2"]
    assert "claude:@2" not in a.windows
    a.check_once()
    lines = a.menu_lines()
    assert "Claude · Lavoro" not in lines and "ChatGPT/Codex · Casa" in lines and "Claude" in lines
    assert set(a.windows) == {"claude", "codex", "codex:@2"}
    # forget_provider dell'account non tocca il principale
    a.state["claude:five_hour"] = WindowState(last_util=40)
    a.state["codex:@2:x"] = WindowState(last_util=10)
    a.forget_provider("codex:@2")
    assert a.state["claude:five_hour"].last_util == 40 and a.state["codex:@2:x"].last_util is None
    assert "codex" in a.windows and "codex:@2" not in a.windows


def test_claude_code_bar_merge_leaves_account_rows_alone(tmp_path, monkeypatch):
    """merge_into_app unisce la barra di Claude Code solo al principale: le righe di «Lavoro» restano sue."""
    claude = FakeProvider("claude", "Claude", [w("claude", "five_hour", 40, 5)])
    a, _ = _app(tmp_path, monkeypatch, [claude], {"claude": "k", "claude:@2": "k2"}, [LAVORO])
    claude.result = [w("claude", "five_hour", 40, 5)]
    a.check_once()
    assert [x.key for x in a.windows["claude"]] == ["claude:five_hour"]
    assert [x.key for x in a.windows["claude:@2"]] == ["claude:@2:five_hour"]
    assert "claude:@2:five_hour" in a.state and "claude:five_hour" in a.state
    assert a.claude_session_windows is not None
    assert all(x.key == "claude:five_hour" for x in a.claude_session_windows)


def test_explicit_providers_are_left_alone(tmp_path, monkeypatch):
    """Con providers passati (test, barra) l'elenco resta quello: niente account aggiunti da soli."""
    monkeypatch.setenv("APPDATA", str(tmp_path))
    storage.save_settings(Settings(accounts=[LAVORO]))
    claude = FakeProvider("claude", "Claude", [])
    a = app_mod.UsageApp(providers=[claude], http=object(), tray=FakeTray())
    assert a.providers == [claude]


def test_settings_window_with_accounts_opens_and_closes():
    tk = pytest.importorskip("tkinter")
    from usageai.providers import PROVIDERS
    from usageai.settings_ui import open_settings
    s = Settings(accounts=[LAVORO])
    try:
        open_settings(s, conti.con_account(PROVIDERS, s), {"claude": True, "claude:@2": True}, {"codex": True},
                      autostart=False, on_save=lambda *a: None, _autoclose_ms=300)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
