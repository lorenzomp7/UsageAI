"""Quota non usata prima del reset (mod. 5) e ore di silenzio (mod. 38).

Stessi casi di android/app/src/test/.../QuotaSilenzioTest.kt. Pulsanti e gruppi (mod. 26) ci sono solo su Android.
"""
import json
import os
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import quiet, storage
from usageai.core import Alert, Settings, Window, WindowState, evaluate, unused_alert
from usageai.providers import Provider

NOW = datetime(2026, 11, 27, 12, 0, tzinfo=timezone.utc)   # venerdì
H5 = timedelta(hours=5)
WEEK = timedelta(days=7)


def only_unused(enabled=True, **kw) -> Settings:
    """Tutto spento tranne la quota non usata."""
    base = dict(short_enabled=False, thresholds_short=[], long_enabled=False, thresholds_long=[],
                pace_enabled=False, daily_enabled=False, forecast_enabled=False,
                reset_alerts_enabled=False, unused_alerts_enabled=enabled)
    return Settings(**{**base, **kw})


def week(util, resets_at):
    return Window("claude", "claude:seven_day", "Settimana", util, resets_at, WEEK)


def session(util, resets_at):
    return Window("claude", "claude:five_hour", "Sessione 5 ore", util, resets_at, H5)


def step(state, window, now, settings=None):
    return evaluate([window], settings or only_unused(), state, now, tz=timezone.utc)


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        if os.environ.get("CI"):
            pytest.fail("fuso Europe/Rome non disponibile: in CI serve il pacchetto tzdata")
        pytest.skip("fuso Europe/Rome non disponibile")


def rome(y, mo, d, hh, mm):
    return datetime(y, mo, d, hh, mm, tzinfo=_rome())


# ---------- mod. 5: quota non usata ----------

def test_week_at_35_percent_ten_hours_before_reset_alerts():
    reset = NOW + timedelta(hours=10)
    alerts, state = step({}, week(35, reset), NOW)
    assert len(alerts) == 1
    a = alerts[0]
    assert a.key == "claude:seven_day:unused"
    assert a.title == "Claude · Settimana: ancora 65% da usare"
    assert a.text == "Reset ven 22:00 (tra 10 h 0 min). Quello che non usi prima del reset va perso."
    assert a.critical is False
    assert state["claude:seven_day"].unused_notified is True


def test_week_at_70_percent_no_alert():
    assert step({}, week(70, NOW + timedelta(hours=10)), NOW)[0] == []


def test_one_alert_per_window_and_again_in_the_next_window():
    reset = NOW + timedelta(hours=10)
    alerts, state = step({}, week(35, reset), NOW)
    assert len(alerts) == 1
    alerts, state = step(state, week(36, reset), NOW + timedelta(hours=1))
    assert alerts == []
    # finestra nuova: a 10 ore dal reset successivo l'avviso può tornare
    nxt = reset + WEEK
    alerts, state = step(state, week(5, nxt), reset + timedelta(minutes=5))
    assert alerts == []
    assert state["claude:seven_day"].unused_notified is False
    alerts, state = step(state, week(20, nxt), nxt - timedelta(hours=10))
    assert [a.title for a in alerts] == ["Claude · Settimana: ancora 80% da usare"]


def test_exactly_twelve_hours_alerts_thirteen_does_not():
    assert len(step({}, week(35, NOW + timedelta(hours=12)), NOW)[0]) == 1
    assert step({}, week(35, NOW + timedelta(hours=13)), NOW)[0] == []


def test_exactly_forty_percent_left_is_not_enough():
    assert step({}, week(60, NOW + timedelta(hours=10)), NOW)[0] == []
    assert len(step({}, week(59, NOW + timedelta(hours=10)), NOW)[0]) == 1


def test_session_thresholds():
    alerts, _ = step({}, session(40, NOW + timedelta(minutes=50)), NOW)
    assert [(a.key, a.title) for a in alerts] == [("claude:five_hour:unused", "Claude · Sessione 5 ore: ancora 60% da usare")]
    assert step({}, session(40, NOW + timedelta(minutes=61)), NOW)[0] == []
    assert step({}, session(55, NOW + timedelta(minutes=50)), NOW)[0] == []


