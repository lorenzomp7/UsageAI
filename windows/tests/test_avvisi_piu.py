"""Avvisi e righe in più della quarta tornata (B2): dato fermo (7), scadenza dei reset di Codex (46),
prossimi reset (49), riserva (43), molto spazio (58), riepilogo del lunedì (44), intervallo della previsione (55),
Codex Analytics parte A (45).

Stessi casi di android/app/src/test/.../AvvisiPiuTest.kt.
"""
import os
from pathlib import Path
from dataclasses import replace
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import dato_fermo, storage
from usageai.core import Window
from usageai.providers import ApiError, Provider

UTC = timezone.utc
NOW = datetime(2026, 11, 27, 12, 0, tzinfo=UTC)
H5 = timedelta(hours=5)
WEEK = timedelta(days=7)


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        if os.environ.get("CI"):
            pytest.fail("fuso Europe/Rome non disponibile: in CI serve il pacchetto tzdata")
        pytest.skip("fuso Europe/Rome non disponibile")


def session(util, resets_at, key="claude:five_hour", provider="claude"):
    return Window(provider, key, "Sessione 5 ore", util, resets_at, H5)


def week(util, resets_at, key="claude:seven_day", provider="claude"):
    return Window(provider, key, "Settimana", util, resets_at, WEEK)


# ---------- mod. 7: dato fermo ----------

M30 = timedelta(minutes=30)


def test_stale_text():
    assert dato_fermo.testo(NOW - timedelta(minutes=45), NOW, M30) == "dato di 45 min fa"
    assert dato_fermo.testo(NOW - timedelta(hours=2, minutes=59), NOW, M30) == "dato di 2 h fa"
    assert dato_fermo.testo(NOW - timedelta(hours=47, minutes=59), NOW, M30) == "dato di 47 h fa"
    assert dato_fermo.testo(NOW - timedelta(hours=50), NOW, M30, UTC) == "dato del 25/11 10:00"
    assert dato_fermo.testo(NOW - timedelta(minutes=29), NOW, M30) is None
    assert dato_fermo.testo(None, NOW, M30) is None
    assert dato_fermo.testo(NOW + timedelta(minutes=40), NOW, M30) is None   # orologio indietro


def test_stale_min_age():
    assert dato_fermo.min_age(15) == timedelta(minutes=30)
    assert dato_fermo.min_age(2) == timedelta(minutes=10)   # almeno 10 minuti


def test_window_has_error():
    w = session(40, NOW)
    assert dato_fermo.ha_errore(w, {"claude": "x"})
    assert not dato_fermo.ha_errore(w, {"codex": "x"})
    extra = session(40, NOW, key="claude:@2:five_hour")
    assert dato_fermo.ha_errore(extra, {"claude:@2": "x"})
    assert not dato_fermo.ha_errore(extra, {"claude": "x"})   # l'errore del principale non tocca l'account in più
    assert not dato_fermo.ha_errore(w, {"claude:@2": "x"})


def test_timbra():
    ws = dato_fermo.timbra([session(10, NOW), week(20, NOW)], NOW)
    assert all(w.fetched_at == NOW for w in ws)


class _Flaky(Provider):
    def __init__(self, result):
        self.id, self.name, self.result, self.fail = "claude", "Claude", result, False

    def auto_credential(self):
        return None

    def fetch(self, credential, http, cache):
        if self.fail:
            raise ApiError("rete assente")
        return self.result


def _app(tmp_path, monkeypatch, providers):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")

    class Tray:
        def notify(self, *_):
            pass

        def update_menu(self):
            pass
    return app_mod.UsageApp(providers=providers, http=object(), tray=Tray())


def test_menu_says_how_old_the_data_is(tmp_path, monkeypatch):
    now = datetime.now(UTC)
    p = _Flaky([week(63.0, now + timedelta(days=2))])
    a = _app(tmp_path, monkeypatch, [p])
    a.check_once()
    assert a.windows["claude"][0].fetched_at is not None
    assert not any("dato di" in line for line in a.menu_lines())
    p.fail = True
    a.check_once()
    # il dato resta con la sua ora vera: lo porto indietro di 2 ore
    a.windows["claude"] = [replace(w, fetched_at=now - timedelta(hours=2, minutes=5)) for w in a.windows["claude"]]
    lines = a.menu_lines()
    assert any(line.startswith("   Settimana: 63% · ") and line.endswith(" (dato di 2 h fa)") for line in lines), lines
    p.fail = False
    a.check_once()
    assert not any("dato di" in line for line in a.menu_lines())


# ---------- mod. 46: scadenza dei reset di Codex ----------

import json  # noqa: E402
from pathlib import Path  # noqa: E402

from usageai import saldi  # noqa: E402
from usageai.providers import codex  # noqa: E402

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures"


def fixture(path):
    return json.loads((FIXTURES / path).read_text(encoding="utf-8"))


RESET_FX = "codex/wham-reset-credits.CodexRateLimitResetCreditsTests_swift.json"


