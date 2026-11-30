"""Mod. 1 (previsione di esaurimento), 56 (previsione di Claude) e 6 (finestra più critica).

Stessi casi di android/app/src/test/.../PrevisioneTest.kt.
"""
import json
import math
import os
from dataclasses import replace
from datetime import datetime, timedelta, timezone

import pytest

from usageai.core import Settings, Window, WindowState, evaluate
from usageai.critical import critical_first, critical_reason, most_critical
from usageai.forecast import (
    OWN, SERVICE, forecast, forecast_alert, forecast_short, forecast_text, pct_al, pct_articolo, round_pct,
)
from usageai.providers import claude
from usageai.storage import data_dir, load_state, save_state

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
    assert forecast_short(w, NOW, UTC) == "Esaurita fino a dom 12:00"
    assert forecast_alert(w, NOW, UTC) is None


# ---------- avviso «finisci prima del reset» ----------

def test_forecast_alert_once_per_window():
    s = Settings(thresholds_long=[], pace_enabled=False)
    w = week(40.0, NOW + timedelta(days=5))                                 # 140% al reset
    alerts, state = evaluate([w], s, {}, NOW, UTC)
    a = [x for x in alerts if x.key.endswith(":forecast")]
    assert len(a) == 1 and a[0].key == "claude:seven_day:forecast"
    assert a[0].title == "Claude · Settimana: finisci prima del reset"
    assert a[0].text == ("Al ritmo attuale finisci lun verso le 12:00, prima del reset di mer 12:00. "
                         "Ora sei al 40%.")
    assert state["claude:seven_day"].forecast_notified
    # stesso stato: nessun nuovo avviso
    again, state2 = evaluate([w], s, state, NOW, UTC)
    assert not [x for x in again if x.key.endswith(":forecast")]
    # finestra nuova: l'avviso torna
    new = week(40.0, NOW + timedelta(days=5, hours=1))
    fresh, _ = evaluate([new], s, state2, NOW, UTC)
    assert [x.key for x in fresh if x.key.endswith(":forecast")] == ["claude:seven_day:forecast"]


def test_forecast_alert_when_not_needed():
    s = Settings(thresholds_long=[], pace_enabled=False)

    def fc(windows, settings=s):
        return [x for x in evaluate(windows, settings, {}, NOW, UTC)[0] if x.key.endswith(":forecast")]

    assert fc([week(10.0, NOW + timedelta(days=4))]) == []                  # arrivi al reset
    low = week(15.0, NOW + timedelta(days=6))                               # finisce prima, ma al 15%
    assert forecast(low, NOW).runs_out_at is not None and fc([low]) == []
    near = week(30.0, NOW + timedelta(days=5))                              # 105%: finisce prima, ma entro il margine
    assert forecast(near, NOW).runs_out_at is not None and fc([near]) == []
    assert fc([week(40.0, NOW + timedelta(days=5))], replace(s, forecast_enabled=False)) == []
    short = session(30.0, NOW + timedelta(hours=4))                         # sessione che finisce prima
    assert forecast(short, NOW).runs_out_at is not None and fc([short]) == []


