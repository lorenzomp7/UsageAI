"""Avviso di reset avvenuto (mod. 4) e controllo all'ora del reset (mod. 57).

Stessi casi di android/app/src/test/.../AvvisiResetTest.kt.
"""
from datetime import datetime, timedelta, timezone

import pytest

from usageai import storage
from usageai.core import Settings, Window, evaluate, next_reset_check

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
    assert a.text.startswith("Il limite si è azzerato: ora sei al 2% (prima 95%).")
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
