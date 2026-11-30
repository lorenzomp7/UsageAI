"""Stato dei servizi (mod. 8) e accesso a Copilot con il codice di GitHub (mod. 11).

Stessi casi di android/app/src/test/.../StatoCopilotGeminiTest.kt. La lettura di Gemini dalla pagina
(mod. 42) c'è solo su Android: su Windows non c'è una WebView.
"""
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from usageai import stato
from usageai.core import Settings

ROOT = Path(__file__).resolve().parents[2]
STATUS = ROOT / "fixtures" / "status"
NOW = datetime(2026, 11, 30, 12, 0, tzinfo=timezone.utc)


def _fx(name: str) -> str:
    return (STATUS / name).read_text(encoding="utf-8")


# ---------------- Mod. 8: letture ----------------

@pytest.mark.parametrize("name,level", [
    ("statuspage-none.json", stato.NONE), ("statuspage-minor.json", stato.MINOR),
    ("statuspage-major.json", stato.MAJOR), ("statuspage-critical.json", stato.MAJOR),
    ("statuspage-maintenance.json", stato.MINOR),
])
def test_statuspage_levels(name, level):
    assert stato.parse_statuspage(_fx(name))[0] == level


def test_statuspage_description_unknown_and_broken():
    assert stato.parse_statuspage(_fx("statuspage-minor.json")) == (stato.MINOR, "Minor Service Outage")
    assert stato.parse_statuspage('{"status":{"indicator":"boh"}}') == (stato.UNKNOWN, "")
    with pytest.raises(stato.StatusError):
        stato.parse_statuspage("<html>")
    with pytest.raises(stato.StatusError):
        stato.parse_statuspage('{"page":{}}')


def _incidents(*ids):
    data = json.loads(_fx("google-incidents.json"))
    return json.dumps([i for i in data if i["id"] in ids])


def test_google_incidents():
    # tutto il feed: vince il più grave
    assert stato.parse_google_incidents(_fx("google-incidents.json"), NOW) == \
        (stato.MAJOR, "Gemini is unavailable for many users.")
    assert stato.parse_google_incidents(_incidents("esempio-gemini-lieve"), NOW) == \
        (stato.MINOR, "Some users are experiencing slow responses in Gemini.")
    assert stato.parse_google_incidents(_incidents("esempio-gemini-grave"), NOW)[0] == stato.MAJOR
    assert stato.parse_google_incidents(_incidents("esempio-gemini-risolto"), NOW) == (stato.NONE, "")
    assert stato.parse_google_incidents(_incidents("esempio-altro-prodotto"), NOW) == (stato.NONE, "")
    with pytest.raises(stato.StatusError):
        stato.parse_google_incidents("{}", NOW)


def test_google_incident_future_end_and_long_text():
    inc = [{"end": (NOW + timedelta(hours=1)).isoformat(), "severity": "medium", "status_impact": "SERVICE_INFORMATION",
            "service_name": "Altro", "affected_products": [{"title": "Gemini", "id": "x"}],
            "external_desc": "\n" + "a" * 200 + "\nseconda riga"}]
    level, text = stato.parse_google_incidents(json.dumps(inc), NOW)
    assert level == stato.MINOR and len(text) == 120 and text.endswith("…")


# ---------------- Mod. 8: stato nel tempo ----------------

def _s(level, at=NOW, since=None):
    return stato.ServiceStatus(level, "Partial System Outage", "https://status.claude.com", at, since)


def test_should_alert():
    major = _s(stato.MAJOR)
    assert stato.should_alert_status(_s(stato.NONE), major)
    assert stato.should_alert_status(None, major)
    assert not stato.should_alert_status(_s(stato.MAJOR), major)
    assert stato.should_alert_status(_s(stato.MINOR), major)
    assert not stato.should_alert_status(None, _s(stato.MINOR))


def test_since_is_kept_until_none():
    start = NOW - timedelta(minutes=30)
    old = _s(stato.MINOR, since=start)
    assert stato.next_status(old, stato.MAJOR, "x", "p", NOW).since == start
    assert stato.next_status(None, stato.MAJOR, "x", "p", NOW).since == NOW
    assert stato.next_status(old, stato.NONE, "", "p", NOW).since is None


def test_stale_after_60_minutes():
    s = _s(stato.MAJOR, at=NOW)
    assert stato.stale_status(s, NOW + timedelta(minutes=59)).level == stato.MAJOR
    assert stato.stale_status(s, NOW + timedelta(minutes=61)).level == stato.UNKNOWN


def test_google_due():
    assert stato.google_due(None, NOW)
    assert not stato.google_due(NOW - timedelta(minutes=29), NOW)
    assert stato.google_due(NOW - timedelta(minutes=31), NOW)


def test_status_line_texts():
    assert stato.status_line(_s(stato.MINOR)) == "● Problemi lievi in corso: Partial System Outage"
    assert stato.status_line(_s(stato.MAJOR)) == "● Disservizio in corso: Partial System Outage"
    assert stato.status_line(_s(stato.NONE)) is None
    assert stato.status_line(_s(stato.UNKNOWN)) is None
    assert stato.status_line(None) is None
    assert stato.suffisso(_s(stato.MAJOR)) == " · ● disservizio in corso"
    assert stato.suffisso(_s(stato.MINOR)) == " · ● problemi lievi in corso"
    assert stato.suffisso(None) == ""


