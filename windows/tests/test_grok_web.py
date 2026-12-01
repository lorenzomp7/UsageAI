"""Mod. 53, parte B: Grok oltre ai crediti della CLI (reset dei limiti, uso per prodotto, saldo acquistato,
percentuale da grok.com). Stessi casi di android/app/src/test/.../GrokWebTest.kt.

Fixture dai test di CodexBar (MIT, commit a26ca57) dove esistono; le «costruita» vanno confermate con una
registrazione vera.
"""
import json
import struct
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

import pytest

from usageai import saldi
from usageai.grpcweb import PbField, pb_decode, pb_encode
from usageai.providers import BY_ID, ApiError, AuthError, base
from usageai.providers import grok

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "fixtures"
ROME = ZoneInfo("Europe/Rome")


def fixture_text(path: str) -> str:
    return (FIXTURES / path).read_text(encoding="utf-8")


def hex_fixture(path: str) -> bytes:
    """Fixture .hex: righe con # = commenti, gli spazi non contano."""
    righe = [r for r in fixture_text(path).splitlines() if not r.lstrip().startswith("#")]
    return bytes.fromhex("".join("".join(righe).split()))


def h(s: str) -> bytes:
    return bytes.fromhex(s.replace(" ", ""))


def ts(s: float) -> datetime:
    return datetime.fromtimestamp(s, tz=timezone.utc)


def f32(v: float) -> bytes:
    return struct.pack("<f", v)


def varint(v: int) -> bytes:
    return pb_encode([PbField(1, "varint", v)])[1:]


RESETS = "grok/remaining-resets.GrokRemainingResetsFetcherTests_swift.hex"
RESETS_EMPTY = "grok/remaining-resets-vuota.GrokRemainingResetsFetcherTests_swift.hex"
CONFIG = "grok/credits-config.GrokWebBillingProductUsageTests_swift.hex"
CONFIG_RAW = "grok/credits-config-grezza.GrokWebBillingFetcherTests_swift.hex"
CONFIG_ZERO = "grok/credits-config-zero.GrokWebBillingFetcherTests_swift.hex"
CONFIG_NO_PERIOD = "grok/credits-config-senza-periodo.GrokWebBillingFetcherTests_swift.hex"
CLI_PRODUCTS = "grok/cli-billing-prodotti.GrokProductUsageTests_swift.json"
CLI_PERIOD_ONLY = "grok/cli-billing-solo-periodo.costruita.json"
CLI_BALANCE = "grok/cli-billing-saldo.costruita.json"


# ---------------- richieste ----------------

def test_request_bodies_and_headers():
    assert grok.RESETS_BODY.hex(" ") == "00 00 00 00 00"
    assert grok.CREDITS_CONFIG_BODY == bytes([0, 0, 0, 0, 2]) + pb_encode([PbField(1, "varint", 0)])
    assert grok.CREDITS_CONFIG_BODY.hex(" ") == "00 00 00 00 02 08 00"
    hd = grok.web_headers("t")
    assert "Cookie" not in hd and not any(k.lower() == "cookie" for k in hd)
    assert hd["Authorization"] == "Bearer t" and hd["x-grpc-web"] == "1"
    assert hd["Content-Type"] == "application/grpc-web+proto" and hd["Origin"] == "https://grok.com"
    assert "User-Agent" not in hd   # resta quello di UsageAI


# ---------------- reset dei limiti ----------------

def test_resets_from_fixture():
    exp = grok.reset_expiries(hex_fixture(RESETS), ts(1_787_647_576))
    assert exp == [ts(1_789_238_940)]
    w = grok.resets_window(exp, timezone.utc)
    assert (w.key, w.label) == ("grok:resets", "Reset dei limiti disponibili")
    assert w.note == "1 (il primo scade il 12/09)" and w.expires_at == ts(1_789_238_940)
    assert "restok" not in w.note and w.is_info
    # Europe/Rome: 12/09 20:49, stesso giorno
    assert grok.resets_window(exp, ROME).note == "1 (il primo scade il 12/09)"


def test_resets_expired_or_empty_give_no_row():
    assert grok.reset_expiries(hex_fixture(RESETS), ts(1_789_238_941)) == []
    assert grok.resets_window([]) is None
    assert grok.reset_expiries(hex_fixture(RESETS_EMPTY), ts(1_787_647_576)) == []


@pytest.mark.parametrize("body", [b"<html>upstream error</html>", h("00 00 00 00 04 52"), h("00 00 00 00 02 08 01")])
def test_resets_malformed_are_errors(body):
    with pytest.raises(ApiError):
        grok.reset_expiries(body, ts(1_787_647_576))


