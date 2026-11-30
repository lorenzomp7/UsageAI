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


def test_zai_bad_number_unit_or_reset_are_ignored():
    """number solo intero da 1 a 1.000.000, unit solo intero, nextResetTime solo prima dell'anno 3000:
    altrimenti durata o reset ignoti, mai un'eccezione (OverflowError, ValueError)."""
    def one(**fields):
        item = {"type": "TOKENS_LIMIT", "percentage": 30, **fields}
        (w,) = zai.parse({"data": {"limits": [item]}}, now=ts(0))
        return w
    assert one(unit=3, number=1_000_000).length == timedelta(hours=1_000_000)
    for bad in (0, -1, 1_000_001, 10**18, 1e300, 10**400, 2.5, "2.5", True):
        w = one(unit=3, number=bad)
        assert w.length is None and w.key == "zai:limit:0", bad
    for bad in (3.5, "3.5", 10**30, True):
        assert one(unit=bad, number=5).length is None, bad
    assert one(unit=3.0, number="5").length == timedelta(hours=5)   # interi scritti come 3.0 o "5"
    year3000 = 32_503_680_000_000
    assert one(unit=6, number=1, nextResetTime=year3000).resets_at == datetime(3000, 1, 1, tzinfo=timezone.utc)
    for bad in (year3000 + 1, 10**20, 1e300, 10**400):
        assert one(unit=6, number=1, nextResetTime=bad).resets_at is None, bad
    # segnaposto del mese MCP solo con interi
    data = {"data": {"limits": [{"type": "TIME_LIMIT", "unit": 5.5, "number": 1, "percentage": 1},
                                {"type": "TOKENS_LIMIT", "unit": 3, "number": 5, "percentage": 1}]}}
    assert zai.parse(data, now=ts(0))[-1].length is None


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
    assert a.caches["saldi"]["expiry_notified"] == [f"perplexity:expiring:{int(row.expires_at.timestamp())}"]
    assert "expiry_notified" not in a.caches.get("perplexity", {})
    # dopo un riavvio l'insieme salvato evita il doppione
    b, tray2 = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    b.settings.expiry_alerts_enabled = True
    b.check_once()
    assert not [t for t, _ in tray2.notes if "scadenza" in t]


def test_expiry_notified_survives_a_credential_change(tmp_path, monkeypatch):
    """Un cookie nuovo di Perplexity tra due controlli svuota la cache del servizio, non le chiavi già avvisate:
    l'avviso dei crediti in scadenza non torna (come SaldiPrefs su Android)."""
    import sys
    import types
    from test_app import FakeProvider, setup
    now = datetime.now(timezone.utc)
    row = Window("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, None, None,
                 note="4,20 $ scadono il 05/12", expires_at=now + timedelta(days=2))
    a, tray = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    a.settings.expiry_alerts_enabled = True
    a.check_once()
    assert [t for t, _ in tray.notes if "scadenza" in t] == ["Perplexity: crediti in scadenza"]
    # l'utente incolla un cookie nuovo nelle Impostazioni: on_save vero, con le stesse impostazioni
    monkeypatch.setattr(storage, "set_credential", lambda pid, value: None)
    monkeypatch.setattr(storage, "set_autostart", lambda on: None)
    monkeypatch.setattr(storage, "autostart_enabled", lambda: False)
    fake_ui = types.ModuleType("usageai.settings_ui")   # niente tkinter: la finestra «salva» subito
    fake_ui.open_settings = lambda s, providers, configured, auto, autostart, on_save: on_save(
        s, {"perplexity": "nuovo"}, False)
    monkeypatch.setitem(sys.modules, "usageai.settings_ui", fake_ui)
    a.caches["perplexity"]["altro"] = 1
    a._settings_thread()
    assert "perplexity" not in a.caches and "saldi" in a.caches
    a.check_once()
    assert [t for t, _ in tray.notes if "scadenza" in t] == ["Perplexity: crediti in scadenza"]
    # anche dopo un riavvio
    b, tray2 = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    b.settings.expiry_alerts_enabled = True
    b.check_once()
    assert not [t for t, _ in tray2.notes if "scadenza" in t]


