"""Mod. 2 (riserva e deficit, budget), 3 (giorni di uso) e 54 (ritmo recente).

Stessi casi di android/app/src/test/.../RitmoTest.kt.
"""
import json
import math
import os
from dataclasses import replace
from datetime import datetime, timedelta, timezone

import pytest

from usageai.core import Alert, Settings, Window, WindowState, daily_quota, evaluate, expected_utilization, pace_text
from usageai.forecast import AVERAGE, RECENT, forecast, forecast_alert, forecast_text
from usageai.history import add_sample, enrich, enrich_all, recent_per_hour, to_ms
from usageai.ritmo import budget_text, pace_line, pct_articolo1
from usageai.storage import data_dir, load_settings, load_state, save_settings, save_state
from usageai.workdays import WORK_DAY_OPTIONS, is_work_day, plus_work_millis, work_millis

UTC = timezone.utc
H = 3_600_000
WEEK = timedelta(days=7)

# Settimana dal lun 16/11/2026 00:00 UTC al lun 23/11 00:00; a metà = gio 19/11 12:00.
START = datetime(2026, 11, 16, tzinfo=UTC)
RESET = datetime(2026, 11, 23, tzinfo=UTC)
HALF = START + timedelta(hours=84)


def week(util, reset=RESET, work_days=7):
    return Window("claude", "claude:seven_day", "Settimana", util, reset, WEEK, work_days=work_days)


def session(util, reset):
    return Window("claude", "claude:five_hour", "Sessione 5 ore", util, reset, timedelta(hours=5))


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        if os.environ.get("CI"):
            pytest.fail("fuso Europe/Rome non disponibile: in CI serve il pacchetto tzdata")
        pytest.skip("fuso Europe/Rome non disponibile")


# ---------- mod. 2: riserva, deficit e budget ----------

def test_on_pace_half_week():
    w = week(50.0)
    assert pace_text(w, HALF, UTC) == "in linea (ideale 50%)"
    assert budget_text(w, HALF, UTC) == "puoi usare il 14,3% al giorno fino al reset"


def test_deficit_and_reserve():
    w = week(70.0)
    assert pace_text(w, HALF, UTC) == "in deficit di 20% (ideale 50%)"
    assert budget_text(w, HALF, UTC) == "puoi usare l'8,6% al giorno fino al reset"
    assert pace_line(w, HALF, UTC) == "in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset"
    assert pace_text(week(30.0), HALF, UTC) == "in riserva di 20% (ideale 50%)"


def test_budget_less_than_one_day():
    assert budget_text(week(60.0), RESET - timedelta(hours=12), UTC) == "puoi usare il 40,0% fino al reset"


def test_no_budget_when_exhausted_or_session():
    assert budget_text(week(100.0), HALF, UTC) is None
    assert budget_text(week(50.0, reset=HALF), HALF, UTC) is None
    assert budget_text(session(20.0, HALF + timedelta(hours=2)), HALF, UTC) is None
    assert pace_line(week(100.0), HALF, UTC) == "in deficit di 50% (ideale 50%)"   # senza budget


def test_daily_quota_alert_unchanged():
    w = week(30.0)
    today = HALF.date().isoformat()
    state = {w.key: WindowState(resets_at=RESET.isoformat(), day=today, day_start=10.0, last_util=10.0)}
    alerts, _ = evaluate([w], Settings(), state, HALF, UTC)
    (day,) = [a for a in alerts if a.key.endswith(":day")]
    assert day.text == "Oggi hai usato 20,0 punti, la quota giornaliera è 14,3% (100% / 7 giorni). Ora sei al 30%."


def test_articles_with_one_decimal():
    assert pct_articolo1(8.6) == "l'8,6%"
    assert pct_articolo1(0.5) == "lo 0,5%"
    assert pct_articolo1(11.2) == "l'11,2%"
    assert pct_articolo1(14.3) == "il 14,3%"
    assert pct_articolo1(1.04) == "l'1,0%"
    assert pct_articolo1(80.0) == "l'80,0%"
    assert pct_articolo1(0.96) == "l'1,0%"


