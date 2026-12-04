"""Avviso di reset avvenuto (mod. 4) e controllo all'ora del reset (mod. 57).

Stessi casi di android/app/src/test/.../AvvisiResetTest.kt.
"""
from datetime import datetime, timedelta, timezone

import pytest

from usageai import storage
from usageai.core import (Settings, Window, WindowState, evaluate, forget_last_util, next_reset_check,
                          round_half_up)

NOW = datetime(2026, 11, 27, 12, 0, tzinfo=timezone.utc)
H5 = timedelta(hours=5)
WEEK = timedelta(days=7)


def only_reset(enabled=True) -> Settings:
    """Tutto spento tranne l'avviso di reset."""
    return Settings(short_enabled=False, thresholds_short=[], long_enabled=False, thresholds_long=[],
                    pace_enabled=False, daily_enabled=False, forecast_enabled=False,
                    reset_alerts_enabled=enabled)


def session(util, resets_at):
    return Window("claude", "claude:five_hour", "Sessione 5 ore", util, resets_at, H5)


def week(util, resets_at):
    return Window("claude", "claude:seven_day", "Settimana", util, resets_at, WEEK)


def step(state, window, now, settings=None):
    return evaluate([window], settings or only_reset(), state, now, tz=timezone.utc)


# ---- mod. 4: avviso di reset ----

def test_reset_after_95_percent_alerts_once():
    alerts, state = step({}, session(95, NOW + timedelta(hours=1)), NOW)
    assert alerts == []
    t1 = NOW + timedelta(hours=1, minutes=5)
    alerts, state = step(state, session(2, NOW + timedelta(hours=6)), t1)
    assert len(alerts) == 1
    a = alerts[0]
    assert a.key == "claude:five_hour:reset"
    assert a.title == "Claude · Sessione 5 ore: di nuovo disponibile"
    assert a.text.startswith("Il limite si è azzerato (utilizzo: 2%, prima 95%).")
    assert "Prossimo reset" in a.text
    # controllo successivo: nessun altro avviso
    alerts, state = step(state, session(5, NOW + timedelta(hours=6)), t1 + timedelta(minutes=15))
    assert alerts == []


def test_reset_alert_survives_restart(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))

    def reload(state):
        storage.save_state(state, {})
        return storage.load_state()[0]

    _, state = step({}, session(95, NOW + timedelta(hours=1)), NOW)
    state = reload(state)
    t1 = NOW + timedelta(hours=1, minutes=5)
    alerts, state = step(state, session(2, NOW + timedelta(hours=6)), t1)
    assert len(alerts) == 1
    state = reload(state)
    assert state["claude:five_hour"].reset_alerted is not None
    alerts, state = step(state, session(2, NOW + timedelta(hours=6)), t1 + timedelta(minutes=15))
    assert alerts == []
    state = reload(state)
    alerts, _ = step(state, session(5, NOW + timedelta(hours=6)), t1 + timedelta(minutes=30))
    assert alerts == []


def test_stale_data_jumping_back_does_not_alert_twice():
    old_reset, new_reset = NOW + timedelta(hours=1), NOW + timedelta(hours=6)
    _, state = step({}, session(95, old_reset), NOW)
    t = NOW + timedelta(hours=1, minutes=5)
    alerts, state = step(state, session(2, new_reset), t)
    assert len(alerts) == 1
    # torna il dato vecchio (95% con il vecchio reset), poi di nuovo quello nuovo
    alerts, state = step(state, session(95, old_reset), t + timedelta(minutes=1))
    assert alerts == []
    alerts, state = step(state, session(2, new_reset), t + timedelta(minutes=2))
    assert alerts == []


def test_no_alert_from_30_percent():
    _, state = step({}, session(30, NOW + timedelta(hours=1)), NOW)
    alerts, _ = step(state, session(0, NOW + timedelta(hours=6)), NOW + timedelta(hours=1, minutes=5))
    assert alerts == []


def test_no_alert_when_switched_off():
    off = only_reset(enabled=False)
    _, state = step({}, session(95, NOW + timedelta(hours=1)), NOW, off)
    alerts, _ = step(state, session(2, NOW + timedelta(hours=6)), NOW + timedelta(hours=1, minutes=5), off)
    assert alerts == []


def test_no_alert_without_a_real_drop():
    # nuova finestra ma il consumo è sceso solo di 20 punti: non è un reset confermato
    _, state = step({}, session(95, NOW + timedelta(hours=1)), NOW)
    alerts, _ = step(state, session(75, NOW + timedelta(hours=6)), NOW + timedelta(hours=1, minutes=5))
    assert alerts == []


