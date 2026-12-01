"""Robustezza (quinta tornata, D10 e D11): date enormi ignorate senza errori; Tk liberato nel thread della finestra.

Le date sono gli stessi casi di android/app/src/test/.../EpocaTest.kt.
"""
from datetime import datetime, timezone

from usageai.providers import codex, perplexity
from usageai.providers.base import MAX_EPOCH, from_epoch

NOW = datetime(2026, 11, 27, 12, 0, tzinfo=timezone.utc)


# ---------------- Date enormi (D10) ----------------

def test_from_epoch_ignora_i_numeri_enormi():
    for v in (1e300, "1e308", 10 ** 400, 32_503_680_001, float("inf"), float("nan"), "Infinity", 0, -5, None, True):
        assert from_epoch(v) is None, v


def test_from_epoch_legge_fino_al_3000_e_i_millisecondi():
    assert MAX_EPOCH == 32_503_680_000
    assert from_epoch(32_503_680_000) == datetime(3000, 1, 1, tzinfo=timezone.utc)
    assert from_epoch(1_764_583_200_000) == from_epoch(1_764_583_200)
    assert from_epoch(1_764_583_200) == datetime(2025, 12, 1, 10, 0, tzinfo=timezone.utc)


def test_codex_con_reset_enorme_non_lancia():
    ws = codex.parse({"plan_type": "plus", "rate_limit": {
        "primary_window": {"used_percent": 42, "reset_at": 1e20, "limit_window_seconds": 18000}}})
    assert [(w.key, w.utilization, w.resets_at) for w in ws] == [("codex:primary_window", 42.0, None)]


def test_perplexity_con_scadenza_enorme_non_lancia():
    data = {"credit_grants": [{"type": "recurring", "amount_cents": 1000},
                              {"type": "promotional", "amount_cents": 420, "expires_at_ts": 1e300}],
            "total_usage_cents": 100}
    ws = perplexity.parse(data, now=NOW)
    assert [w.key for w in ws] == ["perplexity:recurring", "perplexity:promo"]