def test_resets_trailer_error_and_bad_seconds():
    trailer = b"\x80" + len(b"grpc-status:16\r\n").to_bytes(4, "big") + b"grpc-status:16\r\n"
    with pytest.raises(ApiError):
        grok.reset_expiries(h("00 00 00 00 00") + trailer, ts(1_787_647_576))
    # secondi fuori campo (1 000): il reset si scarta, niente errore
    rec = pb_encode([PbField(10, "bytes", b"r"), PbField(30, "bytes", pb_encode([PbField(1, "varint", 1000)]))])
    msg = pb_encode([PbField(10, "bytes", rec)])
    framed = b"\x00" + len(msg).to_bytes(4, "big") + msg
    assert grok.reset_expiries(framed, ts(1_787_647_576)) == []
    # id vuoto: scartato
    rec = pb_encode([PbField(10, "bytes", b""),
                     PbField(30, "bytes", pb_encode([PbField(1, "varint", 1_789_238_940)]))])
    msg = pb_encode([PbField(10, "bytes", rec)])
    assert grok.reset_expiries(b"\x00" + len(msg).to_bytes(4, "big") + msg, ts(1_787_647_576)) == []


def test_two_resets_count_and_first():
    def rec(sec):
        return pb_encode([PbField(10, "bytes", b"x"), PbField(30, "bytes", pb_encode([PbField(1, "varint", sec)]))])
    msg = pb_encode([PbField(10, "bytes", rec(1_789_500_000)), PbField(10, "bytes", rec(1_789_238_940))])
    exp = grok.reset_expiries(b"\x00" + len(msg).to_bytes(4, "big") + msg, ts(1_787_647_576))
    assert exp == [ts(1_789_238_940), ts(1_789_500_000)]
    assert grok.resets_window(exp, timezone.utc).note == "2 (il primo scade il 12/09)"


def test_resets_row_enters_expiry_alert():
    exp = ts(1_789_238_940)
    w = grok.resets_window([exp], timezone.utc)
    now = exp - timedelta(hours=70)
    alerts, keys = saldi.expiry_alerts([w], now, True, set())
    assert [a.title for a in alerts] == ["Grok: reset dei limiti disponibili"]
    assert alerts[0].text == "1 (il primo scade il 12/09) (tra 2 g 22 h). Usali prima che scadano."
    assert saldi.expiry_alerts([w], now, False, set())[0] == []


# ---------------- uso per prodotto e saldo ----------------

def extra(config: dict):
    return grok.proxy_extra({"config": config})


def test_products_from_fixture():
    missing, has_period, products, prepaid = grok.proxy_extra(json.loads(fixture_text(CLI_PRODUCTS)))
    assert not missing and not has_period and prepaid is None
    assert (products.key, products.label) == ("grok:prodotti", "Uso per prodotto")
    assert products.note == "App Grok 4% · Grok Build 2%" and products.is_info


@pytest.mark.parametrize("config", [
    {"creditUsagePercent": 6, "productUsage": [{"product": "GrokChat", "usagePercent": 4},
                                               {"product": "GrokBuild", "usagePercent": 3.1}]},     # somma 7,1
    {"creditUsagePercent": 6, "productUsage": [{"product": "GrokChat", "usagePercent": 6},
                                               {"product": "GrokBuild", "usagePercent": -1}]},
    {"creditUsagePercent": 6, "productUsage": [{"usagePercent": 6}]},
    {"creditUsagePercent": 6, "productUsage": [{"product": "GrokChat", "usagePercent": "6"}]},
    {"creditUsagePercent": 6, "productUsage": {"product": "GrokChat", "usagePercent": 6}},
    {"productUsage": [{"product": "GrokChat", "usagePercent": 6}]},                                  # senza totale
    {"creditUsagePercent": 0, "productUsage": [{"product": "GrokChat", "usagePercent": 0}]},          # tutte a 0
    {"creditUsagePercent": 6, "productUsage": []},
])
def test_products_rejected(config):
    assert extra(config)[2] is None


def test_products_tolerance_is_one_point_inclusive():
    """Come CodexBar (compositionTolerancePercent = 1.0, confronto <=): somma 7 con totale 6 passa, 7,1 no."""
    ok = extra({"creditUsagePercent": 6, "productUsage": [{"product": "GrokChat", "usagePercent": 4},
                                                          {"product": "GrokBuild", "usagePercent": 3}]})[2]
    assert ok.note == "App Grok 4% · Grok Build 3%"