def test_expiry_notified_moves_out_of_the_perplexity_cache(tmp_path, monkeypatch):
    """state.json di una versione precedente: le chiavi nella cache di Perplexity passano in caches["saldi"]."""
    from test_app import FakeProvider, setup
    now = datetime.now(timezone.utc)
    row = Window("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, None, None,
                 note="4,20 $ scadono il 05/12", expires_at=now + timedelta(days=2))
    key = f"perplexity:expiring:{int(row.expires_at.timestamp())}"
    monkeypatch.setenv("APPDATA", str(tmp_path))
    storage.save_state({}, {"perplexity": {"expiry_notified": [key, 3], "altro": 1}})
    a, tray = setup(tmp_path, monkeypatch, [FakeProvider("perplexity", "Perplexity", [row])], {"perplexity": "c"})
    a.settings.expiry_alerts_enabled = True
    a.check_once()
    assert not [t for t, _ in tray.notes if "scadenza" in t]
    _, caches = storage.load_state()
    assert caches["saldi"] == {"expiry_notified": [key]} and caches["perplexity"] == {"altro": 1}


# ---------------- Grok gRPC-web, parte A (mod. 53) ----------------

def h(s: str) -> bytes:
    return bytes.fromhex(s.replace(" ", ""))


def test_grpc_frame_with_varint_and_string():
    from usageai import grpcweb
    ((flag, payload),) = grpcweb.grpc_web_frames(h("00 00000008 08 96 01 12 03 61 62 63"))
    assert flag == 0
    fields = grpcweb.pb_decode(payload)
    assert fields[0] == grpcweb.PbField(1, "varint", 150) and fields[1] == grpcweb.PbField(2, "bytes", b"abc")
    assert grpcweb.pb_dump(fields) == '1: 150\n2: "abc"'


def test_grpc_nested_message_and_fixed_types():
    from usageai import grpcweb
    fields = grpcweb.pb_decode(h("1a 02 08 01 21 01 00 00 00 00 00 00 00 2d 07 00 00 00"))
    assert grpcweb.pb_dump(fields) == "3 {\n  1: 1\n}\n4: fixed64 1\n5: fixed32 7"


def test_grpc_trailer_frame():
    from usageai import grpcweb
    trailer = b"grpc-status:0\r\ngrpc-message: ok\r\n"
    ((flag, payload),) = grpcweb.grpc_web_frames(b"\x80" + len(trailer).to_bytes(4, "big") + trailer)
    assert flag == 0x80 and grpcweb.grpc_trailers(payload) == {"grpc-status": "0", "grpc-message": "ok"}


def test_grpc_ten_byte_varint_is_negative_int64():
    from usageai import grpcweb
    assert grpcweb.pb_decode(h("08 ff ff ff ff ff ff ff ff ff 01"))[0].value == -1
    with pytest.raises(ApiError):
        grpcweb.pb_decode(h("08 ff ff ff ff ff ff ff ff ff ff 01"))   # 11 byte


def test_grpc_truncated_and_empty_frames():
    from usageai import grpcweb
    with pytest.raises(ApiError, match="Risposta di Grok non leggibile."):
        grpcweb.grpc_web_frames(h("00 00000008 08 96"))
    with pytest.raises(ApiError):
        grpcweb.grpc_web_frames(h("00 0000"))
    assert grpcweb.grpc_web_frames(h("00 00000000")) == [(0, b"")]
    assert grpcweb.pb_decode(b"") == []


@pytest.mark.parametrize("data", ["12 05 61 62", "0b", "00 01", "09 01 02"])
def test_pb_decode_rejects_bad_input(data):
    from usageai import grpcweb
    with pytest.raises(ApiError):
        grpcweb.pb_decode(h(data))


def test_pb_dump_stops_at_depth_eight():
    from usageai import grpcweb
    msg = h("08 01")
    for _ in range(10):
        msg = bytes([0x0A, len(msg)]) + msg
    dump = grpcweb.pb_dump(grpcweb.pb_decode(msg))
    assert [line for line in dump.splitlines() if "bytes" in line][-1].startswith("  " * 7 + "1: bytes 0a")
    assert sum(1 for line in dump.splitlines() if line.rstrip().endswith("{")) == 7


