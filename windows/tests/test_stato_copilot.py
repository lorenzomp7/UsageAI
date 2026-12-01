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

def _s(level, at=NOW, since=None, text="Partial System Outage"):
    return stato.ServiceStatus(level, text, "https://status.claude.com", at, since)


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
    assert [i.text for i in items] == ["Stato di Claude: Partial System Outage"]   # senza «Disservizio in corso:»


# ---------------- Mod. 11: Copilot con il codice di GitHub ----------------

from usageai import copilot_login as cl   # noqa: E402

DEVICE = json.dumps({"device_code": "codice-dispositivo-finto", "user_code": "WDJB-MJHT",
                     "verification_uri": "https://github.com/login/device", "expires_in": 900, "interval": 5})


def test_client_id_is_the_registered_oauth_app():
    assert cl.COPILOT_CLIENT_ID == "Ov23ct4SAz6ANexXR76Q"   # OAuth App «UsageAI» registrata da Lorenzo (01/12/2026)
    from usageai.providers.copilot import CopilotProvider
    assert "Accedi con GitHub" in CopilotProvider.help   # con il client_id l'aiuto propone il pulsante


def test_device_code_valid_and_checks():
    d = cl.github_device_code(DEVICE)
    assert (d.device_code, d.user_code, d.verification_uri, d.interval, d.expires_in) == \
        ("codice-dispositivo-finto", "WDJB-MJHT", "https://github.com/login/device", 5, 900)
    for uri in ("http://github.com/login/device", "https://evil.example.com/login/device", "https://github.com.evil.io/x"):
        with pytest.raises(cl.LoginError):
            cl.github_device_code(DEVICE.replace("https://github.com/login/device", uri))
    with pytest.raises(cl.LoginError):
        cl.github_device_code(DEVICE.replace("WDJB-MJHT", "wdjb mjht"))
    fast = json.loads(DEVICE) | {"interval": 0, "expires_in": 10}
    slow = json.loads(DEVICE) | {"interval": 99}
    assert (cl.github_device_code(json.dumps(fast)).interval, cl.github_device_code(json.dumps(fast)).expires_in) == (1, 60)
    assert cl.github_device_code(json.dumps(slow)).interval == 30
    with pytest.raises(cl.LoginError, match="non è attivo"):
        cl.github_device_code('{"error":"device_flow_disabled"}')


@pytest.mark.parametrize("body,kind,value", [
    ('{"access_token":"gho_finto123","token_type":"bearer","scope":"read:user"}', cl.TOKEN, "gho_finto123"),
    ('{"error":"authorization_pending"}', cl.PENDING, ""),
    ('{"error":"slow_down","interval":10}', cl.SLOW_DOWN, ""),
    ('{"error":"expired_token"}', cl.FAILED, "Il codice è scaduto: riprova."),
    ('{"error":"token_expired"}', cl.FAILED, "Il codice è scaduto: riprova."),
    ('{"error":"access_denied"}', cl.FAILED, "Accesso negato su GitHub."),
    ('{"error":"device_flow_disabled"}', cl.FAILED, "L'accesso con codice non è attivo per l'app UsageAI su GitHub."),
    ('{"error":"incorrect_client_credentials"}', cl.FAILED,
     "Identificativo dell'app GitHub non valido: aggiorna UsageAI."),
    ('{"error":"incorrect_device_code"}', cl.FAILED, "Accesso a GitHub non riuscito (incorrect_device_code)."),
    ("non json", cl.FAILED, "Risposta di GitHub non leggibile."),
    ('{"access_token":"gho_x\\r\\nX-Altro: 1"}', cl.FAILED, "Risposta di GitHub non leggibile."),
])
def test_github_poll(body, kind, value):
    assert cl.github_poll(body) == cl.GithubPoll(kind, value)


def _fake_post(answers):
    calls = []

    def post(url, data):
        calls.append((url, dict(data)))
        return answers.pop(0)
    return post, calls


