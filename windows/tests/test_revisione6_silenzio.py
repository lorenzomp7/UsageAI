"""Revisione sesta (B2): ore di silenzio per il disservizio e il riepilogo del lunedì.

Stessi casi di android/app/src/test/.../RevisioneSestaAndroidTest.kt (statusAlertAfterQuiet, weeklySummaryDue).
"""
import json
from datetime import datetime, timezone
from pathlib import Path

import pytest

from usageai import piu, stato, storage
from usageai.core import Settings

ROOT = Path(__file__).resolve().parents[2]
STATUS = ROOT / "fixtures" / "status"
CLAUDE = "https://status.claude.com/api/v2/status.json"
UTC = timezone.utc


def _fx(name: str) -> str:
    return (STATUS / name).read_text(encoding="utf-8")


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        pytest.skip("tzdata mancante")


def _rome_at(tz, y, mo, d, h, mi=0):
    return datetime(y, mo, d, h, mi, tzinfo=tz).astimezone(UTC)


# ---------------- regola pura ----------------

def test_disservizio_nel_silenzio_aspetta_e_arriva_se_ancora_grave():
    post, attesa = stato.status_alert_after_quiet("claude", True, stato.MAJOR, True, set())
    assert post is False and attesa == {"claude"}
    # ancora grave nel silenzio: resta in attesa
    post, attesa = stato.status_alert_after_quiet("claude", False, stato.MAJOR, True, attesa)
    assert post is False and attesa == {"claude"}
    # fine del silenzio, ancora grave: arriva, e l'attesa si svuota
    post, attesa = stato.status_alert_after_quiet("claude", False, stato.MAJOR, False, attesa)
    assert post is True and attesa == set()
    # controllo dopo: niente di nuovo
    post, attesa = stato.status_alert_after_quiet("claude", False, stato.MAJOR, False, attesa)
    assert post is False and attesa == set()


def test_disservizio_finito_nel_silenzio_non_arriva():
    _, attesa = stato.status_alert_after_quiet("claude", True, stato.MAJOR, True, {"codex"})
    post, attesa = stato.status_alert_after_quiet("claude", False, stato.MINOR, True, attesa)
    assert post is False and attesa == {"codex"}   # tolto solo claude
    post, attesa = stato.status_alert_after_quiet("claude", False, stato.MINOR, False, attesa)
    assert post is False and "claude" not in attesa


def test_fuori_dal_silenzio_come_prima():
    assert stato.status_alert_after_quiet("claude", True, stato.MAJOR, False, set()) == (True, set())
    assert stato.status_alert_after_quiet("claude", False, stato.MAJOR, False, set()) == (False, set())
    assert stato.status_alert_after_quiet("claude", False, stato.NONE, False, set()) == (False, set())


def test_riepilogo_del_lunedi_dopo_le_ore_di_silenzio():
    rome = _rome()
    lungo = Settings(quiet_enabled=True, quiet_start=22, quiet_end=10)
    # Il silenzio copre le 8-10: il riepilogo arriva al primo controllo dopo la fine (prima si perdeva).
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 10, 30), None, lungo, rome) == "2026-W49"
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 9, 30), None, lungo, rome) is None   # ancora silenzio
    s = Settings()
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 7, 59), None, s, rome) is None
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 15, 0), None, s, rome) == "2026-W49"   # dalle 8
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 12, 1, 10, 30), None, lungo, rome) is None     # martedì
    assert piu.weekly_summary_due(_rome_at(rome, 2026, 11, 30, 10, 30), "2026-W49", lungo, rome) is None


# ---------------- stato.aggiorna con app finta ----------------

class _P:
    def __init__(self, pid):
        self.id, self.name = pid, pid


class _Resp:
    def __init__(self, status, text):
        self.status_code, self.text = status, text


class _Http:
    def __init__(self, answers):
        self.answers, self.calls = answers, []

    def get(self, url, headers=None, timeout=None):
        self.calls.append(url)
        a = self.answers.get(url)
        return _Resp(*a) if a else _Resp(404, "")


class _App:
    def __init__(self, settings, ids):
        self.settings = settings
        self.notes = []
        self.providers = [_P(i) for i in ids]

    def active_providers(self):
        return [(p, "credenziale") for p in self.providers]

    def notify(self, title, text):
        self.notes.append((title, text))
        return True


def _silenzio():
    return Settings(status_alerts_enabled=True, quiet_enabled=True, quiet_start=23, quiet_end=7)


def test_aggiorna_disservizio_della_notte_arriva_alla_fine_se_ancora_in_corso(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    rome = _rome()
    app = _App(_silenzio(), ["claude"])
    grave = _Http({CLAUDE: (200, _fx("statuspage-critical.json"))})
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 2, 0), http=grave, tz=rome)
    assert app.notes == []   # nelle ore di silenzio aspetta
    salvato = json.loads((storage.data_dir() / stato.FILE).read_text(encoding="utf-8"))
    assert salvato["in_attesa"] == ["claude"]
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 7, 10), http=grave, tz=rome)
    assert [t for t, _ in app.notes] == ["Claude: disservizio in corso"]
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 7, 20), http=grave, tz=rome)
    assert len(app.notes) == 1   # una volta sola


def test_aggiorna_disservizio_finito_nella_notte_non_arriva(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    rome = _rome()
    app = _App(_silenzio(), ["claude"])
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 2, 0), http=_Http({CLAUDE: (200, _fx("statuspage-critical.json"))}),
                   tz=rome)
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 3, 0), http=_Http({CLAUDE: (200, _fx("statuspage-none.json"))}),
                   tz=rome)
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 7, 10), http=_Http({CLAUDE: (200, _fx("statuspage-none.json"))}),
                   tz=rome)
    assert app.notes == []


def test_aggiorna_attesa_rotta_o_di_servizi_spenti(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    rome = _rome()
    path = storage.data_dir() / stato.FILE
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"servizi": {}, "in_attesa": ["codex", 3, None]}), encoding="utf-8")
    app = _App(_silenzio(), ["claude"])
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 7, 10), http=_Http({CLAUDE: (200, _fx("statuspage-none.json"))}),
                   tz=rome)
    assert json.loads(path.read_text(encoding="utf-8"))["in_attesa"] == []   # codex non è acceso
    path.write_text(json.dumps({"servizi": {}, "in_attesa": "rotto"}), encoding="utf-8")
    stato.aggiorna(app, _rome_at(rome, 2026, 12, 2, 7, 20), http=_Http({CLAUDE: (200, _fx("statuspage-none.json"))}),
                   tz=rome)
    assert app.notes == []


# ---------------- rev. 6 (A7): stato dei servizi anche con i soli account in più ----------------

def test_aggiorna_legge_la_pagina_con_il_solo_account_in_piu(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = _App(Settings(), ["claude:@2"])
    http = _Http({CLAUDE: (200, _fx("statuspage-minor.json"))})
    out = stato.aggiorna(app, datetime(2026, 12, 2, 12, 0, tzinfo=UTC), http=http)
    assert http.calls == [CLAUDE]
    assert out["claude"].level == stato.MINOR
