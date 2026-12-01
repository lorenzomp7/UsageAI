"""Mod. 31 (icona a due barrette) e mod. 41 (registro diagnostico senza segreti)."""
import random
import string
import time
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
    # numeri sotto chiavi segrete: via anche loro (nelle risposte di errore i contatori non servono)
    ('{"phone":393331234567,"total_tokens":5000}', '{"phone":<rimosso>,"total_tokens":<rimosso>}'),
    ('{"user_code":48213907,"session_id":9876543210,"token":1234567,"used":3}',
     '{"user_code":<rimosso>,"session_id":<rimosso>,"token":<rimosso>,"used":3}'),
    ("sk-or-v1-abcdef and sk-proj1234567890abcdefghij and xai-ABCDEFGHIJKLMNOPQRSTUVWX",
     "<rimosso> and <rimosso> and <rimosso>"),
    ("key sk-" "proj-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_abcdefghij end", "key <rimosso> end"),
    # Copilot (copilot_internal/user): login, identificativo di tracciamento, organizzazioni
    ('{"login":"mario-rossi","access_type_sku":"free_limited_copilot",'
     '"analytics_tracking_id":"0123456789abcdef0123456789abcdef","assigned_date":null,"chat_enabled":true,'
     '"organization_login_list":["acme-corp","open-source-org"],'
     '"organization_list":[{"login":"acme-corp","name":"Acme"}],"limited_user_quotas":{"chat":500,"completions":4000}}',
     '{"login":"<id>","access_type_sku":"free_limited_copilot","analytics_tracking_id":"<id>","assigned_date":null,'
     '"chat_enabled":true,"organization_login_list":<id>,"organization_list":<id>,'
     '"limited_user_quotas":{"chat":500,"completions":4000}}'),
    # ChatGPT (api/auth/session): utente con id, nome, email e immagini; token di accesso
    ('{"user":{"id":"user-AbCdEf1234567890","name":"Mario Rossi","email":"mario.rossi@gmail.com",'
     '"image":"https://s.gravatar.com/avatar/abc?s=480","picture":"https://lh3.googleusercontent.com/a/xyz",'
     '"idp":"google-oauth2","iat":1732960000,"mfa":false},"expires":"2026-12-30T10:00:00.000Z",'
     '"account":{"id":"3f2504e0-4f89-41d3-9a0c-0305e82c3301","planType":"plus","structure":"personal"},'
     '"accessToken":"eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.sig123","authProvider":"openai"}',
     '{"user":{"id":"<id>","name":"<id>","email":"<rimosso>","image":"<id>","picture":"<id>",'
     '"idp":"google-oauth2","iat":1732960000,"mfa":false},"expires":"2026-12-30T10:00:00.000Z",'
     '"account":{"id":"<id>","planType":"plus","structure":"personal"},'
     '"accessToken":"<rimosso>","authProvider":"openai"}'),
    # Codex, accesso con codice (deviceauth/usercode)
    ('{"device_auth_id":"deviceauth_0123456789abcdef","user_code":"ABCD-EFGH","interval":"5",'
     '"expires_at":"2026-11-30T10:30:00Z"}',
     '{"device_auth_id":"<rimosso>","user_code":"<rimosso>","interval":"5","expires_at":"2026-11-30T10:30:00Z"}'),
    # valori lista/oggetto di chiavi segrete; JSON dentro una stringa; testo troncato a metà valore
    ('{"tokens":{"id_token":"x","access_token":"y"},"used":3}', '{"tokens":<rimosso>,"used":3}'),
    ('"{\\"user\\":{\\"id\\":\\"u-1\\",\\"email\\":\\"a@b.co\\"}}"',
     '"{\\"user\\":{\\"id\\":\\"<id>\\",\\"email\\":\\"<rimosso>\\"}}"'),
    ('{"access_token":"abc', '{"access_token":"<rimosso>"'),
    ("key AI" "zaSyA1234567890abcdefghijklmnopqrstuv end", "key <rimosso> end"),
    ("key AI" "zaSyA1234567890abcdefghijklmnopqrstuvWXYZ_-9 end", "key <rimosso> end"),   # più lunga: niente coda
    ("cf_clearance=Abc.123-xyz; __cf_bm=x", "cf_clearance=<rimosso>; __cf_bm=x"),
    ('{"cf_clearance":"abc"}', '{"cf_clearance":"<rimosso>"}'),
    ('{"headers":{"x-api-key":"abc123","Cookie":"sessionKey=x"}}',
     '{"headers":{"x-api-key":"<rimosso>","Cookie":"<rimosso>"}}'),
    ("set-cookie: __Host-session=abc; Path=/\nok", "set-cookie: <rimosso>\nok"),
    # Unicode: stesse regole ASCII in Python e Kotlin (lettere accentate e emoji non sono «parola»)
    ("città 😀 Bearer abc123 ünï mario.rossi@gmail.com", "città 😀 Bearer <rimosso> ünï utente@example.com"),
    ("éghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123 fine", "é<rimosso> fine"),
    ('{"name":"Zoë Müller","città":"Milano"}', '{"name":"<id>","città":"Milano"}'),
    ("scrivi a zoë.müller@città.it ora", "scrivi a utente@example.com ora"),
    ("contatto «mario@x.it», grazie", "contatto «utente@example.com», grazie"),
    ("usa Bearer\u00a0abc.def-123 qui", "usa Bearer <rimosso> qui"),
    ("usa Bearer\u3000abc qui", "usa Bearer <rimosso> qui"),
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
    assert diag.servizio("https://api.moonshot.cn/v1/x") == "moonshot"   # mod. 47: saldo della piattaforma API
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
    assert diag.percorso("https://example.org/u/mario.rossi%40gmail.com/x") == "example.org/u/<id>/x"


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
    # risposte 2xx: niente estratto (contengono i dati dell'account)
    assert diag.riga(at, "https://claude.ai/x", 200, '{"email":"a@b.co"}', tz=_zona("Europe/Rome")) == (
        "2026-11-30 11:15:30 · claude · ok · HTTP 200 · claude.ai/x")
    assert diag.riga(at, "https://claude.ai/x", 204, "x", tz=UTC).endswith("HTTP 204 · claude.ai/x")
    assert diag.riga_rete(at, "https://api.kimi.com/coding/v1/usages?k=1", "ConnectionError", tz=UTC) == (
        "2026-11-30 10:15:30 · kimi · errore di rete · HTTP – · api.kimi.com/coding/v1/usages · ConnectionError")


