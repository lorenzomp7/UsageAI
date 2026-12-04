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
from usageai.history import add_sample, enrich, recent_per_hour, to_ms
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
    assert expected_utilization(w, HALF, UTC) == pytest.approx(50.0, abs=1e-12)   # 84 h su 168
    assert expected_utilization(w, START + timedelta(hours=42), UTC) == pytest.approx(25.0, abs=1e-12)
    assert daily_quota(w) == pytest.approx(100.0 / 7, abs=1e-9)


def test_monthly_quota_with_work_days():
    # dicembre 2026 (dal 01/12 al 01/01): 23 giorni lun-ven → 100% / 23 = 4,35%
    month = Window("cursor", "cursor:plan", "Mese", 50.0, datetime(2027, 1, 1, tzinfo=UTC), timedelta(days=31),
                   work_days=5)
    assert daily_quota(month, UTC) == pytest.approx(100.0 / 23, abs=1e-9)
    today = datetime(2026, 12, 9, 15, 0, tzinfo=UTC)
    state = {month.key: WindowState(resets_at=month.resets_at.isoformat(), day=today.date().isoformat(),
                                    day_start=40.0, last_util=40.0, forecast_notified=True, pace_notified=True)}
    alerts, _ = evaluate([replace(month, work_days=7)], Settings(work_days=5), state, today, UTC)
    (day,) = [a for a in alerts if a.key.endswith(":day")]
    assert day.text == ("Oggi hai usato 10,0 punti, la quota giornaliera è 4,3% (100% / 23 giorni di uso). "
                        "Ora sei al 50%.")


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
    assert wf.recent_hours == pytest.approx(24.0, abs=1e-9)   # dall'ultimo campione di 24 h fa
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
    few = [[t - 19 * H, 10.0], [t, 19.0]]                 # meno di 20 h per un periodo lungo
    assert recent_per_hour(few, AT54, True) is None
    wf = enrich(week(19.0), WindowState(samples=few), 7, AT54, UTC)
    assert wf.recent_per_hour is None and wf.recent_hours is None
    assert forecast(wf, AT54, UTC).basis == AVERAGE
    assert recent_per_hour([[t - 20 * H, 10.0], [t, 20.0]], AT54, True) == pytest.approx(0.5, abs=1e-9)
    # meno di 20 min per una sessione
    assert recent_per_hour([[t - 15 * 60_000, 10.0], [t, 20.0]], AT54, False) is None
    assert recent_per_hour([[t - 20 * 60_000, 5.0], [t, 20.0]], AT54, False) == pytest.approx(45.0, abs=1e-9)
    # nessun campione, oppure uno solo
    assert recent_per_hour([], AT54, True) is None
    assert recent_per_hour([[t, 20.0]], AT54, True) is None
    # un calo non dà un ritmo negativo
    assert recent_per_hour([[t - 21 * H, 30.0], [t, 20.0]], AT54, True) == 0.0


def test_recent_respects_work_days():
    rome = _rome()
    now = datetime(2026, 11, 23, 11, 0, tzinfo=UTC)   # lun 23/11 12:00 a Roma, +24 punti
    # da ven 12:00: il ritmo copre tutto il buco (72 h), con 7 giorni 24 / 72
    s = [[to_ms(datetime(2026, 11, 20, 11, 0, tzinfo=UTC)), 10.0], [to_ms(now), 34.0]]
    assert recent_per_hour(s, now, True, 7, rome) == pytest.approx(1 / 3, abs=1e-9)
    # con lun-ven: tempo di uso ven 12-24 e lun 0-12 = 24 h; aumento nei giorni di uso 24 × 24/72 = 8 punti
    assert recent_per_hour(s, now, True, 5, rome) == pytest.approx(8 / 24, abs=1e-9)
    # da dom 12:00: solo 12 h di uso (lun 0-12), meno di 20 → niente ritmo recente
    s2 = [[to_ms(datetime(2026, 11, 22, 11, 0, tzinfo=UTC)), 10.0], [to_ms(now), 34.0]]
    assert recent_per_hour(s2, now, True, 5, rome) is None
    # lun 03:00: 3 h di uso dopo il fine settimana → niente ritmo recente
    early = datetime(2026, 11, 23, 2, 0, tzinfo=UTC)
    assert recent_per_hour([[to_ms(early - timedelta(hours=30)), 10.0], [to_ms(early), 12.0]], early, True, 5, rome) \
        is None


