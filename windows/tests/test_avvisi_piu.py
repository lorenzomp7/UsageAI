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