def test_scenario_a_account_change_before_reset():
    """Cambio account prima del reset: 95% -> 10% con un'altra ora di reset, nessun avviso."""
    _, state = step({}, session(95, NOW + timedelta(hours=3)), NOW)
    alerts, _ = step(state, session(10, NOW + timedelta(hours=5)), NOW + timedelta(minutes=5))
    assert alerts == []


def test_scenario_a_credential_change_forgets_last_util():
    _, state = step({}, session(95, NOW + timedelta(hours=1)), NOW)
    state["codex:week"] = WindowState(resets_at=None, last_util=50)
    state = forget_last_util(state, "claude")
    assert state["claude:five_hour"].last_util is None and state["codex:week"].last_util == 50
    # anche dopo l'ora del vecchio reset il nuovo account non dà un avviso
    alerts, _ = step(state, session(10, NOW + timedelta(hours=6)), NOW + timedelta(hours=1, minutes=5))
    assert alerts == []


def test_same_account_login_again_no_repeated_alerts():
    """Nuovo accesso con lo stesso account: soglie, ritmo e quota di oggi già avvisati non tornano."""
    s = Settings(reset_alerts_enabled=True)          # tutti gli avvisi accesi (default)
    ws = [session(95, NOW + timedelta(hours=1)), week(90, NOW + timedelta(days=1))]
    alerts, state = evaluate(ws, s, {}, NOW, tz=timezone.utc)
    assert alerts                                      # soglie e ritmo avvisati la prima volta
    state = forget_last_util(state, "claude")
    alerts, state = evaluate(ws, s, state, NOW + timedelta(minutes=5), tz=timezone.utc)
    assert alerts == []
    assert state["claude:five_hour"].last_util == 95


def test_faulty_drop_before_reset_keeps_last_util():
    """Stessa finestra, prima del reset: un calo di 30 punti (0% difettoso) non abbassa l'ultimo consumo,
    l'allarme resta e al reset vero l'avviso arriva."""
    reset = NOW + timedelta(hours=1)
    _, state = step({}, session(95, reset), NOW)
    alerts, state = step(state, session(0, reset), NOW + timedelta(minutes=20))
    assert alerts == []
    assert state["claude:five_hour"].last_util == 95
    assert next_reset_check([session(0, reset)], NOW + timedelta(minutes=20), state) == reset + timedelta(minutes=1)
    assert next_reset_check([session(0, reset)], NOW + timedelta(minutes=20)) is None
    alerts, _ = step(state, session(0, reset), reset + timedelta(minutes=2))
    assert [a.key for a in alerts] == ["claude:five_hour:reset"]


def test_small_drop_before_reset_updates_last_util():
    reset = NOW + timedelta(hours=1)
    _, state = step({}, session(95, reset), NOW)
    _, state = step(state, session(80, reset), NOW + timedelta(minutes=20))
    assert state["claude:five_hour"].last_util == 80


def test_scenario_g_faulty_zero_then_real_reset():
    """Risposta difettosa (0% con un reset nuovo) prima del reset, poi di nuovo 95%: niente avviso falso,
    poi l'avviso arriva al reset vero."""
    old_reset = NOW + timedelta(hours=2)
    _, state = step({}, session(95, old_reset), NOW)
    alerts, state = step(state, session(0, NOW + timedelta(hours=7)), NOW + timedelta(minutes=15))
    assert alerts == []
    alerts, state = step(state, session(95, old_reset), NOW + timedelta(minutes=30))
    assert alerts == []
    alerts, state = step(state, session(1, old_reset + timedelta(hours=5)), old_reset + timedelta(minutes=2))
    assert [a.key for a in alerts] == ["claude:five_hour:reset"]
    alerts, _ = step(state, session(3, old_reset + timedelta(hours=5)), old_reset + timedelta(minutes=20))
    assert alerts == []


def test_same_window_zeroed_after_reset_time():
    """Il servizio azzera il consumo prima di aggiornare l'ora di reset: vale come reset, una volta sola."""
    reset = NOW + timedelta(hours=1)
    _, state = step({}, session(95, reset), NOW)
    # prima dell'ora di reset un calo nella stessa finestra non conta
    alerts, state = step(state, session(40, reset), NOW + timedelta(minutes=30))
    assert alerts == []
    _, state = step({}, session(95, reset), NOW)
    alerts, state = step(state, session(3, reset), reset + timedelta(minutes=1))
    assert [a.key for a in alerts] == ["claude:five_hour:reset"]
    # poi arriva la nuova ora di reset: nessun secondo avviso
    alerts, _ = step(state, session(4, reset + timedelta(hours=5)), reset + timedelta(minutes=16))
    assert alerts == []