def test_products_labels_and_decimals():
    w = extra({"creditUsagePercent": 1.71, "productUsage": [
        {"product": "GrokVoice", "usagePercent": 1.21}, {"product": "GrokImagine", "usagePercent": 0.5},
        {"product": "GrokAppBuilder", "usagePercent": 0}]})[2]
    assert w.note == "Grok Voice 1,2% · Imagine 0,5%"
    assert grok.product_label("GrokVoice") == "Grok Voice"
    assert grok.product_label("GrokAppBuilder") == "App Builder"
    assert len(grok.product_label("UnProdottoConUnNomeMoltoLungo")) <= 20
    assert grok.share_text(4.0) == "4%" and grok.share_text(3.96) == "4%" and grok.share_text(1.21) == "1,2%"


def test_prepaid_balance():
    def note(v):
        w = extra({"prepaidBalance": v})[3]
        return None if w is None else (w.note, w.amount)
    assert note({"val": 1446}) == ("14,46 $", 14.46)
    assert note({"val": "1446"}) == ("14,46 $", 14.46)
    assert note({"val": 0}) == ("0,00 $", 0.0) and note({"val": "0"}) == ("0,00 $", 0.0)   # importo scritto
    w0 = extra({"prepaidBalance": {"val": 0}})[3]
    assert saldi.is_low_balance(w0, 5)   # anche 0,00 $ con la soglia
    for bad in ({}, {"val": -5}, {"val": None}, {"val": "x"}, None, 1446, {"val": True}, {"val": 1.5}, {"x": 1}):
        assert note(bad) is None, bad
    w = extra({"prepaidBalance": {"val": 1446}})[3]
    assert (w.key, w.label) == ("grok:prepaid", "Saldo acquistato")
    assert saldi.is_low_balance(w, 20) and not saldi.is_low_balance(w, 10)


def test_negative_monthly_limit_is_no_cap():
    # come Parsers.grok: un tetto negativo (o zero) non dà una percentuale, né qui né in proxy_extra
    for cap in (-2000, 0, "-2000"):
        cfg = {"monthlyLimit": {"val": cap}, "used": {"val": 500}}
        assert extra(cfg)[0] is True, cap
        with pytest.raises(ApiError):
            grok.parse({"config": cfg})
        assert grok.parse({"config": cfg}, web_percent=6.0)[0].utilization == 6.0
        both = {**cfg, "onDemandCap": {"val": 2000}, "onDemandUsed": {"val": 500}}
        assert grok.parse({"config": both})[0].utilization == 25 and extra(both)[0] is False


def test_proxy_extra_never_raises():
    for data in (None, [], "x", {"config": None}, {"config": []}, {}):
        assert grok.proxy_extra(data) == (False, False, None, None)


# ---------------- ripiego GetGrokCreditsConfig ----------------

def test_percent_missing_and_period():
    assert grok.proxy_extra(json.loads(fixture_text(CLI_PERIOD_ONLY)))[:2] == (True, True)
    missing, has_period, _, prepaid = grok.proxy_extra(json.loads(fixture_text(CLI_BALANCE)))
    assert (missing, has_period) == (False, True) and prepaid.note == "14,46 $"
    assert extra({"billingPeriodEnd": "2026-12-01T00:00:00Z"})[:2] == (True, True)
    assert extra({"onDemandCap": {"val": 2000}, "onDemandUsed": {"val": 500}})[:2] == (False, False)
    assert extra({})[:2] == (True, False)


def test_credits_config_percent_fixtures():
    assert grok.credits_config_percent(hex_fixture(CONFIG), ts(1_790_456_400)) == 6.0
    assert grok.credits_config_percent(hex_fixture(CONFIG_RAW), ts(1_780_000_000)) == 1.222000002861023
    assert grok.credits_config_percent(hex_fixture(CONFIG_ZERO), ts(1_781_000_000)) == 0.0
    assert grok.credits_config_percent(hex_fixture(CONFIG_ZERO), ts(1_790_000_000)) is None   # periodo finito
    assert grok.credits_config_percent(hex_fixture(CONFIG_NO_PERIOD), ts(1_768_000_000)) is None


def _zero_with(*extra_fields: PbField) -> bytes:
    """La fixture dello «zero implicito» con altri campi nella config, rifatta in frame con il trailer."""
    body = hex_fixture(CONFIG_ZERO)
    n = int.from_bytes(body[1:5], "big")
    config = pb_decode(pb_decode(body[5:5 + n])[0].value) + list(extra_fields)
    msg = pb_encode([PbField(1, "bytes", pb_encode(config))])
    return b"\x00" + len(msg).to_bytes(4, "big") + msg + body[5 + n:]


