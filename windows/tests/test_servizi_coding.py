"""Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18)
e codifica protobuf.

Stessi casi di android/app/src/test/.../ServiziCodingTest.kt. Le fixture «costruita» vanno confermate con una
registrazione vera.
"""
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from usageai import diag, grpcweb
from usageai.core import PROVIDER_NAMES
from usageai.grpcweb import PbField
from usageai.providers import BY_ID, ApiError, AuthError
from usageai.core import month_before
import subprocess

from usageai.providers import amp, base, opencode, windsurf
from usageai import sanifica

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "fixtures"


def fixture_text(path: str) -> str:
    return (FIXTURES / path).read_text(encoding="utf-8")


def fixture(path: str):
    return json.loads(fixture_text(path))


def hex_fixture(path: str) -> bytes:
    """Fixture .hex: righe con # = commenti, gli spazi non contano."""
    righe = [r for r in fixture_text(path).splitlines() if not r.lstrip().startswith("#")]
    return bytes.fromhex("".join("".join(righe).split()))


def ts(s: float) -> datetime:
    return datetime.fromtimestamp(s, tz=timezone.utc)


class Resp:
    def __init__(self, status, body):
        self.status_code = status
        if isinstance(body, bytes):
            self.content = body
            self.text = body.decode("utf-8", errors="replace")
        else:
            self.text = body if isinstance(body, str) else json.dumps(body)
            self.content = self.text.encode("utf-8")


class Http:
    def __init__(self, *responses):
        self.responses = list(responses)
        self.calls = []

    def get(self, url, headers=None, timeout=None):
        self.calls.append(("GET", url, headers or {}, None))
        return self.responses.pop(0)

    def post(self, url, headers=None, data=None, timeout=None):
        self.calls.append(("POST", url, headers or {}, data))
        return self.responses.pop(0)


# ---------------- Infrastruttura: codifica protobuf e POST ----------------

def test_pb_encode_round_trips_through_pb_decode():
    fields = [
        PbField(1, "bytes", b"tok"),
        PbField(2, "varint", 1),
        PbField(3, "varint", -1),                  # 10 byte
        PbField(4, "varint", -(2 ** 63)),          # 10 byte
        PbField(5, "varint", 300),
        PbField(6, "fixed64", -2),
        PbField(7, "fixed32", 123_456),
        PbField(536_870_911, "bytes", b""),
    ]
    assert grpcweb.pb_decode(grpcweb.pb_encode(fields)) == fields
    assert len(grpcweb.pb_encode_field(3, "varint", -1)) == 1 + 10
    assert grpcweb.pb_encode_field(1, "varint", 300).hex(" ") == "08 ac 02"


def test_post_binary_skips_observers_and_logs_only_the_size(monkeypatch):
    seen, logged = [], []
    monkeypatch.setattr(base, "OSSERVATORI", [lambda url, text: seen.append(url)])
    monkeypatch.setattr(base, "DIAGNOSI", [lambda url, status, text: logged.append((status, text))])
    http = Http(Resp(200, b"\x0a\x01\x00\xff"))
    status, body = base.post(http, "https://esempio.test/x", {"A": "b"}, b"\x01\x02", binary=True)
    assert (status, body) == (200, b"\x0a\x01\x00\xff")
    assert seen == []
    assert logged == [(200, "(binario, 4 byte)")]
    assert http.calls[0][3] == b"\x01\x02"


def test_post_text_works_like_request(monkeypatch):
    seen, logged = [], []
    monkeypatch.setattr(base, "OSSERVATORI", [lambda url, text: seen.append(text)])
    monkeypatch.setattr(base, "DIAGNOSI", [lambda url, status, text: logged.append((status, text))])
    assert base.post(Http(Resp(200, '{"ok":true}')), "https://esempio.test/x", {}, "{}") == (200, '{"ok":true}')
    assert seen == ['{"ok":true}'] and logged == [(200, '{"ok":true}')]
    with pytest.raises(AuthError):
        base.post(Http(Resp(401, b"")), "https://esempio.test/x", {}, b"", binary=True)
    with pytest.raises(ApiError):
        base.post(Http(Resp(503, b"\x00")), "https://esempio.test/x", {}, b"", binary=True)


