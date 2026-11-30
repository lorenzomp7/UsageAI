"""Storico di 30 giorni (mod. 21): gli stessi casi di android/.../StoricoTest.kt."""
import os
from datetime import datetime, timedelta, timezone

import pytest

from usageai import storico, storage
from usageai.core import Window
from usageai.storico import Punto

UTC = timezone.utc
NOW = datetime(2026, 11, 20, 12, 0, tzinfo=UTC)   # venerdì
WEEK = timedelta(days=7)


def _rome():
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    try:
        return ZoneInfo("Europe/Rome")
    except ZoneInfoNotFoundError:           # Windows senza il pacchetto tzdata
        if os.environ.get("CI"):
            pytest.fail("fuso Europe/Rome non disponibile: in CI serve il pacchetto tzdata")
        pytest.skip("fuso Europe/Rome non disponibile")


def win(reset, length=WEEK, work_days=7, u=10.0):
    return Window("claude", "claude:seven_day", "Settimana", u, reset, length, work_days=work_days)


def ts(d: datetime) -> int:
    return int(d.timestamp())


def registra_finto(file: list, p: Punto) -> None:
    """Come storico.registra: riga scritta e riletta, poi should_store."""
    line = storico.storico_line(p)
    q = storico.parse_storico_line(line)
    last = [x for x in (storico.parse_storico_line(y) for y in file) if x and x.key == q.key]
    if storico.should_store(last[-1] if last else None, q):
        file.append(line)


# ---------- storico ----------

def test_due_giorni_ogni_15_minuti_tornano_tutte_le_misure_salvate():
    reset = NOW + timedelta(days=3)
    file = []
    t0 = ts(NOW - timedelta(days=2))
    for i in range(2 * 96):
        registra_finto(file, Punto(t0 + i * 900, "claude:seven_day", 20.0 + i * 0.04, ts(reset)))
    saved = [storico.parse_storico_line(x) for x in file]
    assert 2 <= len(saved) < 2 * 96
    assert storico.periodo_punti(saved, win(reset), NOW) == saved


def test_dopo_il_reset_il_periodo_nuovo_parte_vuoto():
    reset = NOW - timedelta(minutes=30)   # il reset è appena passato
    file = []
    for i in range(10):
        registra_finto(file, Punto(ts(NOW) - 3600 * (11 - i), "claude:seven_day", 50.0 + i, ts(reset)))
    nuovo = reset + WEEK
    pts = lambda: [storico.parse_storico_line(x) for x in file]   # noqa: E731
    assert len(storico.periodo_punti(pts(), win(reset), NOW)) == 10
    assert storico.periodo_punti(pts(), win(nuovo), NOW) == []
    registra_finto(file, Punto(ts(NOW), "claude:seven_day", 0.0, ts(nuovo)))
    assert len(storico.periodo_punti(pts(), win(nuovo), NOW)) == 1


def test_senza_reset_gli_ultimi_30_giorni():
    n = ts(NOW)
    pts = [Punto(n - 31 * 86400, "perplexity:credits", 1.0, None), Punto(n - 29 * 86400, "perplexity:credits", 2.0, None),
           Punto(n - 60, "perplexity:credits", 3.0, None), Punto(n - 60, "altro", 3.0, None)]
    w = Window("perplexity", "perplexity:credits", "Crediti", 3.0, None, None)
    assert [p.u for p in storico.periodo_punti(pts, w, NOW)] == [2.0, 3.0]


def test_should_store():
    last = Punto(1_000_000, "k", 50.0, 2_000_000)
    rep = lambda **kw: Punto(**{**last.__dict__, **kw})   # noqa: E731
    assert storico.should_store(None, last)
    assert not storico.should_store(last, rep(t=last.t + 600, u=50.05))
    assert storico.should_store(last, rep(t=last.t + 600, u=50.1))
    assert storico.should_store(Punto(0, "k", 50.2, None), Punto(600, "k", 50.3, None))   # 0,1 in virgola mobile
    assert storico.should_store(last, rep(t=last.t + 61 * 60))
    assert not storico.should_store(last, rep(t=last.t + 59 * 60))
    assert storico.should_store(last, rep(t=last.t + 600, reset=last.reset + 7 * 86400))
    assert not storico.should_store(last, rep(t=last.t + 600, reset=last.reset + 600))   # entro 30 min
    assert storico.should_store(last, rep(t=last.t + 600, reset=None))


def test_potatura_sotto_il_limite_e_senza_righe_vecchie():
    t0 = ts(NOW) - 31 * 86400   # un giorno in più dei 30 da tenere
    lines = [storico.storico_line(Punto(t0 + step * 900, f"claude:finestra_numero_{k}", (step * 7 + k) % 1000 / 10.0,
                                        ts(NOW) + 86400))
             for step in range(31 * 96) for k in range(10)]
    assert sum(len(x) + 1 for x in lines) > storico.STORICO_MAX_BYTES
    kept = storico.prune_storico(lines, NOW)
    assert 0 < sum(len(x.encode()) + 1 for x in kept) <= storico.STORICO_KEEP_BYTES
    assert all(storico.parse_storico_line(x).t >= ts(NOW) - 30 * 86400 for x in kept)
    assert kept[-1] == lines[-1]
    days = storico.prune_storico(lines, NOW, max_bytes=10**9)
    assert len(days) == sum(1 for x in lines if storico.parse_storico_line(x).t >= ts(NOW) - 30 * 86400)