def test_login_reaches_token_with_slow_down():
    post, calls = _fake_post([(200, DEVICE), (200, '{"error":"authorization_pending"}'),
                              (200, '{"error":"slow_down"}'), (200, '{"access_token":"gho_finto123"}')])
    slept, shown = [], []
    token = cl.login("client-di-prova", post=post, on_code=shown.append, sleep=slept.append)
    assert token == "gho_finto123" and shown[0].user_code == "WDJB-MJHT"
    assert calls[0] == (cl.DEVICE_CODE_URL, {"client_id": "client-di-prova", "scope": "read:user"})
    assert calls[1] == (cl.TOKEN_URL, {"client_id": "client-di-prova", "device_code": "codice-dispositivo-finto",
                                       "grant_type": "urn:ietf:params:oauth:grant-type:device_code"})
    assert sum(slept) == 5 + 5 + 10   # dopo slow_down l'attesa cresce di 5 secondi


def test_login_errors_cancel_and_expiry():
    post, _ = _fake_post([(200, DEVICE), (200, '{"error":"access_denied"}')])
    with pytest.raises(cl.LoginError, match="negato"):
        cl.login("client-di-prova", post=post, sleep=lambda s: None)
    post, _ = _fake_post([(503, "")])
    with pytest.raises(cl.LoginError, match="HTTP 503"):
        cl.login("client-di-prova", post=post, sleep=lambda s: None)
    post, calls = _fake_post([(200, DEVICE)])
    assert cl.login("client-di-prova", post=post, cancelled=lambda: True, sleep=lambda s: None) is None
    assert len(calls) == 1
    t = [0.0]
    post, _ = _fake_post([(200, DEVICE)] + [(200, '{"error":"authorization_pending"}')] * 200)

    def sleep(s):
        t[0] += s
    with pytest.raises(cl.LoginError, match="scaduto"):
        cl.login("client-di-prova", post=post, sleep=sleep, clock=lambda: t[0])
    with pytest.raises(cl.LoginError):
        cl.login("", post=post)


def test_settings_box_fills_the_token(monkeypatch):
    """Il riquadro con una post finta arriva al token e riempie la variabile (serve un display: Windows, CI)."""
    tk = pytest.importorskip("tkinter")
    from usageai.settings_ui import _copilot_login_box
    try:
        root = tk.Tk()
    except tk.TclError as e:
        pytest.skip(f"nessun display: {e}")
    try:
        frame = tk.Frame(root)
        var = tk.StringVar(master=root)
        assert _copilot_login_box(frame, 0, var, client_id="") is None   # senza client_id niente riquadro
        post, _ = _fake_post([(200, DEVICE), (200, '{"access_token":"gho_finto123"}')])
        box = _copilot_login_box(frame, 0, var, client_id="client-di-prova", post=post, start=lambda f: f())
        button = next(w for w in box.winfo_children() if str(w.cget("text") if "text" in w.keys() else "")
                      == "Accedi con GitHub")
        monkeypatch.setattr(cl, "_sleep", lambda s: None)
        button.invoke()
        for _ in range(20):
            root.update()
        assert var.get() == "gho_finto123"
    finally:
        root.destroy()


# ---------------- Correzioni della revisione (mod. 8 e 11) ----------------

def test_voce_menu_without_repeating_the_kind():
    assert stato.voce_menu("Claude", _s(stato.MAJOR)) == "Stato di Claude: Partial System Outage"
    assert stato.voce_menu("Claude", _s(stato.MINOR, text="")) == "Stato di Claude: Problemi lievi in corso"
    assert stato.voce_menu("Claude", _s(stato.MAJOR, text=" ")) == "Stato di Claude: Disservizio in corso"
    assert stato.voce_menu("Claude", _s(stato.NONE)) is None and stato.voce_menu("Claude", None) is None
    lunga = stato.voce_menu("Claude", _s(stato.MAJOR, text="x" * 300))
    assert len(lunga) == 100 and lunga.endswith("…")


def test_apply_read_compares_with_saved_level_without_expiry():
    """Dopo più di 60 minuti senza controlli (sospensione) lo stesso disservizio non si notifica di nuovo."""
    saved = _s(stato.MAJOR, at=NOW - timedelta(hours=2), since=NOW - timedelta(hours=3))
    new, alert = stato.apply_read(saved, stato.MAJOR, "Ancora giù", "https://status.claude.com", NOW)
    assert alert is False and new.since == saved.since
    new, alert = stato.apply_read(_s(stato.MINOR), stato.MAJOR, "Giù", "https://status.claude.com", NOW)
    assert alert is True
    assert stato.apply_read(None, stato.MAJOR, "", "p", NOW)[1] is True


