"""Difetti d'integrazione trovati dal QA dopo l'unione dei 4 branch (previsione, avvisi di reset, widget,
barra di stato di Claude Code)."""
import threading
import time
from dataclasses import replace
from datetime import datetime, timedelta, timezone

import pytest

from usageai import statusline, storage
from usageai.core import Settings, Window, evaluate
from usageai.critical import critical_reason
from usageai.forecast import RECENT, forecast, forecast_text

NOW = datetime(2026, 11, 27, 12, 0, tzinfo=timezone.utc)
H5 = timedelta(hours=5)
WEEK = timedelta(days=7)


def session(util, resets_at, **kw):
    return Window("claude", "claude:five_hour", "Sessione 5 ore", util, resets_at, H5, **kw)


def week(util, resets_at, **kw):
    return Window("claude", "claude:seven_day", "Settimana", util, resets_at, WEEK, **kw)


def only(**kw):
    base = dict(short_enabled=False, thresholds_short=[], long_enabled=False, thresholds_long=[],
                pace_enabled=False, daily_enabled=False, forecast_enabled=False, reset_alerts_enabled=False,
                unused_alerts_enabled=False)
    base.update(kw)
    return Settings(**base)


def rec(ts, five=None, seven=None):
    r = {"ts": ts.isoformat()}
    if five:
        r["five_hour"] = {"used_percentage": five[0], "resets_at": five[1].timestamp()}
    if seven:
        r["seven_day"] = {"used_percentage": seven[0], "resets_at": seven[1].timestamp()}
    return r


# ---------- 1. barra di stato e previsione di Claude (mod. 9 + mod. 56) ----------

def test_merge_same_window_higher_bar_drops_vendor_forecast():
    """Stessa finestra, % più alta dalla barra: la previsione di Claude era per la % del sessionKey e si toglie."""
    r = NOW + timedelta(days=3)
    sess = [week(40, r, vendor_at_reset=60.0, vendor_runs_out_at=None, vendor_text="ok")]
    w = statusline.merge(sess, rec(NOW, seven=(75, r)), NOW - timedelta(minutes=4), NOW)[0]
    assert w.utilization == 75
    assert (w.vendor_at_reset, w.vendor_runs_out_at, w.vendor_text) == (None, None, None)
    txt = forecast_text(w, NOW, tz=timezone.utc)
    assert "Previsione di Claude" not in txt and "circa il 60%" not in txt, txt


def test_merge_same_window_sessionkey_higher_keeps_vendor_forecast():
    """Stessa finestra con la % del sessionKey (uguale o più alta): la previsione di Claude resta."""
    r = NOW + timedelta(days=3)
    for bar in (40, 30):
        sess = [week(40, r, vendor_at_reset=60.0, vendor_text="ok")]
        w = statusline.merge(sess, rec(NOW, seven=(bar, r)), NOW - timedelta(minutes=4), NOW)[0]
        assert (w.utilization, w.vendor_at_reset, w.vendor_text) == (40, 60.0, "ok"), bar


def test_merge_new_window_from_bar_drops_vendor_forecast():
    """Barra più recente con un reset diverso (finestra nuova): niente «finisce prima del reset» della vecchia."""
    old_reset = NOW - timedelta(minutes=1)
    new_reset = NOW + H5 - timedelta(minutes=1)
    sess = [session(97, old_reset, vendor_runs_out_at=NOW + timedelta(minutes=50), vendor_text="x")]
    w = statusline.merge(sess, rec(NOW, five=(3, new_reset)), NOW - timedelta(minutes=4), NOW)[0]
    assert (w.utilization, w.resets_at) == (3, new_reset)
    assert (w.vendor_at_reset, w.vendor_runs_out_at, w.vendor_text) == (None, None, None)
    f = forecast(w, NOW)
    assert f is None or f.runs_out_at is None
    assert critical_reason(w, NOW) is None


# ---------- 2. cambio di credenziale e apply_live (mod. 9 + mod. 4) ----------

class FrozenDT(datetime):
    current = NOW

    @classmethod
    def now(cls, tz=None):
        return cls.current if tz is None else cls.current.astimezone(tz)


