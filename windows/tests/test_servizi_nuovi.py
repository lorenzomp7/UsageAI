"""Servizi nuovi della terza tornata (B1): z.ai, DeepSeek, crediti in scadenza, gRPC-web.

Stessi casi di android/app/src/test/.../ServiziNuoviTest.kt.
"""
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from usageai import diag
from usageai.core import PROVIDER_NAMES
from usageai.providers import BY_ID, ApiError, AuthError
from usageai.providers import zai

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "fixtures"


def fixture(path: str):
    return json.loads((FIXTURES / path).read_text(encoding="utf-8"))


def ts(s: float) -> datetime:
    return datetime.fromtimestamp(s, tz=timezone.utc)


class Resp:
    def __init__(self, status, body):
        self.status_code = status
        self.text = body if isinstance(body, str) else json.dumps(body)


class Http:
    def __init__(self, *responses):
        self.responses = list(responses)
        self.calls = []

    def get(self, url, headers=None, timeout=None):
        self.calls.append((url, headers or {}))
        return self.responses.pop(0)


# ---------------- z.ai (mod. 13) ----------------

def test_zai_target_chooses_host_from_prefix():
    assert zai.target("cn:abc") == ("https://open.bigmodel.cn/api/monitor/usage/quota/limit", "abc")
    assert zai.target(" CN: abc ") == ("https://open.bigmodel.cn/api/monitor/usage/quota/limit", "abc")
    assert zai.target(" abc ") == ("https://api.z.ai/api/monitor/usage/quota/limit", "abc")


def test_zai_fixture_from_codexbar_tests():
    ws = zai.parse(fixture("zai/quota-limit.codexbar_tests.json"), now=ts(1_785_816_000))
    assert [w.key for w in ws] == ["zai:18000s", "zai:604800s", "zai:mcp"]
    five, week, mcp = ws
    assert (five.label, five.utilization, five.resets_at, five.length) == (
        "Sessione 5 ore", 25, ts(1_785_816_000), timedelta(hours=5))
    assert (week.label, week.utilization, week.resets_at) == ("Settimana", 9, ts(1_786_291_200))
    assert mcp.label == "Strumenti MCP · Mese"
    assert mcp.utilization == pytest.approx(22.4)   # dai campi (224 su 1000), non da «percentage» = 22
    assert mcp.length == timedelta(days=30) and mcp.resets_at is None
    assert not any(w.is_info for w in ws)
    assert five.full_label == "z.ai · Sessione 5 ore"


def test_zai_credit_limit_fixture():
    ws = zai.parse(fixture("zai/quota-limit-credit.codexbar_tests.json"), now=ts(1_786_073_946))
    assert [w.key for w in ws] == ["zai:18000s", "zai:604800s"]
    assert ws[0].utilization == pytest.approx(5) and ws[1].utilization == pytest.approx(10)
    assert ws[0].resets_at == ts(1_786_073_946.574)


def test_zai_percent_from_fields_without_percentage():
    data = {"success": True, "data": {"limits": [
        {"type": "TOKENS_LIMIT", "unit": 3, "number": 5, "usage": 200, "remaining": 150}]}}
    assert zai.parse(data, now=ts(0))[0].utilization == pytest.approx(25)


def test_zai_five_hour_reset_too_far_is_dropped():
    now = datetime(2026, 12, 1, 10, tzinfo=timezone.utc)
    week_reset = now + timedelta(days=6)

    def data(reset: datetime):
        return {"data": {"limits": [
            {"type": "TOKENS_LIMIT", "unit": 3, "number": 5, "percentage": 40,
             "nextResetTime": int(reset.timestamp() * 1000)},
            {"type": "TOKENS_LIMIT", "unit": 6, "number": 1, "percentage": 10,
             "nextResetTime": int(week_reset.timestamp() * 1000)}]}}
    ok = now + timedelta(hours=5, minutes=1)
    assert zai.parse(data(ok), now=now)[0].resets_at == ok
    far = zai.parse(data(ok + timedelta(seconds=1)), now=now)
    assert far[0].resets_at is None and far[0].utilization == 40
    assert far[1].resets_at == week_reset   # la settimana non si tocca


def test_zai_unknown_unit_goes_last_without_duration():
    data = {"data": {"limits": [{"type": "TOKENS_LIMIT", "unit": 9, "number": 2, "percentage": 70},
                                {"type": "TOKENS_LIMIT", "unit": 6, "number": 1, "percentage": 10},
                                {"type": "SOMETHING_NEW", "percentage": 99}]}}
    ws = zai.parse(data, now=ts(0))
    assert [w.key for w in ws] == ["zai:604800s", "zai:limit:0"]
    assert ws[1].label == "Limite 1" and ws[1].length is None


def test_zai_empty_or_refused_is_an_error():
    with pytest.raises(ApiError, match=r"^z\.ai non riporta limiti per questa chiave \(serve il GLM Coding Plan\)\.$"):
        zai.parse({"success": True, "data": {"limits": []}}, now=ts(0))
    with pytest.raises(ApiError, match="Messaggio di z.ai: «no plan»."):
        zai.parse({"code": 500, "msg": "no plan", "success": False}, now=ts(0))
    with pytest.raises(ApiError, match="Risposta di z.ai cambiata."):
        zai.parse({"data": {}}, now=ts(0))


def test_zai_fetch_sends_key_and_maps_401():
    body = fixture("zai/quota-limit.codexbar_tests.json")
    http = Http(Resp(200, body))
    ws = BY_ID["zai"].fetch("cn:abc", http, {})
    assert ws and http.calls[0][0].startswith("https://open.bigmodel.cn/")
    assert http.calls[0][1]["Authorization"] == "Bearer abc"
    with pytest.raises(AuthError, match="La chiave di z.ai non è valida o è scaduta."):
        BY_ID["zai"].fetch("abc", Http(Resp(401, "{}")), {})


def test_zai_names_and_diagnostics():
    assert PROVIDER_NAMES["zai"] == "z.ai" and BY_ID["zai"].name == "z.ai"
    assert diag.servizio("https://api.z.ai/api/monitor/usage/quota/limit") == "zai"
    assert diag.servizio("https://open.bigmodel.cn/api/monitor/usage/quota/limit") == "zai"