def _nested(depth: int, inner: PbField) -> PbField:
    """inner chiuso in depth messaggi: _nested(1, x) = 11 { x }."""
    for _ in range(depth):
        inner = PbField(11 if _ == depth - 1 else 1, "bytes", pb_encode([inner]))
    return inner


def test_implicit_zero_refused_with_fixed32_in_any_submessage():
    now = ts(1_781_000_000)
    five = PbField(1, "fixed32", struct.unpack("<i", f32(5.0))[0])
    assert grok.credits_config_percent(_zero_with(), now) == 0.0          # la fixture rifatta è identica
    assert _zero_with() == hex_fixture(CONFIG_ZERO)
    assert grok.credits_config_percent(_zero_with(_nested(1, five)), now) is None   # 11 {1: fixed32 5.0}
    assert grok.credits_config_percent(_zero_with(_nested(4, five)), now) is None   # 4 livelli sotto la config
    assert grok.credits_config_percent(_zero_with(_nested(5, five)), now) == 0.0    # oltre il limite: non si guarda
    # byte che non sono un messaggio (una stringa) non bloccano lo zero
    assert grok.credits_config_percent(_zero_with(PbField(9, "bytes", b"hello")), now) == 0.0
    assert grok.credits_config_percent(_zero_with(PbField(9, "varint", 3)), now) == 0.0


def test_credits_config_percent_edge_cases():
    now = ts(1_790_000_000)
    assert grok.credits_config_percent(h("00 00 00 00 0a"), now) is None
    assert grok.credits_config_percent(b"\x10" + varint(1_800_000_001), now) is None
    assert grok.credits_config_percent(b"\x0d" + f32(42.0) + b"\x10" + varint(1_800_000_001), now) == 42.0
    assert grok.credits_config_percent(b"\x0d" + f32(float("nan")), now) is None
    assert grok.credits_config_percent(b"\x0d" + f32(120.0), now) is None
    trailer = b"\x80" + len(b"grpc-status:7\r\n").to_bytes(4, "big") + b"grpc-status:7\r\n"
    good = hex_fixture(CONFIG)
    assert grok.credits_config_percent(good[:-20] + trailer, ts(1_790_456_400)) is None


# ---------------- servizio con http finto ----------------

class Resp:
    def __init__(self, status, body, headers=None):
        self.status_code = status
        if isinstance(body, bytes):
            self.content = body
            self.text = body.decode("utf-8", errors="replace")
        else:
            self.text = body if isinstance(body, str) else json.dumps(body)
            self.content = self.text.encode("utf-8")
        self.headers = headers or {}


class Http:
    """GET della CLI e POST a grok.com; le risposte dei POST per indirizzo (un'eccezione = errore di rete)."""

    def __init__(self, cli, posts=None):
        self.cli = cli
        self.posts = posts or {}
        self.calls = []

    def get(self, url, headers=None, timeout=None):
        self.calls.append(("GET", url, headers or {}, None, timeout))
        return self.cli

    def post(self, url, headers=None, data=None, timeout=None):
        self.calls.append(("POST", url, headers or {}, data, timeout))
        r = self.posts.get(url)
        if r is None:
            return Resp(404, b"")
        if isinstance(r, Exception):
            raise r
        return r


@pytest.fixture
def diagnosi():
    righe = []
    base.DIAGNOSI.append(lambda url, status, text: righe.append((url, status, text)))
    yield righe
    base.DIAGNOSI.pop()


CLI_OK = {"config": {"creditUsagePercent": 37.5,
                     "currentPeriod": {"start": "2026-11-23T00:00:00Z", "end": "2026-11-30T00:00:00Z"}}}


def test_service_normal_response(diagnosi):
    http = Http(Resp(200, CLI_OK), {grok.RESETS_URL: Resp(200, hex_fixture(RESETS))})
    ws = BY_ID["grok"].fetch("tok", http, {})
    posts = [c for c in http.calls if c[0] == "POST"]
    assert [c[1] for c in posts] == [grok.RESETS_URL]          # nessun GetGrokCreditsConfig
    assert posts[0][3] == grok.RESETS_BODY and posts[0][4] == 5
    assert posts[0][2]["Authorization"] == "Bearer tok" and "Cookie" not in posts[0][2]
    keys = [w.key for w in ws]
    assert keys[0] == "grok:credits" and ws[0].utilization == 37.5
    # con l'orologio vero il reset della fixture (12/09/2026) può essere già scaduto: la riga può mancare
    assert set(keys) <= {"grok:credits", "grok:resets"}
    grok_com = [r for r in diagnosi if "grok.com/prod_mc_billing" in r[0]]
    assert grok_com == [(grok.RESETS_URL, 200, f"(binario, {len(hex_fixture(RESETS))} byte)")]