def test_add_sample_rules():
    t0 = START
    z = to_ms(t0)
    # il primo campione resta; quelli entro 10 min dal penultimo sono provvisori e vengono sostituiti
    s = add_sample([], t0, 1.0, True)
    s = add_sample(s, t0 + timedelta(minutes=4), 2.0, True)
    assert [x[0] - z for x in s] == [0, 240_000]
    s = add_sample(s, t0 + timedelta(minutes=8), 3.0, True)
    assert s == [[z, 1.0], [z + 480_000, 3.0]]
    s = add_sample(s, t0 + timedelta(minutes=10), 4.0, True)
    s = add_sample(s, t0 + timedelta(minutes=15), 5.0, True)
    assert [x[0] - z for x in s] == [0, 600_000, 900_000]
    # con un controllo ogni 5 minuti (Windows) i campioni restano ad almeno 10 minuti (tranne l'ultimo)
    dense = []
    for i in range(0, 121, 5):
        dense = add_sample(dense, t0 + timedelta(minutes=i), float(i), True)
    assert all(b[0] - a[0] >= 600_000 for a, b in zip(dense[:-2], dense[1:-1]))
    assert dense[-1] == [z + 7_200_000, 120.0] and len(dense) == 13
    # più vecchi di 26 h (o di 1 h per le sessioni) via, tranne l'ultimo prima del limite
    old = [[z, 1.0], [z + H, 1.5], [z + 3 * H, 2.0]]
    assert add_sample(old, t0 + timedelta(hours=26), 3.0, True)[:3] == old
    assert add_sample(old, t0 + timedelta(hours=26, seconds=1), 3.0, True)[:-1] == old
    assert add_sample(old, t0 + timedelta(hours=27, seconds=1), 3.0, True)[:-1] == [[z + H, 1.5], [z + 3 * H, 2.0]]
    assert add_sample(old, t0 + timedelta(hours=30), 3.0, False)[:-1] == [[z + 3 * H, 2.0]]
    assert old == [[z, 1.0], [z + H, 1.5], [z + 3 * H, 2.0]]   # la lista di partenza non cambia
    # al massimo 400
    many = [[z + i * 60_000, float(i)] for i in range(500)]
    capped = add_sample(many, t0 + timedelta(hours=10), 600.0, True)
    assert len(capped) == 400 and capped[-1][1] == 600.0
    # un valore non finito non entra
    assert add_sample([[z, 1.0]], t0 + timedelta(minutes=5), math.nan, True) == [[z, 1.0]]


def _simulate(reset, step, usage, checking, settings):
    """Una settimana di controlli ogni `step`: usage(t) = punti aggiunti in quel passo, checking(t) = PC acceso.
    Restituisce gli avvisi (chiave, ora, testo) e l'utilizzo finale."""
    st, t, u, out = {}, reset - WEEK, 0.0, []
    while t < reset:
        u = min(100.0, u + usage(t))
        if checking(t):
            alerts, st = evaluate([week(round(u, 1), reset)], settings, st, t, UTC)
            out += [(a.key.split(":")[-1], t, a.text) for a in alerts]
        t += step
    return out, u


def test_gap_in_history_gives_no_false_alert():
    # PC acceso solo lun-ven 8-19; uso lun-ven 9-18 a 1,8 punti l'ora; il reset è gio 17:00.
    # Prima lo storico si fermava alle ultime 26 h: lunedì alle 14 il ritmo di poche ore di lavoro valeva per
    # tutta la settimana e partiva un avviso «finisci prima del reset» falso (si arriva all'81%).
    reset = datetime(2026, 11, 26, 17, 0, tzinfo=UTC)
    alerts, final = _simulate(reset, timedelta(minutes=15),
                              lambda t: 0.45 if t.weekday() < 5 and 9 <= t.hour < 18 else 0.0,
                              lambda t: t.weekday() < 5 and 8 <= t.hour < 19,
                              Settings(thresholds_long=[], daily_enabled=False))
    assert final == pytest.approx(81.0, abs=1e-6)
    assert [a for a in alerts if a[0] == "forecast"] == []
    # il ritmo dopo il fine settimana copre tutto il buco e lo dice
    mon = datetime(2026, 11, 23, 14, 0, tzinfo=UTC)
    samples = []
    t = datetime(2026, 11, 19, 17, 0, tzinfo=UTC)
    u = 0.0
    while t <= mon:
        if t.weekday() < 5 and 9 <= t.hour < 18:
            u += 0.45
        if t.weekday() < 5 and 8 <= t.hour < 19:
            samples = add_sample(samples, t, round(u, 1), True)
        t += timedelta(minutes=15)
    wf = enrich(week(round(u, 1), reset), WindowState(samples=samples), 7, mon, UTC)
    assert wf.recent_hours == pytest.approx(67.25, abs=1e-9)   # da ven 18:45 a lun 14:00
    assert forecast_text(wf, mon, UTC).startswith("Al ritmo degli ultimi 3 giorni arrivi al reset di gio 17:00")