def test_no_alert_long_after_reset():
    """PC spento o servizio disattivato per più di 12 ore dopo il reset: nessun avviso."""
    reset = NOW + timedelta(hours=1)
    _, state = step({}, session(95, reset), NOW)
    alerts, _ = step(state, session(2, reset + timedelta(hours=15)), reset + timedelta(hours=13))
    assert alerts == []
    alerts, _ = step(state, session(2, reset + timedelta(hours=15)), reset + timedelta(hours=11))
    assert len(alerts) == 1


def test_claude_null_reset_and_zero_after_reset():
    """Dopo il reset Claude può rispondere 0% senza ora di reset: avviso, senza «Prossimo reset»."""
    reset = NOW + timedelta(hours=1)
    _, state = step({}, session(95, reset), NOW)
    alerts, state = step(state, session(0, None), reset + timedelta(minutes=3))
    assert len(alerts) == 1
    assert alerts[0].text == "Il limite si è azzerato (utilizzo: 0%, prima 95%)."
    alerts, _ = step(state, session(0, None), reset + timedelta(minutes=18))
    assert alerts == []


def test_old_state_without_reset_alerted(tmp_path, monkeypatch):
    """Stato salvato da una versione precedente (senza reset_alerted): l'avviso funziona."""
    import json
    monkeypatch.setenv("APPDATA", str(tmp_path))
    reset = NOW + timedelta(hours=1)
    (tmp_path / "UsageAI").mkdir()
    (tmp_path / "UsageAI" / "state.json").write_text(json.dumps({"windows": {"claude:five_hour": {
        "resets_at": reset.isoformat(), "notified": [80], "pace_notified": False,
        "day": "2026-11-27", "day_start": 60.0, "day_notified": False, "last_util": 95.0}}}), encoding="utf-8")
    state = storage.load_state()[0]
    assert state["claude:five_hour"].reset_alerted is None
    alerts, _ = step(state, session(2, reset + timedelta(hours=5)), reset + timedelta(minutes=2))
    assert len(alerts) == 1


def test_rounding_half_up():
    assert [round_half_up(x) for x in (0.5, 1.5, 2.5, 94.5, 2.49)] == [1, 2, 3, 95, 2]
    _, state = step({}, session(94.5, NOW + timedelta(hours=1)), NOW)
    alerts, _ = step(state, session(2.5, NOW + timedelta(hours=6)), NOW + timedelta(hours=1, minutes=5))
    assert alerts[0].text.startswith("Il limite si è azzerato (utilizzo: 3%, prima 95%).")


def test_reset_alert_is_off_by_default():
    assert Settings().reset_alerts_enabled is False


# ---- mod. 57: prossimo controllo all'ora del reset ----

def test_next_reset_check_picks_nearest_almost_full_window():
    ws = [session(85, NOW + timedelta(hours=3)), week(50, NOW + timedelta(days=2))]
    assert next_reset_check(ws, NOW) == NOW + timedelta(hours=3, minutes=1)


def test_next_reset_check_none_below_80():
    assert next_reset_check([session(30, NOW + timedelta(hours=3))], NOW) is None


def test_next_reset_check_retries_just_after_reset():
    assert next_reset_check([session(85, NOW - timedelta(minutes=5))], NOW) == NOW + timedelta(minutes=2)


def test_next_reset_check_gives_up_after_10_minutes():
    assert next_reset_check([session(85, NOW - timedelta(minutes=20))], NOW) is None


def test_next_reset_check_ignores_info_rows():
    info = Window("codex", "codex:credits", "Crediti", 95, NOW + timedelta(hours=1), None, note="12 crediti")
    assert next_reset_check([info], NOW) is None
    assert next_reset_check([info, session(90, NOW + timedelta(hours=2))], NOW) == NOW + timedelta(hours=2, minutes=1)


# ---- impostazioni e app ----