# ---------------- OpenCode (mod. 16) ----------------

NOW = datetime(2026, 12, 1, 10, 0, tzinfo=timezone.utc)


def test_opencode_tells_key_from_cookie():
    assert opencode.is_cookie("abc") is False
    assert opencode.is_cookie("  sk-opencode-123  ") is False
    assert opencode.is_cookie("auth=x; a=b") is True
    assert opencode.is_cookie("Cookie: __Host-console_session=abc") is True


def test_opencode_api_fixture():
    ws = opencode.parse_usage(fixture("opencode/go-usage.costruita.json"), NOW)
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:week", "opencode:month"]
    five, week, month = ws
    assert (five.label, five.utilization, five.resets_at, five.length) == (
        "Sessione 5 ore", 1, NOW + timedelta(seconds=3600), timedelta(hours=5))   # 1 è l'1%, non il 100%
    assert (week.label, week.utilization, week.resets_at) == ("Settimana", 35.5, NOW + timedelta(seconds=259_200))
    reset = NOW + timedelta(seconds=1_209_600)
    assert (month.label, month.utilization, month.resets_at) == ("Mese", 12, reset)
    assert month.length == reset - month_before(reset)
    assert all(w.provider == "opencode" and not w.is_info for w in ws)


def test_opencode_api_variants():
    data = {"usage": {"rolling": {"used_percent": "40", "resetAt": 1764597600000},
                      "monthly": {"used": 5, "limit": 20}, "renew_at": "2026-12-15T00:00:00Z"}}
    ws = opencode.parse_usage(data, NOW)
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:month"]
    assert (ws[0].utilization, ws[0].resets_at) == (40, ts(1_764_597_600))
    assert (ws[1].utilization, ws[1].resets_at) == (25, datetime(2026, 12, 15, tzinfo=timezone.utc))
    (only,) = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 150}}}, NOW)
    assert only.resets_at is None and only.utilization == 100
    for bad in ({"usage": {"weekly": {"usagePercent": 3}}}, []):
        with pytest.raises(ApiError, match="Risposta di OpenCode cambiata."):
            opencode.parse_usage(bad, NOW)


def test_opencode_org_id_picks_workspace():
    assert opencode.org_id(fixture("opencode/console-orgs.costruita.json")) == "wrk_01JEXAMPLEWORK"
    assert opencode.org_id({"data": [{"id": "x"}, {"id": "org_abc"}]}) == "org_abc"
    assert opencode.org_id([{"id": "usr_1"}]) is None
    assert opencode.org_id("non json") is None


def test_opencode_console_fixture():
    ws = opencode.parse_console(fixture("opencode/console-go-status.costruita.json"), NOW)
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:week", "opencode:month"]
    five, week, month = ws
    assert five.utilization == pytest.approx(41.6667, abs=1e-3)
    assert five.resets_at == datetime(2026, 12, 1, 15, tzinfo=timezone.utc)
    assert (week.utilization, week.resets_at, week.length) == (25, None, timedelta(days=7))
    end = datetime(2026, 12, 20, tzinfo=timezone.utc)
    assert (month.utilization, month.resets_at, month.length) == (25, end, end - month_before(end))


def test_opencode_console_without_go():
    for data in (None, {"access": None}):
        with pytest.raises(ApiError, match="Nessun abbonamento OpenCode Go su questo account."):
            opencode.parse_console(data, NOW)
    with pytest.raises(ApiError, match="cambiata"):
        opencode.parse_console({"access": {"meters": {}}}, NOW)


def test_opencode_zen_balance():
    w = opencode.zen_balance(fixture("opencode/billing-status.costruita.json"))
    assert (w.key, w.label, w.note, w.amount, w.is_info) == ("opencode:zen", "Saldo Zen", "4,20 $", 4.2, True)
    neg = opencode.zen_balance({"billingMode": "prepaid", "mode": "pay-as-you-go", "balanceMicroCents": "-100000000"})
    assert (neg.note, neg.amount) == ("-1,00 $", -1.0)
    for data in ({"billingMode": "seat", "mode": "pay-as-you-go", "balanceMicroCents": "420000000"},
                 {"billingMode": "prepaid", "mode": "invoiceable", "balanceMicroCents": "420000000"},
                 {"billingMode": "prepaid", "mode": "pay-as-you-go", "balanceMicroCents": "4.2"}):
        assert opencode.zen_balance(data) is None