def test_codex_reset_first_expiry_skips_expired_and_unknown():
    july1 = datetime(2026, 7, 1, tzinfo=UTC)
    data = fixture(RESET_FX)
    assert codex.reset_first_expiry(data, july1) == datetime(2026, 7, 12, 4, 3, 43, 263391, tzinfo=UTC)
    assert codex.reset_first_expiry(data, datetime(2026, 8, 1, tzinfo=UTC)) is None
    bad = {"credits": [{"status": "available", "expires_at": "2026-07-12T00:00:00Z"}], "available_count": -1}
    assert codex.reset_first_expiry(bad, july1) is None
    assert codex.reset_first_expiry({"credits": []}, july1) is None
    assert codex.reset_first_expiry("non json", july1) is None


def test_with_reset_expiry_rewrites_only_resets_row(monkeypatch):
    monkeypatch.setattr(codex, "_date", lambda dt: dt.astimezone(UTC).strftime("%d/%m") if dt else "")
    exp = datetime(2026, 12, 12, 10, 0, tzinfo=UTC)
    resets = Window("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, None, None, note="1")
    credits = Window("codex", "codex:credits", "Crediti ChatGPT", 0.0, None, None, note="5 rimasti")
    out = {w.key: w for w in codex.with_reset_expiry([resets, credits], exp)}
    assert out["codex:resets"].note == "1 (il primo scade il 12/12)"
    assert out["codex:resets"].expires_at == exp
    assert out["codex:credits"] == credits
    assert codex.with_reset_expiry([resets], None) == [resets]


def test_codex_resets_use_expiry_alert(monkeypatch):
    monkeypatch.setattr(codex, "_date", lambda dt: dt.astimezone(UTC).strftime("%d/%m") if dt else "")
    exp = NOW + timedelta(hours=70)
    ws = codex.with_reset_expiry(
        [Window("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, None, None, note="1")], exp)
    alerts, keys = saldi.expiry_alerts(ws, NOW, True, set())
    assert [a.title for a in alerts] == ["ChatGPT/Codex: reset dei limiti disponibili"]
    assert alerts[0].text == "1 (il primo scade il 30/11) (tra 2 g 22 h). Usali prima che scadano."
    assert keys == {f"codex:resets:{int(exp.timestamp())}"}
    assert saldi.expiry_alerts(ws, NOW, False, set())[0] == []


def test_app_server_resets_have_expires_at():
    ws = {w.key: w for w in codex.parse_app_server(fixture("codex/app-server-rateLimits-read.rate_limits_rs.json"))}
    assert ws["codex:resets"].expires_at == datetime.fromtimestamp(1784246400, UTC)


class _Http:
    """Risponde a wham/usage e (se c'è) a rate-limit-reset-credits; ricorda gli indirizzi chiesti."""
    def __init__(self, usage, resets=None, status=200):
        self.usage, self.resets, self.status, self.urls = usage, resets, status, []

    def get(self, url, headers=None, timeout=None):
        self.urls.append(url)

        class R:
            pass
        r = R()
        if "auth/session" in url:
            r.status_code, r.text = 200, json.dumps({"accessToken": "tok"})
        elif url == codex.RESET_CREDITS_URL:
            r.status_code, r.text = self.status, json.dumps(self.resets)
        else:
            r.status_code, r.text = 200, json.dumps(self.usage)
        return r


def _usage(with_resets: bool):
    data = {"rate_limit": {"primary_window": {"used_percent": 10, "limit_window_seconds": 18000,
                                              "reset_at": 1767225600}}}
    if with_resets:
        data["rate_limit_reset_credits"] = {"available_count": 1}
    return data


def test_web_fetch_asks_reset_credits_only_with_resets():
    future = (datetime.now(UTC) + timedelta(days=5)).isoformat()
    resets = {"credits": [{"id": "x", "status": "available", "expires_at": future}], "available_count": 1}
    http = _Http(_usage(True), resets)
    ws = {w.key: w for w in codex.CodexProvider(find_exe=lambda: None).fetch("a=b", http, {})}
    assert codex.RESET_CREDITS_URL in http.urls
    assert ws["codex:resets"].expires_at is not None and "(il primo scade il " in ws["codex:resets"].note
    http = _Http(_usage(False))
    codex.CodexProvider(find_exe=lambda: None).fetch("a=b", http, {})
    assert codex.RESET_CREDITS_URL not in http.urls
    # un errore della richiesta in più non toglie le finestre
    http = _Http(_usage(True), {"x": 1}, status=500)
    ws = {w.key: w for w in codex.CodexProvider(find_exe=lambda: None).fetch("a=b", http, {})}
    assert ws["codex:resets"].note == "1" and ws["codex:resets"].expires_at is None


# ---------- mod. 49: prossimi reset ----------

from usageai import prossimi_reset  # noqa: E402


def _five_services():
    # NOW = ven 27/11 12:00 UTC
    return [
        session(82, NOW.replace(hour=15)),                                         # oggi 15:00
        week(40, NOW + timedelta(days=1, hours=-3), key="codex:week", provider="codex"),   # domani 09:00
        session(10, NOW + timedelta(days=5), key="cursor:s", provider="cursor"),  # mer 02/12 12:00
        session(5, NOW + timedelta(days=5, hours=2), key="kimi:s", provider="kimi"),       # mer 02/12 14:00
        week(50, NOW - timedelta(hours=1), key="copilot:old", provider="copilot"),         # passato
        week(60, NOW + timedelta(days=8), key="gemini:far", provider="gemini"),             # oltre 7 giorni
        Window("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, NOW + timedelta(hours=1), None,
               note="1"),                                                                   # informativa
    ]


def test_upcoming_resets_grouped_by_day():
    groups = prossimi_reset.righe(_five_services(), NOW, UTC)
    assert [g for g, _ in groups] == ["Oggi", "Domani", "mer 02/12"]
    assert [t for _, t in groups[0][1]] == ["15:00 · Claude · Sessione 5 ore (82%)"]
    assert [t for _, t in groups[1][1]] == ["09:00 · ChatGPT/Codex · Settimana (40%)"]
    assert [t for _, t in groups[2][1]] == ["12:00 · Cursor · Sessione 5 ore (10%)", "14:00 · Kimi Code · Sessione 5 ore (5%)"]
    assert prossimi_reset.testi(_five_services(), NOW, UTC)[:2] == ["Oggi", "   15:00 · Claude · Sessione 5 ore (82%)"]


def test_upcoming_resets_limits_and_empty():
    many = [session(1, NOW + timedelta(minutes=10 + i), key=f"claude:s{i}") for i in range(30)]
    assert sum(len(r) for _, r in prossimi_reset.righe(many, NOW, UTC)) == 20
    assert prossimi_reset.righe([], NOW, UTC) == []
    assert prossimi_reset.testi([], NOW, UTC) == ["Nessun reset nei prossimi 7 giorni"]


def test_upcoming_resets_menu_items():
    class Item:
        def __init__(self, text, action, enabled=True):
            self.text, self.enabled = text, enabled

    class Pystray:
        MenuItem = Item

    class App:
        windows = {"claude": [session(50, datetime.now(UTC) + timedelta(hours=1))]}
    items = prossimi_reset.voci(App(), Pystray)
    assert items[0].text == "Oggi" or items[0].text == "Domani"
    assert all(not i.enabled for i in items)


# ---------- mod. 43: riserva settimanale ----------

from usageai import piu  # noqa: E402
from usageai.core import Settings  # noqa: E402

RESET_W = NOW + timedelta(days=2)


def _reserve(util, notified=frozenset(), reserve=20, now=NOW, resets_at=RESET_W):
    return piu.reserve_alerts([week(util, resets_at)], reserve, set(notified), now, UTC)


def test_reserve_alerts_at_75_then_80_once():
    alerts, keys = _reserve(74.9)
    assert alerts == []
    alerts, keys = _reserve(75.0, keys)
    assert [a.title for a in alerts] == ["Claude · Settimana: 5% prima della riserva"]
    assert alerts[0].text == "Sei al 75%: la riserva del 20% parte dall'80%. reset dom 12:00 (tra 2 g 0 h)"
    assert _reserve(77.0, keys)[0] == []                       # nessuna ripetizione
    alerts, keys = _reserve(81.0, keys)
    assert [a.title for a in alerts] == ["Claude · Settimana: sei nella riserva"]
    assert alerts[0].text == ("Sei all'81%: oltre questo punto usi il 20% tenuto per le emergenze. "
                              "reset dom 12:00 (tra 2 g 0 h)")
    assert _reserve(90.0, keys)[0] == []


def test_reserve_jump_gives_only_inside():
    _, keys = _reserve(70.0)
    alerts, keys = _reserve(85.0, keys)
    assert [a.title for a in alerts] == ["Claude · Settimana: sei nella riserva"]
    assert any(":riserva205:" in k for k in keys)


def test_reserve_keys_leave_after_reset_and_off_cases():
    _, keys = _reserve(81.0)
    assert len(keys) == 2
    later = RESET_W + timedelta(minutes=1)
    alerts, keys2 = piu.reserve_alerts([week(5.0, RESET_W + WEEK)], 20, keys, later, UTC)
    assert alerts == [] and keys2 == set()
    assert _reserve(95.0, reserve=0)[0] == []                  # riserva 0: niente
    alerts, _ = piu.reserve_alerts([session(95.0, NOW + H5)], 20, set(), NOW, UTC)
    assert alerts == []                                         # sessioni brevi escluse


def test_reserve_moving_reset_alerts_once():
    """Kimi (reset_in) e Gemini (pagina): il reset è «adesso + durata» e si sposta a ogni controllo. Quattro
    controlli a 15 minuti, e anche otto con 2 ore di spostamento in tutto: un avviso solo e le chiavi non crescono."""
    for checks in (4, 8):
        keys, n = set(), 0
        for i in range(checks):
            t = NOW + timedelta(minutes=15 * i)
            reset = (t + timedelta(days=3, hours=20)).replace(second=0)
            w = week(85.0, reset, key="kimi:weekly", provider="kimi")
            alerts, keys = piu.reserve_alerts([w], 20, keys, t, UTC)
            n += len(alerts)
        assert n == 1 and len(keys) == 2, (checks, n, keys)
        assert all(k.endswith(f":{int(reset.timestamp())}") for k in keys)   # chiavi spostate sull'ultimo reset
    # un reset lontano più di 30 minuti è un'altra finestra: si avvisa di nuovo
    _, keys = _reserve(85.0)
    assert [a.title for a in _reserve(85.0, keys, resets_at=RESET_W + timedelta(minutes=31))[0]] == \
        ["Claude · Settimana: sei nella riserva"]


def test_reserve_key_has_the_reserve_so_changing_it_rearms():
    alerts, keys = _reserve(72.0, reserve=30)
    assert [a.title for a in alerts] == ["Claude · Settimana: sei nella riserva"]
    assert keys == {f"claude:seven_day:riserva30:{int(RESET_W.timestamp())}",
                    f"claude:seven_day:riserva305:{int(RESET_W.timestamp())}"}
    alerts, keys = _reserve(86.0, keys, reserve=10, now=NOW + timedelta(hours=1))
    assert [a.title for a in alerts] == ["Claude · Settimana: 5% prima della riserva"]
    alerts, keys = _reserve(91.0, keys, reserve=10, now=NOW + timedelta(hours=2))
    assert [a.title for a in alerts] == ["Claude · Settimana: sei nella riserva"]


def test_reserve_rearms_after_true_drop_but_not_during_suspect_drop():
    _, keys = _reserve(85.0)
    # calo sospetto in corso (drop_since): le chiavi restano
    _, kept = piu.reserve_alerts([week(0.0, RESET_W)], 20, set(keys), NOW, UTC, suspicious={"claude:seven_day"})
    assert kept == keys
    # calo accettato (niente più drop_since): sotto le due soglie le chiavi escono e gli avvisi si riarmano
    alerts, keys = _reserve(40.0, keys)
    assert alerts == [] and keys == set()
    assert [a.title for a in _reserve(76.0, keys)[0]] == ["Claude · Settimana: 5% prima della riserva"]


def test_reserve_line():
    assert piu.reserve_line(week(63.0, RESET_W), 20) == "Riserva 20%: libera fino all'80% (ora 63%)"
    assert piu.reserve_line(week(84.0, RESET_W), 20) == "Sei nella riserva: 84% (libera fino all'80%)"
    assert piu.reserve_line(week(63.0, RESET_W), 30) == "Riserva 30%: libera fino al 70% (ora 63%)"
    assert piu.reserve_line(week(63.0, RESET_W), 0) is None
    assert piu.reserve_line(session(63.0, NOW + H5), 20) is None


def test_reserve_settings_saved_and_read(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    storage.save_settings(Settings(reserve_pct=20))
    assert storage.load_settings().reserve_pct == 20
    for bad in (15, True, "20", None):
        (storage.data_dir() / "config.json").write_text(json.dumps({"reserve_pct": bad}), encoding="utf-8")
        assert storage.load_settings().reserve_pct == 0, bad


def test_reserve_in_app_and_menu(tmp_path, monkeypatch):
    now = datetime.now(UTC)
    p = _Flaky([week(82.0, now + timedelta(days=2))])
    a = _app(tmp_path, monkeypatch, [p])
    a.settings = replace(a.settings, reserve_pct=20)
    alerts = a.check_once()
    assert [x.title for x in alerts if "riserva" in x.title] == ["Claude · Settimana: sei nella riserva"]
    assert "      Sei nella riserva: 82% (libera fino all'80%)" in a.menu_lines()
    assert not [x for x in a.check_once() if "riserva" in x.title]   # salvato in caches["piu"]
    assert a.caches["piu"]["reserve_notified"]


def _save_settings_window(monkeypatch, settings):
    """Apre le Impostazioni, preme «Salva» e restituisce le impostazioni salvate e gli errori mostrati.

    Come in test_avvisi_reset.py: il command del pulsante «Salva» si intercetta e si chiama con after() dentro il
    mainloop vero (event_generate("<Return>") sul runner Windows non arriva dal secondo Tk in poi)."""
    tk = pytest.importorskip("tkinter")
    from usageai import settings_ui
    from usageai.providers import PROVIDERS
    saved, errors = [], []
    monkeypatch.setattr(settings_ui.messagebox, "showerror", lambda *a, **k: errors.append(a))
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
    try:
        settings_ui.open_settings(settings, PROVIDERS, {}, {}, autostart=False,
                                  on_save=lambda s, c, a: saved.append(s), _autoclose_ms=5000)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    return saved, errors


def test_settings_window_keeps_reserve(monkeypatch):
    saved, errors = _save_settings_window(monkeypatch, Settings(reserve_pct=20))
    assert errors == [] and [s.reserve_pct for s in saved] == [20]


# ---------- mod. 58: molto spazio nella sessione ----------

def _roomy(util, elapsed_h=3.0, notified=frozenset(), settings=None, now=NOW):
    w = session(util, now + H5 - timedelta(hours=elapsed_h))
    return piu.roomy_alerts([w], set(notified), now, settings or Settings(), UTC)


def test_roomy_alert_once_after_half_session():
    alerts, keys = _roomy(10.0)
    assert [a.title for a in alerts] == ["Claude · Sessione 5 ore: molto spazio"]
    assert alerts[0].text == "Solo il 10% usato e mancano 2 h al reset."
    assert alerts[0].key.endswith(":spazio") and keys == {alerts[0].key}
    assert _roomy(10.0, notified=keys)[0] == []                       # seconda volta nella stessa sessione
    assert _roomy(8.0, elapsed_h=2.83)[0][0].text == "Solo l'8% usato e mancano 2 h 10 min al reset."


def test_roomy_no_alert_cases():
    assert _roomy(30.0)[0] == []                                        # troppo uso
    assert _roomy(10.0, elapsed_h=2.0)[0] == []                         # prima di metà
    quiet = Settings(quiet_enabled=True, quiet_start=11, quiet_end=13)  # NOW = 12:00 UTC
    assert _roomy(10.0, settings=quiet)[0] == []                        # ore di silenzio: niente, nemmeno in coda
    alerts, _ = piu.roomy_alerts([week(1.0, NOW + timedelta(days=1))], set(), NOW, Settings(), UTC)
    assert alerts == []                                                 # periodi lunghi esclusi
    _, keys = _roomy(10.0)
    assert piu.roomy_alerts([], keys, NOW + timedelta(hours=3), Settings(), UTC)[1] == set()   # reset passato


def test_roomy_moving_reset_alerts_once():
    keys, n = set(), 0
    for i in range(4):
        t = NOW + timedelta(minutes=15 * i)
        w = Window("gemini", "gemini:s", "Sessione 5 ore", 5.0, (t + timedelta(hours=2)).replace(second=0), H5)
        alerts, keys = piu.roomy_alerts([w], keys, t, Settings(), UTC)
        n += len(alerts)
    assert n == 1 and len(keys) == 1


def test_roomy_skipped_during_suspect_drop():
    w = session(0.0, NOW + timedelta(hours=2))
    alerts, keys = piu.roomy_alerts([w], set(), NOW, Settings(), UTC, suspicious={"claude:five_hour"})
    assert alerts == [] and keys == set()


def test_roomy_in_app_skipped_with_drop_since(tmp_path, monkeypatch):
    from usageai.core import WindowState
    now = datetime.now(UTC)
    w = session(0.0, now + timedelta(hours=1))
    a = _app(tmp_path, monkeypatch, [])
    a.settings = replace(a.settings, roomy_alerts_enabled=True)
    a.windows = {"claude": [w]}
    a.state = {w.key: WindowState(resets_at=w.resets_at.isoformat(), drop_since=now.isoformat())}
    assert not [x for x in piu.avvisi(a, now) if "molto spazio" in x.title]
    a.state = {w.key: WindowState(resets_at=w.resets_at.isoformat())}
    assert [x.title for x in piu.avvisi(a, now) if "molto spazio" in x.title] == \
        ["Claude · Sessione 5 ore: molto spazio"]


def test_roomy_in_app_only_when_enabled(tmp_path, monkeypatch):
    now = datetime.now(UTC)
    p = _Flaky([session(5.0, now + timedelta(hours=1))])
    a = _app(tmp_path, monkeypatch, [p])
    assert not [x for x in a.check_once() if "molto spazio" in x.title]   # spento di default
    a.settings = replace(a.settings, roomy_alerts_enabled=True)
    assert [x.title for x in a.check_once() if "molto spazio" in x.title] == ["Claude · Sessione 5 ore: molto spazio"]
    assert not [x for x in a.check_once() if "molto spazio" in x.title]


def test_settings_window_keeps_roomy(monkeypatch):
    saved, errors = _save_settings_window(monkeypatch, Settings(roomy_alerts_enabled=True))
    assert errors == [] and [s.roomy_alerts_enabled for s in saved] == [True]


# ---------- mod. 44: riepilogo del lunedì ----------

from usageai.storico import Punto  # noqa: E402


def _rome_at(tz, y, mo, d, h, mi=0):
    return datetime(y, mo, d, h, mi, tzinfo=tz).astimezone(UTC)


def test_weekly_summary_due():
    rome = _rome()
    s = Settings()
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 8, 30), None, s, rome) == "2026-W49"
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 9, 59), None, s, rome) == "2026-W49"
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 10, 1), None, s, rome) == "2026-W49"   # rev. 6: dalle 8
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 7, 59), None, s, rome) is None
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 12, 1, 8, 30), None, s, rome) is None      # martedì
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 8, 30), "2026-W49", s, rome) is None   # già mandato
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 8, 30), "2026-W48", s, rome) == "2026-W49"
    quiet = Settings(quiet_enabled=True, quiet_start=23, quiet_end=9)
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 8, 30), None, quiet, rome) is None