TOKEN = "Zx9" + "aB3_-cD4eF5gH6iJ7kL8mN9oP0qR1sT2uV3wX4yZ"   # 43 caratteri: riconosciuto solo dalla lunghezza


def test_estratto_mascherato_prima_del_taglio_senza_a_capo():
    at = datetime(2026, 11, 30, 10, 15, 30, tzinfo=UTC)
    # Il token comincia al carattere 280: tagliato a 300 ne resterebbero 20, troppo pochi per riconoscerlo.
    body = "a" * 279 + " " + TOKEN + "\nriga2"
    line = diag.riga(at, "https://chatgpt.com/backend-api/wham/usage", 500, body, tz=UTC)
    estratto = line.split("chatgpt.com/backend-api/wham/usage · ", 1)[1]
    assert estratto == "a" * 279 + " <rimosso> riga2"
    assert TOKEN[:10] not in line and "\n" not in line
    assert "errore del servizio · HTTP 500" in line
    assert len(diag.riga(at, "https://x.ai/", 500, "b" * 1000, tz=UTC).split("x.ai/ · ", 1)[1]) == diag.EXCERPT
    # taglio per caratteri Unicode (come in Kotlin, che non spezza le coppie surrogate)
    assert diag.riga(at, "https://x.ai/", 500, "a" + "😀" * 400, tz=UTC).split("x.ai/ · ", 1)[1] == "a" + "😀" * 299


def test_testi_lunghi_veloci_e_senza_segreti_spezzati():
    at = datetime(2026, 11, 30, 10, 15, 30, tzinfo=UTC)
    rnd = random.Random(41)
    b64 = "".join(rnd.choice(string.ascii_letters + string.digits + "-_") for _ in range(100_000))
    for body in (b64, "x" * 100_000, "a@" * 50_000, '{"name":"' + "y" * 100_000, "é" * 100_000):
        t0 = time.perf_counter()
        line = diag.riga(at, "https://claude.ai/api/x", 500, body, tz=UTC)
        assert time.perf_counter() - t0 < 2, body[:20]
        assert len(line) < 400
    line = diag.riga(at, "https://claude.ai/api/x", 500, b64, tz=UTC)
    assert not any(b64[i:i + 12] in line for i in range(len(b64) - 12))
    # Segreto a cavallo del prefisso mascherato: ne restano 23 caratteri, troppo pochi per riconoscerlo.
    # Senza togliere la coda comparirebbero nell'estratto (il resto si riduce a «<rimosso>»).
    corpo = "Q1" * ((diag.PREFISSO - 24) // 2) + " " + TOKEN
    line = diag.riga(at, "https://claude.ai/api/x", 500, corpo, tz=UTC)
    assert TOKEN[:10] not in line and line.endswith("claude.ai/api/x · ")


def test_registro_tiene_200_righe_e_si_ricarica(tmp_path):
    path = tmp_path / "diagnosi.log"
    reg = diag.Registro(path)
    for i in range(1, 251):
        reg.add(f"riga {i}")
    assert len(reg.lines()) == diag.MAX_LINES
    assert reg.lines()[0] == "riga 51" and reg.lines()[-1] == "riga 250"
    assert diag.Registro(path).lines() == reg.lines()   # file letto all'avvio
    reg.add("a\nb\u2028c")
    assert reg.lines()[-1] == "a b\u2028c" and diag.Registro(path).lines()[-1] == "a b\u2028c"
    assert not (tmp_path / "diagnosi.log.tmp").exists()   # scrittura atomica: .tmp rinominato
    reg.clear()
    assert reg.lines() == [] and diag.Registro(path).lines() == []


def test_cancella_il_registro_dal_menu(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    app = app_mod.UsageApp(providers=[], http=object(), tray=FakeTray())
    app.clear_diag()   # senza registro non fa nulla
    app.diag = diag.Registro(tmp_path / "diagnosi.log")
    app.diag.add("riga")
    app.clear_diag()
    assert app.diag.lines() == []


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