def test_diagonale_del_ritmo_costante():
    reset = NOW + timedelta(days=2)
    c = storico.ideal_curve(win(reset), NOW, tz=UTC)
    assert len(c) == 49
    assert c[0] == (ts(reset - WEEK), 0.0)
    assert c[-1][0] == ts(reset) and c[-1][1] == pytest.approx(100.0)
    assert storico.ideal_curve(win(reset, length=None), NOW) == []
    assert storico.ideal_curve(win(None), NOW) == []


def test_con_lun_ven_piatta_nel_fine_settimana():
    rome = _rome()
    reset = datetime(2026, 11, 23, 8, 0, tzinfo=UTC)   # lunedì 9:00 a Roma
    c = storico.ideal_curve(win(reset, work_days=5), NOW, tz=rome)
    sat, mon = ts(datetime(2026, 11, 20, 23, 0, tzinfo=UTC)), ts(datetime(2026, 11, 22, 23, 0, tzinfo=UTC))
    weekend = [v for t, v in c if sat <= t <= mon]
    assert len(weekend) >= 3 and all(v == pytest.approx(weekend[0]) for v in weekend)
    assert c[0][1] == pytest.approx(0.0) and c[-1][1] == pytest.approx(100.0)
    assert all(b[1] >= a[1] - 1e-9 and b[0] > a[0] for a, b in zip(c, c[1:]))


def test_coordinate_del_grafico():
    assert storico.chart_xy(0, 0.0, 0, 100, 200, 100, 10) == (10, 90)
    assert storico.chart_xy(100, 100.0, 0, 100, 200, 100, 10) == (190, 10)
    assert storico.chart_xy(50, 50.0, 0, 100, 200, 100, 10) == (100, 50)
    assert storico.chart_xy(100, 120.0, 0, 100, 200, 100, 10) == (190, 10)   # 120% limitato
    assert storico.chart_xy(-5, -3.0, 0, 100, 200, 100, 10) == (10, 90)


def test_righe_rovinate_si_saltano():
    assert storico.storico_line(Punto(100, "a;b\nc", 12.34, None)) == "100;a_b_c;12.3;"
    assert storico.parse_storico_line("100;k;12.3;200") == Punto(100, "k", 12.3, 200)
    assert storico.parse_storico_line("100;k;12.3;") == Punto(100, "k", 12.3, None)
    for bad in ("100;a;b;12.3;", "100;k;12.3", "x;k;12.3;", "100;;12.3;", "100;k;nan;", "100;k;1.0;abc", ""):
        assert storico.parse_storico_line(bad) is None
    assert storico.prune_storico(["rotta", f"{ts(NOW)};k;1.0;", "1;2;3"], NOW) == [f"{ts(NOW)};k;1.0;"]


def test_registra_su_file_salta_le_righe_informative_e_riscrive_oltre_il_limite(tmp_path, monkeypatch):
    reset = NOW + timedelta(days=3)
    ws = [win(reset, u=42.0), Window("codex", "codex:credits", "Crediti", 0.0, None, None, note="5 rimasti")]
    storico.registra(tmp_path, ws, NOW)
    storico.registra(tmp_path, ws, NOW + timedelta(minutes=5))   # stesso valore: niente riga nuova
    pts = storico.punti(tmp_path)
    assert pts == [Punto(ts(NOW), "claude:seven_day", 42.0, ts(reset))]
    # oltre il limite il file si riscrive con le righe più nuove
    monkeypatch.setattr(storico, "STORICO_MAX_BYTES", 300)
    monkeypatch.setattr(storico, "STORICO_KEEP_BYTES", 200)
    for i in range(20):
        storico.registra(tmp_path, [win(reset, u=43.0 + i)], NOW + timedelta(minutes=10 + i))
    size = (tmp_path / "storico.txt").stat().st_size
    assert size <= 300
    assert storico.punti(tmp_path)[-1].u == 62.0


def test_registra_non_ferma_mai_il_controllo(tmp_path):
    folder = tmp_path / "non-esiste" / "x"
    storico.registra(folder, [win(NOW + WEEK)], NOW)   # nessuna eccezione
    assert storico.punti(folder) == []


def test_testi_dello_storico():
    reset = datetime(2026, 11, 23, 9, 0, tzinfo=UTC)
    w = win(reset, u=63.0)
    mine = [Punto(ts(NOW) - 60 * i, w.key, 63.0, ts(reset)) for i in range(42)][::-1]
    assert storico.intestazione(w, mine, NOW, UTC) == "Dal lun 16/11 09:00 al lun 23/11 09:00 · 42 misure"
    assert storico.intestazione(Window("x", "x:y", "Crediti", 1.0, None, None), mine[:1], NOW) == \
        "Ultimi 30 giorni · 1 misura"
    assert storico.descrizione(w, mine, NOW, UTC) == \
        "Storico di Claude · Settimana: 42 misure, ultima 63%, ritmo costante 59%"


def test_app_registra_lo_storico_a_ogni_controllo(tmp_path, monkeypatch):
    from usageai import app as app_mod
    from test_app import FakeProvider, FakeTray, w as finestra
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "k")
    a = app_mod.UsageApp(providers=[FakeProvider("claude", "Claude", [finestra("claude", "Settimana", 40, 168)])],
                         http=object(), tray=FakeTray())
    a.check_once()
    assert [p.key for p in storico.punti(storage.data_dir())] == ["claude:Settimana"]


def test_finestra_storico_si_apre_e_chiude():
    tk = pytest.importorskip("tkinter")
    from usageai.storico_ui import open_storico
    reset = NOW + timedelta(days=3)
    try:
        open_storico([win(reset)], [Punto(ts(NOW), "claude:seven_day", 10.0, ts(reset))], NOW, _autoclose_ms=300)
        open_storico([], [], NOW, _autoclose_ms=300)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