def test_aggiorna_no_repeat_after_sleep(monkeypatch, tmp_path):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = _App(Settings(status_alerts_enabled=True), ["claude"])
    url = "https://status.claude.com/api/v2/status.json"
    stato.aggiorna(app, NOW, http=_Http({url: (200, _fx("statuspage-major.json"))}))
    assert len(app.notes) == 1
    stato.aggiorna(app, NOW + timedelta(minutes=95), http=_Http({url: (200, _fx("statuspage-major.json"))}))
    assert len(app.notes) == 1   # PC sospeso 95 minuti durante lo stesso disservizio: nessuna seconda notifica


def test_status_reads_stay_out_of_the_diagnostic_log(monkeypatch, tmp_path):
    from usageai.providers import base
    monkeypatch.setenv("APPDATA", str(tmp_path))
    seen, saved = [], []
    monkeypatch.setattr(base, "DIAGNOSI", [lambda u, st, t: seen.append(u)])
    monkeypatch.setattr(base, "OSSERVATORI", [lambda u, t: saved.append(u)])
    app = _App(Settings(), ["claude", "codex"])
    http = _Http({"https://status.claude.com/api/v2/status.json": (200, _fx("statuspage-minor.json")),
                  "https://status.openai.com/api/v2/status.json": (503, "")})
    out = stato.aggiorna(app, NOW, http=http)
    assert out["claude"].level == stato.MINOR and "codex" not in out
    assert seen == [] and saved == []


def test_status_timeout_is_short():
    timeouts = []

    class _H:
        def get(self, url, headers=None, timeout=None):
            timeouts.append(timeout)
            return _Resp(200, _fx("statuspage-none.json"))
    stato._leggi(_H(), stato.SOURCES[0], NOW)
    assert timeouts == [stato.TIMEOUT] and stato.TIMEOUT <= 8


@pytest.mark.parametrize("status,body,expected", [
    (404, "<html>Not Found</html>", "Accesso a GitHub non riuscito (HTTP 404)."),
    (422, "", "Accesso a GitHub non riuscito (HTTP 422)."),
    (400, '{"error":"incorrect_device_code"}', None),   # errore in JSON: si legge la risposta
    (429, '{"error":"x"}', "Accesso a GitHub non riuscito (HTTP 429)."),
    (502, "", "Accesso a GitHub non riuscito (HTTP 502)."),
    (200, "non json", None),
])
def test_github_http_error(status, body, expected):
    assert cl.github_http_error(status, body) == expected


def test_login_4xx_not_json_shows_the_code():
    post, _ = _fake_post([(404, "<html>Not Found</html>")])
    with pytest.raises(cl.LoginError, match=r"^Accesso a GitHub non riuscito \(HTTP 404\)\.$"):
        cl.login("client-di-prova", post=post, sleep=lambda s: None)
    post, _ = _fake_post([(200, DEVICE), (403, "Forbidden")])
    with pytest.raises(cl.LoginError, match=r"HTTP 403"):
        cl.login("client-di-prova", post=post, sleep=lambda s: None)


def test_settings_closed_during_login_stops_the_thread(monkeypatch):
    """Chiusa la finestra Impostazioni durante l'attesa: il thread si ferma e non tocca più l'interfaccia."""
    tk = pytest.importorskip("tkinter")
    from usageai.settings_ui import _copilot_login_box
    try:
        root = tk.Tk()
    except tk.TclError as e:
        pytest.skip(f"nessun display: {e}")
    try:
        frame = tk.Frame(root)
        var = tk.StringVar(master=root, value="vecchio")
        works = []
        post, calls = _fake_post([(200, DEVICE)] + [(200, '{"access_token":"gho_finto123"}')] * 5)
        box = _copilot_login_box(frame, 0, var, client_id="client-di-prova", post=post, start=works.append)
        button = next(w for w in box.winfo_children() if str(w.cget("text") if "text" in w.keys() else "")
                      == "Accedi con GitHub")
        button.invoke()
        frame.destroy()   # come chiudere la finestra Impostazioni: la finestra del codice sparisce con lei
        root.update()
        monkeypatch.setattr(cl, "_sleep", lambda s: None)
        works[0]()        # l'attesa (qui nel thread principale) vede l'annullamento
        root.update()
        assert len(calls) == 1 and var.get() == "vecchio"
    finally:
        root.destroy()