def test_opencode_fetch_with_key(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    http = Http(Resp(200, fixture("opencode/go-usage.costruita.json")))
    ws = BY_ID["opencode"].fetch(" chiave ", http, {})
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:week", "opencode:month"]
    assert http.calls[0][1] == opencode.API_URL and http.calls[0][2]["Authorization"] == "Bearer chiave"
    with pytest.raises(AuthError, match="La chiave di OpenCode Go non è valida."):
        BY_ID["opencode"].fetch("chiave", Http(Resp(401, "{}")), {})


def test_opencode_fetch_with_cookie_uses_workspace_header(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    cache = {}
    http = Http(Resp(200, fixture("opencode/console-orgs.costruita.json")),
                Resp(200, fixture("opencode/console-go-status.costruita.json")),
                Resp(200, fixture("opencode/billing-status.costruita.json")))
    ws = BY_ID["opencode"].fetch("__Host-console_session=abc", http, cache)
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:week", "opencode:month", "opencode:zen"]
    assert cache["org_id"] == "wrk_01JEXAMPLEWORK"
    assert "x-org-id" not in http.calls[0][2]
    assert [c[2].get("x-org-id") for c in http.calls[1:]] == ["wrk_01JEXAMPLEWORK"] * 2
    assert http.calls[1][2]["Cookie"] == "__Host-console_session=abc"
    # id in cache rifiutato (400): lo dimentico e lo rileggo una volta; un errore del saldo non toglie le finestre
    http = Http(Resp(400, "{}"), Resp(200, fixture("opencode/console-orgs.costruita.json")),
                Resp(200, fixture("opencode/console-go-status.costruita.json")), Resp(500, ""))
    cache = {"org_id": "wrk_vecchio"}
    ws = BY_ID["opencode"].fetch("auth=x", http, cache)
    assert [w.key for w in ws] == ["opencode:five_hour", "opencode:week", "opencode:month"]
    assert cache["org_id"] == "wrk_01JEXAMPLEWORK"


def test_opencode_fetch_zen_only_and_expired(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    http = Http(Resp(200, '{"access": null}'), Resp(200, fixture("opencode/billing-status.costruita.json")))
    (zen,) = BY_ID["opencode"].fetch("auth=x", http, {"org_id": "wrk_1"})
    assert zen.key == "opencode:zen"
    with pytest.raises(ApiError, match="Nessun abbonamento"):
        BY_ID["opencode"].fetch("auth=x", Http(Resp(200, "null"), Resp(200, "{}")), {"org_id": "wrk_1"})
    with pytest.raises(AuthError, match="Accesso a opencode.ai scaduto"):
        BY_ID["opencode"].fetch("auth=x", Http(Resp(401, "{}")), {"org_id": "wrk_1"})


def test_opencode_name_diagnosis_and_recordings():
    assert PROVIDER_NAMES["opencode"] == "OpenCode" and BY_ID["opencode"].name == "OpenCode"
    assert diag.servizio("https://opencode.ai/console/api/go/status") == "opencode"
    nomi = {nome for servizio, nome, rx in sanifica.SERVIZI if servizio == "opencode"}
    assert nomi == {"go-usage", "console-go-status", "console-billing"}


# ---------------- Amp (mod. 17) ----------------

def test_amp_free_display_fixture():
    now = ts(1_700_000_000)
    ws = amp.parse(fixture_text("amp/display-free.AmpUsageParserTests_swift.txt"), now, timezone.utc)
    assert [w.key for w in ws] == ["amp:free", "amp:credits", "amp:ws:meow"]
    free, credits, meow = ws
    assert free.label == "Amp Free" and free.utilization == pytest.approx(52.9)
    assert free.length == timedelta(hours=24)
    assert free.resets_at == now + timedelta(seconds=round(5.29 / 0.42 * 3600))
    assert (credits.label, credits.note, credits.amount) == ("Crediti personali", "25,64 $", 25.64)
    assert (meow.label, meow.note, meow.amount) == ("Crediti workspace meow", "10,22 $", None)


def test_amp_tier_display_fixture():
    now = datetime(2026, 9, 16, 12, tzinfo=timezone.utc)
    ws = amp.parse(fixture_text("amp/display-tier.AmpUsageParserTests_swift.txt"), now, timezone.utc)
    assert [w.key for w in ws] == ["amp:agent", "amp:credits"]
    agent = ws[0]
    assert agent.label == "Agent del piano Megawatt" and agent.utilization == pytest.approx(7.15)
    assert (agent.resets_at, agent.length) == (datetime(2026, 10, 13, tzinfo=timezone.utc), timedelta(days=30))
    assert ws[1].note == "20,00 $"
    (days,) = amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $5 of $10 remaining - resets upon renewal "
                        "in 3 days", now, timezone.utc)
    assert (days.utilization, days.resets_at) == (50, now + timedelta(days=3))
    (months,) = amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $10 of $10 remaining, resets upon renewal "
                          "in 1 month", now, timezone.utc)
    assert (months.resets_at, months.length) == (datetime(2026, 10, 16, 12, tzinfo=timezone.utc), timedelta(days=30))
    with pytest.raises(ApiError):
        amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $0 of $0 remaining - resets upon renewal in 3 days",
                  now)


