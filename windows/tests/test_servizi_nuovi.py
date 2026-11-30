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
from usageai.providers import deepseek, zai
from usageai import saldi, storage
from usageai.core import Window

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


# ---------------- DeepSeek (mod. 14) ----------------

# Fixture costruita sullo schema della documentazione ufficiale («Get User Balance»): da confermare con una risposta vera.
DEEPSEEK_BOTH = {"is_available": True, "balance_infos": [
    {"currency": "CNY", "total_balance": "30.00", "granted_balance": "0.00", "topped_up_balance": "30.00"},
    {"currency": "USD", "total_balance": "4.20", "granted_balance": "1.20", "topped_up_balance": "3.00"}]}


def test_deepseek_prefers_usd_and_splits_topped_up_and_granted():
    (w,) = deepseek.parse(DEEPSEEK_BOTH)
    assert (w.key, w.label) == ("deepseek:balance", "Saldo")
    assert w.note == "4,20 $ (ricaricati 3,00 $ · omaggio 1,20 $)"
    assert w.amount == pytest.approx(4.2) and w.is_info and w.resets_at is None


def test_deepseek_only_cny_zero_and_unavailable():
    def note(available, cur, total, granted="0.00"):
        return deepseek.parse({"is_available": available, "balance_infos": [
            {"currency": cur, "total_balance": total, "granted_balance": granted, "topped_up_balance": total}]})[0].note
    assert note(True, "CNY", "30.00") == "30,00 CNY"
    assert note(False, "USD", "0.00") == "0,00 $: ricarica il credito"
    assert note(False, "USD", "2.50", "0") == "2,50 $ · non utilizzabile per le API"


def test_deepseek_empty_is_an_error():
    with pytest.raises(ApiError, match="DeepSeek non riporta un saldo per questa chiave."):
        deepseek.parse({"is_available": False, "balance_infos": []})
    with pytest.raises(ApiError, match="Risposta di DeepSeek cambiata."):
        deepseek.parse({"x": 1})


def test_deepseek_fetch_maps_401():
    http = Http(Resp(200, DEEPSEEK_BOTH))
    assert BY_ID["deepseek"].fetch(" sk-x ", http, {})[0].amount == pytest.approx(4.2)
    assert http.calls[0][0] == "https://api.deepseek.com/user/balance"
    assert http.calls[0][1]["Authorization"] == "Bearer sk-x"
    with pytest.raises(AuthError, match="La chiave di DeepSeek non è valida."):
        BY_ID["deepseek"].fetch("sk-x", Http(Resp(401, "{}")), {})


def test_money_text_formats():
    assert saldi.money_text(4.2, "USD") == "4,20 $"
    assert saldi.money_text(30, "cny") == "30,00 CNY"


def test_low_balance_threshold():
    def bal(v):
        return Window("deepseek", "deepseek:balance", "Saldo", 0.0, None, None, note="x", amount=v)
    assert saldi.is_low_balance(bal(4.99), 5)
    assert not saldi.is_low_balance(bal(5.0), 5)
    assert not saldi.is_low_balance(bal(None), 5)


@pytest.mark.parametrize("raw, expected", [
    (2.5, 2.5), (0, 0.0), (10000, 10000.0), ("3", 5.0), (True, 5.0), (float("nan"), 5.0), (-1, 5.0), (10001, 5.0)])
def test_balance_low_setting_is_validated(tmp_path, monkeypatch, raw, expected):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    (tmp_path / "UsageAI").mkdir()
    (tmp_path / "UsageAI" / "config.json").write_text(json.dumps({"balance_low": raw}), encoding="utf-8")
    assert storage.load_settings().balance_low == expected


def test_low_balance_row_has_warning_in_menu(tmp_path, monkeypatch):
    from test_app import FakeProvider, setup
    row = deepseek.parse(DEEPSEEK_BOTH)
    a, _ = setup(tmp_path, monkeypatch, [FakeProvider("deepseek", "DeepSeek", row)], {"deepseek": "k"})
    a.check_once()
    assert "   ⚠ Saldo: 4,20 $ (ricaricati 3,00 $ · omaggio 1,20 $)" in a.menu_lines()   # soglia di default: 5
    a.settings.balance_low = 4
    assert "   Saldo: 4,20 $ (ricaricati 3,00 $ · omaggio 1,20 $)" in a.menu_lines()
    a.settings.balance_low = 10
    assert "   ⚠ Saldo: 4,20 $ (ricaricati 3,00 $ · omaggio 1,20 $)" in a.menu_lines()


def test_deepseek_names_and_diagnostics():
    assert PROVIDER_NAMES["deepseek"] == "DeepSeek" and BY_ID["deepseek"].name == "DeepSeek"
    assert diag.servizio("https://api.deepseek.com/user/balance") == "deepseek"


# ---------------- Crediti in scadenza (mod. 52) ----------------

NOW52 = datetime(2026, 12, 3, 5, tzinfo=timezone.utc)