def _grpc_har():
    import base64
    body = h("00 00000008 08 96 01 12 03 61 62 63") + b"\x80" + h("0000000f") + b"grpc-status:0\r\n"
    return {"log": {"entries": [{
        "request": {
            "url": "https://grok.com/grok_api.RateLimits/GetRateLimits",
            "headers": [{"name": "Content-Type", "value": "application/grpc-web+proto"},
                        {"name": "Cookie", "value": "sso=SEGRETO-DI-PROVA-123456; sso-rw=ALTRO-SEGRETO-7890"},
                        {"name": "x-xai-request-id", "value": "0f3a8c1e-1111-4222-8333-944455556666"}],
            "postData": {"mimeType": "application/grpc-web+proto", "encoding": "base64",
                         "text": base64.b64encode(h("00 00000002 08 01")).decode()}},
        "response": {"status": 200, "content": {"mimeType": "application/grpc-web+proto", "encoding": "base64",
                                                 "text": base64.b64encode(body).decode()}}}]}}


def test_sanitizer_keeps_request_body_and_only_header_names():
    import sys
    sys.path.insert(0, str(ROOT / "tools"))
    import sanifica_registrazione
    ((path, text),) = sanifica_registrazione.estrai(_grpc_har())
    data = json.loads(text)
    assert path.name.endswith("GetRateLimits.grpc.json")
    assert data["intestazioni_richiesta"] == ["Content-Type", "Cookie", "x-xai-request-id"]
    assert data["cookie_richiesta"] == ["sso", "sso-rw"]
    assert "SEGRETO" not in text and "0f3a8c1e" not in text and "application/grpc-web+proto" in text
    import base64
    assert base64.b64decode(data["richiesta_base64"]) == h("00 00000002 08 01")


def test_sanitizer_skips_headers_and_cookies_that_are_not_objects():
    import sys
    sys.path.insert(0, str(ROOT / "tools"))
    import sanifica_registrazione
    har = _grpc_har()
    req = har["log"]["entries"][0]["request"]
    req["headers"] = ["Cookie: sso=x", None, 3, ["a"], {"name": "Cookie", "value": None}] + req["headers"]
    req["cookies"] = ["sso", None, {"name": "extra"}]
    ((_, text),) = sanifica_registrazione.estrai(har)
    data = json.loads(text)
    assert data["intestazioni_richiesta"] == ["Cookie", "Content-Type", "x-xai-request-id"]
    assert data["cookie_richiesta"] == ["sso", "sso-rw", "extra"]
    assert "SEGRETO" not in text


def test_fixture_check_looks_inside_base64_fields(tmp_path):
    """controlla_fixture decodifica i campi «base64», «richiesta_base64» ecc. e cerca lì gli stessi segreti."""
    import base64
    import sys
    sys.path.insert(0, str(ROOT / "tools"))
    import controlla_fixture
    d = tmp_path / "fixtures" / "grok" / "registrate"
    d.mkdir(parents=True)

    def b64(raw: bytes) -> str:
        return base64.b64encode(raw).decode("ascii")
    secret = b"\x00\x00\x00\x00\x30\x0a\x18mario.rossi@gmail.com\x12\x20sk-ant-sid01-AAAAAAAAAAAAAAAA\xff"
    (d / "x.grpc.json").write_text(json.dumps({
        "content_type": "application/grpc-web+proto", "base64": b64(h("00 00000002 08 01")),
        "richiesta_base64": b64(secret), "altro": {"corpo_base64": b64(b"Bearer abcdefghijklmnop")},
        "rotto_base64": "%%%non base64%%%", "numero_base64": 3}))
    (d / "ok.grpc.json").write_text(json.dumps({"base64": b64(h("00 00000008 08 96 01 12 03 61 62 63")),
                                                "richiesta_base64": b64(b"utente@example.com")}))
    problemi = controlla_fixture.controlla(tmp_path / "fixtures")
    assert all("x.grpc.json" in p for p in problemi)
    assert sorted(p.split(": ", 1)[1] for p in problemi) == [
        "campo altro.corpo_base64 (decodificato): sembra un header Bearer",
        "campo richiesta_base64 (decodificato): sembra un email",
        "campo richiesta_base64 (decodificato): sembra un sessionKey di Claude",
    ]
    # nel testo del file non c'è niente: senza la decodifica il controllo non vedeva nulla
    testo = (d / "x.grpc.json").read_text()
    assert not any(rx.search(testo) for _, rx in controlla_fixture.CONTROLLI)


