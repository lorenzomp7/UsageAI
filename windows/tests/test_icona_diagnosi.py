"""Mod. 31 (icona a due barrette) e mod. 41 (registro diagnostico senza segreti)."""
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import diag, storage
from usageai.core import Window
from usageai.icon import GREEN, ORANGE, RED
from usageai.icon_bars import TRACK, bar_color, bar_values, render_bars
from usageai.providers import AuthError
from usageai.providers import base

UTC = timezone.utc


def _zona(nome):
    try:
        from zoneinfo import ZoneInfo
        return ZoneInfo(nome)
    except Exception:   # serve tzdata (in CI è installato)
        pytest.fail("manca tzdata: pip install tzdata")


# ---------- mod. 31: icona a due barrette ----------

def _x(frac):
    return 4 + int(56 * frac)


def test_barrette_sessione_80_rossa_e_settimana_30_verde():
    img = render_bars(80, 30)
    assert img.size == (64, 64) and img.mode == "RGBA"
    assert img.getpixel((_x(0.5), 17)) == RED
    assert img.getpixel((_x(0.95), 17)) == TRACK
    assert img.getpixel((_x(0.15), 47)) == GREEN
    assert img.getpixel((_x(0.6), 47)) == TRACK


def test_barrette_vuote_e_piene():
    vuota = render_bars(None, None)
    for x in (_x(0.02), _x(0.5), _x(0.98)):
        assert vuota.getpixel((x, 17)) == TRACK   # la barra vuota tiene posto e altezza
        assert vuota.getpixel((x, 47)) == TRACK
    assert vuota.getpixel((32, 32)) == (0, 0, 0, 0)   # spazio fra le due barre
    piena = render_bars(120, 0)
    assert piena.getpixel((_x(0.99), 17)) == RED
    assert piena.getpixel((_x(0.5), 47)) == TRACK
    assert render_bars(50, 79, size=32).size == (32, 32)


def test_colori_delle_barrette():
    assert bar_color(None) != GREEN
    assert bar_color(49.9) == GREEN
    assert bar_color(50) == ORANGE
    assert bar_color(79.9) == ORANGE
    assert bar_color(80) == RED


def _w(pid, label, util, hours, note=None):
    now = datetime.now(UTC)
    length = timedelta(hours=hours) if hours else None
    return Window(pid, f"{pid}:{label}", label, util, now + timedelta(hours=1), length, note)


def test_valori_delle_barrette():
    ws = [_w("claude", "Sessione 5 ore", 80, 5), _w("codex", "Sessione", 40, 5),
          _w("claude", "Settimana", 30, 168), _w("cursor", "Mese", 55, None),
          _w("grok", "Crediti", 0, 168, note="12 crediti")]
    assert bar_values(ws) == (80, 55)
    assert bar_values([_w("claude", "Settimana", 30, 168)]) == (None, 30)
    assert bar_values([]) == (None, None)


class FakeTray:
    def __init__(self):
        self.icon, self.title = None, ""

    def notify(self, text, title):
        pass

    def update_menu(self):
        pass