def _week_points(tz):
    def p(d, h, key, u):
        return Punto(int(datetime(2026, 11, d, h, tzinfo=tz).timestamp()), key, u, None)
    c = "claude:seven_day"
    x = "codex:secondary_window"
    return [p(22, 20, c, 20.0), p(23, 12, c, 30.0), p(24, 12, c, 50.0), p(25, 12, c, 60.0), p(26, 12, c, 76.0),
            p(27, 12, c, 80.0), p(28, 12, c, 92.0), p(29, 12, c, 85.0), p(30, 8, c, 86.0),   # lunedì 30: settimana nuova
            p(23, 10, x, 10.0), p(25, 10, x, 20.0),
            p(24, 10, "claude:five_hour", 50.0)]


def test_weekly_summary_text():
    rome = _rome()
    now = _rome_at(rome, 2026, 11, 30, 8, 30)
    windows = [session(10.0, now + H5), week(86.0, now + timedelta(days=3)),
               week(20.0, now + timedelta(days=3), key="codex:secondary_window", provider="codex"),
               week(5.0, now + timedelta(days=3), key="cursor:week", provider="cursor")]   # senza storico
    a = piu.weekly_summary(_week_points(rome), windows, now, rome)
    assert a.key == "riepilogo:2026-W49:riepilogo" and a.title == "UsageAI: la tua settimana"
    assert a.text == ("Claude · Settimana: picco 92%, fine 85%, 2 giorni sopra la quota; "
                      "ChatGPT/Codex · Settimana: picco 20%, fine 20%, nessun giorno sopra la quota")
    assert piu.weekly_summary([], windows, now, rome) is None