def test_decodifica_grpc_prints_tree(tmp_path, capsys):
    import sys
    sys.path.insert(0, str(ROOT / "tools"))
    import decodifica_grpc
    import sanifica_registrazione
    ((_, text),) = sanifica_registrazione.estrai(_grpc_har())
    f = tmp_path / "x.grpc.json"
    f.write_text(text, encoding="utf-8")
    assert decodifica_grpc.main([str(f)]) == 0
    out = capsys.readouterr().out
    assert "Frame 1 (flag 0x00, 8 byte):\n  1: 150\n  2: \"abc\"" in out
    assert "Trailer 2: grpc-status=0" in out
    assert "Richiesta (7 byte)" in out and "  1: 1" in out
    assert "Intestazioni della richiesta (solo nomi): Content-Type, Cookie, x-xai-request-id" in out
    assert "Cookie della richiesta (solo nomi): sso, sso-rw" in out and "SEGRETO" not in out
    bad = tmp_path / "rotto.grpc.json"
    bad.write_text("{}", encoding="utf-8")
    assert decodifica_grpc.main([str(bad)]) == 1


# ---------------- Impostazioni di Windows (mod. 14 e 52) ----------------

def _open_and_save(monkeypatch, start, edit=None):
    """Apre le Impostazioni, cambia eventualmente un campo e preme «Salva». Restituisce (salvate, errori)."""
    tk = pytest.importorskip("tkinter")
    from usageai import settings_ui
    from usageai.providers import PROVIDERS
    found, errors, saved = {}, [], []
    real_button, real_entry, real_tk = settings_ui.ttk.Button, settings_ui.ttk.Entry, settings_ui.tk.Tk
    entries = []

    def spy_button(*args, **kwargs):
        if kwargs.get("text") == "Salva":
            found["save"] = kwargs["command"]
        return real_button(*args, **kwargs)

    class SpyEntry(real_entry):   # classe e non funzione: Combobox chiama Entry.__init__
        def __init__(self, *args, **kwargs):
            entries.append(kwargs.get("textvariable"))
            real_entry.__init__(self, *args, **kwargs)

    class AutoSaveTk(real_tk):
        def mainloop(self, n=0):
            def go():
                if edit:
                    edit(entries)
                found["save"]()
                if not saved:
                    self.destroy()
            self.after(100, go)
            super().mainloop(n)

    monkeypatch.setattr(settings_ui.ttk, "Button", spy_button)
    monkeypatch.setattr(settings_ui.ttk, "Entry", SpyEntry)
    monkeypatch.setattr(settings_ui.tk, "Tk", AutoSaveTk)
    monkeypatch.setattr(settings_ui.messagebox, "showerror", lambda title, msg, **k: errors.append(msg))
    try:
        settings_ui.open_settings(start, PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=lambda s, c, a: saved.append(s), _autoclose_ms=5000)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    return saved, errors


def test_settings_window_keeps_balance_and_expiry(monkeypatch):
    from usageai.core import Settings
    saved, errors = _open_and_save(monkeypatch, Settings(expiry_alerts_enabled=True, balance_low=2.5))
    assert errors == [] and len(saved) == 1
    assert saved[0].expiry_alerts_enabled is True and saved[0].balance_low == 2.5


def test_settings_window_rejects_bad_balance(monkeypatch):
    from usageai.core import Settings

    def edit(entries):
        (var,) = [v for v in entries if v is not None and v.get() == "2,5"]
        var.set("abc")
    saved, errors = _open_and_save(monkeypatch, Settings(balance_low=2.5), edit)
    assert saved == [] and errors == ["Saldo basso: un numero da 0 a 10000"]
