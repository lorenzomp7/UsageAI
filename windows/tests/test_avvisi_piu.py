"""Avvisi e righe in più della quarta tornata (B2): dato fermo (7), scadenza dei reset di Codex (46),
prossimi reset (49), riserva (43), molto spazio (58), riepilogo del lunedì (44), intervallo della previsione (55),
Codex Analytics parte A (45).

Stessi casi di android/app/src/test/.../AvvisiPiuTest.kt.
"""
import os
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