def test_amp_api_fixture_and_free_dollars():
    now = ts(1_700_005_000)
    ws = amp.parse(amp.display_text(fixture("amp/balance-info.costruita.json")), now, timezone.utc)
    assert [w.key for w in ws] == ["amp:free", "amp:credits", "amp:ws:Alpha Team", "amp:ws:Beta"]
    free = ws[0]
    assert (free.utilization, free.length, free.resets_at) == (40, timedelta(hours=20), now + timedelta(hours=8))
    assert [w.note for w in ws[1:]] == ["12,50 $", "1234,56 $", "7,00 $"]


@pytest.mark.parametrize("zone", [None, "manuale"])
def test_amp_free_percent_resets_at_eight_pm_new_york(monkeypatch, zone):
    if zone == "manuale":   # come su Windows senza tzdata: regole USA scritte a mano
        monkeypatch.setattr(amp, "_new_york", lambda: None)
    else:
        try:
            from zoneinfo import ZoneInfo
            ZoneInfo("America/New_York")
        except Exception:
            pytest.fail("fuso America/New_York non disponibile: in CI serve il pacchetto tzdata")
    winter = ts(1_700_000_000)   # 14/11/2023 17:13 a New York (EST)
    (w,) = amp.parse("Signed in as utente\nAmp Free: 80% remaining today (resets daily) - https://ampcode.com/settings",
                     winter)
    assert (w.utilization, w.resets_at, w.length) == (20, datetime(2023, 11, 15, 1, tzinfo=timezone.utc),
                                                      timedelta(hours=24))
    summer = datetime(2026, 7, 1, 12, tzinfo=timezone.utc)   # EDT
    assert amp.next_free_reset(summer) == datetime(2026, 7, 2, 0, tzinfo=timezone.utc)
    assert amp.next_free_reset(datetime(2026, 7, 2, tzinfo=timezone.utc)) == datetime(2026, 7, 3, tzinfo=timezone.utc)
    # giorni del cambio d'ora: 8/3/2026 (inizia l'ora legale) e 1/11/2026 (finisce)
    assert amp.next_free_reset(datetime(2026, 3, 8, 12, tzinfo=timezone.utc)) == datetime(2026, 3, 9, 0, tzinfo=timezone.utc)
    assert amp.next_free_reset(datetime(2026, 11, 1, 12, tzinfo=timezone.utc)) == datetime(2026, 11, 2, 1, tzinfo=timezone.utc)
    (no_reset,) = amp.parse("Signed in as utente\nAmp Free: 61% remaining", winter)
    assert no_reset.resets_at is None


def test_amp_cleans_ansi_bold_and_enterprise():
    ws = amp.parse("\x1b[2mSigned in as utente (team)\x1b[0m\n**Amp Free:** 0% remaining today (resets daily)\n"
                   "**Workspace Acme Corp:** usage paid by your enterprise", ts(1_700_000_000))
    assert [w.key for w in ws] == ["amp:free", "amp:ent:Acme Corp"]
    assert ws[0].utilization == 100
    assert (ws[1].label, ws[1].note) == ("Workspace Acme Corp", "pagato dall'azienda")


