"""Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18)
e codifica protobuf.

Stessi casi di android/app/src/test/.../ServiziCodingTest.kt. Le fixture «costruita» vanno confermate con una
registrazione vera.
"""
import json
import os
import shutil
import threading
import time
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


@pytest.mark.parametrize("huge", [1e18, 1e20, "1e20", 32_503_680_001])
def test_opencode_dates_beyond_year_3000_are_unknown(huge):
    """Come windsurf.py (anno 3000): oltre → reset ignoto, mai eccezioni. Stessi casi in ServiziCodingTest.kt."""
    now = ts(1_764_500_000)
    ws = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 1, "resetInSec": huge},
                                         "weekly": {"usagePercent": 2, "resetAt": huge},
                                         "monthly": {"usagePercent": 3}},
                               "renewAt": huge}, now)
    assert [(w.key, w.resets_at) for w in ws] == [("opencode:five_hour", None), ("opencode:week", None),
                                                  ("opencode:month", None)]
    assert ws[2].length == timedelta(days=30)
    ws = opencode.parse_console({"access": {"endsAt": huge, "meters": {
        "fiveHour": {"usedMicroCents": 1, "limitMicroCents": 10, "resetInSec": huge},
        "week": {"usedMicroCents": 1, "limitMicroCents": 10, "resetsAt": huge},
        "month": {"usedMicroCents": 1, "limitMicroCents": 10}}}}, now)
    assert [w.resets_at for w in ws] == [None, None, None]


def test_opencode_dates_up_to_year_3000_still_work():
    now = ts(1_764_500_000)
    limit = 32_503_680_000
    (five,) = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 1, "resetAt": limit}}}, now)
    assert five.resets_at == ts(limit)
    (five,) = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 1, "resetAt": limit * 1000}}}, now)
    assert five.resets_at == ts(limit)
    (five,) = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 1, "resetInSec": limit - 1_764_500_000}}}, now)
    assert five.resets_at == ts(limit)
    (five,) = opencode.parse_usage({"usage": {"rolling": {"usagePercent": 1, "resetInSec": limit - 1_764_500_000 + 1,
                                                          "resetAt": "2026-12-01T00:00:00Z"}}}, now)
    assert five.resets_at == datetime(2026, 12, 1, tzinfo=timezone.utc)   # resetIn fuori scala: vale resetAt