def test_json_roundtrip():
    m = {"claude": _s(stato.MAJOR, since=NOW - timedelta(minutes=5)), "codex": _s(stato.NONE)}
    back, google_at = stato.from_json(json.loads(json.dumps(stato.to_json(m, NOW))))
    assert back == m and google_at == NOW
    assert stato.from_json({"servizi": {"x": {"level": "BOH"}, "y": 3}}) == ({}, None)


# ---------------- Mod. 8: aggiornamento con app finta ----------------

class _P:
    def __init__(self, pid, name):
        self.id, self.name = pid, name


class _Resp:
    def __init__(self, status, text):
        self.status_code, self.text = status, text


class _Http:
    def __init__(self, answers):
        self.answers, self.calls = answers, []

    def get(self, url, headers=None, timeout=None):
        self.calls.append((url, headers))
        a = self.answers.get(url)
        if isinstance(a, Exception):
            raise a
        return _Resp(*a) if a else _Resp(404, "")


class _App:
    def __init__(self, settings, ids):
        self.settings = settings
        self.notes = []
        self._ids = ids
        self.providers = [_P(i, i.capitalize()) for i in ids]

    def active_providers(self):
        return [(p, "credenziale") for p in self.providers]

    def notify(self, title, text):
        self.notes.append((title, text))
        return True


def test_aggiorna_reads_without_credentials_and_alerts_once(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = _App(Settings(status_alerts_enabled=True), ["claude", "gemini", "perplexity"])
    http = _Http({
        "https://status.claude.com/api/v2/status.json": (200, _fx("statuspage-major.json")),
        "https://www.google.com/appsstatus/dashboard/incidents.json": (200, _fx("google-incidents.json")),
    })
    out = stato.aggiorna(app, NOW, http=http)
    assert out["claude"].level == stato.MAJOR and out["gemini"].level == stato.MAJOR
    assert "perplexity" not in out   # nessuna pagina di stato
    assert all(h == {"Accept": "application/json"} for _, h in http.calls)   # niente cookie né token
    assert sorted(t for t, _ in app.notes) == ["Claude: disservizio in corso", "Gemini: disservizio in corso"]
    # Secondo controllo dopo 5 minuti: niente notifica nuova, Google non si rilegge (30 minuti)
    app.notes.clear()
    http.calls.clear()
    out = stato.aggiorna(app, NOW + timedelta(minutes=5), http=http)
    assert app.notes == [] and out["gemini"].level == stato.MAJOR
    assert [u for u, _ in http.calls] == ["https://status.claude.com/api/v2/status.json"]


def test_aggiorna_error_keeps_previous_and_quiet_blocks_alert(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    settings = Settings(status_alerts_enabled=True, quiet_enabled=True, quiet_start=0, quiet_end=23)
    app = _App(settings, ["claude"])
    url = "https://status.claude.com/api/v2/status.json"
    stato.aggiorna(app, NOW, http=_Http({url: (200, _fx("statuspage-minor.json"))}))
    out = stato.aggiorna(app, NOW + timedelta(minutes=5), http=_Http({url: OSError("rete")}))
    assert out["claude"].level == stato.MINOR   # errore: resta lo stato di prima
    out = stato.aggiorna(app, NOW + timedelta(minutes=70), http=_Http({url: (503, "")}))
    assert out["claude"].level == stato.UNKNOWN   # dopo 60 minuti senza letture: sconosciuto
    stato.aggiorna(app, NOW + timedelta(minutes=75), http=_Http({url: (200, _fx("statuspage-critical.json"))}),
                   tz=timezone.utc)
    assert app.notes == []   # 13:15 UTC: dentro le ore di silenzio, e niente coda


def test_aggiorna_switched_off(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = _App(Settings(status_enabled=False), ["claude"])
    http = _Http({})
    assert stato.aggiorna(app, NOW, http=http) == {} and http.calls == []


def test_settings_roundtrip(monkeypatch, tmp_path):
    from usageai import storage
    monkeypatch.setenv("APPDATA", str(tmp_path))
    assert storage.load_settings().status_enabled is True
    assert storage.load_settings().status_alerts_enabled is False
    storage.save_settings(Settings(status_enabled=False, status_alerts_enabled=True))
    s = storage.load_settings()
    assert s.status_enabled is False and s.status_alerts_enabled is True


def test_menu_shows_status(monkeypatch, tmp_path):
    from usageai import app as app_mod
    from usageai.core import Window
    monkeypatch.setenv("APPDATA", str(tmp_path))
    a = app_mod.UsageApp(providers=[_P("claude", "Claude")], http=object())
    a.windows = {"claude": [Window("claude", "claude:five_hour", "Sessione 5 ore", 10.0, None, timedelta(hours=5))]}
    a.status = {"claude": _s(stato.MAJOR)}
    assert "Claude · ● disservizio in corso" in a.menu_lines()

    class _Pystray:
        class MenuItem:
            def __init__(self, text, action):
                self.text, self.action = text, action
    items = list(a.status_items(_Pystray))
    assert [i.text for i in items] == ["Stato di Claude: Disservizio in corso: Partial System Outage"]