def test_sunday_use_does_not_count_with_work_days():
    # lun-ven, PC sempre acceso: uso lun-ven 9-18 (1,2 punti l'ora) e un po' la domenica 10-14.
    # Gli aumenti della domenica non vanno nel ritmo per ora di uso: lunedì mattina nessun avviso falso.
    reset = datetime(2026, 11, 26, 17, 0, tzinfo=UTC)

    def usage(t):
        if t.weekday() < 5 and 9 <= t.hour < 18:
            return 0.3
        return 0.5 if t.weekday() == 6 and 10 <= t.hour < 14 else 0.0

    alerts, final = _simulate(reset, timedelta(minutes=15), usage, lambda t: True,
                              Settings(thresholds_long=[], daily_enabled=False, work_days=5))
    assert final == pytest.approx(62.0, abs=1e-6)
    assert [a for a in alerts if a[0] == "forecast"] == []


def test_monday_after_weekend_with_work_days_no_false_alert():
    # lun-ven, uso 9-18 a 2,1 punti l'ora, PC acceso giorno e notte nei feriali e spento nel fine settimana;
    # reset gio 17:00. Con 6 h di uso bastanti, lunedì alle 17 il ritmo di una sola giornata di lavoro valeva per
    # tutte le ore di uso rimaste e partiva un avviso falso (si arriva al 94,5%).
    reset = datetime(2026, 11, 26, 17, 0, tzinfo=UTC)
    alerts, final = _simulate(reset, timedelta(minutes=15),
                              lambda t: 2.1 * 0.25 if t.weekday() < 5 and 9 <= t.hour < 18 else 0.0,
                              lambda t: t.weekday() < 5,
                              Settings(thresholds_long=[], daily_enabled=False, work_days=5))
    assert final == pytest.approx(94.5, abs=1e-6)
    assert [a for a in alerts if a[0] == "forecast"] == []


def test_strong_start_then_slower_no_alert_thanks_to_recent_pace():
    # 25% nelle prime 12 ore (avviso sul ritmo), poi rallenti: 30% 24 ore dopo.
    # Il ritmo medio direbbe 140% al reset; quello delle ultime 24 h (+5 punti) 58%: nessun avviso.
    # (Se la lettura del 30% arriva solo 12 ore dopo, le ore di dati sono meno di 20 e vale il ritmo medio:
    # lo prova test_early_pace_does_not_block_forecast in test_previsione.py.)
    start = datetime(2026, 11, 16, tzinfo=UTC)
    reset = start + WEEK
    s = Settings(thresholds_long=[], daily_enabled=False)
    alerts, st = evaluate([week(25.0, reset)], s, {}, start + timedelta(hours=12), UTC)
    assert [a.key for a in alerts] == ["claude:seven_day:pace"]
    now = start + timedelta(hours=36)
    alerts, st = evaluate([week(30.0, reset)], s, st, now, UTC)
    assert alerts == []
    assert forecast_alert(week(30.0, reset), now, UTC, 10) is not None   # senza storico avviserebbe
    wf = enrich(week(30.0, reset), st["claude:seven_day"], 7, now, UTC)
    assert forecast_text(wf, now, UTC) == \
        "Al ritmo delle ultime 24 h arrivi al reset di lun 00:00 con circa il 58%: nessun problema"


def test_no_recent_pace_without_length():
    # Crediti del piano di Perplexity: reset ma durata ignota → nessuna previsione propria, anche con lo storico
    w = Window("perplexity", "perplexity:recurring", "Crediti del piano", 40.0, START + timedelta(days=20), None)
    samples = []
    for m in range(0, 25 * 60 + 1, 15):
        samples = add_sample(samples, START + timedelta(minutes=m), 30 + 10 * m / 1500, True)
    now = START + timedelta(hours=25)
    wf = enrich(w, WindowState(samples=samples), 7, now, UTC)
    assert wf.recent_per_hour is None
    assert forecast(replace(w, recent_per_hour=5.0), now, UTC) is None
    assert forecast_text(wf, now, UTC) is None and forecast_alert(wf, now, UTC) is None
    alerts, _ = evaluate([w], Settings(thresholds_long=[], daily_enabled=False),
                         {w.key: WindowState(resets_at=w.resets_at.isoformat(), samples=samples)}, now, UTC)
    assert alerts == []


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


def test_enrich_and_info_rows():   # rev. 6: enrich_all (mai usata) tolta, gli stessi casi con enrich
    info = Window("cursor", "cursor:credits", "Crediti", 0.0, None, None, note="10 $")
    ws = [enrich(w, None, 5, HALF, UTC) for w in (week(40.0), session(10.0, HALF + timedelta(hours=2)), info)]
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