def test_amp_errors():
    for text in ("", "Signed in as utente\nNiente da leggere"):
        with pytest.raises(ApiError, match="Risposta di Amp cambiata."):
            amp.parse(text, ts(0))
    with pytest.raises(AuthError, match="Accesso ad Amp scaduto"):
        amp.parse("You are not logged in. Run amp login.", ts(0))
    with pytest.raises(AuthError, match="Accesso ad Amp scaduto"):
        amp.display_text(fixture("amp/balance-info-auth.costruita.json"))
    with pytest.raises(ApiError, match="Amp ha risposto con un errore: «boom»."):
        amp.display_text({"ok": False, "error": {"code": "x", "message": "boom"}})
    with pytest.raises(ApiError, match="cambiata"):
        amp.display_text({"ok": True, "result": {}})


def test_amp_fetch_with_token(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    monkeypatch.setattr(base, "OSSERVATORI", [])
    http = Http(Resp(200, fixture("amp/balance-info.costruita.json")))
    provider = amp.AmpProvider(find_exe=lambda: None)
    assert provider.auto_credential() is None
    ws = provider.fetch(" tok ", http, {})
    assert [w.key for w in ws][:2] == ["amp:free", "amp:credits"]
    method, url, headers, data = http.calls[0]
    assert (method, url, data) == ("POST", amp.URL, '{"method":"userDisplayBalanceInfo","params":{}}')
    assert headers["Authorization"] == "Bearer tok" and headers["Content-Type"] == "application/json"
    with pytest.raises(AuthError, match="Accesso ad Amp scaduto"):
        provider.fetch("tok", Http(Resp(401, "{}")), {})


def test_amp_fetch_with_cli():
    text = fixture_text("amp/display-free.AmpUsageParserTests_swift.txt")
    provider = amp.AmpProvider(find_exe=lambda: "amp", cli=lambda exe: text)
    assert provider.auto_credential() == amp.AUTO
    cache = {}
    ws = provider.fetch(amp.AUTO, Http(), cache)
    assert [w.key for w in ws] == ["amp:free", "amp:credits", "amp:ws:meow"] and cache["source"] == "cli"


def test_amp_read_with_cli_uses_fixed_arguments_and_limits_output():
    calls = []

    class Done:
        def __init__(self, code, out, err=b""):
            self.returncode, self.stdout, self.stderr = code, out, err

    def run(args, **kw):
        calls.append((args, kw))
        return Done(0, b"Signed in as utente\n" + b"x" * (amp.MAX_OUTPUT + 10))

    out = amp.read_with_cli("C:/amp.cmd", run=run)
    assert calls[0][0] == ["C:/amp.cmd", "usage"]
    assert calls[0][1]["timeout"] == amp.CLI_TIMEOUT and calls[0][1]["stdin"] == subprocess.DEVNULL
    assert len(out) == amp.MAX_OUTPUT
    with pytest.raises(AuthError):
        amp.read_with_cli("amp", run=lambda a, **k: Done(1, b"", b"Not logged in. Run amp login"))
    with pytest.raises(ApiError, match="codice 2"):
        amp.read_with_cli("amp", run=lambda a, **k: Done(2, b"", b"boom"))

    def slow(a, **k):
        raise subprocess.TimeoutExpired(a, 20)
    with pytest.raises(ApiError, match="in tempo"):
        amp.read_with_cli("amp", run=slow)


def test_amp_name_diagnosis_and_recordings():
    assert PROVIDER_NAMES["amp"] == "Amp" and BY_ID["amp"].name == "Amp"
    assert diag.servizio("https://ampcode.com/api/internal?userDisplayBalanceInfo") == "amp"
    assert sanifica.servizio_di("https://ampcode.com/api/internal?userDisplayBalanceInfo") == ("amp", "balance-info")


# ---------------- Windsurf (mod. 18) ----------------

def test_windsurf_request_bytes():
    assert windsurf.request_body("tok").hex(" ") == "0a 03 74 6f 6b 10 01"


def test_windsurf_fixture_gives_day_week_and_plan():
    ws = windsurf.parse(hex_fixture("windsurf/plan-status.costruita.hex"), ts(1_764_500_000), timezone.utc)
    assert [w.key for w in ws] == ["windsurf:day", "windsurf:week", "windsurf:plan"]
    day, week, plan = ws
    assert (day.label, day.utilization, day.resets_at, day.length) == (
        "Giorno", 28, ts(1_764_583_200), timedelta(days=1))
    assert (week.label, week.utilization, week.resets_at, week.length) == (
        "Settimana", 60, ts(1_764_928_800), timedelta(days=7))
    assert plan.is_info and (plan.label, plan.note) == ("Piano", "Pro")
    assert all(w.provider == "windsurf" for w in ws)


def test_windsurf_plan_end_and_missing_zero():
    info = grpcweb.pb_encode([PbField(2, "bytes", b"Teams")])
    end = grpcweb.pb_encode([PbField(1, "varint", 1_798_675_200), PbField(2, "varint", 5)])
    status = grpcweb.pb_encode([PbField(1, "bytes", info), PbField(3, "bytes", end),
                                PbField(17, "varint", 1_764_583_200)])
    ws = windsurf.parse(grpcweb.pb_encode([PbField(1, "bytes", status)]), ts(1_764_500_000), timezone.utc)
    assert [w.key for w in ws] == ["windsurf:day", "windsurf:plan"]
    assert ws[0].utilization == 100
    assert ws[1].note == "Teams · fino al 31/12"


def test_windsurf_auth_accepts_snake_and_camel_case():
    snake = ('{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc",'
             '"devin_primary_org_id":"org"}')
    expected = windsurf.WindsurfAuth("s", "a", "acc", "org")
    assert windsurf.auth(snake) == expected
    camel = '{\n  "devinSessionToken": "s",\n  "auth1Token": "a",\n  "accountId": "acc",\n  "primaryOrgId": "org"\n}'
    assert windsurf.auth(camel) == expected
    assert windsurf.auth(f"'{snake}'") == expected
    assert windsurf.auth('{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc"}') is None
    assert windsurf.auth('{"devin_session_token":" ","devin_auth1_token":"a","devin_account_id":"acc",'
                         '"devin_primary_org_id":"org"}') is None
    assert windsurf.auth("non è json") is None


def test_windsurf_truncated_bytes_are_unreadable():
    good = hex_fixture("windsurf/plan-status.costruita.hex")
    for body in (good[:-3], grpcweb.pb_encode([PbField(2, "varint", 1)]), b""):
        with pytest.raises(ApiError, match="Risposta di Windsurf non leggibile."):
            windsurf.parse(body, ts(0))


def test_windsurf_fetch_sends_protobuf_and_headers(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    cred = ('{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc",'
            '"devin_primary_org_id":"org"}')
    http = Http(Resp(200, hex_fixture("windsurf/plan-status.costruita.hex")))
    ws = BY_ID["windsurf"].fetch(cred, http, {})
    assert [w.key for w in ws] == ["windsurf:day", "windsurf:week", "windsurf:plan"]
    method, url, headers, data = http.calls[0]
    assert method == "POST" and url == windsurf.URL
    assert data == windsurf.request_body("s")
    assert headers["Content-Type"] == "application/proto" and headers["Connect-Protocol-Version"] == "1"
    assert (headers["x-devin-auth1-token"], headers["x-devin-account-id"], headers["x-devin-primary-org-id"]) == (
        "a", "acc", "org")
    with pytest.raises(AuthError, match="Sessione di Windsurf non valida"):
        BY_ID["windsurf"].fetch("{}", Http(), {})
    with pytest.raises(AuthError, match="Accesso a Windsurf scaduto"):
        BY_ID["windsurf"].fetch(cred, Http(Resp(401, b"")), {})


def test_windsurf_name_and_diagnosis():
    assert PROVIDER_NAMES["windsurf"] == "Windsurf" and BY_ID["windsurf"].name == "Windsurf"
    assert diag.servizio("https://windsurf.com/_backend/x") == "windsurf"
    assert diag.servizio("https://app.devin.ai/x") == "windsurf"