@pytest.fixture
def app_env(tmp_path, monkeypatch):
    from usageai import app as app_mod
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(app_mod, "datetime", FrozenDT)
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")
    return app_mod


def make_app(app_mod, behaviour):
    from usageai.providers import Provider

    class Claude(Provider):
        id, name = "claude", "Claude"

        def auto_credential(self):
            return None

        def fetch(self, credential, http, cache):
            return behaviour["claude"]

    a = app_mod.UsageApp(providers=[Claude()], http=object(), tray=None)
    a.settings = Settings(reset_alerts_enabled=True)
    a.refreshed = 0

    def refresh():
        a.refreshed += 1
    a.refresh_tray = refresh
    return a


def test_apply_live_after_credential_change_does_not_bring_back_old_account(app_env):
    """forget_provider("claude") dimentica anche i dati del sessionKey vecchio: un record della barra che arriva
    subito dopo mostra solo la barra, non le finestre del vecchio account."""
    reset = NOW + timedelta(hours=2)
    a = make_app(app_env, {"claude": [session(70, reset)]})
    FrozenDT.current = NOW
    a.check_once()
    assert a.claude_session_windows is not None
    a.forget_provider("claude")
    assert "claude" not in a.windows
    assert a.claude_session_windows is None and a.claude_session_time is None and not a.claude_session_ok
    t = NOW + timedelta(minutes=1)
    statusline.append_record(storage.data_dir(), rec(t, seven=(10, NOW + timedelta(days=3))))
    statusline.apply_live(a, t)
    assert sorted(w.utilization for w in a.windows["claude"] if not w.is_info) == [10]
    assert any(w.key == "claude:statusline" for w in a.windows["claude"])   # solo la barra, con la nota
    assert a.refreshed == 1


def test_apply_live_waits_for_the_check_lock(app_env):
    """apply_live prende il lock dei controlli: con un controllo o un cambio di credenziale in corso aspetta."""
    a = make_app(app_env, {"claude": []})
    statusline.append_record(storage.data_dir(), rec(NOW, five=(20, NOW + H5)))
    done = threading.Event()
    with a._check_lock:
        t = threading.Thread(target=lambda: (statusline.apply_live(a, NOW), done.set()))
        t.start()
        time.sleep(0.2)
        assert not done.is_set() and "claude" not in a.windows
    t.join(5)
    assert done.is_set() and [w.utilization for w in a.windows["claude"] if not w.is_info] == [20]


# ---------- 3. risposta difettosa allo 0% prima del reset (mod. 1/54 + mod. 4) ----------