def test_service_with_resets_row(monkeypatch):
    monkeypatch.setattr(grok, "datetime", _Clock(ts(1_787_647_576)))
    http = Http(Resp(200, CLI_OK), {grok.RESETS_URL: Resp(200, hex_fixture(RESETS))})
    ws = {w.key: w for w in BY_ID["grok"].fetch("tok", http, {})}
    assert ws["grok:resets"].expires_at == ts(1_789_238_940)


class _Clock:
    """Sostituto di datetime nel modulo grok: solo now() è fisso, fromtimestamp resta quello vero."""

    def __init__(self, now):
        self._now = now

    def now(self, tz=None):
        return self._now

    @staticmethod
    def fromtimestamp(*a, **k):
        return datetime.fromtimestamp(*a, **k)


def test_service_fallback_adopts_grok_com_percent(monkeypatch):
    monkeypatch.setattr(grok, "datetime", _Clock(ts(1_790_456_400)))
    cli = json.loads(fixture_text(CLI_PERIOD_ONLY))
    http = Http(Resp(200, cli), {grok.CREDITS_CONFIG_URL: Resp(200, hex_fixture(CONFIG)),
                                 grok.RESETS_URL: ConnectionError("rete")})
    ws = BY_ID["grok"].fetch("tok", http, {})
    assert [w.key for w in ws] == ["grok:credits"]
    w = ws[0]
    assert w.utilization == 6.0 and w.label == "Crediti · Settimana"
    assert w.resets_at == datetime(2026, 9, 27, 18, 42, 45, tzinfo=timezone.utc)   # il reset della CLI
    cfg = [c for c in http.calls if c[1] == grok.CREDITS_CONFIG_URL][0]
    assert cfg[3] == grok.CREDITS_CONFIG_BODY and cfg[4] == 6


def test_service_fallback_failure_keeps_todays_error():
    cli = json.loads(fixture_text(CLI_PERIOD_ONLY))
    for posts in ({grok.CREDITS_CONFIG_URL: Resp(500, b"")},
                  {grok.CREDITS_CONFIG_URL: Resp(200, b"", {"grpc-status": "16"})},
                  {grok.CREDITS_CONFIG_URL: TimeoutError()}):
        with pytest.raises(ApiError, match="non riporta la percentuale"):
            BY_ID["grok"].fetch("tok", Http(Resp(200, cli), posts), {})


def test_service_balance_only():
    http = Http(Resp(200, {"config": {"prepaidBalance": {"val": 1446}}}))
    ws = BY_ID["grok"].fetch("tok", http, {})
    assert [w.key for w in ws] == ["grok:prepaid"] and ws[0].note == "14,46 $"
    assert not any(c[1] == grok.CREDITS_CONFIG_URL for c in http.calls)   # senza periodo niente ripiego


def test_service_resets_errors_keep_credits():
    for r in (ConnectionError("rete"), Resp(200, b"<html>upstream error</html>"), Resp(403, b""),
              Resp(200, b"", {"Grpc-Status": "16"})):
        ws = BY_ID["grok"].fetch("tok", Http(Resp(200, CLI_OK), {grok.RESETS_URL: r}), {})
        assert [w.key for w in ws] == ["grok:credits"]


def test_service_cli_401_is_still_auth_error():
    with pytest.raises(AuthError):
        BY_ID["grok"].fetch("tok", Http(Resp(401, "{}")), {})


def test_service_products_and_balance_rows():
    cli = json.loads(fixture_text(CLI_BALANCE))
    cli["config"]["productUsage"] = [{"product": "GrokChat", "usagePercent": 20},
                                     {"product": "GrokBuild", "usagePercent": 9}]
    ws = BY_ID["grok"].fetch("tok", Http(Resp(200, cli)), {})
    assert [w.key for w in ws] == ["grok:credits", "grok:prodotti", "grok:prepaid"]
    assert ws[1].note == "App Grok 20% · Grok Build 9%" and ws[2].amount == 14.46


def test_no_token_in_diagnosis(diagnosi):
    http = Http(Resp(200, CLI_OK), {grok.RESETS_URL: Resp(200, hex_fixture(RESETS))})
    BY_ID["grok"].fetch("tok-segreto-123", http, {})
    assert not any("tok-segreto-123" in str(r) for r in diagnosi)
    assert not any("restok" in str(r) for r in diagnosi)