def test_reset_toggle_is_saved(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = Settings(reset_alerts_enabled=True, forecast_enabled=False)
    storage.save_settings(s)
    s2 = storage.load_settings()
    assert s2.reset_alerts_enabled is True and s2.forecast_enabled is False
    assert s2 == s


def test_loop_wakes_up_after_reset(tmp_path, monkeypatch):
    from usageai import app as app_mod
    monkeypatch.setenv("APPDATA", str(tmp_path))
    class Claude:
        id, name = "claude", "Claude"

    a = app_mod.UsageApp(providers=[Claude()], http=object(), tray=None)
    a.settings = Settings(interval_min=15, reset_alerts_enabled=True)
    now = datetime.now(timezone.utc)
    a.windows["claude"] = [session(90, now + timedelta(minutes=3))]
    assert 30 <= a.next_wait() <= 4 * 60 + 5          # circa 3 min + 1 min, non 15 min
    a.settings.reset_alerts_enabled = False
    assert a.next_wait() == 15 * 60
    a.settings.reset_alerts_enabled = True
    a.windows["claude"] = [session(90, now - timedelta(minutes=5))]   # reset passato da 5 min, dato vecchio
    assert a.next_wait() == pytest.approx(120, abs=5)
    a.windows["claude"] = [session(90, now - timedelta(seconds=45))]  # allarme fra 15 s: minimo 30 s
    assert a.next_wait() == 30
    a.settings.notifications_enabled = False                            # notifiche spente: intervallo normale
    assert a.next_wait() == 15 * 60


def test_credential_change_forgets_last_util_only(tmp_path, monkeypatch):
    from usageai import app as app_mod
    monkeypatch.setenv("APPDATA", str(tmp_path))
    a = app_mod.UsageApp(providers=[], http=object(), tray=None)
    a.state = {"claude:five_hour": WindowState(notified=[80], last_util=95), "codex:week": WindowState(last_util=10)}
    a.windows["claude"] = [session(95, NOW)]
    a.forget_provider("claude")
    assert "claude" not in a.windows
    assert a.state["claude:five_hour"].notified == [80] and a.state["claude:five_hour"].last_util is None
    saved = storage.load_state()[0]
    assert saved["claude:five_hour"].notified == [80] and saved["codex:week"].last_util == 10


def test_same_account_login_again_in_app(tmp_path, monkeypatch):
    """Windows: stessa chiave reincollata → nessun avviso ripetuto al controllo dopo."""
    from usageai import app as app_mod
    from usageai.providers import Provider
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")

    class Claude(Provider):
        id, name = "claude", "Claude"

        def auto_credential(self):
            return None

        def fetch(self, credential, http, cache):
            now = datetime.now(timezone.utc)
            return [session(95, now + timedelta(hours=1)), week(90, now + timedelta(days=1))]

    tray_notes = []

    class Tray:
        def notify(self, text, title):
            tray_notes.append(title)

    a = app_mod.UsageApp(providers=[Claude()], http=object(), tray=Tray())
    a.settings = Settings(reset_alerts_enabled=True)
    assert a.check_once()
    a.forget_provider("claude")
    assert a.check_once() == []


def test_check_lock_is_reentrant_for_credential_change(tmp_path, monkeypatch):
    from usageai import app as app_mod
    monkeypatch.setenv("APPDATA", str(tmp_path))
    a = app_mod.UsageApp(providers=[], http=object(), tray=None)
    import threading

    def come_on_save():
        with a._check_lock:
            a.forget_provider("claude")   # dentro on_save il lock è già preso: non deve bloccarsi
    t = threading.Thread(target=come_on_save, daemon=True)   # rev. 6 (Q-T2): con un tempo massimo
    t.start()
    t.join(5)
    assert not t.is_alive()


def test_settings_window_keeps_fields_it_does_not_show(monkeypatch):
    """Salvare le Impostazioni non deve azzerare forecast_enabled (gestito da un'altra modifica)."""
    tk = pytest.importorskip("tkinter")
    from usageai import settings_ui
    from usageai.providers import PROVIDERS

    found = {}
    real_button = settings_ui.ttk.Button

    def spy_button(*args, **kwargs):
        if kwargs.get("text") == "Salva":
            found["save"] = kwargs["command"]
        return real_button(*args, **kwargs)

    real_tk = settings_ui.tk.Tk

    class AutoSaveTk(real_tk):
        def mainloop(self, n=0):
            self.after(100, found["save"])
            super().mainloop(n)

    monkeypatch.setattr(settings_ui.ttk, "Button", spy_button)
    monkeypatch.setattr(settings_ui.tk, "Tk", AutoSaveTk)
    saved = []
    start = Settings(forecast_enabled=False, reset_alerts_enabled=True)
    try:
        settings_ui.open_settings(start, PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=lambda s, c, a: saved.append(s), _autoclose_ms=5000)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    assert len(saved) == 1
    assert saved[0].forecast_enabled is False
    assert saved[0].reset_alerts_enabled is True