def test_forecast_notified_is_saved(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = Settings(thresholds_long=[], pace_enabled=False)
    _, state = evaluate([week(40.0, NOW + timedelta(days=5))], s, {}, NOW, UTC)
    save_state(state, {})
    loaded, _ = load_state()
    assert loaded["claude:seven_day"].forecast_notified is True


def test_old_state_without_forecast_key_starts_from_pace(tmp_path, monkeypatch):
    # stato salvato da una versione senza la previsione: parte da pace_notified
    monkeypatch.setenv("APPDATA", str(tmp_path))
    reset = (NOW + timedelta(days=5)).isoformat()
    raw = {"windows": {
        "claude:seven_day": {"resets_at": reset, "notified": [], "pace_notified": True},
        "codex:seven_day": {"resets_at": reset, "notified": [], "pace_notified": False},
        "cursor:seven_day": {"resets_at": reset, "notified": [], "pace_notified": True, "forecast_notified": False},
    }}
    (data_dir() / "state.json").write_text(json.dumps(raw), encoding="utf-8")
    loaded, _ = load_state()
    assert loaded["claude:seven_day"].forecast_notified is True
    assert loaded["codex:seven_day"].forecast_notified is False
    assert loaded["cursor:seven_day"].forecast_notified is False            # la chiave presente vince
    # subito dopo l'aggiornamento: chi aveva già avuto l'avviso sul ritmo non riceve anche la previsione
    s = Settings(thresholds_long=[], daily_enabled=False)
    alerts, _ = evaluate([week(40.0, NOW + timedelta(days=5)), week(40.0, NOW + timedelta(days=5), "codex")],
                         s, loaded, NOW, UTC)
    assert [a.key for a in alerts] == ["codex:seven_day:forecast"]


# ---------- ritmo e previsione insieme: niente doppioni ----------

def test_pace_and_forecast_together_give_one_alert():
    s = Settings(thresholds_long=[], daily_enabled=False)                   # ritmo e previsione accesi
    w = week(40.0, NOW + timedelta(days=5))     # avanti di 11 punti sul ritmo (28,6%) e 140% al reset
    alerts, state = evaluate([w], s, {}, NOW, UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:forecast"]
    assert state["claude:seven_day"].pace_notified and state["claude:seven_day"].forecast_notified
    again, _ = evaluate([w], s, state, NOW, UTC)
    assert again == []
    # previsione già data in questa finestra: se il ritmo si riarma e riscatta, arriva solo lui
    rearmed = {w.key: replace(state[w.key], pace_notified=False)}
    alerts, _ = evaluate([w], s, rearmed, NOW, UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:pace"]
    # con la previsione spenta torna l'avviso sul ritmo
    alerts, _ = evaluate([w], replace(s, forecast_enabled=False), {}, NOW, UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:pace"]


def test_pace_and_forecast_over_several_checks():
    s = Settings(thresholds_long=[], daily_enabled=False)
    reset = NOW + timedelta(days=5)                                         # settimana iniziata 2 giorni fa

    def check(util, at, state):
        alerts, state = evaluate([week(util, reset)], s, state, at, UTC)
        return [a.key for a in alerts], state

    keys, st = check(40.0, NOW, {})                                         # 140% al reset
    assert keys == ["claude:seven_day:forecast"] and st["claude:seven_day"].pace_notified
    keys, st = check(45.0, NOW + timedelta(hours=6), st)                    # ancora avanti di 13 punti: niente ritmo
    assert keys == []
    keys, st = check(55.0, NOW + timedelta(days=2), st)                     # rientro (ideale 57%): il ritmo si riarma
    assert keys == [] and not st["claude:seven_day"].pace_notified
    keys, st = check(85.0, NOW + timedelta(days=3), st)                     # secondo sforamento: ritmo
    assert keys == ["claude:seven_day:pace"]
    assert "Hai usato l'85%, a ritmo costante saresti al 71%." in evaluate(
        [week(85.0, reset)], s, {"claude:seven_day": replace(st["claude:seven_day"], pace_notified=False)},
        NOW + timedelta(days=3), UTC)[0][0].text


def test_no_forecast_when_pace_already_warned_in_same_overrun():
    # il ritmo avvisa quando la previsione è calcolabile (Claude dice 105%, entro il margine): poi Claude sale
    # al 130%, ma è lo stesso sforamento e la previsione non si aggiunge
    s = Settings(thresholds_long=[], daily_enabled=False)
    reset = NOW + timedelta(days=5)                                         # settimana iniziata 2 giorni fa

    def check(w, at, state):
        alerts, state = evaluate([w], s, state, at, UTC)
        return [a.key for a in alerts], state

    keys, st = check(replace(week(40.0, reset), vendor_at_reset=105.0), NOW, {})
    assert keys == ["claude:seven_day:pace"] and not st["claude:seven_day"].pace_early
    keys, st = check(replace(week(42.0, reset), vendor_at_reset=130.0), NOW + timedelta(hours=6), st)
    assert keys == [] and not st["claude:seven_day"].forecast_notified
    keys, st = check(week(55.0, reset), NOW + timedelta(days=2), st)        # rientro (ideale 57%)
    assert keys == []
    keys, st = check(week(85.0, reset), NOW + timedelta(days=3), st)        # nuovo sforamento: la previsione
    assert keys == ["claude:seven_day:forecast"]


def test_early_pace_does_not_block_forecast():
    # partenza forte: 25% in 12 ore (previsione non ancora calcolabile) → ritmo; poi ancora più veloce → previsione
    # (con lo storico della mod. 54 conta il ritmo delle ultime 12 ore: +20 punti, quindi 285% al reset)
    s = Settings(thresholds_long=[], daily_enabled=False)
    reset = NOW + timedelta(days=6, hours=12)

    def check(util, at, state):
        alerts, state = evaluate([week(util, reset)], s, state, at, UTC)
        return [a.key for a in alerts], state

    keys, st = check(25.0, NOW, {})
    assert keys == ["claude:seven_day:pace"] and st["claude:seven_day"].pace_early
    keys, st = check(45.0, NOW + timedelta(hours=12), st)
    assert keys == ["claude:seven_day:forecast"]
    assert st["claude:seven_day"].pace_notified and not st["claude:seven_day"].pace_early


def test_pace_early_is_saved(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = Settings(thresholds_long=[], daily_enabled=False)
    _, state = evaluate([week(25.0, NOW + timedelta(days=6, hours=12))], s, {}, NOW, UTC)
    save_state(state, {})
    assert load_state()[0]["claude:seven_day"].pace_early is True


def test_forecast_marks_pace_so_pace_does_not_follow():
    # metà settimana al 57,5%: 115% al reset (oltre 110), avanti solo 7,5 punti → solo previsione
    s = Settings(thresholds_long=[], daily_enabled=False)
    reset = NOW + timedelta(days=3, hours=12)
    alerts, st = evaluate([week(57.5, reset)], s, {}, NOW, UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:forecast"]
    # 12 ore dopo al 70%: avanti di 12,9 punti; senza la marcatura del ritmo partirebbe «troppo veloce»
    alerts, st = evaluate([week(70.0, reset)], s, st, NOW + timedelta(hours=12), UTC)
    assert alerts == []
    unmarked = {"claude:seven_day": replace(st["claude:seven_day"], pace_notified=False)}
    assert [a.key for a in evaluate([week(70.0, reset)], s, unmarked, NOW + timedelta(hours=12), UTC)[0]] == \
        ["claude:seven_day:pace"]


def test_forecast_with_pace_off_ignores_pace_flag():
    s = Settings(thresholds_long=[], daily_enabled=False, pace_enabled=False)
    reset = NOW + timedelta(days=3, hours=12)
    state = {"claude:seven_day": WindowState(resets_at=reset.isoformat(), pace_notified=True, forecast_notified=False)}
    alerts, _ = evaluate([week(57.5, reset)], s, state, NOW, UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:forecast"]


def test_other_alerts_use_articles():
    s = Settings(thresholds_long=[], forecast_enabled=False, daily_enabled=False, pace_margin=5)
    alerts, _ = evaluate([week(80.0, NOW + timedelta(days=2))], s, {}, NOW, UTC)   # ideale 71%
    assert alerts[0].text.startswith("Hai usato l'80%, a ritmo costante saresti al 71%.")
    early = NOW + timedelta(days=7) - timedelta(hours=13, minutes=26, seconds=24)  # ideale esattamente 8%
    alerts, _ = evaluate([week(20.0, early)], s, {}, NOW, UTC)
    assert alerts[0].text.startswith("Hai usato il 20%, a ritmo costante saresti all'8%.")
    s = Settings(thresholds_long=[], pace_enabled=False, forecast_enabled=False)
    ws = {"claude:seven_day": WindowState(resets_at=(NOW + timedelta(days=2)).isoformat(), day=NOW.date().isoformat(),
                                          day_start=60.0, last_util=60.0)}
    alerts, _ = evaluate([week(80.0, NOW + timedelta(days=2))], s, ws, NOW, UTC)
    assert alerts[0].text.endswith("Ora sei all'80%.")


# ---------- bordi ----------

def test_edge_first_10_percent_and_15_minutes():
    tenth = WEEK / 10                                                       # 16,8 ore
    assert forecast(week(30.0, NOW + WEEK - tenth), NOW) is not None
    assert forecast(week(30.0, NOW + WEEK - tenth + timedelta(seconds=1)), NOW) is None
    assert forecast(session(30.0, NOW + timedelta(minutes=285)), NOW) is not None
    assert forecast(session(30.0, NOW + timedelta(minutes=285, seconds=1)), NOW) is None


def test_edge_exactly_100_and_100_plus_margin():
    half = NOW + timedelta(days=3, hours=12)                                # metà settimana
    at100 = week(50.0, half)
    f = forecast(at100, NOW)
    assert f.at_reset == 100 and f.runs_out_at is None
    assert forecast_text(at100, NOW, UTC) == "Al ritmo attuale arrivi al reset di mar 00:00 con circa il 100%: al limite"
    assert forecast_alert(at100, NOW, UTC) is None and critical_reason(at100, NOW) is None
    at110 = week(55.0, half)                                                # esattamente 100 + margine 10
    assert forecast(at110, NOW).at_reset == 110 and forecast(at110, NOW).runs_out_at is not None
    assert forecast_alert(at110, NOW, UTC, 10) is None
    assert critical_reason(at110, NOW) == "finisce prima del reset"         # l'ordine non usa il margine
    assert forecast_alert(week(56.0, half), NOW, UTC, 10) is not None       # 112%
    # il margine viene dalle impostazioni del ritmo
    s = Settings(thresholds_long=[], pace_enabled=False)
    assert [a for a in evaluate([at110], s, {}, NOW, UTC)[0]] == []
    assert [a.key for a in evaluate([at110], replace(s, pace_margin=5), {}, NOW, UTC)[0]] == ["claude:seven_day:forecast"]


# ---------- testi: articoli, arrotondamento, date ----------

def test_articles():
    assert [pct_articolo(n) for n in (0, 1, 8, 11, 18, 23, 80, 89, 100, 108, 800, 1000, 8000)] == [
        "lo 0%", "l'1%", "l'8%", "l'11%", "il 18%", "il 23%", "l'80%", "l'89%", "il 100%", "il 108%",
        "l'800%", "il 1000%", "l'8000%"]
    assert [pct_al(n) for n in (0, 8, 11, 23, 80)] == ["allo 0%", "all'8%", "all'11%", "al 23%", "all'80%"]
    w = replace(week(40.0, NOW + timedelta(days=4)), vendor_at_reset=80.0)
    assert forecast_short(w, NOW, UTC) == "Arrivi al reset con circa l'80%"
    assert forecast_text(w, NOW, UTC).endswith("con circa l'80%: nessun problema")


def test_rounding_half_up_like_android():
    assert [round_pct(x) for x in (78.5, 0.5, 2.5, 22.5, 78.49)] == [79, 1, 3, 23, 78]
    # valori non finiti come Double.toInt() di Kotlin, senza eccezioni
    assert [round_pct(x) for x in (math.nan, math.inf, -math.inf)] == [0, 2**31 - 1, -(2**31)]


def test_fmt_pct_tenths_half_up_like_android():
    from usageai.core import fmt_pct
    assert [fmt_pct(x) for x in (0.15, 0.25, 14.285714, 2.0, 0.05, -0.25, 9.95)] == \
        ["0,2", "0,3", "14,3", "2,0", "0,1", "-0,2", "10,0"]
    assert fmt_pct(math.nan) == "0,0"


def test_non_finite_numbers_are_dropped():
    from usageai.providers.base import number
    assert [number(x) for x in (math.nan, math.inf, -math.inf, "NaN", "Infinity", "-inf", "12.5", 3)] == \
        [None, None, None, None, None, None, 12.5, 3.0]
    ws = claude.parse(json.loads('{"five_hour": {"utilization": NaN, "resets_at": "2026-09-09T17:00:00Z"},'
                                 ' "seven_day": {"utilization": 40.0, "pace": {"projected_utilization": Infinity}}}'), NOW56)
    assert [w.key for w in ws] == ["claude:seven_day"] and ws[0].vendor_at_reset is None


def test_currency_labels_round_half_up():
    from usageai.providers import openrouter
    ws = openrouter.parse_key({"data": {"limit": 12.5, "limit_remaining": 10.0}}, NOW)
    assert ws[0].label == "Limite della chiave (13 $)"
    from usageai.providers import cursor
    ws = cursor.parse({"individualUsage": {"plan": {"totalPercentUsed": 10}, "onDemand": {"used": 50, "limit": 250}}})
    assert [w.label for w in ws if w.key == "cursor:ondemand"] == ["Spesa extra (limite 3 $)"]
    own = week(39.25, NOW + timedelta(days=3, hours=12))                    # 78,5% al reset
    assert forecast(own, NOW).at_reset == 78.5
    assert forecast_text(own, NOW, UTC).endswith("con circa il 79%: nessun problema")
    assert forecast_short(own, NOW, UTC) == "Arrivi al reset con circa il 79%"
    a = forecast_alert(week(22.5, NOW + timedelta(days=6)), NOW, UTC)      # 157,5% al reset
    assert a.text == ("Al ritmo attuale finisci lun verso le 22:40, prima del reset di gio 03/12 12:00. "
                      "Ora sei al 23%.")


def test_tight_above_90():
    w = week(40.0, NOW + timedelta(days=4))
    assert forecast_text(replace(w, vendor_at_reset=90.0), NOW, UTC).endswith("circa il 90%: nessun problema")
    assert forecast_text(replace(w, vendor_at_reset=90.5), NOW, UTC).endswith("circa il 91%: al limite")
    # solo l'ora del servizio, poco dopo il reset: 60 punti in 97 ore, al reset (96 ore) sei al 99%
    just_after = replace(w, vendor_runs_out_at=NOW + timedelta(days=4, hours=1))
    assert forecast_text(just_after, NOW, UTC) == "Previsione di Claude: al ritmo attuale arrivi al reset di mar 12:00: al limite"


def test_date_from_six_days():
    assert forecast_text(week(100.0, NOW + timedelta(days=6)), NOW, UTC) == \
        "Esaurita: torna disponibile al reset di gio 03/12 12:00"
    assert forecast_text(week(100.0, NOW + timedelta(days=6) - timedelta(minutes=1)), NOW, UTC) == \
        "Esaurita: torna disponibile al reset di gio 11:59"
    month = Window("cursor", "cursor:plan", "Mese", 40.0, NOW + timedelta(days=20), timedelta(days=30))
    assert forecast_text(month, NOW, UTC) == \
        "Al ritmo attuale finisci sab 12/12 verso le 12:00, prima del reset di gio 17/12 12:00"
    assert forecast_short(month, NOW, UTC) == "Finisci sab 12/12 12:00, prima del reset"


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        if os.environ.get("CI"):
            pytest.fail("fuso Europe/Rome non disponibile: in CI serve il pacchetto tzdata")
        pytest.skip("fuso Europe/Rome non disponibile")


def test_dst_october_2026_rome():
    rome = _rome()
    now = datetime(2026, 10, 24, 10, 0, tzinfo=UTC)                         # sab 12:00 (ora legale)
    reset = datetime(2026, 10, 28, 10, 0, tzinfo=UTC)                       # mer 11:00 (ora solare)
    assert forecast_text(week(30.0, reset), now, rome) == \
        "Al ritmo attuale arrivi al reset di mer 11:00 con circa il 70%: nessun problema"
    w = week(60.0, reset)
    assert forecast(w, now).runs_out_at == datetime(2026, 10, 26, 10, 0, tzinfo=UTC)   # 48 ore vere dopo
    assert forecast_text(w, now, rome) == "Al ritmo attuale finisci lun verso le 11:00, prima del reset di mer 11:00"
    assert forecast_short(w, now, rome) == "Finisci lun 11:00, prima del reset"


def test_dst_march_2027_rome():
    rome = _rome()
    now = datetime(2027, 3, 26, 11, 0, tzinfo=UTC)                          # ven 12:00 (ora solare)
    reset = datetime(2027, 3, 30, 11, 0, tzinfo=UTC)                        # mar 13:00 (ora legale)
    w = week(60.0, reset)
    assert forecast_text(w, now, rome) == "Al ritmo attuale finisci dom verso le 13:00, prima del reset di mar 13:00"
    a = forecast_alert(w, now, rome)
    assert a.text == "Al ritmo attuale finisci dom verso le 13:00, prima del reset di mar 13:00. Ora sei al 60%."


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
                                            "con circa il 92%: al limite")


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


def test_alert_with_claude_sentence_uses_own_text():
    # Claude dà solo una frase: la riga dell'app la mostra, ma l'avviso nasce dal calcolo proprio e usa la sua frase
    w = replace(week(40.0, NOW + timedelta(days=5)), vendor_text="Al ritmo attuale finisci presto.")
    assert forecast_text(w, NOW, UTC) == "Previsione di Claude: Al ritmo attuale finisci presto."
    a = forecast_alert(w, NOW, UTC)
    assert a.text == "Al ritmo attuale finisci lun verso le 12:00, prima del reset di mer 12:00. Ora sei al 40%."
    assert ".." not in a.text


def test_service_time_already_passed_uses_own_forecast():
    w = replace(week(40.0, NOW + timedelta(days=4)), vendor_runs_out_at=NOW - timedelta(hours=1))
    f = forecast(w, NOW)
    assert f.source == OWN and f.runs_out_at is None and round_pct(f.at_reset) == 93
    assert forecast_text(w, NOW, UTC) == "Al ritmo attuale arrivi al reset di mar 12:00 con circa il 93%: al limite"
    # ora del servizio non ancora passata: vale la sua
    w = replace(week(40.0, NOW + timedelta(days=4)), vendor_runs_out_at=NOW + timedelta(days=1))
    assert forecast(w, NOW).source == SERVICE and forecast(w, NOW).runs_out_at == NOW + timedelta(days=1)


def test_service_time_alert_uses_equivalent_percent():
    # solo l'ora di esaurimento: 60 punti in 1 giorno su 4 restanti = 280% al reset, ben oltre il margine
    soon = replace(week(40.0, NOW + timedelta(days=4)), vendor_runs_out_at=NOW + timedelta(days=1))
    assert forecast_alert(soon, NOW, UTC).text == ("Previsione di Claude: al ritmo attuale finisci sab verso le 12:00, "
                                                   "prima del reset di mar 12:00. Ora sei al 40%.")
    # finisce poco prima del reset: 60 punti in 3,9 giorni su 4 = 101,5%, sotto 100 + 10
    late = replace(week(40.0, NOW + timedelta(days=4)), vendor_runs_out_at=NOW + timedelta(days=3, hours=21, minutes=36))
    assert forecast(late, NOW).runs_out_at is not None and forecast_alert(late, NOW, UTC) is None


# ---------- ritocchi finali: crediti di Copilot, numeri enormi, reset imminente ----------

def test_copilot_credits_tenths_half_up_like_android():
    from usageai.providers import copilot
    ws = copilot.parse({"token_based_billing": True, "quota_reset_date": "2026-12-01",
                        "quota_snapshots": {"premium_interactions": {"credits_used": 287.25, "entitlement": 300}}})
    assert [w.note for w in ws if w.key == "copilot:credits_used"] == ["287,3 usati su 300 compresi"]


def test_number_rejects_huge_integers():
    from usageai.providers.base import number
    assert number(10 ** 400) is None and number(str(10 ** 400)) is None and number("1e400") is None
    assert number(10 ** 10) == 1e10


def test_format_reset_under_one_second_is_in_progress():
    from usageai.core import format_reset
    assert format_reset(NOW + timedelta(milliseconds=500), NOW) == "reset in corso"
    assert format_reset(NOW + timedelta(seconds=1), NOW).startswith("reset ")
    assert format_reset(NOW + timedelta(seconds=1), NOW) != "reset in corso"