def test_weekly_summary_in_app_once(tmp_path, monkeypatch):
    rome = _rome()
    now = _rome_at(rome, 2026, 11, 30, 8, 30)
    p = _Flaky([week(86.0, now + timedelta(days=3))])
    a = _app(tmp_path, monkeypatch, [p])
    a.windows = {"claude": p.result}
    monkeypatch.setattr(piu.storico, "punti", lambda folder: _week_points(rome))
    monkeypatch.setattr(piu, "weekly_summary_due",
                        lambda now_, last, settings, tz=None: None if last == "2026-W49" else "2026-W49")
    got = [x for x in piu.avvisi(a, now) if x.key.startswith("riepilogo:")]
    assert len(got) == 1 and a.caches["piu"]["monday_last"] == "2026-W49"
    assert not [x for x in piu.avvisi(a, now) if x.key.startswith("riepilogo:")]
    a.settings = replace(a.settings, weekly_summary_enabled=False)
    a.caches["piu"].pop("monday_last")
    assert not [x for x in piu.avvisi(a, now) if x.key.startswith("riepilogo:")]


def test_weekly_summary_counts_rise_over_peak_not_after_bad_drop():
    """60 → 0 → 60 → 61 con lo stesso reset: il giorno dopo il calo difettoso conta 1 punto, non 61."""
    rome = _rome()
    now = _rome_at(rome, 2026, 11, 30, 8, 30)
    reset = int((now + timedelta(days=3)).timestamp())

    def p(d, h, u):
        return Punto(int(datetime(2026, 11, d, h, tzinfo=rome).timestamp()), "claude:seven_day", u, reset)
    pts = [p(23, 9, 0.0), p(24, 9, 60.0), p(25, 9, 0.0), p(25, 10, 60.0), p(26, 9, 61.0)]
    a = piu.weekly_summary(pts, [week(61.0, now + timedelta(days=3))], now, rome)
    assert a.text == "Claude · Settimana: picco 61%, fine 61%, 1 giorno sopra la quota"   # solo il 24 (+60)