def test_no_alert_after_forecast_when_off_or_without_reset():
    reset = NOW + timedelta(hours=10)
    forecast = {"claude:seven_day": WindowState(resets_at=reset.isoformat(), forecast_notified=True)}
    assert step(forecast, week(35, reset), NOW)[0] == []
    assert step({}, week(35, reset), NOW, only_unused(False))[0] == []
    info = Window("cursor", "cursor:credits", "Crediti", 0.0, reset, None, note="10 €")
    assert unused_alert(info, NOW, only_unused()) is None
    assert step({}, week(35, None), NOW)[0] == []
    assert unused_alert(week(35, NOW - timedelta(minutes=1)), NOW, only_unused()) is None


def test_no_alert_on_a_suspicious_drop_before_the_reset():
    # Risposta difettosa: nella stessa finestra il consumo crolla da 90 a 35 prima del reset.
    reset = NOW + timedelta(hours=10)
    before = {"claude:seven_day": WindowState(resets_at=reset.isoformat(), last_util=90.0)}
    for reset_on in (False, True):
        alerts, state = step(before, week(35, reset), NOW, only_unused(reset_alerts_enabled=reset_on))
        assert not [a for a in alerts if a.key.endswith(":unused")], reset_on
        assert state["claude:seven_day"].unused_notified is False
    # Due letture difettose di seguito, con l'avviso di reset spento: l'ultimo consumo vero (90) resta.
    _, state = step(before, week(35, reset), NOW)
    assert state["claude:seven_day"].last_util == 90.0
    alerts, state = step(state, week(36, reset), NOW + timedelta(minutes=15))
    assert alerts == []
    assert state["claude:seven_day"].last_util == 90.0
    # Lettura di nuovo vera (92%): niente calo, l'ultimo consumo si aggiorna e la quota libera è poca.
    alerts, state = step(state, week(92, reset), NOW + timedelta(minutes=30))
    assert alerts == [] and state["claude:seven_day"].last_util == 92.0
    # Un calo piccolo (meno di 30 punti) non è sospetto: con quota libera sufficiente l'avviso arriva.
    small = {"claude:seven_day": WindowState(resets_at=reset.isoformat(), last_util=50.0)}
    assert [a.key for a in step(small, week(35, reset), NOW)[0]] == ["claude:seven_day:unused"]


def test_custom_thresholds():
    s = only_unused(unused_long_hours=24, unused_long_pct=70)
    assert len(step({}, week(25, NOW + timedelta(hours=20)), NOW, s)[0]) == 1
    assert step({}, week(35, NOW + timedelta(hours=20)), NOW, s)[0] == []


