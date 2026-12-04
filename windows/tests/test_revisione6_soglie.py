"""Mod. 34 (sesta tornata, D36): le soglie scattano anche sulla «Settimana Fable» di Claude, non solo il parser.
Stessi casi di android/app/src/test/.../SoglieFableTest.kt."""
import json
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from pathlib import Path

from usageai.core import Settings, evaluate
from usageai.providers import claude

ROOT = Path(__file__).resolve().parents[2]
# Reset della Fable nella fixture: 16/09/2026 20:00 UTC; quattro giorni prima, a metà settimana.
NOW = datetime(2026, 9, 12, 12, 0, tzinfo=timezone.utc)


def fable(util: float):
    data = json.loads((ROOT / "fixtures" / "claude" / "usage.ClaudeUsageParserTest_kt.json").read_text(encoding="utf-8"))
    w = next(w for w in claude.parse(data, NOW) if w.key == "claude:seven_day_fable")
    assert w.is_long and w.length == timedelta(days=7)
    return replace(w, utilization=util)


def test_fable_all_80_due_avvisi_poi_niente():
    alerts, state = evaluate([fable(80.0)], Settings(), {}, NOW, timezone.utc)
    assert [a.key for a in alerts] == ["claude:seven_day_fable", "claude:seven_day_fable:forecast"]
    assert all(a.key.startswith("claude:seven_day_fable") and "Settimana Fable" in a.title for a in alerts)
    assert alerts[0].title == "Claude · Settimana Fable: 80% (soglia 75%)"
    assert state["claude:seven_day_fable"].notified == [50, 75]
    # Secondo controllo, stessa finestra e stesso valore: nessun avviso nuovo.
    again, _ = evaluate([fable(80.0)], Settings(), state, NOW + timedelta(minutes=15), timezone.utc)
    assert again == []


def test_fable_soglia_90_al_controllo_dopo():
    _, state = evaluate([fable(80.0)], Settings(), {}, NOW, timezone.utc)
    alerts, _ = evaluate([fable(92.0)], Settings(), state, NOW + timedelta(minutes=15), timezone.utc)
    soglie = [a for a in alerts if a.key == "claude:seven_day_fable"]
    assert [a.title for a in soglie] == ["Claude · Settimana Fable: 92% (soglia 90%)"]


def test_fable_al_40_nessun_avviso():
    alerts, _ = evaluate([fable(40.0)], Settings(), {}, NOW, timezone.utc)
    assert alerts == []