def test_refresh_tray_usa_le_barrette(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    tray = FakeTray()
    claude = type("P", (), {"id": "claude", "name": "Claude"})()
    app = app_mod.UsageApp(providers=[claude], http=object(), tray=tray)
    calls = []
    monkeypatch.setattr(app_mod, "render_bars", lambda s, w: calls.append((s, w)) or "barrette")
    monkeypatch.setattr(app_mod, "render", lambda *a: "numero")
    app.windows = {"claude": [_w("claude", "Sessione 5 ore", 80, 5), _w("claude", "Settimana", 30, 168)]}
    app.settings.icon_style = "barrette"
    app.refresh_tray()
    assert tray.icon == "barrette" and calls == [(80, 30)]
    assert tray.title.startswith("UsageAI · ")   # tooltip invariato
    app.settings.icon_style = "numero"
    app.refresh_tray()
    assert tray.icon == "numero"


def test_icon_style_salvato_e_controllato(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = storage.load_settings()
    assert s.icon_style == "numero"
    s.icon_style = "barrette"
    storage.save_settings(s)
    assert storage.load_settings().icon_style == "barrette"
    (tmp_path / "UsageAI" / "config.json").write_text('{"icon_style": "cerchio"}', encoding="utf-8")
    assert storage.load_settings().icon_style == "numero"


# ---------- mod. 41: registro diagnostico ----------

# (testo vero, testo atteso nel registro): stessi casi di DiagnosiTest.kt
VETTORI = [
    ("token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF123_-x fine", "token <rimosso> fine"),
    ('{"error":"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"}', '{"error":"invalid <rimosso>"}'),
    ("Authorization: Bearer abc.def-123", "Authorization: <rimosso>"),
    ('{"detail":"use Bearer abcdef123456 please"}', '{"detail":"use Bearer <rimosso> please"}'),
    ("Cookie: sessionKey=abc123; lastActiveOrg=3f2504e0-4f89-41d3-9a0c-0305e82c3301", "Cookie: <rimosso>"),
    ("sessionKey=abcDEF123456; theme=dark", "sessionKey=<rimosso>; theme=dark"),
    ('{"access_token":"ya29.a0AfH6SMB","expires_in":3599}', '{"access_token":"<rimosso>","expires_in":3599}'),
    ('{"msg":"logged as mario.rossi@gmail.com"}', '{"msg":"logged as utente@example.com"}'),
    ('{"email":"mario.rossi@gmail.com"}', '{"email":"<rimosso>"}'),
    ("org 3f2504e0-4f89-41d3-9a0c-0305e82c3301 ok", "org <id> ok"),
    ('{"name":"Lorenzo","limit_name":"Fable","utilization":42.5}',
     '{"name":"<id>","limit_name":"Fable","utilization":42.5}'),
    ('{"user_id":123456789,"used":12}', '{"user_id":<id>,"used":12}'),
    ('[\\"display_name\\":\\"Mario Rossi\\",\\"percent\\":40]', '[\\"display_name\\":\\"<id>\\",\\"percent\\":40]'),
    ("__Secure-next-auth.session-token=abc123def; path=/", "__Secure-next-auth.session-token=<rimosso>; path=/"),
    ("see https://claude.ai/login?code=SECRET123&state=x now", "see https://claude.ai/login?<rimosso> now"),
    ("pat ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123 end", "pat <rimosso> end"),
    ("x Q2xhdWRlQ29kZVNlc3Npb25Ub2tlbjEyMzQ1Njc4OTBhYmNkZWY y", "x <rimosso> y"),
    ('{"device_code":"GmRhmhcxhwAzkoEqiMEg_DnyEysNkuNhszIySk9eS","user_code":"WDJB-MJHT","interval":5}',
     '{"device_code":"<rimosso>","user_code":"<rimosso>","interval":5}'),
    ("ory_session_abcdefgh=MTY5ODc2; csrf_token=1", "ory_session_abcdefgh=<rimosso>; csrf_token=<rimosso>"),
    ("WorkosCursorSessionToken=user_01ABC%3A%3Axyz", "WorkosCursorSessionToken=<rimosso>"),
    ('{"phone":393331234567,"total_tokens":5000}', '{"phone":<rimosso>,"total_tokens":5000}'),
    ("sk-or-v1-abcdef and sk-proj1234567890abcdefghij and xai-ABCDEFGHIJKLMNOPQRSTUVWX",
     "<rimosso> and <rimosso> and <rimosso>"),
    ("key sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_abcdefghij end", "key <rimosso> end"),
    ('{"login":"mario-rossi","analytics_tracking_id":"0123456789abcdef0123456789abcdef","chat_enabled":true}',
     '{"login":"<id>","analytics_tracking_id":"<id>","chat_enabled":true}'),
    ('{"headers":{"x-api-key":"abc123","Cookie":"sessionKey=x"}}',
     '{"headers":{"x-api-key":"<rimosso>","Cookie":"<rimosso>"}}'),
    ("set-cookie: __Host-session=abc; Path=/\nok", "set-cookie: <rimosso>\nok"),
]


@pytest.mark.parametrize("vero,atteso", VETTORI)
def test_maschera(vero, atteso):
    assert diag.maschera(vero) == atteso


def test_servizio_e_percorso():
    assert diag.servizio("https://claude.ai/api/organizations") == "claude"
    assert diag.servizio("https://auth.openai.com/oauth/token") == "codex"
    assert diag.servizio("https://www.cursor.com/api/usage-summary") == "cursor"
    assert diag.servizio("https://user:pw@api.github.com:443/copilot_internal/user") == "copilot"
    assert diag.servizio("https://cli-chat-proxy.grok.com/v1/billing") == "grok"
    assert diag.servizio("https://api.x.ai/v1/x") == "grok"
    assert diag.servizio("https://api.moonshot.cn/v1/x") == "kimi"
    assert diag.servizio("https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/u.json") == "aggiornamenti"
    assert diag.servizio("https://Example.org/a") == "example.org"
    assert diag.servizio("nonsense") == "sconosciuto"
    assert (diag.percorso("https://claude.ai/api/organizations/3f2504e0-4f89-41d3-9a0c-0305e82c3301/usage?x=1#f")
            == "claude.ai/api/organizations/<id>/usage")
    assert diag.percorso("https://user:pw@api.github.com:443/copilot_internal/user") == "api.github.com/copilot_internal/user"
    assert (diag.percorso("https://www.perplexity.ai/rest/billing/credits?version=2.18&source=default")
            == "www.perplexity.ai/rest/billing/credits")
    assert diag.percorso("https://api.moonshot.cn/x/1234567") == "api.moonshot.cn/x/<id>"
    assert diag.percorso("https://example.org/a/mario.rossi@gmail.com/b") == "example.org/a/<id>/b"


def test_esiti():
    assert [diag.esito(c) for c in (200, 401, 403, 429, 500, 503, 404)] == [
        "ok", "accesso negato", "accesso negato", "troppe richieste", "errore del servizio",
        "errore del servizio", "risposta inattesa"]


def test_riga_con_ora_fissa():
    at = datetime(2026, 11, 30, 10, 15, 30, tzinfo=UTC)
    line = diag.riga(at, "https://claude.ai/api/organizations?x=1", 401,
                     '{"error":"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"}', tz=UTC)
    assert line == ('2026-11-30 10:15:30 · claude · accesso negato · HTTP 401 · claude.ai/api/organizations'
                    ' · {"error":"invalid <rimosso>"}')
    assert diag.riga(at, "https://claude.ai/x", 200, "{}", tz=_zona("Europe/Rome")).startswith(
        "2026-11-30 11:15:30 · claude · ok · HTTP 200")
    assert diag.riga_rete(at, "https://api.kimi.com/coding/v1/usages?k=1", "ConnectionError", tz=UTC) == (
        "2026-11-30 10:15:30 · kimi · errore di rete · HTTP – · api.kimi.com/coding/v1/usages · ConnectionError")


def test_estratto_mascherato_prima_del_taglio_senza_a_capo():
    at = datetime(2026, 11, 30, 10, 15, 30, tzinfo=UTC)
    body = "a" * 290 + " Bearer abcdefghijklmnopqrstuvwxyz0123456789\nriga2"
    line = diag.riga(at, "https://chatgpt.com/backend-api/wham/usage", 500, body, tz=UTC)
    estratto = line.split("chatgpt.com/backend-api/wham/usage · ", 1)[1]
    assert len(estratto) <= diag.EXCERPT
    assert "abcdefghij" not in line and "\n" not in line
    assert "errore del servizio · HTTP 500" in line
    assert len(diag.riga(at, "https://x.ai/", 200, "b" * 1000, tz=UTC).split("x.ai/ · ", 1)[1]) == diag.EXCERPT


def test_registro_tiene_200_righe_e_si_ricarica(tmp_path):
    path = tmp_path / "diagnosi.log"
    reg = diag.Registro(path)
    for i in range(1, 251):
        reg.add(f"riga {i}")
    assert len(reg.lines()) == diag.MAX_LINES
    assert reg.lines()[0] == "riga 51" and reg.lines()[-1] == "riga 250"
    assert diag.Registro(path).lines() == reg.lines()   # file letto all'avvio
    reg.add("a\nb")
    assert reg.lines()[-1] == "a b"
    reg.clear()
    assert reg.lines() == [] and diag.Registro(path).lines() == []


class _Resp:
    def __init__(self, status, text):
        self.status_code, self.text = status, text


class _Http:
    def __init__(self, resp=None, exc=None):
        self.resp, self.exc = resp, exc

    def get(self, url, headers=None, timeout=None):
        if self.exc:
            raise self.exc
        return self.resp


def test_credenziale_sbagliata_401_senza_la_chiave(tmp_path, monkeypatch):
    reg = diag.install(tmp_path)
    try:
        http = _Http(_Resp(401, '{"error":"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"}'))
        with pytest.raises(AuthError):
            base.request(http, "https://claude.ai/api/organizations",
                         {"Cookie": "sessionKey=sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"})
        ultima = reg.lines()[-1]
        assert "claude" in ultima and "accesso negato" in ultima and "HTTP 401" in ultima
        assert "ABCDEFGHIJ" not in ultima and "sessionKey" not in ultima
        assert "ABCDEFGHIJ" not in (tmp_path / "diagnosi.log").read_text(encoding="utf-8")

        with pytest.raises(Exception):
            base.request(_Http(exc=ConnectionError("https://x.ai/?token=SEGRETO")), "https://api.x.ai/v1/x?k=1", {})
        ultima = reg.lines()[-1]
        assert "errore di rete" in ultima and "HTTP –" in ultima and "ConnectionError" in ultima
        assert "SEGRETO" not in ultima and "k=1" not in ultima
    finally:
        base.DIAGNOSI.remove(reg.hook)


def test_un_registro_rotto_non_ferma_il_controllo():
    def rotto(url, status, text):
        raise RuntimeError("disco pieno")
    base.DIAGNOSI.append(rotto)
    try:
        assert base.request(_Http(_Resp(200, "{}")), "https://claude.ai/x", {}) == (200, "{}")
    finally:
        base.DIAGNOSI.remove(rotto)


def test_mistral_scrive_nel_registro(tmp_path):
    from usageai.providers.mistral import MistralProvider
    reg = diag.install(tmp_path)
    try:
        with pytest.raises(AuthError):
            MistralProvider().fetch("ory_session_abc=SEGRETO", _Http(_Resp(401, "<html>login</html>")), {})
        ultima = reg.lines()[-1]
        assert "mistral" in ultima and "HTTP 401" in ultima and "SEGRETO" not in ultima
    finally:
        base.DIAGNOSI.remove(reg.hook)
