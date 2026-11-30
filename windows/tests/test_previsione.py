"""Mod. 1 (previsione di esaurimento), 56 (previsione di Claude) e 6 (finestra più critica).

Stessi casi di android/app/src/test/.../PrevisioneTest.kt.
"""
from dataclasses import replace
from datetime import datetime, timedelta, timezone

from usageai.core import Settings, Window, evaluate
from usageai.critical import critical_first, critical_reason, most_critical
from usageai.forecast import OWN, SERVICE, forecast, forecast_alert, forecast_short, forecast_text
from usageai.providers import claude
from usageai.storage import load_state, save_state

UTC = timezone.utc
NOW = datetime(2026, 11, 27, 12, 0, tzinfo=UTC)   # venerdì
WEEK, FIVE = timedelta(days=7), timedelta(hours=5)


def week(util, reset, provider="claude", key=None):
    return Window(provider, key or f"{provider}:seven_day", "Settimana", util, reset, WEEK)


def session(util, reset, provider="claude"):
    return Window(provider, f"{provider}:five_hour", "Sessione 5 ore", util, reset, FIVE)


# ---------- previsione (mod. 1) ----------

def test_week_runs_out_before_reset():
    w = week(30.0, NOW + timedelta(days=5))
    f = forecast(w, NOW)
    assert f.at_reset == 105 and f.runs_out_at == datetime(2026, 12, 2, 4, 0, tzinfo=UTC)
    assert not f.exhausted and f.source == OWN
    assert forecast_text(w, NOW, UTC) == "Al ritmo attuale finisci mer verso le 04:00, prima del reset di mer 12:00"
    assert forecast_short(w, NOW, UTC) == "Finisci mer 04:00, prima del reset"


def test_week_arrives_at_reset():
    w = week(10.0, NOW + timedelta(days=4))
    f = forecast(w, NOW)
    assert f.runs_out_at is None and round(f.at_reset) == 23
    assert forecast_text(w, NOW, UTC) == "Al ritmo attuale arrivi al reset di mar 12:00 con circa il 23%: nessun problema"
    assert forecast_short(w, NOW, UTC) == "Arrivi al reset con circa il 23%"


def test_no_forecast_at_the_start():
    # passate 12 ore: meno del 10% della settimana (16,8 ore)
    assert forecast(week(5.0, NOW + timedelta(days=6, hours=12)), NOW) is None
    assert forecast_text(week(5.0, NOW + timedelta(days=6, hours=12)), NOW, UTC) is None
    # sessione: niente previsione nei primi 15 minuti
    assert forecast(session(30.0, NOW + timedelta(hours=4, minutes=50)), NOW) is None
    assert forecast(session(30.0, NOW + timedelta(hours=4, minutes=40)), NOW) is not None


def test_no_forecast_without_reset_or_for_info_rows():
    assert forecast(week(50.0, None), NOW) is None
    assert forecast(week(50.0, NOW - timedelta(minutes=1)), NOW) is None
    info = Window("claude", "claude:resets", "Reset dei limiti disponibili", 0.0, None, None, note="2")
    assert forecast(info, NOW) is None


def test_exhausted():
    w = week(100.0, NOW + timedelta(days=2))
    f = forecast(w, NOW)
    assert f.exhausted and f.runs_out_at == NOW
    assert forecast_text(w, NOW, UTC) == "Esaurita: torna disponibile al reset di dom 12:00"
    assert forecast_short(w, NOW, UTC) == "Esaurita"
    assert forecast_alert(w, NOW, UTC) is None


# ---------- avviso «finisci prima del reset» ----------

def test_forecast_alert_once_per_window():
    s = Settings(thresholds_long=[], pace_enabled=False)
    w = week(30.0, NOW + timedelta(days=5))
    alerts, state = evaluate([w], s, {}, NOW, UTC)
    a = [x for x in alerts if x.key.endswith(":forecast")]
    assert len(a) == 1 and a[0].key == "claude:seven_day:forecast"
    assert a[0].title == "Claude · Settimana: finisci prima del reset"
    assert a[0].text == ("Al ritmo attuale finisci mer verso le 04:00, prima del reset di mer 12:00. "
                         "Ora sei al 30%.")
    assert state["claude:seven_day"].forecast_notified
    # stesso stato: nessun nuovo avviso
    again, state2 = evaluate([w], s, state, NOW, UTC)
    assert not [x for x in again if x.key.endswith(":forecast")]
    # finestra nuova: l'avviso torna
    new = week(30.0, NOW + timedelta(days=5, hours=1))
    fresh, _ = evaluate([new], s, state2, NOW, UTC)
    assert [x.key for x in fresh if x.key.endswith(":forecast")] == ["claude:seven_day:forecast"]


def test_forecast_alert_when_not_needed():
    s = Settings(thresholds_long=[], pace_enabled=False)

    def fc(windows, settings=s):
        return [x for x in evaluate(windows, settings, {}, NOW, UTC)[0] if x.key.endswith(":forecast")]

    assert fc([week(10.0, NOW + timedelta(days=4))]) == []                  # arrivi al reset
    low = week(15.0, NOW + timedelta(days=6))                               # finisce prima, ma al 15%
    assert forecast(low, NOW).runs_out_at is not None and fc([low]) == []
    assert fc([week(30.0, NOW + timedelta(days=5))], replace(s, forecast_enabled=False)) == []
    short = session(30.0, NOW + timedelta(hours=4))                         # sessione che finisce prima
    assert forecast(short, NOW).runs_out_at is not None and fc([short]) == []