def test_weekly_summary_in_app_uses_work_days(tmp_path, monkeypatch):
    """Lun-ven: +17% al giorno sta sotto la quota del 20% (come le finestre già arricchite su Android), mentre con 7
    giorni (quota 14,29%) sarebbero 5 giorni sopra la quota."""
    rome = _rome()
    now = _rome_at(rome, 2026, 11, 30, 8, 30)
    reset = now + timedelta(days=4)
    w = week(10.0, reset)
    start_s = int((reset - WEEK).timestamp())
    pts, u = [], 0.0
    for d in range(23, 28):
        pts.append(Punto(int(datetime(2026, 11, d, 9, tzinfo=rome).timestamp()), w.key, u, start_s))
        u += 17
        pts.append(Punto(int(datetime(2026, 11, d, 17, tzinfo=rome).timestamp()), w.key, u, start_s))
    a = _app(tmp_path, monkeypatch, [])
    a.windows = {"claude": [w]}
    a.settings = replace(a.settings, work_days=5)
    monkeypatch.setattr(piu.storico, "punti", lambda folder: pts)
    monkeypatch.setattr(piu, "weekly_summary_due", lambda now_, last, settings, tz=None: "2026-W49")
    monkeypatch.setattr(piu, "weekly_summary",
                        lambda points, windows, now_, tz=None, _f=piu.weekly_summary: _f(points, windows, now_, rome))
    got = [x.text for x in piu.avvisi(a, now) if x.key.startswith("riepilogo:")]
    assert got == ["Claude · Settimana: picco 85%, fine 85%, nessun giorno sopra la quota"]
    assert piu.weekly_summary(pts, [w], now, rome).text.endswith("5 giorni sopra la quota")   # con 7 giorni