def expiring(exp: datetime) -> Window:
    return Window("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, None, None,
                  note="4,20 $ scadono il 05/12", expires_at=exp)


def test_expiry_alert_within_72_hours():
    exp = datetime(2026, 12, 5, 10, tzinfo=timezone.utc)   # tra 2 g 5 h
    alerts, notified = saldi.expiry_alerts([expiring(exp)], NOW52, True, set())
    (a,) = alerts
    assert a.title == "Perplexity: crediti in scadenza"
    assert a.text == "4,20 $ scadono il 05/12 (tra 2 g 5 h). Usali prima che scadano."
    assert a.key == f"perplexity:expiring:{int(exp.timestamp())}" and not a.critical
    assert notified == {a.key}
    assert saldi.expiry_alerts([expiring(exp)], NOW52 + timedelta(minutes=15), True, notified)[0] == []   # una sola volta


def test_expiry_alert_boundaries():
    assert len(saldi.expiry_alerts([expiring(NOW52 + timedelta(hours=72))], NOW52, True, set())[0]) == 1
    assert saldi.expiry_alerts([expiring(NOW52 + timedelta(hours=73))], NOW52, True, set())[0] == []
    assert saldi.expiry_alerts([expiring(NOW52 + timedelta(hours=10))], NOW52, False, set())[0] == []
    assert saldi.expiry_alert(expiring(NOW52 - timedelta(seconds=1)), NOW52, set()) is None
    from dataclasses import replace
    assert saldi.expiry_alert(replace(expiring(NOW52 + timedelta(hours=1)), note=None), NOW52, set()) is None


def test_expired_keys_leave_the_set():
    old = f"perplexity:expiring:{int((NOW52 - timedelta(minutes=1)).timestamp())}"
    future = f"perplexity:expiring:{int((NOW52 + timedelta(days=10)).timestamp())}"
    alerts, kept = saldi.expiry_alerts([expiring(NOW52 - timedelta(minutes=1))], NOW52, True, {old, future, "rotta"})
    assert alerts == [] and kept == {future}
    assert saldi.expiry_alerts([], NOW52, False, {old, future})[1] == {future}   # anche da spento


def test_in_text_formats():
    assert saldi.in_text(NOW52 + timedelta(minutes=90), NOW52) == "tra 1 h 30 min"
    assert saldi.in_text(NOW52 + timedelta(minutes=10), NOW52) == "tra 10 min"
    assert saldi.in_text(NOW52 + timedelta(hours=5), NOW52) == "tra 5 h"
    assert saldi.in_text(NOW52 + timedelta(days=3), NOW52) == "tra 3 g"
    assert saldi.in_text(NOW52 + timedelta(hours=53, seconds=59), NOW52) == "tra 2 g 5 h"


def test_perplexity_expiring_row_carries_expiry():
    from usageai.providers import perplexity
    exp = int((NOW52 + timedelta(days=2)).timestamp())
    data = {"credit_grants": [{"type": "recurring", "amount_cents": 1000},
                              {"type": "promotional", "amount_cents": 420, "expires_at_ts": exp}],
            "total_usage_cents": 100}
    ws = perplexity.parse(data, now=NOW52)
    (row,) = [w for w in ws if w.key == "perplexity:expiring"]
    assert row.expires_at == ts(exp) and row.note.startswith("4,20 $ scadono il ")
    assert len(saldi.expiry_alerts(ws, NOW52, True, set())[0]) == 1


def test_expiry_setting_is_saved(tmp_path, monkeypatch):
    from usageai.core import Settings
    monkeypatch.setenv("APPDATA", str(tmp_path))
    storage.save_settings(Settings(expiry_alerts_enabled=True, balance_low=2.5))
    s = storage.load_settings()
    assert s.expiry_alerts_enabled is True and s.balance_low == 2.5
    assert Settings().expiry_alerts_enabled is False and Settings().balance_low == 5.0


def test_app_notifies_expiring_credits_once(tmp_path, monkeypatch):
    from test_app import FakeProvider, setup
    now = datetime.now(timezone.utc)
    row = Window("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, None, None,
                 note="4,20 $ scadono il 05/12", expires_at=now + timedelta(days=2))
    a, tray = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    a.check_once()
    assert not [t for t, _ in tray.notes if "scadenza" in t]   # spento di default
    a.settings.expiry_alerts_enabled = True
    a.check_once()
    a.check_once()
    assert [t for t, _ in tray.notes if "scadenza" in t] == ["Perplexity: crediti in scadenza"]
    assert a.caches["perplexity"]["expiry_notified"] == [f"perplexity:expiring:{int(row.expires_at.timestamp())}"]
    # dopo un riavvio l'insieme salvato evita il doppione
    b, tray2 = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    b.settings.expiry_alerts_enabled = True
    b.check_once()
    assert not [t for t, _ in tray2.notes if "scadenza" in t]