@pytest.mark.parametrize("reset_on", [False, True])
def test_faulty_zero_does_not_rearm_pace(reset_on):
    """Stessa settimana: 60% (previsione data), 0% difettoso, poi 61%: nessun secondo avviso di ritmo."""
    s = only(forecast_enabled=True, pace_enabled=True, reset_alerts_enabled=reset_on)
    r = NOW + timedelta(days=4)
    alerts, st = evaluate([week(60, r)], s, {}, NOW, tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day:forecast"]
    before = st["claude:seven_day"]
    t1 = NOW + timedelta(minutes=15)
    alerts, st = evaluate([week(0, r)], s, st, t1, tz=timezone.utc)
    assert alerts == []
    # stato invariato (ritmo, previsione, campioni, ultimo consumo); si ricorda solo da quando dura il calo
    assert st["claude:seven_day"] == replace(before, drop_since=t1.isoformat())
    alerts, st = evaluate([week(61, r)], s, st, NOW + timedelta(minutes=30), tz=timezone.utc)
    assert alerts == []
    ws = st["claude:seven_day"]
    assert ws.pace_notified and ws.forecast_notified and ws.last_util == 61 and ws.drop_since is None


def test_faulty_zero_does_not_restart_today_quota():
    """La lettura difettosa non abbassa la base di oggi: al controllo dopo nessun «superata la quota di oggi»."""
    s = only(daily_enabled=True)
    r = NOW + timedelta(days=4)
    alerts, st = evaluate([week(50, r)], s, {}, NOW, tz=timezone.utc)
    assert alerts == [] and st["claude:seven_day"].day_start == 50
    alerts, st = evaluate([week(0, r)], s, st, NOW + timedelta(minutes=15), tz=timezone.utc)
    assert alerts == [] and st["claude:seven_day"].day_start == 50
    alerts, st = evaluate([week(52, r)], s, st, NOW + timedelta(minutes=30), tz=timezone.utc)
    assert alerts == [] and st["claude:seven_day"].day_start == 50


def test_small_drop_and_new_window_still_update_state():
    """Un calo piccolo (meno di 30 punti) o una finestra nuova non sono letture difettose: lo stato si aggiorna."""
    s = only(pace_enabled=True)
    r = NOW + timedelta(days=4)
    _, st = evaluate([week(60, r)], s, {}, NOW, tz=timezone.utc)
    _, st = evaluate([week(40, r)], s, st, NOW + timedelta(minutes=15), tz=timezone.utc)
    assert st["claude:seven_day"].last_util == 40
    _, st = evaluate([week(0, r + WEEK)], s, st, NOW + timedelta(minutes=30), tz=timezone.utc)
    assert st["claude:seven_day"].last_util == 0 and not st["claude:seven_day"].pace_notified


def test_faulty_zero_for_15_minutes_keeps_state():
    """0% difettoso per 15 minuti (due letture): stato fermo, poi la lettura vera azzera drop_since."""
    s = only(pace_enabled=True, daily_enabled=True, reset_alerts_enabled=True, unused_alerts_enabled=True)
    r = NOW + timedelta(days=4)
    _, st = evaluate([week(60, r)], s, {}, NOW, tz=timezone.utc)
    before = st["claude:seven_day"]
    t1, t2 = NOW + timedelta(minutes=5), NOW + timedelta(minutes=20)
    for t in (t1, t2):
        alerts, st = evaluate([week(0, r)], s, st, t, tz=timezone.utc)
        assert alerts == []
        assert st["claude:seven_day"] == replace(before, drop_since=t1.isoformat())
    alerts, st = evaluate([week(60, r)], s, st, NOW + timedelta(minutes=25), tz=timezone.utc)
    assert alerts == [] and st["claude:seven_day"].drop_since is None and st["claude:seven_day"].pace_notified


def test_real_drop_longer_than_60_minutes_is_accepted():
    """Cambio di piano a metà periodo (es. Copilot 270/300 → 270/1500, stesso reset): dopo 60 minuti di calo
    lo stato si aggiorna e gli avvisi ripartono (ritmo riarmato, quota non usata)."""
    s = only(pace_enabled=True, unused_alerts_enabled=True)
    r = NOW + timedelta(hours=10)                       # settimana quasi finita: quota non usata possibile
    _, st = evaluate([week(90, r)], s, {}, NOW, tz=timezone.utc)
    st["claude:seven_day"] = replace(st["claude:seven_day"], pace_notified=True)   # ritmo avvisato prima
    t1 = NOW + timedelta(minutes=15)
    for t in (t1, t1 + timedelta(minutes=30), t1 + timedelta(minutes=59)):
        alerts, st = evaluate([week(18, r)], s, st, t, tz=timezone.utc)
        assert alerts == [] and st["claude:seven_day"].last_util == 90
    alerts, st = evaluate([week(18, r)], s, st, t1 + timedelta(minutes=60), tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day:unused"]
    ws = st["claude:seven_day"]
    assert ws.last_util == 18 and ws.drop_since is None and not ws.pace_notified and ws.unused_notified


def test_real_drop_rearms_pace_alert():
    s = only(pace_enabled=True)
    r = NOW + timedelta(days=4)                          # 3 giorni passati su 7: ideale circa 43%
    alerts, st = evaluate([week(80, r)], s, {}, NOW, tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day:pace"]
    for m in (10, 40, 75):                               # 65 minuti di calo vero
        alerts, st = evaluate([week(20, r)], s, st, NOW + timedelta(minutes=m), tz=timezone.utc)
        assert alerts == []
    assert st["claude:seven_day"].last_util == 20 and not st["claude:seven_day"].pace_notified
    alerts, _ = evaluate([week(70, r)], s, st, NOW + timedelta(minutes=90), tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day:pace"]


def test_drop_in_last_hour_before_reset_keeps_reset_alert():
    """Il servizio azzera il consumo prima di aggiornare l'ora: nell'ultima ora prima del reset il calo non si
    accetta, anche se dura più di 60 minuti; dopo il reset arriva «di nuovo disponibile» come prima."""
    s = only(reset_alerts_enabled=True)
    r = NOW + H5 - timedelta(hours=4)                    # reset alle 13:00
    _, st = evaluate([session(95, r)], s, {}, r - timedelta(hours=2), tz=timezone.utc)
    t1 = r - timedelta(minutes=90)
    for t in (t1, r - timedelta(minutes=40), r - timedelta(minutes=20)):   # alle 12:40: 70 minuti di calo
        alerts, st = evaluate([session(2, r)], s, st, t, tz=timezone.utc)
        assert alerts == [] and st["claude:five_hour"].last_util == 95
    alerts, st = evaluate([session(3, r)], s, st, r + timedelta(minutes=2), tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:five_hour:reset"]
    assert st["claude:five_hour"].drop_since is None


def test_drop_since_survives_save_and_load(tmp_path, monkeypatch):
    from usageai.core import WindowState
    monkeypatch.setenv("APPDATA", str(tmp_path))
    st = {"claude:seven_day": WindowState(resets_at=NOW.isoformat(), last_util=60.0, drop_since=NOW.isoformat()),
          "claude:five_hour": WindowState(last_util=10.0)}
    storage.save_state(st, {})
    back = storage.load_state()[0]
    assert back["claude:seven_day"].drop_since == NOW.isoformat() and back["claude:five_hour"].drop_since is None


# ---------- 4. quota non usata solo se la finestra non finisce prima del reset (mod. 5 + mod. 1) ----------

def test_unused_not_sent_when_vendor_forecast_runs_out_before_reset():
    s = only(unused_alerts_enabled=True)
    reset = NOW + timedelta(hours=10)
    out = week(35, reset, vendor_runs_out_at=NOW + timedelta(hours=5))   # Claude: finisci fra 5 ore
    alerts, st = evaluate([out], s, {}, NOW, tz=timezone.utc)
    assert alerts == [] and not st["claude:seven_day"].unused_notified
    # previsione di Claude «arrivi al reset con il 50%»: l'avviso arriva
    calm = week(35, reset, vendor_at_reset=50.0)
    alerts, _ = evaluate([calm], s, {}, NOW, tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day:unused"]


def test_unused_not_sent_when_own_forecast_runs_out_before_reset():
    """Sessione al 45% a 50 minuti dal reset, ma al ritmo degli ultimi 25 minuti finisce prima: niente avviso."""
    s = only(unused_alerts_enabled=True)
    reset = NOW + timedelta(minutes=50)
    t0 = NOW - timedelta(minutes=25)
    alerts, st = evaluate([session(5, reset)], s, {}, t0, tz=timezone.utc)   # 75 minuti dal reset: troppo presto
    assert alerts == []
    from usageai.history import add_sample, enrich
    ws = st["claude:five_hour"]
    ws = replace(ws, samples=add_sample(ws.samples, NOW, 45, False))   # come fa evaluate
    f = forecast(enrich(session(45, reset), ws, 7, NOW, timezone.utc), NOW)
    assert f is not None and f.basis == RECENT and f.runs_out_at is not None and f.runs_out_at < reset
    alerts, st = evaluate([session(45, reset)], s, st, NOW, tz=timezone.utc)
    assert alerts == [] and not st["claude:five_hour"].unused_notified
    # stesso punto senza storico (ritmo medio: circa il 54% al reset): l'avviso arriva
    alerts, _ = evaluate([session(45, reset)], s, {}, NOW, tz=timezone.utc)
    assert [a.key for a in alerts] == ["claude:five_hour:unused"]