def test_forecast_notified_is_saved(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = Settings(thresholds_long=[], pace_enabled=False)
    _, state = evaluate([week(30.0, NOW + timedelta(days=5))], s, {}, NOW, UTC)
    save_state(state, {})
    loaded, _ = load_state()
    assert loaded["claude:seven_day"].forecast_notified is True


# ---------- finestra più critica (mod. 6) ----------

def test_critical_first():
    week_runs_out = week(60.0, NOW + timedelta(days=4))
    session_calm = session(70.0, NOW + timedelta(minutes=30))
    assert critical_first([session_calm, week_runs_out], NOW) == [week_runs_out, session_calm]
    assert critical_reason(week_runs_out, NOW) == "finisce prima del reset"
    assert critical_reason(session_calm, NOW) is None

    codex_out = week(100.0, NOW + timedelta(days=3), provider="codex")
    assert critical_first([session_calm, week_runs_out, codex_out], NOW)[0] == codex_out
    assert critical_reason(codex_out, NOW) == "esaurita"

    sooner = week(90.0, NOW + timedelta(days=4), provider="codex")          # finisce ben prima della claude al 60%
    assert critical_first([week_runs_out, sooner], NOW) == [sooner, week_runs_out]

    a = week(50.0, None, provider="codex")
    b = week(50.0, None, provider="claude")
    assert critical_first([a, b], NOW) == [b, a]
    assert most_critical([], NOW) is None


def test_critical_skips_info_rows():
    info = Window("claude", "claude:resets", "Reset dei limiti disponibili", 0.0, None, None, note="2")
    w = week(10.0, None)
    assert critical_first([info, w], NOW) == [w]


# ---------- previsione di Claude (mod. 56) ----------

NOW56 = datetime(2026, 9, 9, 12, 0, tzinfo=UTC)   # mercoledì


def test_claude_pace_percent():
    ws = claude.parse({"seven_day": {"utilization": 40.0, "resets_at": "2026-09-14T00:00:00Z",
                                     "pace": {"projected_utilization": 92}}}, NOW56)
    assert [w.key for w in ws] == ["claude:seven_day"]               # nessuna riga «:pace»
    w = ws[0]
    assert w.vendor_at_reset == 92
    assert forecast(w, NOW56).source == SERVICE
    assert forecast_text(w, NOW56, UTC) == ("Previsione di Claude: al ritmo attuale arrivi al reset di lun 00:00 "
                                            "con circa il 92%: nessun problema")


def test_claude_pace_time():
    data = {"five_hour": {"utilization": 30.0, "resets_at": "2026-09-09T17:00:00Z",
                          "pace": {"runs_out_at": "2026-09-09T15:00:00Z"}}}
    w = claude.parse(data, NOW56)[0]
    assert forecast_text(w, NOW56, UTC) == ("Previsione di Claude: al ritmo attuale finisci mer verso le 15:00, "
                                            "prima del reset di mer 17:00")
    # senza «pace» torna il calcolo dell'app: alle 12:00 la sessione è appena iniziata (nessuna previsione),
    # un'ora dopo la previsione è la propria
    del data["five_hour"]["pace"]
    own = claude.parse(data, NOW56)[0]
    assert (own.vendor_at_reset, own.vendor_runs_out_at, own.vendor_text) == (None, None, None)
    assert forecast(own, NOW56) is None
    assert forecast(own, NOW56 + timedelta(hours=1)).source == OWN


def test_claude_pace_text_and_odd_shapes():
    w = claude.parse({"seven_day": {"utilization": 40.0, "resets_at": "2026-09-14T00:00:00Z",
                                    "pace": {"message": "Al ritmo attuale ci arrivi"}}}, NOW56)[0]
    assert forecast_text(w, NOW56, UTC) == "Previsione di Claude: Al ritmo attuale ci arrivi"
    for odd in ({"strange": [1, 2]}, "on_track", 7, None, {"projected_utilization": True}):
        w = claude.parse({"seven_day": {"utilization": 40.0, "pace": odd}}, NOW56)[0]
        assert (w.vendor_at_reset, w.vendor_runs_out_at, w.vendor_text) == (None, None, None), odd


def test_service_forecast_runs_out_from_percent():
    # il servizio dice 120% al reset: finisce prima, con l'ora ricavata dalla sua percentuale
    w = replace(week(40.0, NOW + timedelta(days=4)), vendor_at_reset=120.0)
    f = forecast(w, NOW)
    assert f.source == SERVICE and f.at_reset == 120
    assert f.runs_out_at == NOW + timedelta(days=3)                   # 60 punti su 80 dei 4 giorni restanti
    # ora di esaurimento dopo il reset: nessuna percentuale
    w = replace(week(40.0, NOW + timedelta(days=4)), vendor_runs_out_at=NOW + timedelta(days=5))
    assert forecast_text(w, NOW, UTC) == "Previsione di Claude: al ritmo attuale arrivi al reset di mar 12:00: nessun problema"
    assert forecast_short(w, NOW, UTC) == "Arrivi al reset"