def test_opencode_key_with_control_characters_is_refused_without_echo(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    for bad in ("segreto\nX-Evil: 1", "seg\treto", "segreto\x7f"):
        with pytest.raises(AuthError, match="La chiave di OpenCode Go contiene caratteri non validi") as e:
            BY_ID["opencode"].fetch(bad, Http(), {})
        assert "seg" not in str(e.value) and "Evil" not in str(e.value)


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


class _Stream:
    """Pipe finta: restituisce i byte e poi la fine (b""), oppure resta bloccata finché release non è impostato."""

    def __init__(self, data: bytes = b"", release: threading.Event | None = None):
        self.data, self.release = data, release

    def read(self, n=-1):
        if self.release is not None:
            self.release.wait(30)
            return b""
        out, self.data = self.data[:n], self.data[n:]
        return out


class _Proc:
    def __init__(self, out=b"", err=b"", code=0, release=None, pid=4242):
        self.stdout = _Stream(out, release)
        self.stderr = _Stream(err, release)
        self.code, self.release, self.pid = code, release, pid
        self.killed = False

    def wait(self, timeout=None):
        if self.release is not None and not self.release.wait(timeout):
            raise subprocess.TimeoutExpired("amp", timeout)
        return self.code

    def kill(self):
        self.killed = True

    def communicate(self, *a, **k):   # mai: su Windows può restare bloccato per sempre
        raise AssertionError("communicate() non va usato")


def test_amp_read_with_cli_uses_fixed_arguments_and_limits_output():
    calls = []

    def popen(args, **kw):
        calls.append((args, kw))
        return _Proc(b"Signed in as utente\n" + b"x" * (amp.MAX_OUTPUT + 10))

    killed = []
    out = amp.read_with_cli("C:/amp.cmd", popen=popen, kill=killed.append)
    assert calls[0][0] == ["C:/amp.cmd", "usage"]
    kw = calls[0][1]
    assert kw["stdin"] == subprocess.DEVNULL and kw["stdout"] == kw["stderr"] == subprocess.PIPE
    assert kw["env"]["NO_COLOR"] == "1" and "timeout" not in kw
    assert len(out) == amp.MAX_OUTPUT and len(killed) == 1   # troppo lunga: tronco e fermo la CLI
    assert amp.read_with_cli("amp", popen=lambda a, **k: _Proc(b"ok\n")) == "ok\n"
    with pytest.raises(AuthError):
        amp.read_with_cli("amp", popen=lambda a, **k: _Proc(b"", b"Not logged in. Run amp login", 1))
    with pytest.raises(ApiError, match="codice 2"):
        amp.read_with_cli("amp", popen=lambda a, **k: _Proc(b"", b"boom", 2))

    def broken(a, **k):
        raise FileNotFoundError("amp")
    with pytest.raises(ApiError, match="Non riesco ad avviare"):
        amp.read_with_cli("amp", popen=broken)


def test_amp_read_with_cli_uses_stderr_when_stdout_is_empty():
    text = amp.read_with_cli("amp", popen=lambda a, **k: _Proc(b"  \n", b"Signed in as utente\nAmp Free: 80% remaining"))
    assert text.startswith("Signed in as utente")
    assert amp.read_with_cli("amp", popen=lambda a, **k: _Proc(b"out", b"err")) == "out"


def test_amp_read_with_cli_times_out_even_if_the_pipes_never_close():
    """amp.cmd su Windows: ucciso cmd.exe, node.exe tiene aperte le pipe. La lettura non deve bloccarsi."""
    release = threading.Event()
    proc = _Proc(release=release)
    killed = []
    t0 = time.monotonic()
    try:
        with pytest.raises(ApiError, match="non ha risposto in tempo"):
            amp.read_with_cli("amp", timeout=0.3, popen=lambda a, **k: proc, kill=killed.append)
    finally:
        release.set()
    assert time.monotonic() - t0 < 5
    assert killed == [proc]
    # stdout chiusa ma il processo non finisce: stessa scadenza
    release2 = threading.Event()
    proc2 = _Proc(b"Signed in as utente\n", b"")
    proc2.release = release2   # wait() resta in attesa, le pipe no
    killed2 = []
    try:
        with pytest.raises(ApiError, match="in tempo"):
            amp.read_with_cli("amp", timeout=0.3, popen=lambda a, **k: proc2, kill=killed2.append)
    finally:
        release2.set()
    assert killed2 == [proc2]


def test_amp_kill_tree_uses_taskkill_on_windows(monkeypatch):
    runs = []
    monkeypatch.setattr(amp.sys, "platform", "win32")
    monkeypatch.setattr(amp.subprocess, "run", lambda args, **kw: runs.append((args, kw)))
    proc = _Proc(pid=777)
    amp._kill_tree(proc)
    (args, kw), = runs
    assert args[0].endswith("System32\\taskkill.exe") and args[1:] == ["/T", "/F", "/PID", "777"]   # rev. 6, S2
    assert kw["timeout"] == 5 and kw["creationflags"] == 0x08000000 and kw["stdin"] == subprocess.DEVNULL
    assert proc.killed

    def slow(args, **kw):
        raise subprocess.TimeoutExpired(args, 5)
    monkeypatch.setattr(amp.subprocess, "run", slow)
    proc = _Proc()
    amp._kill_tree(proc)   # taskkill bloccato: nessuna eccezione, kill comunque
    assert proc.killed
    monkeypatch.setattr(amp.sys, "platform", "linux")
    monkeypatch.setattr(amp.subprocess, "run", lambda *a, **k: pytest.fail("taskkill solo su Windows"))
    proc = _Proc()
    amp._kill_tree(proc)
    assert proc.killed


def test_amp_executable_ignores_the_current_folder(monkeypatch, tmp_path):
    here, bin_dir = tmp_path / "download", tmp_path / "bin"
    here.mkdir()
    bin_dir.mkdir()
    exe_name = "amp.cmd" if os.name == "nt" else "amp"   # su Windows which() vuole un'estensione di PATHEXT
    for d in (here, bin_dir):
        exe = d / exe_name
        exe.write_text("#!/bin/sh\n", encoding="utf-8")
        exe.chmod(0o755)
    monkeypatch.chdir(here)
    monkeypatch.setenv("PATH", os.pathsep.join([".", "", str(here)]))
    assert amp.amp_executable() is None   # solo nella cartella corrente (anche se è in PATH): mai
    monkeypatch.setenv("PATH", os.pathsep.join([".", "relativa", str(bin_dir)]))
    assert os.path.normcase(amp.amp_executable()) == os.path.normcase(str(bin_dir / exe_name))
    # la stessa CLI anche nella cartella corrente non nasconde quella in PATH (su Windows which() la vedrebbe prima)
    monkeypatch.setenv("PATH", os.pathsep.join([str(bin_dir)]))
    assert os.path.normcase(amp.amp_executable()) == os.path.normcase(str(bin_dir / exe_name))


def test_amp_token_with_control_characters_is_refused_without_echo(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    provider = amp.AmpProvider(find_exe=lambda: None)
    for bad in ("segreto\nX-Evil: 1", "seg\treto", "seg\x00reto", "seg\x85reto"):
        with pytest.raises(AuthError, match="Il token di Amp contiene caratteri non validi") as e:
            provider.fetch(bad, Http(), {})
        assert "seg" not in str(e.value) and "Evil" not in str(e.value)
    http = Http(Resp(200, fixture("amp/balance-info.costruita.json")))
    provider.fetch(" tok\n", http, {})   # a capo solo ai lati: tolto come prima
    assert http.calls[0][2]["Authorization"] == "Bearer tok"


def test_amp_legacy_subscription_lines():
    now = datetime(2026, 9, 16, 12, tzinfo=timezone.utc)
    (w,) = amp.parse("Signed in as utente\nSubscription Megawatt: 68% other usage and 97% orb usage remaining - "
                     "resets upon renewal in 12 days - https://ampcode.com/settings", now, timezone.utc)
    assert (w.key, w.label, w.utilization) == ("amp:agent", "Agent del piano Megawatt", 32)
    assert (w.resets_at, w.length) == (now + timedelta(days=12), timedelta(days=30))
    (w,) = amp.parse("Signed in as utente\r\n**Amp Pro Subscription:** 150% other usage and 0% orb usage remaining "
                     "- resets upon renewal in 1 month\r\n", now, timezone.utc)
    assert (w.label, w.utilization, w.resets_at) == ("Agent del piano Pro", 0, datetime(2026, 10, 16, 12, tzinfo=timezone.utc))
    # la riga «Tier» vince sulla frase vecchia
    ws = amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $5 of $10 remaining - resets upon renewal in 3 days\n"
                   "Subscription Pro: 10% other usage and 10% orb usage remaining - resets upon renewal in 3 days",
                   now, timezone.utc)
    assert [(w.key, w.utilization) for w in ws] == [("amp:agent", 50)]
    with pytest.raises(ApiError, match="cambiata"):   # testo dopo i giorni o troppi giorni: non si legge
        amp.parse("Signed in as utente\nSubscription Pro: 10% other usage and 10% orb usage remaining - resets "
                  "upon renewal in 1201 days", now)


def test_amp_name_diagnosis_and_recordings():
    assert PROVIDER_NAMES["amp"] == "Amp" and BY_ID["amp"].name == "Amp"
    assert diag.servizio("https://ampcode.com/api/internal?userDisplayBalanceInfo") == "amp"
    assert sanifica.servizio_di("https://ampcode.com/api/internal?userDisplayBalanceInfo") == ("amp", "balance-info")


def test_amp_recordings_hide_who_is_signed_in_and_workspace_names(tmp_path):
    text = ("Signed in as mario.rossi@gmail.com (Rossi Srl)\n**Signed in as** mario\nAmp Free: $6/$10 remaining\n"
            "Workspace Alpha Team: $1,234.56 remaining\n**Workspace Rossi Srl:** usage paid by your enterprise\n"
            "  Workspace Alpha Team: $2 remaining")
    data = {"ok": True, "result": {"displayText": text}}
    ids: dict = {}
    clean = sanifica.pulisci_risposta("amp", "balance-info", data, ids)["result"]["displayText"]
    assert "Rossi" not in clean and "mario" not in clean and "Alpha" not in clean
    lines = clean.splitlines()
    assert lines[0] == lines[1].replace("**", "") == "Signed in as utente@example.com"
    assert lines[3] == "Workspace workspace-1: $1,234.56 remaining" and lines[5] == "  Workspace workspace-1: $2 remaining"
    assert lines[4] == "**Workspace workspace-2:** usage paid by your enterprise"
    ws = amp.parse(clean, ts(1_700_000_000))   # il testo pulito si legge ancora
    assert [w.key for w in ws] == ["amp:free", "amp:ws:workspace-1", "amp:ent:workspace-2"]
    # altre risposte: solo la pulizia generale
    assert sanifica.pulisci_risposta("opencode", "go-usage", {"note": "Workspace X: $1 remaining"}, {}) == {
        "note": "Workspace X: $1 remaining"}
    # stessa pulizia nello strumento delle registrazioni e nel salvataggio automatico
    import sys
    sys.path.insert(0, str(ROOT / "tools"))
    import sanifica_registrazione
    har = {"log": {"entries": [{"request": {"url": amp.URL}, "response": {"status": 200, "content": {
        "mimeType": "application/json", "text": json.dumps(data)}}}]}}
    ((_, out),) = sanifica_registrazione.estrai(har)
    assert "Rossi" not in out and "Alpha" not in out and "workspace-1" in out
    from usageai.registra import Registratore
    saved = Registratore(tmp_path)(amp.URL, json.dumps(data))
    assert saved and "Rossi" not in saved.read_text(encoding="utf-8")


def test_customer_id_in_camel_case_is_an_identifier():
    for key in ("customerId", "customerID", "stripeCustomerId", "customer_id"):
        assert sanifica.pulisci({key: "cus_123"}, {})[key].startswith("id-"), key
    assert diag.maschera('{"customerId": "cus_123"}') == '{"customerId": "<id>"}'   # anche nel registro (CHIAVI_ID)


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
    # reset senza % (17 senza 14): niente riga del giorno, come CodexBar (prima era un falso 100%)
    assert [w.key for w in ws] == ["windsurf:plan"]
    assert ws[0].note == "Teams · fino al 31/12"
    only_reset = grpcweb.pb_encode([PbField(17, "varint", 1_764_583_200), PbField(18, "varint", 1_764_928_800)])
    with pytest.raises(ApiError, match="non leggibile"):
        windsurf.parse(grpcweb.pb_encode([PbField(1, "bytes", only_reset)]), ts(1_764_500_000))
    zero = grpcweb.pb_encode([PbField(14, "varint", 0), PbField(17, "varint", 1_764_583_200)])
    (day,) = windsurf.parse(grpcweb.pb_encode([PbField(1, "bytes", zero)]), ts(1_764_500_000))
    assert (day.key, day.utilization) == ("windsurf:day", 100)   # uno zero scritto esplicitamente vale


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


def test_windsurf_auth_refuses_control_characters_without_echo(monkeypatch):
    monkeypatch.setattr(base, "DIAGNOSI", [])
    for field in ("devin_session_token", "devin_auth1_token", "devin_account_id", "devin_primary_org_id"):
        values = {"devin_session_token": "s", "devin_auth1_token": "a", "devin_account_id": "acc",
                  "devin_primary_org_id": "org", field: "segreto\r\nX-Evil: 1"}
        cred = json.dumps(values)
        with pytest.raises(AuthError, match="caratteri di controllo") as e:
            windsurf.auth(cred)
        assert "segreto" not in str(e.value) and "Evil" not in str(e.value)
        with pytest.raises(AuthError, match="caratteri di controllo"):
            BY_ID["windsurf"].fetch(cred, Http(), {})
    with pytest.raises(AuthError, match="caratteri di controllo"):
        windsurf.auth(json.dumps({"devin_session_token": "s\x7f", "devin_auth1_token": "a", "devin_account_id": "acc",
                                  "devin_primary_org_id": "org"}))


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