def test_settings_window_keeps_weekly_summary(monkeypatch):
    saved, errors = _save_settings_window(monkeypatch, Settings(weekly_summary_enabled=False))
    assert errors == [] and [s.weekly_summary_enabled for s in saved] == [False]


# ---------- mod. 55: intervallo della previsione ----------

import random  # noqa: E402

BASE = [0.0] * 24
for _h in (9, 10, 11, 12):
    BASE[_h] = 0.6
for _h in (14, 15, 16, 17, 18):
    BASE[_h] = 0.8
for _h in (20, 21, 22):
    BASE[_h] = 0.3
START = datetime(2026, 10, 1, tzinfo=UTC)   # giovedì; reset settimanali da qui
KEY = "claude:seven_day"


def _simulate(days=60, seed=7):
    """Una misura all'ora per `days` giorni (l'uso all'istante della misura; l'aumento dell'ora h arriva nella misura
    delle h+1): profilo orario con rumore (fattore del giorno e dell'ora), reset ogni 7 giorni. Restituisce i punti,
    l'uso a ogni ora e l'uso finale di ogni periodo (per reset)."""
    rnd = random.Random(seed)
    points, u = [], 0.0
    uses: dict[int, float] = {}
    finals: dict[int, float] = {}
    for d in range(days):
        factor = rnd.uniform(0.5, 1.5)
        for h in range(24):
            t = START + timedelta(days=d, hours=h)
            reset = START + timedelta(days=7 * (d // 7 + 1))
            if t == reset - WEEK:
                u = 0.0
            uses[int(t.timestamp())] = u
            points.append(Punto(int(t.timestamp()), KEY, round(u, 1), int(reset.timestamp())))
            u += BASE[h] * factor * rnd.uniform(0.7, 1.3)
            finals[int(reset.timestamp())] = u
    return points, uses, finals


def test_forecast_range_covers_truth_80_percent():
    points, uses, finals = _simulate()
    rnd = random.Random(3)
    hits = 0
    for i in range(20):
        t = START + timedelta(days=36 + i * 13 / 20, hours=rnd.randrange(24))
        t = t.replace(minute=0, second=0, microsecond=0)
        reset = START + timedelta(days=7 * ((t - START).days // 7 + 1))
        now_u = uses[int(t.timestamp())]
        truth = finals[int(reset.timestamp())]
        r = piu.forecast_range(points, week(now_u, reset), t, UTC)
        assert r is not None and r[0] <= r[1]
        hits += r[0] - 0.5 <= truth <= r[1] + 0.5
    assert hits >= 16, hits


def test_forecast_range_needs_14_days_and_long_window():
    points, _, _ = _simulate(days=14)                          # 13 giorni passati con dati il 15° giorno
    t = START + timedelta(days=13, hours=12)
    reset = START + timedelta(days=14)
    assert len(piu.hourly_profiles(points, KEY, t, UTC)) == 13
    assert piu.forecast_range(points, week(10.0, reset), t, UTC) is None
    points, _, _ = _simulate(days=20)
    t = START + timedelta(days=19, hours=12)
    assert piu.forecast_range(points, week(10.0, START + timedelta(days=21)), t, UTC) is not None
    assert piu.forecast_range(points, session(10.0, t + H5, key=KEY), t, UTC) is None   # sessione: niente
    assert piu.forecast_range(points, week(10.0, None), t, UTC) is None                  # senza reset: niente


def _p(t, u, reset=None, key=KEY):
    return Punto(int(t.timestamp()), key, u, int(reset.timestamp()) if reset else None)


def test_hourly_profiles_rise_over_peak_after_bad_drop():
    """60 → 0 → 60 → 61 a 15 minuti l'uno dall'altro: l'unico aumento dopo il 60 è 1 punto."""
    reset = START + timedelta(days=7)
    d = START + timedelta(days=1)
    pts = [_p(d + timedelta(minutes=15 * i), u, reset) for i, u in enumerate([60.0, 0.0, 60.0, 61.0])]
    pts += [_p(d + timedelta(hours=h), 61.0, reset) for h in range(1, 24)]   # il resto del giorno, fermo
    prof = piu.hourly_profiles(pts, KEY, START + timedelta(days=3), UTC)
    assert len(prof) == 1 and sum(prof[0]) == pytest.approx(1.0)


def test_hourly_profiles_spread_long_gap_and_need_12_hours():
    reset = START + timedelta(days=7)
    d = START + timedelta(days=1)
    # una misura ogni ora dalle 0 alle 8, poi il PC spento fino alle 20 (+12 punti), poi ogni ora fino a mezzanotte
    pts = [_p(d + timedelta(hours=h), 10.0, reset) for h in range(0, 9)]
    pts += [_p(d + timedelta(hours=h), 22.0, reset) for h in range(20, 25)]
    prof = piu.hourly_profiles(pts, KEY, START + timedelta(days=3), UTC)
    assert len(prof) == 1
    assert prof[0][8:20] == pytest.approx([1.0] * 12)                     # 12 punti sulle 12 ore del buco
    assert sum(prof[0]) == pytest.approx(12.0)
    # solo 11 ore coperte (dalle 8 alle 19, nessun buco lungo): il giorno non conta
    short = [_p(d + timedelta(hours=h), float(h), reset) for h in range(8, 20)]
    assert piu.hourly_profiles(short, KEY, START + timedelta(days=3), UTC) == []
    # 12 ore coperte: conta
    short.append(_p(d + timedelta(hours=20), 20.0, reset))
    assert len(piu.hourly_profiles(short, KEY, START + timedelta(days=3), UTC)) == 1


def test_forecast_range_text():
    assert piu.forecast_range_text((70.0, 95.0)) == "Intervallo probabile al reset: tra il 70% e il 95%"
    assert piu.forecast_range_text((70.2, 79.6)) == "Intervallo probabile al reset: tra il 70% e l'80%"
    assert piu.forecast_range_text((8.0, 11.0)) == "Intervallo probabile al reset: tra l'8% e l'11%"
    assert piu.forecast_range_text((50.0, 50.2)) == "Intervallo probabile al reset: circa il 50%"


def test_forecast_range_in_menu(tmp_path, monkeypatch):
    points, uses, _ = _simulate(days=30)
    now = START + timedelta(days=29, hours=12)
    p = _Flaky([week(uses[int(now.timestamp())], START + timedelta(days=35))])
    a = _app(tmp_path, monkeypatch, [p])
    a.windows = {"claude": p.result}
    monkeypatch.setattr(piu.storico, "punti", lambda folder: points)
    piu.avvisi(a, now)
    assert KEY in a.intervalli
    monkeypatch.setattr(app_mod, "datetime", type("D", (), {"now": staticmethod(lambda tz=None: now)}))
    assert any(line.startswith("      Intervallo probabile al reset: tra ") for line in a.menu_lines())


# ---------- mod. 45 parte A: Codex Analytics ----------

from usageai import sanifica  # noqa: E402


def test_sanitizer_knows_codex_analytics():
    base = "https://chatgpt.com/backend-api/wham/analytics/"
    assert sanifica.servizio_di(base + "daily-token-usage-breakdown?start=2026-11-01") == \
        ("codex", "analytics-token-breakdown")
    assert sanifica.servizio_di(base + "daily-workspace-usage-counts") == ("codex", "analytics-usage-counts")
    assert sanifica.servizio_di("https://chatgpt.com/backend-api/wham/rate-limit-reset-credits") == \
        ("codex", "wham-reset-credits")
    assert sanifica.servizio_di("https://chatgpt.com/backend-api/wham/usage") == ("codex", "wham-usage")


def _analytics_body():
    return {"rows": [
        {"date": "2026-11-30", "user_display_name": "Mario Rossi", "display_name": "Mario",
         "name": "mario", "email": "mario.rossi@gmail.com", "tokens": 1200},
        {"date": "2026-11-30", "user_display_name": "Anna Bianchi", "display_name": "Anna",
         "name": "anna", "email": "anna@azienda.it", "tokens": 300},
        {"date": "2026-12-01", "user_display_name": "Mario Rossi", "display_name": "Mario", "tokens": 50},
    ], "workspace": {"owner_name": "Mario Rossi", "plan": "team"}}


def test_sanitizer_replaces_people_in_codex_analytics():
    out = sanifica.pulisci_persone("analytics-usage-counts", _analytics_body())
    r = out["rows"]
    assert r[0]["user_display_name"] == r[2]["user_display_name"] != r[1]["user_display_name"]   # stabili
    assert all(v.startswith("persona-") for row in r for k, v in row.items() if k not in ("date", "tokens"))
    assert out["workspace"] == {"owner_name": out["workspace"]["owner_name"], "plan": "team"}
    assert out["workspace"]["owner_name"].startswith("persona-") and r[0]["tokens"] == 1200
    text = json.dumps(out)
    assert "Mario" not in text and "Anna" not in text and "@" not in text
    assert sanifica.pulisci_persone("wham-usage", _analytics_body()) == _analytics_body()   # altre fixture: come sono


def test_sanitizer_script_and_app_clean_people_in_codex_analytics(tmp_path):
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
    import sanifica_registrazione
    body = json.dumps(_analytics_body())
    url = "https://chatgpt.com/backend-api/wham/analytics/daily-workspace-usage-counts"
    har = {"log": {"entries": [{"request": {"url": url}, "response": {"status": 200, "content": {
        "mimeType": "application/json", "text": body}}}]}}
    (path, text), = sanifica_registrazione.estrai(har)
    assert path.name.endswith("-analytics-usage-counts.json")
    assert "Mario" not in text and "Anna" not in text and "gmail" not in text and '"tokens": 1200' in text
    from usageai.registra import Registratore
    saved = Registratore(tmp_path)(url, body)
    text = saved.read_text(encoding="utf-8")
    assert "Mario" not in text and "Anna" not in text and "gmail" not in text and '"tokens": 1200' in text