def test_unused_notified_survives_save_and_load(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    _, state = step({}, week(35, NOW + timedelta(hours=10)), NOW)
    storage.save_state(state, {})
    back, _ = storage.load_state()
    assert back["claude:seven_day"].unused_notified is True
    # stato vecchio senza il campo: False
    (tmp_path / "UsageAI" / "state.json").write_text(json.dumps({"windows": {"claude:seven_day": {}}}), encoding="utf-8")
    back, _ = storage.load_state()
    assert back["claude:seven_day"].unused_notified is False


def test_settings_are_loaded_with_limits(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = storage.load_settings()
    assert (s.unused_alerts_enabled, s.unused_long_hours, s.unused_long_pct, s.unused_short_minutes,
            s.unused_short_pct, s.quiet_enabled, s.quiet_start, s.quiet_end) == (False, 12, 40, 60, 50, False, 23, 7)
    storage.save_settings(Settings(unused_alerts_enabled=True, unused_long_hours=24, quiet_enabled=True,
                                   quiet_start=22, quiet_end=6))
    s = storage.load_settings()
    assert (s.unused_alerts_enabled, s.unused_long_hours, s.quiet_enabled, s.quiet_start, s.quiet_end) == \
        (True, 24, True, 22, 6)
    # valori fuori dai limiti o del tipo sbagliato: restano quelli di default
    (tmp_path / "UsageAI" / "config.json").write_text(json.dumps({
        "unused_long_hours": 49, "unused_long_pct": 0, "unused_short_minutes": 4, "unused_short_pct": True,
        "quiet_start": 24, "quiet_end": -1, "quiet_enabled": "sì"}), encoding="utf-8")
    s = storage.load_settings()
    assert (s.unused_long_hours, s.unused_long_pct, s.unused_short_minutes, s.unused_short_pct,
            s.quiet_start, s.quiet_end, s.quiet_enabled) == (12, 40, 60, 50, 23, 7, False)


# ---------- mod. 38: ore di silenzio ----------

NIGHT = Settings(quiet_enabled=True, quiet_start=23, quiet_end=7)


def test_is_quiet_across_midnight():
    tz = _rome()
    assert quiet.is_quiet(rome(2026, 11, 27, 2, 0), 23, 7, tz)
    assert not quiet.is_quiet(rome(2026, 11, 27, 7, 0), 23, 7, tz)
    assert not quiet.is_quiet(rome(2026, 11, 27, 22, 59), 23, 7, tz)
    assert quiet.is_quiet(rome(2026, 11, 27, 23, 0), 23, 7, tz)
    assert quiet.is_quiet(rome(2026, 11, 27, 12, 0), 9, 17, tz)
    assert not quiet.is_quiet(rome(2026, 11, 27, 17, 0), 9, 17, tz)
    assert not quiet.is_quiet(rome(2026, 11, 27, 2, 0), 7, 7, tz)


def test_threshold_at_2_is_queued_and_summarised_at_7():
    tz = _rome()
    alert = Alert("claude:seven_day", "Claude · Settimana: 80% (soglia 75%)", "reset …")
    post, queue, flushed = quiet.route([alert], [], rome(2026, 11, 27, 2, 0), NIGHT, tz)
    assert post == [] and len(queue) == 1 and flushed == []
    post, queue, flushed = quiet.route([], queue, rome(2026, 11, 27, 7, 0), NIGHT, tz)
    assert post == [] and queue == [] and len(flushed) == 1
    assert quiet.summary(flushed) == ("UsageAI: 1 avviso durante le ore di silenzio",
                                      "Claude · Settimana: 80% (soglia 75%)")
    assert quiet.summary([]) is None


def test_critical_alert_passes_at_2():
    tz = _rome()
    crit = Alert("claude:five_hour:forecast", "Finisci prima del reset", "…", critical=True)
    normal = Alert("claude:seven_day", "Soglia", "…")
    post, queue, _ = quiet.route([crit, normal], [], rome(2026, 11, 27, 2, 0), NIGHT, tz)
    assert post == [crit]
    assert [e["key"] for e in queue] == ["claude:seven_day"]


def test_outside_quiet_hours_everything_passes():
    tz = _rome()
    a = Alert("claude:seven_day", "Soglia", "…")
    assert quiet.route([a], [], rome(2026, 11, 27, 12, 0), NIGHT, tz) == ([a], [], [])
    off = Settings(quiet_enabled=False, quiet_start=23, quiet_end=7)
    assert quiet.route([a], [], rome(2026, 11, 27, 2, 0), off, tz) == ([a], [], [])


def test_queue_same_key_old_items_and_summary_lines():
    tz = _rome()
    t = rome(2026, 11, 27, 2, 0)
    _, queue, _ = quiet.route([Alert("k", "primo", "")], [], t, NIGHT, tz)
    _, queue, _ = quiet.route([Alert("k", "secondo", "")], queue, t + timedelta(minutes=15), NIGHT, tz)
    assert [e["title"] for e in queue] == ["secondo"]
    # più vecchio di 24 ore: scartato
    old = {"key": "vecchio", "title": "vecchio", "text": "", "at": (t - timedelta(hours=25)).timestamp()}
    fresh = {"key": "nuovo", "title": "nuovo", "text": "", "at": (t - timedelta(hours=23)).timestamp()}
    _, queue, _ = quiet.route([], [old, fresh], t, NIGHT, tz)
    assert [e["key"] for e in queue] == ["nuovo"]
    # alla fine del silenzio esce solo quello ancora valido
    night1 = {"key": "notte", "title": "notte", "text": "", "at": (t - timedelta(hours=1)).timestamp()}
    _, _, flushed = quiet.route([], [old, night1], rome(2026, 11, 27, 8, 0), NIGHT, tz)
    assert [e["key"] for e in flushed] == ["notte"]
    # 7 elementi: 5 righe più «…e altri 2»
    seven = [{"key": f"k{i}", "title": f"Avviso {i}", "text": "", "at": t.timestamp()} for i in range(1, 8)]
    title, text = quiet.summary(seven)
    assert title == "UsageAI: 7 avvisi durante le ore di silenzio"
    assert text.split("\n") == ["Avviso 1", "Avviso 2", "Avviso 3", "Avviso 4", "Avviso 5", "…e altri 2"]


def test_queued_alerts_remember_their_window_and_are_dropped_when_stale():
    tz = _rome()
    t = rome(2026, 11, 27, 2, 0)
    reset = rome(2026, 11, 27, 9, 0)
    _, queue, _ = quiet.route([Alert("claude:seven_day:pace", "Veloce", ""), Alert("codex:primary", "Codex", "")],
                              [], t, NIGHT, tz, windows=[week(80, reset)])
    assert [e["window"] for e in queue] == ["claude:seven_day", None]
    assert quiet.parse_datetime(queue[0]["resets_at"]) == reset and queue[1]["resets_at"] is None
    # alle 8 il reset delle 9 non è ancora passato: restano tutti e due
    assert len(quiet.drop_stale(queue, rome(2026, 11, 27, 8, 0))) == 2
    # alle 10 il reset è passato: l'avviso della settimana non vale più, quello senza finestra resta
    assert [e["key"] for e in quiet.drop_stale(queue, rome(2026, 11, 27, 10, 0))] == ["codex:primary"]


def test_expired_credits_alert_is_dropped_from_the_summary():
    """Mod. 52: l'avviso «crediti in scadenza» messo in coda di notte non entra nel riassunto se i crediti
    sono già scaduti alla fine del silenzio (usa expires_at della riga)."""
    tz = _rome()
    t = rome(2026, 11, 27, 2, 0)
    exp = rome(2026, 11, 27, 6, 30)
    row = Window("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, None, None,
                 note="4,20 $ scadono il 27/11", expires_at=exp)
    key = f"perplexity:expiring:{int(exp.timestamp())}"
    _, queue, _ = quiet.route([Alert(key, "Perplexity: crediti in scadenza", ""), Alert("codex:primary", "Codex", "")],
                              [], t, NIGHT, tz, windows=[row])
    assert [e["window"] for e in queue] == ["perplexity:expiring", None]
    assert quiet.parse_datetime(queue[0]["expires_at"]) == exp and queue[0]["resets_at"] is None
    assert len(quiet.drop_stale(queue, rome(2026, 11, 27, 6, 29))) == 2
    assert [e["key"] for e in quiet.drop_stale(queue, rome(2026, 11, 27, 6, 30))] == ["codex:primary"]
    _, _, flushed = quiet.route([], queue, rome(2026, 11, 27, 7, 0), NIGHT, tz)
    assert quiet.summary(quiet.drop_stale(flushed, rome(2026, 11, 27, 7, 0))) == (
        "UsageAI: 1 avviso durante le ore di silenzio", "Codex")


def test_dst_change_october_2026():
    tz = _rome()
    # 25/10/2026: alle 03:00 di ora legale si torna alle 02:00, quindi le 02:30 ci sono due volte.
    first = datetime(2026, 10, 25, 0, 30, tzinfo=timezone.utc)    # 02:30 ora legale
    second = datetime(2026, 10, 25, 1, 30, tzinfo=timezone.utc)   # 02:30 ora solare
    assert first.astimezone(tz).hour == 2 and second.astimezone(tz).hour == 2
    assert quiet.is_quiet(first, 23, 7, tz)
    assert quiet.is_quiet(second, 23, 7, tz)
    assert not quiet.is_quiet(datetime(2026, 10, 25, 6, 0, tzinfo=timezone.utc), 23, 7, tz)   # 07:00 ora solare


def test_queue_file(tmp_path):
    q = [{"key": "claude:seven_day", "title": "Titolo «è»", "text": "testo\nsu due righe", "at": 1_700_000_000.0,
          "window": "claude:seven_day", "resets_at": "2026-11-27T08:00:00+00:00", "expires_at": None},
         {"key": "perplexity:expiring:1", "title": "Crediti", "text": "", "at": 1.0, "window": "perplexity:expiring",
          "resets_at": None, "expires_at": "2026-11-29T08:00:00+00:00"}]
    quiet.save_queue(tmp_path, q)
    assert quiet.load_queue(tmp_path) == q
    # coda salvata prima dei campi window, resets_at ed expires_at: si legge lo stesso
    (tmp_path / quiet.QUEUE_FILE).write_text('[{"key": "k", "title": "T", "text": "", "at": 5}]', encoding="utf-8")
    assert quiet.load_queue(tmp_path) == [{"key": "k", "title": "T", "text": "", "at": 5.0, "window": None,
                                           "resets_at": None, "expires_at": None}]
    assert quiet.load_queue(tmp_path / "manca") == []
    (tmp_path / quiet.QUEUE_FILE).write_text("non json", encoding="utf-8")
    assert quiet.load_queue(tmp_path) == []
    (tmp_path / quiet.QUEUE_FILE).write_text('[{"key": "x"}, 3, {"key": "y", "title": "Y", "at": true}]', encoding="utf-8")
    assert quiet.load_queue(tmp_path) == []


# ---------- l'app: coda salvata e riassunto nel fumetto ----------

class FakeTray:
    """Come pystray su Windows: oltre 255 caratteri di testo o 63 di titolo la notifica non parte."""

    def __init__(self, fail=False):
        self.notes, self.fail = [], fail

    def notify(self, text, title):
        if self.fail or len(text) > 255 or len(title) > 63:
            raise ValueError("stringa troppo lunga")
        self.notes.append((title, text))

    def update_menu(self):
        pass


class FakeProvider(Provider):
    id, name = "claude", "Claude"

    def __init__(self, windows):
        self.windows = windows

    def auto_credential(self):
        return None

    def fetch(self, credential, http, cache):
        return self.windows


def _app(tmp_path, monkeypatch, windows, settings):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")
    storage.save_settings(settings)
    tray = FakeTray()
    return app_mod.UsageApp(providers=[FakeProvider(windows)], http=object(), tray=tray), tray


def test_app_queues_at_night_and_summarises_after(tmp_path, monkeypatch):
    # Ore di silenzio che coprono l'ora attuale; solo le soglie accese, così l'avviso è uno solo.
    h = datetime.now().astimezone().hour
    settings = Settings(pace_enabled=False, forecast_enabled=False, daily_enabled=False,
                        quiet_enabled=True, quiet_start=h, quiet_end=(h + 1) % 24)
    a, tray = _app(tmp_path, monkeypatch, [Window("claude", "claude:seven_day", "Settimana", 80.0,
                                                  datetime.now(timezone.utc) + timedelta(days=3), WEEK)], settings)
    a.check_once()
    if not quiet.is_quiet(datetime.now(timezone.utc), settings.quiet_start, settings.quiet_end):
        pytest.skip("l'ora è cambiata durante il test")
    assert tray.notes == []
    assert [e["key"] for e in quiet.load_queue(storage.data_dir())] == ["claude:seven_day"]

    # Riavvio dell'app a silenzio finito: la coda salvata arriva come riassunto, una volta sola.
    later = Settings(quiet_enabled=True, quiet_start=(h + 2) % 24, quiet_end=(h + 3) % 24)
    b, tray2 = _app(tmp_path, monkeypatch, [], later)
    b.deliver([], datetime.now(timezone.utc))
    assert tray2.notes == [("UsageAI: 1 avviso durante le ore di silenzio", "Claude · Settimana: 80% (soglia 75%)")]
    assert quiet.load_queue(storage.data_dir()) == []
    b.deliver([], datetime.now(timezone.utc))
    assert len(tray2.notes) == 1


def test_app_with_notifications_off_queues_nothing(tmp_path, monkeypatch):
    h = datetime.now().astimezone().hour
    settings = Settings(notifications_enabled=False, quiet_enabled=True, quiet_start=h, quiet_end=(h + 1) % 24)
    a, tray = _app(tmp_path, monkeypatch, [], settings)
    a.deliver([Alert("claude:seven_day", "Soglia", "…")], datetime.now(timezone.utc))
    assert tray.notes == []
    assert quiet.load_queue(storage.data_dir()) == []


def test_settings_window_saves_unused_and_quiet_fields(monkeypatch):
    """La finestra Impostazioni mostra e salva i campi nuovi; quelli che non mostra restano come sono."""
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
    start = Settings(forecast_enabled=False, unused_alerts_enabled=True, unused_long_hours=24, unused_long_pct=30,
                     unused_short_minutes=90, unused_short_pct=60, quiet_enabled=True, quiet_start=22, quiet_end=6)
    try:
        settings_ui.open_settings(start, PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=lambda s, c, a: saved.append(s), _autoclose_ms=5000)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    assert len(saved) == 1
    s = saved[0]
    assert (s.unused_alerts_enabled, s.unused_long_hours, s.unused_long_pct, s.unused_short_minutes,
            s.unused_short_pct, s.quiet_enabled, s.quiet_start, s.quiet_end) == (True, 24, 30, 90, 60, True, 22, 6)
    assert s.forecast_enabled is False


def test_long_summary_is_cut_to_the_windows_limits(tmp_path, monkeypatch):
    long_titles = [f"Claude · Finestra con un nome molto lungo numero {i}: 80% (soglia 75%)" for i in range(7)]
    monkeypatch.setenv("APPDATA", str(tmp_path))
    queue = [{"key": f"k{i}", "title": t, "text": "", "at": datetime.now(timezone.utc).timestamp(),
              "window": None, "resets_at": None} for i, t in enumerate(long_titles)]
    quiet.save_queue(storage.data_dir(), queue)
    h = datetime.now().astimezone().hour
    b, tray = _app(tmp_path, monkeypatch, [], Settings(quiet_enabled=True, quiet_start=(h + 2) % 24,
                                                         quiet_end=(h + 3) % 24))
    b.deliver([], datetime.now(timezone.utc))
    assert len(tray.notes) == 1
    title, text = tray.notes[0]
    assert title == "UsageAI: 7 avvisi durante le ore di silenzio"
    assert len(text) == 255 and text.endswith("…")
    assert text.startswith(long_titles[0] + "\n")
    assert quiet.load_queue(storage.data_dir()) == []
    # titolo troppo lungo: tagliato a 63 con «…»
    assert b.notify("x" * 100, "testo") and tray.notes[-1][0] == "x" * 62 + "…"
    assert app_mod._fit("ab😀cd", 4) == "ab…"   # l'emoji vale 2 unità UTF-16, come per Windows


def test_queue_is_kept_if_the_summary_does_not_go_out(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    item = {"key": "k", "title": "Soglia", "text": "", "at": datetime.now(timezone.utc).timestamp(),
            "window": None, "resets_at": None, "expires_at": None}
    quiet.save_queue(storage.data_dir(), [item])
    h = datetime.now().astimezone().hour
    b, _ = _app(tmp_path, monkeypatch, [], Settings(quiet_enabled=True, quiet_start=(h + 2) % 24, quiet_end=(h + 3) % 24))
    b.tray = FakeTray(fail=True)
    b.deliver([], datetime.now(timezone.utc))
    assert quiet.load_queue(storage.data_dir()) == [item]
    b.tray = FakeTray()
    b.deliver([], datetime.now(timezone.utc))
    assert [n[0] for n in b.tray.notes] == ["UsageAI: 1 avviso durante le ore di silenzio"]
    assert quiet.load_queue(storage.data_dir()) == []


def test_queue_is_flushed_even_without_active_services(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    item = {"key": "k", "title": "Soglia", "text": "", "at": datetime.now(timezone.utc).timestamp(),
            "window": None, "resets_at": None}
    quiet.save_queue(storage.data_dir(), [item])
    h = datetime.now().astimezone().hour
    b, tray = _app(tmp_path, monkeypatch, [], Settings(quiet_enabled=True, quiet_start=(h + 2) % 24,
                                                         quiet_end=(h + 3) % 24))
    b.providers = []
    assert b.check_once() == []
    assert tray.notes == [("UsageAI: 1 avviso durante le ore di silenzio", "Soglia")]


def test_stale_queued_alert_is_not_summarised(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    past = (datetime.now(timezone.utc) - timedelta(hours=1)).isoformat()
    item = {"key": "claude:seven_day", "title": "Soglia", "text": "",
            "at": datetime.now(timezone.utc).timestamp(), "window": "claude:seven_day", "resets_at": past}
    quiet.save_queue(storage.data_dir(), [item])
    h = datetime.now().astimezone().hour
    b, tray = _app(tmp_path, monkeypatch, [], Settings(quiet_enabled=True, quiet_start=(h + 2) % 24,
                                                         quiet_end=(h + 3) % 24))
    b.deliver([], datetime.now(timezone.utc))
    assert tray.notes == []
    assert quiet.load_queue(storage.data_dir()) == []