# ---------- mod. 3: giorni di uso ----------

# Settimana da lun 16/11/2026 09:00 a lun 23/11 09:00 a Roma; giovedì sera alle 20:00, al 70%.
ROME_RESET = datetime(2026, 11, 23, 8, 0, tzinfo=UTC)
THU_EVENING = datetime(2026, 11, 19, 19, 0, tzinfo=UTC)


def test_work_days_pace():
    rome = _rome()
    assert pace_text(week(70.0, ROME_RESET, 5), THU_EVENING, rome) == "in linea (ideale 69%)"
    assert pace_text(week(70.0, ROME_RESET, 7), THU_EVENING, rome) == "in deficit di 21% (ideale 49%)"
    assert pace_line(week(70.0, ROME_RESET, 5), THU_EVENING, rome) == \
        "in linea (ideale 69%) · puoi usare il 19,5% al giorno di uso fino al reset"


def test_work_days_forecast():
    rome = _rome()
    five = week(70.0, ROME_RESET, 5)
    assert forecast_text(five, THU_EVENING, rome) == \
        "Al ritmo attuale finisci lun verso le 07:34, prima del reset di lun 09:00"
    assert forecast(five, THU_EVENING, rome).at_reset == pytest.approx(70.0 * 120.0 / 83.0, abs=1e-9)   # 101%
    assert forecast_alert(five, THU_EVENING, rome, 10) is None
    seven = week(70.0, ROME_RESET, 7)
    assert forecast_text(seven, THU_EVENING, rome) == \
        "Al ritmo attuale finisci sab verso le 07:34, prima del reset di lun 09:00"
    assert forecast_alert(seven, THU_EVENING, rome, 10) is not None


def test_work_days_daily_quota():
    rome = _rome()
    assert daily_quota(week(70.0, ROME_RESET, 5)) == pytest.approx(20.0, abs=1e-9)
    today = THU_EVENING.astimezone(rome).date().isoformat()
    state = {"claude:seven_day": WindowState(resets_at=ROME_RESET.isoformat(), day=today, day_start=45.0,
                                             last_util=45.0, forecast_notified=True, pace_notified=True)}
    alerts, _ = evaluate([week(70.0, ROME_RESET)], Settings(work_days=5), state, THU_EVENING, rome)
    (day,) = [a for a in alerts if a.key.endswith(":day")]
    assert day.text == ("Oggi hai usato 25,0 punti, la quota giornaliera è 20,0% (100% / 5 giorni di uso). "
                        "Ora sei al 70%.")


def test_weekend_does_not_move_expected():
    rome = _rome()
    w = week(30.0, ROME_RESET, 5)
    sat = expected_utilization(w, datetime(2026, 11, 21, 9, 0, tzinfo=UTC), rome)
    sun = expected_utilization(w, datetime(2026, 11, 22, 21, 0, tzinfo=UTC), rome)
    assert sat == pytest.approx(sun, abs=1e-12)
    assert sat == pytest.approx(expected_utilization(w, datetime(2026, 11, 20, 23, 0, tzinfo=UTC), rome), abs=1e-12)


def test_work_millis_daylight_saving():
    rome = _rome()
    r = datetime(2026, 10, 26, 8, 0, tzinfo=UTC)   # lun 26/10 09:00, ora solare
    s = r - WEEK                                   # lun 19/10 10:00, ora legale
    assert work_millis(s, r, 5, rome) == 119 * H
    assert work_millis(s, r, 4, rome) == 95 * H
    assert work_millis(s, r, 7, rome) == 168 * H
    assert work_millis(r, s, 5, rome) == 0
    assert is_work_day(5, 6) and not is_work_day(5, 5)   # sabato
    # plus_work_millis salta il fine settimana: ven 23:00 + 2 h di uso = lun 01:00
    assert plus_work_millis(datetime(2026, 10, 23, 21, 0, tzinfo=UTC), 2 * H, 5, rome) == \
        datetime(2026, 10, 26, 0, 0, tzinfo=UTC)
    assert [n for n, _ in WORK_DAY_OPTIONS] == [7, 6, 5, 4]


def test_seven_days_unchanged():
    w = week(70.0)
    assert expected_utilization(w, HALF, UTC) == expected_utilization(replace(w, work_days=7), HALF)
    assert daily_quota(w) == pytest.approx(100.0 / 7, abs=1e-9)


def test_work_days_setting_saved(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    save_settings(Settings(work_days=5))
    assert load_settings().work_days == 5
    for bad in (3, 8, True, "5", 5.0):
        (data_dir() / "config.json").write_text(json.dumps({"work_days": bad}), encoding="utf-8")
        assert load_settings().work_days == 7


# ---------- mod. 54: ritmo recente ----------

def week_samples(at54):
    """Campioni ogni 15 min: 2% al giorno fino a 48 h, poi lineari fino a at54 a 54 h."""
    out = []
    for m in range(0, 54 * 60 + 1, 15):
        hours = m / 60.0
        u = 2.0 * hours / 24.0 if hours <= 48.0 else 4.0 + (at54 - 4.0) * (hours - 48.0) / 6.0
        out = add_sample(out, START + timedelta(minutes=m), u, True)
    return out


AT54 = START + timedelta(hours=54)


def test_recent_long_window_tight():
    w = week(19.0)
    assert forecast_text(w, AT54, UTC) == \
        "Al ritmo attuale arrivi al reset di lun 00:00 con circa il 59%: nessun problema"
    ws = WindowState(resets_at=RESET.isoformat(), samples=week_samples(19.0))
    wf = enrich(w, ws, 7, AT54, UTC)
    assert wf.recent_per_hour == pytest.approx(16.5 / 24.0, abs=1e-9)
    assert forecast(wf, AT54, UTC).basis == RECENT
    assert forecast_text(wf, AT54, UTC) == \
        "Al ritmo delle ultime 24 h arrivi al reset di lun 00:00 con circa il 97%: al limite"


def test_recent_long_window_runs_out():
    ws = WindowState(resets_at=RESET.isoformat(), samples=week_samples(24.0))
    wf = enrich(week(24.0), ws, 7, AT54, UTC)
    assert forecast_text(wf, AT54, UTC) == \
        "Al ritmo delle ultime 24 h finisci sab verso le 18:50, prima del reset di lun 00:00"
    a = forecast_alert(wf, AT54, UTC, 10)
    assert a is not None and not a.critical
    # senza lo storico la previsione media non avvisa
    assert forecast_alert(week(24.0), AT54, UTC, 10) is None


def test_recent_session():
    s_start = datetime(2026, 11, 16, 10, 0, tzinfo=UTC)
    s_reset = s_start + timedelta(hours=5)
    now = s_start + timedelta(minutes=210)   # 13:30
    samples = []
    for m in range(0, 211, 5):
        u = 5.0 * m / 60.0 if m <= 180 else 15.0 + 25.0 * (m - 180) / 30.0
        samples = add_sample(samples, s_start + timedelta(minutes=m), u, False)
    w = session(40.0, s_reset)
    assert forecast_text(w, now, UTC) == \
        "Al ritmo attuale arrivi al reset di lun 15:00 con circa il 57%: nessun problema"
    wf = enrich(w, WindowState(samples=samples), 7, now, UTC)
    assert wf.recent_per_hour == pytest.approx(50.0, abs=1e-9)
    assert wf.work_days == 7
    assert forecast_text(wf, now, UTC) == \
        "Al ritmo degli ultimi 30 min finisci lun verso le 14:42, prima del reset di lun 15:00"


def test_not_enough_data_falls_back_to_average():
    t = to_ms(AT54)
    few = [[t - 5 * H, 10.0], [t, 19.0]]                  # meno di 6 h per un periodo lungo
    assert recent_per_hour(few, AT54, True) is None
    wf = enrich(week(19.0), WindowState(samples=few), 7, AT54, UTC)
    assert wf.recent_per_hour is None
    assert forecast(wf, AT54, UTC).basis == AVERAGE
    # meno di 15 min per una sessione
    assert recent_per_hour([[t - 10 * 60_000, 10.0], [t, 20.0]], AT54, False) is None
    assert recent_per_hour([[t - 15 * 60_000, 5.0], [t, 20.0]], AT54, False) == pytest.approx(60.0, abs=1e-9)
    # nessun campione, oppure uno solo
    assert recent_per_hour([], AT54, True) is None
    assert recent_per_hour([[t, 20.0]], AT54, True) is None
    # un calo non dà un ritmo negativo
    assert recent_per_hour([[t - 7 * H, 30.0], [t, 20.0]], AT54, True) == 0.0


def test_recent_respects_work_days():
    rome = _rome()
    now = datetime(2026, 11, 23, 11, 0, tzinfo=UTC)   # lun 23/11 12:00 a Roma, +24 punti
    s = [[to_ms(datetime(2026, 11, 20, 11, 0, tzinfo=UTC)), 10.0], [to_ms(now), 34.0]]
    assert recent_per_hour(s, now, True, 7, rome) is None   # il primo campione è più vecchio di 24 h
    s2 = [[to_ms(datetime(2026, 11, 22, 11, 0, tzinfo=UTC)), 10.0], [to_ms(now), 34.0]]
    assert recent_per_hour(s2, now, True, 5, rome) == pytest.approx(2.0, abs=1e-9)   # contano lun 00:00-12:00


def test_add_sample_rules():
    t0 = START
    z = to_ms(t0)
    # il primo campione resta; quelli entro 4 min dal penultimo sono provvisori e vengono sostituiti
    s = add_sample([], t0, 1.0, True)
    s = add_sample(s, t0 + timedelta(seconds=60), 2.0, True)
    assert [x[0] - z for x in s] == [0, 60_000]
    s = add_sample(s, t0 + timedelta(seconds=120), 3.0, True)
    assert s == [[z, 1.0], [z + 120_000, 3.0]]
    s = add_sample(s, t0 + timedelta(seconds=300), 4.0, True)
    s = add_sample(s, t0 + timedelta(seconds=360), 5.0, True)
    assert [x[0] - z for x in s] == [0, 300_000, 360_000]
    # con un controllo al minuto i campioni restano ad almeno 4 minuti (tranne l'ultimo)
    dense = []
    for i in range(121):
        dense = add_sample(dense, t0 + timedelta(minutes=i), float(i), True)
    assert all(b[0] - a[0] >= 240_000 for a, b in zip(dense[:-2], dense[1:-1]))
    assert dense[-1] == [z + 7_200_000, 120.0]
    # più vecchi di 26 h (o di 1 h per le sessioni) via
    old = [[z, 1.0], [z + 3 * H, 2.0]]
    assert len(add_sample(old, t0 + timedelta(hours=26), 3.0, True)) == 3
    assert len(add_sample(old, t0 + timedelta(hours=26, seconds=1), 3.0, True)) == 2
    assert len(add_sample(old, t0 + timedelta(hours=26, seconds=1), 3.0, False)) == 1
    assert add_sample(old, t0 + timedelta(hours=27), 3.0, True)[:-1] == [[z + 3 * H, 2.0]]
    assert old == [[z, 1.0], [z + 3 * H, 2.0]]   # la lista di partenza non cambia
    # al massimo 400
    many = [[z + i * 60_000, float(i)] for i in range(500)]
    capped = add_sample(many, t0 + timedelta(hours=10), 600.0, True)
    assert len(capped) == 400 and capped[-1][1] == 600.0
    # un valore non finito non entra
    assert add_sample([[z, 1.0]], t0 + timedelta(minutes=5), math.nan, True) == [[z, 1.0]]


def test_new_window_starts_with_empty_history():
    w = week(50.0)
    old = {w.key: WindowState(resets_at=(RESET - WEEK).isoformat(), samples=week_samples(19.0))}
    _, st = evaluate([w], Settings(), old, HALF, UTC)
    assert st[w.key].samples == [[to_ms(HALF), 50.0]]
    _, st2 = evaluate([w], Settings(), st, HALF + timedelta(minutes=15), UTC)
    assert len(st2[w.key].samples) == 2
    assert len(st[w.key].samples) == 1   # lo stato di prima non cambia


def test_samples_saved_and_bad_values_dropped(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    ws = WindowState(resets_at=RESET.isoformat(), samples=[[1, 2.5], [2, 3.0]])
    save_state({"claude:seven_day": ws}, {})
    assert load_state()[0]["claude:seven_day"].samples == [[1, 2.5], [2, 3.0]]
    bad = '{"windows": {"claude:seven_day": {"samples": [[1, "x"], [2], ["3", 4], [5, 6.5], [7, null], "z", ' \
          '[8.5, 1], [9, 1e400], [true, 1], [10, false]]}}}'
    (data_dir() / "state.json").write_text(bad, encoding="utf-8")
    assert load_state()[0]["claude:seven_day"].samples == [[5, 6.5]]
    (data_dir() / "state.json").write_text('{"windows": {"claude:seven_day": {"samples": "no"}}}', encoding="utf-8")
    assert load_state()[0]["claude:seven_day"].samples == []
    long = {"windows": {"claude:seven_day": {"samples": [[i, 1.0] for i in range(450)]}}}
    (data_dir() / "state.json").write_text(json.dumps(long), encoding="utf-8")
    assert load_state()[0]["claude:seven_day"].samples[0] == [50, 1.0]


def test_enrich_all_and_info_rows():
    info = Window("cursor", "cursor:credits", "Crediti", 0.0, None, None, note="10 $")
    ws = enrich_all([week(40.0), session(10.0, HALF + timedelta(hours=2)), info], {}, 5, HALF, UTC)
    assert [w.work_days for w in ws] == [5, 7, 7]
    assert ws[2] is info
    assert enrich(week(40.0), None, 9, HALF, UTC).work_days == 7


def test_critical_within_one_hour():
    base = week(40.0, HALF + timedelta(days=4))
    soon = replace(base, vendor_runs_out_at=HALF + timedelta(minutes=59))
    assert forecast_alert(soon, HALF, UTC).critical
    later = replace(base, vendor_runs_out_at=HALF + timedelta(minutes=60))
    assert not forecast_alert(later, HALF, UTC).critical
    assert isinstance(forecast_alert(later, HALF, UTC), Alert)


def test_menu_shows_ritmo_line_also_with_forecast(tmp_path, monkeypatch):
    from usageai import app as app_mod, storage
    from usageai.providers import Provider

    class OneProvider(Provider):
        id, name = "claude", "Claude"

        def auto_credential(self):
            return None

        def fetch(self, credential, http, cache):
            now = datetime.now(UTC)
            return [Window("claude", "claude:seven_day", "Settimana", 90.0, now + timedelta(hours=84), WEEK)]

    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")
    a = app_mod.UsageApp(providers=[OneProvider()], http=object(), tray=None)
    a.check_once()
    lines = a.menu_lines()
    assert any(line.startswith("      Al ritmo attuale finisci") for line in lines)
    ritmo = [line for line in lines if line.startswith("      Ritmo: ")]
    assert len(ritmo) == 1 and ritmo[0].startswith("      Ritmo: in deficit di 40% (ideale 50%) · puoi usare")
    # i giorni di uso arrivano alle finestre dell'app
    a.settings = replace(a.settings, work_days=5)
    assert [w.work_days for w in a.all_windows()] == [5]
