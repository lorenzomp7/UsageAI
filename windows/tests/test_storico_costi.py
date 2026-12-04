"""Storico di 30 giorni (mod. 21) e costo stimato dai log locali (mod. 12).

Lo storico ha gli stessi casi di android/.../StoricoTest.kt.
I log di prova in tests/dati_costi/ sono COSTRUITI con la forma descritta da CodexBar, senza testi veri:
i test che li usano hanno «da_confermare» nel nome e vanno ricontrollati con una riga vera di Claude Code e
di Codex (vedi README, «Costo stimato»).
"""
import json
import math
import os
import shutil
from datetime import datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace

import pytest

from usageai import costi, prezzi, storico, storage
from usageai.core import Settings, Window
from usageai.storico import Punto

UTC = timezone.utc
NOW = datetime(2026, 11, 20, 12, 0, tzinfo=UTC)   # venerdì
WEEK = timedelta(days=7)
DATI = Path(__file__).parent / "dati_costi"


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


def test_registra_dopo_una_riga_troncata_o_con_nul(tmp_path):
    reset = NOW + timedelta(days=3)
    f = tmp_path / "storico.txt"
    buona = storico.storico_line(Punto(ts(NOW) - 600, "claude:seven_day", 40.0, ts(reset)))
    for coda in ("123;claude:sev", "\0\0\0\0", "\n\0\0"):    # riga troncata, NUL dopo uno spegnimento
        f.write_bytes((buona + "\n" + coda).encode("utf-8"))
        storico.registra(tmp_path, [win(reset, u=41.0)], NOW)
        pts = storico.punti(tmp_path)
        assert [p.u for p in pts] == [40.0, 41.0], repr(coda)
        assert f.read_bytes().endswith(b"\n")
    f.write_bytes(b"")
    storico.registra(tmp_path, [win(reset, u=42.0)], NOW)
    assert f.read_text(encoding="utf-8") == storico.storico_line(Punto(ts(NOW), "claude:seven_day", 42.0, ts(reset))) + "\n"


def test_prima_riga_rovinata_non_ferma_la_potatura(tmp_path):
    reset = NOW + timedelta(days=3)
    vecchia = storico.storico_line(Punto(ts(NOW - timedelta(days=40)), "claude:seven_day", 5.0, None))
    recente = storico.storico_line(Punto(ts(NOW - timedelta(days=1)), "claude:seven_day", 30.0, ts(reset)))
    (tmp_path / "storico.txt").write_text(f"\0\0rotta\n{vecchia}\n{recente}\n", encoding="utf-8")
    storico.registra(tmp_path, [win(reset, u=31.0)], NOW)
    righe = (tmp_path / "storico.txt").read_text(encoding="utf-8").splitlines()
    assert righe == [recente, storico.storico_line(Punto(ts(NOW), "claude:seven_day", 31.0, ts(reset)))]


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


# ---------- costo stimato: righe ----------

def test_cartelle():
    home = Path("/casa")
    assert costi.cartelle_claude({}, home) == [home / ".config/claude/projects", home / ".claude/projects"]
    assert costi.cartelle_claude({"CLAUDE_CONFIG_DIR": "/a, /b"}, home)[:2] == [Path("/a/projects"), Path("/b/projects")]
    assert costi.cartelle_codex({}, home) == [home / ".codex"]
    assert costi.cartelle_codex({"CODEX_HOME": "/c"}, home) == [Path("/c")]


def test_prezzi_e_normalizzazione():
    assert prezzi.normalizza("Anthropic/Claude-Sonnet-4-5-20250929") == "claude-sonnet-4-5"
    assert prezzi.normalizza("openai/gpt-5-2025-08-07") == "gpt-5"
    assert prezzi.prezzo("claude-opus-4-1-20250805") == prezzi.PREZZI["claude-opus-4-1"]
    assert prezzi.prezzo("gpt-5-codex") == prezzi.PREZZI["gpt-5"]          # stesso modello, variante Codex
    assert prezzi.prezzo("gpt-5.3-codex") == prezzi.PREZZI["gpt-5.3-codex"]
    assert prezzi.prezzo("claude-opus-4-9") is None                        # versione nuova: non quella vecchia
    assert prezzi.prezzo("gpt-5.1-codex-mini") is None                     # una «mini» non prende il prezzo pieno
    assert prezzi.prezzo("gpt-5.9") is None
    assert costi.costo_usd("claude-nuovo-9", [1, 0, 0, 1, 0, 0, 0]) is None


def test_nomi_di_vertex_e_bedrock():
    sonnet = prezzi.PREZZI["claude-sonnet-4-5"]
    for nome in ("claude-sonnet-4-5@20250929",                        # Vertex
                 "anthropic.claude-sonnet-4-5-20250929-v1:0",          # Bedrock
                 "us.anthropic.claude-sonnet-4-5-20250929-v1:0",       # Bedrock, profilo di regione
                 "eu.anthropic.claude-sonnet-4-5-20250929-v1:0",
                 "apac.anthropic.claude-sonnet-4-5-20250929-v2:0",
                 "global.anthropic.claude-sonnet-4-5-20250929-v1:0",
                 "ANTHROPIC.CLAUDE-SONNET-4-5-V1"):
        assert prezzi.normalizza(nome) == "claude-sonnet-4-5", nome
        assert prezzi.prezzo(nome) == sonnet, nome
    assert prezzi.prezzo("us.anthropic.claude-opus-4-1-20250805-v1:0") == prezzi.PREZZI["claude-opus-4-1"]
    assert prezzi.prezzo("claude-opus-4-1@20250805") == prezzi.PREZZI["claude-opus-4-1"]
    assert prezzi.prezzo("us.anthropic.claude-opus-4-9-v1:0") is None    # versione nuova: resta senza prezzo
    assert prezzi.normalizza("gpt-5.4") == "gpt-5.4"                       # i nomi di OpenAI non cambiano


def test_leggi_claude_tollerante():
    base = {"type": "assistant", "timestamp": "2026-11-30T23:30:00Z", "requestId": "r", "sessionId": "s",
            "message": {"id": "m", "model": "claude-haiku-4-5", "usage": {"input_tokens": "x", "output_tokens": 5}}}
    assert costi.leggi_claude(base, UTC) == ("m|r", "2026-11-30", "claude-haiku-4-5", [0, 0, 0, 5, 0, 0, 0])
    assert costi.leggi_claude(base, _rome())[1] == "2026-12-01"   # giorno locale
    senza_req = json.loads(json.dumps(base))
    del senza_req["requestId"]
    assert costi.leggi_claude(senza_req, UTC)[0] == "s|m"
    assert costi.leggi_claude({"type": "user"}, UTC) is None
    assert costi.leggi_claude({**base, "timestamp": None}, UTC) is None


def test_leggi_codex_differenze_e_totale_che_scende():
    st = {}
    tc = lambda i, c, o, last=0: {"type": "event_msg", "timestamp": "2026-11-30T10:00:00Z", "payload": {   # noqa: E731
        "type": "token_count", "info": {"total_token_usage": {"input_tokens": i, "cached_input_tokens": c,
                                                              "output_tokens": o},
                                        "last_token_usage": {"input_tokens": last}}}}
    assert costi.leggi_codex({"type": "turn_context", "payload": {"model": "gpt-5.4"}}, st) is None
    assert costi.leggi_codex(tc(100, 40, 10), st, UTC) == ("2026-11-30", "gpt-5.4", [60, 40, 0, 10, 0, 0, 0])
    assert costi.leggi_codex(tc(100, 40, 10), st, UTC) is None                       # stesso totale
    assert costi.leggi_codex(tc(50, 0, 5), st, UTC) == ("2026-11-30", "gpt-5.4", [50, 0, 0, 5, 0, 0, 0])
    assert costi.leggi_codex({"type": "event_msg", "payload": {"type": "token_count", "info": None}}, st) is None


# ---------- costo stimato: scansione ----------

CLAUDE_USD = (100 * 3 + 5000 * 0.30 + 1000 * 3.75 + 50 * 15 + 20 * 3 + 2000 * 0.30 + 300 * 15) / 1e6
CODEX_USD = (600 * 2.5 + 400 * 0.25 + 100 * 15            # primo token_count
             + 1000 * 2.5 + 1000 * 0.25 + 200 * 15         # differenza dal primo
             + 2 * (200_000 * 2.5 + 100_000 * 0.25) + 1.5 * 1000 * 15) / 1e6   # oltre 272K: ×2 e ×1,5
OGGI = datetime(2026, 11, 30, 12, 0, tzinfo=UTC)


def copia_dati(tmp_path) -> tuple[Path, Path]:
    shutil.copytree(DATI, tmp_path / "dati")
    return tmp_path / "dati" / "claude", tmp_path / "dati" / "codex"


def scansiona(stato, c, x, **kw):
    return costi.scansiona(stato, [c], [x], tz=UTC, now=OGGI, **kw)


def test_totale_uguale_al_calcolo_a_mano_da_confermare(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    r = costi.rapporto(stato, OGGI, 1.0, UTC)
    assert r["giorni"][0]["claude"] == pytest.approx(CLAUDE_USD)
    assert r["giorni"][0]["codex"] == pytest.approx(CODEX_USD)
    assert r["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD)
    assert r["settimana"] == pytest.approx(CLAUDE_USD + CODEX_USD)
    assert r["mancanti"] == [("claude-nuovo-9", 2000)]          # mai contato come 0
    assert r["mancanti_settimana"] is True
    modelli = {m["modello"]: m for m in r["per_modello"]}
    assert set(modelli) == {"claude-sonnet-4-5-20250929", "gpt-5.4", "claude-nuovo-9"}   # <synthetic> saltato
    assert modelli["claude-nuovo-9"]["eur"] is None
    assert len(r["giorni"]) == 30 and stato["da_leggere"] is False


def test_righe_aggiunte_solo_le_nuove_e_riga_incompleta_da_confermare(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    path = c / "progetto-prova" / "sessione-1.jsonl"
    riga = json.dumps({"type": "assistant", "timestamp": "2026-11-30T11:00:00Z", "requestId": "req_F",
                       "message": {"id": "msg_F", "model": "claude-haiku-4-5",
                                   "usage": {"input_tokens": 1000, "output_tokens": 1000}}})
    with path.open("a", encoding="utf-8", newline="\n") as f:
        f.write(riga[:40])   # riga finale senza a capo: non si legge
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD)
    with path.open("a", encoding="utf-8", newline="\n") as f:
        f.write(riga[40:] + "\n")
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD + 0.006)


def test_file_accorciato_riletto_senza_doppioni_da_confermare(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    path = c / "progetto-prova" / "sessione-1.jsonl"
    righe = path.read_bytes().split(b"\n")
    path.write_bytes(b"\n".join(righe[:2]) + b"\n")   # solo l'utente e msg_A
    stato = scansiona(stato, c, x)
    claude_a = (100 * 3 + 5000 * 0.30 + 1000 * 3.75 + 50 * 15) / 1e6
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["giorni"][0]["claude"] == pytest.approx(claude_a)


def test_file_codex_spostato_in_archivio_contato_una_volta_da_confermare(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    src = next((x / "sessions").rglob("*.jsonl"))
    (x / "archived_sessions").mkdir()
    shutil.move(str(src), str(x / "archived_sessions" / src.name))
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["giorni"][0]["codex"] == pytest.approx(CODEX_USD)
    # anche se per un momento il file c'è in tutte e due le cartelle
    shutil.copy(str(x / "archived_sessions" / src.name), str(src))
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["giorni"][0]["codex"] == pytest.approx(CODEX_USD)


def test_file_spariti_restano_e_giorni_vecchi_potati(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    shutil.rmtree(c)
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["giorni"][0]["claude"] == pytest.approx(CLAUDE_USD)
    dopo = OGGI + timedelta(days=61)
    stato = costi.scansiona(stato, [c], [x], tz=UTC, now=dopo)
    assert all(not e["agg"] for e in stato["file"].values())
    assert all(e["offset"] > 0 for e in stato["file"].values())   # i file letti non si rileggono


def test_budget_per_passata(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x, budget_byte=1500)
    assert stato["da_leggere"] is True
    for _ in range(10):
        if not stato["da_leggere"]:
            break
        stato = scansiona(stato, c, x, budget_byte=1500)
    assert stato["da_leggere"] is False
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD)


def test_stato_salvato_e_ricaricato(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    costi.salva_stato(tmp_path, stato)
    caricato = costi.carica_stato(tmp_path)
    assert caricato["file"] == json.loads(json.dumps(stato["file"]))
    assert dict(caricato["claude_chiavi"]) == dict(stato["claude_chiavi"]) and caricato["claude_chiavi"]
    assert "cambiato" not in caricato and caricato["versione"] == costi.VERSIONE
    assert costi.rapporto(caricato, OGGI, 1.0, UTC) == costi.rapporto(stato, OGGI, 1.0, UTC)
    (tmp_path / "costi.json").write_text("rotto", encoding="utf-8")
    assert costi.carica_stato(tmp_path) == {"versione": costi.VERSIONE, "file": {}, "claude_chiavi": {}}


def riga_claude(mid: str, req: str, out: int = 1000, pad: int = 0, ora: str = "11:00") -> str:
    r = {"type": "assistant", "timestamp": f"2026-11-30T{ora}:00Z", "requestId": req, "sessionId": "sess-segreta",
         "message": {"id": mid, "model": "claude-haiku-4-5", "usage": {"input_tokens": 0, "output_tokens": out}}}
    if pad:
        r["pad"] = "x" * pad
    return json.dumps(r) + "\n"


def test_riga_lunga_al_confine_del_budget_si_rilegge_alla_passata_dopo(tmp_path):
    # A (più recente, letto per primo) usa quasi tutto il budget; B comincia con una riga di circa 5 KB.
    c = tmp_path / "claude"
    (c / "p").mkdir(parents=True)
    a, b = c / "p" / "a.jsonl", c / "p" / "b.jsonl"
    a.write_text("".join(riga_claude(f"msg_a{i}", f"req_a{i}", pad=1000) for i in range(6)), encoding="utf-8")
    b.write_text(riga_claude("msg_b", "req_b", out=2000, pad=5000), encoding="utf-8")
    os.utime(b, (1_000_000, 1_000_000))
    budget = a.stat().st_size + 1000           # dopo A restano 1000 byte: meno della riga di B
    assert b.stat().st_size > 5000 and b.stat().st_size < budget
    stato = costi.scansiona({}, [c], [], tz=UTC, now=OGGI, budget_byte=budget)
    assert stato["da_leggere"] is True
    eb = stato["file"][costi.chiave_file("claude", str(b))]
    assert eb["offset"] == 0                   # la riga di B non è saltata
    stato = costi.scansiona(stato, [c], [], tz=UTC, now=OGGI, budget_byte=budget)
    assert stato["da_leggere"] is False
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx((6 * 1000 + 2000) * 5 / 1e6)
    # Una riga più lunga dell'intero budget, con il budget pieno, si salta (e la passata dopo va avanti).
    c2 = tmp_path / "claude2"
    (c2 / "p").mkdir(parents=True)
    (c2 / "p" / "lunga.jsonl").write_text(riga_claude("m1", "r1", pad=8000) + riga_claude("m2", "r2"),
                                          encoding="utf-8")
    stato = costi.scansiona({}, [c2], [], tz=UTC, now=OGGI, budget_byte=4000)
    stato = costi.scansiona(stato, [c2], [], tz=UTC, now=OGGI, budget_byte=4000)
    assert stato["da_leggere"] is False
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(1000 * 5 / 1e6)


def test_costi_json_riscritto_solo_se_cambia_qualcosa(tmp_path, monkeypatch):
    c, x = copia_dati(tmp_path)
    salvataggi = []
    vero = costi.salva_stato
    monkeypatch.setattr(costi, "salva_stato", lambda f, s: (salvataggi.append(1), vero(f, s)))
    passate = iter([False, False, True])        # tre passate, poi stop
    app = SimpleNamespace(settings=Settings(), refresh_tray=lambda: None,
                          _stop=SimpleNamespace(is_set=lambda: False))
    costi.loop(app, wait=lambda s: next(passate), folder=tmp_path, cartelle=([c], [x]))
    assert len(salvataggi) == 1                  # solo la prima passata ha letto qualcosa
    prima = (tmp_path / "costi.json").stat().st_mtime_ns
    passate = iter([True])
    costi.loop(app, wait=lambda s: next(passate), folder=tmp_path, cartelle=([c], [x]))
    assert len(salvataggi) == 1 and (tmp_path / "costi.json").stat().st_mtime_ns == prima
    with (c / "progetto-prova" / "sessione-1.jsonl").open("a", encoding="utf-8", newline="\n") as f:
        f.write(riga_claude("msg_nuovo", "req_nuovo"))
    passate = iter([True])
    costi.loop(app, wait=lambda s: next(passate), folder=tmp_path, cartelle=([c], [x]))
    assert len(salvataggi) == 2


def test_scansione_non_tocca_lo_stato_vecchio_e_copia_solo_i_file_letti(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    stato.pop("cambiato")
    foto = json.dumps(stato, sort_keys=True)
    path = c / "progetto-prova" / "sessione-1.jsonl"
    with path.open("a", encoding="utf-8", newline="\n") as f:
        f.write(riga_claude("msg_nuovo", "req_nuovo"))
    nuovo = scansiona(stato, c, x)
    assert json.dumps(stato, sort_keys=True) == foto          # il menu intanto legge lo stato vecchio intatto
    kc = costi.chiave_file("claude", str(path))
    kx = next(k for k in nuovo["file"] if k.startswith("codex:"))
    assert nuovo["file"][kx] is stato["file"][kx]              # file non cambiato: niente copia
    assert nuovo["file"][kc] is not stato["file"][kc]
    assert nuovo["cambiato"] is True
    assert scansiona(nuovo, c, x)["cambiato"] is False


def test_chiavi_per_file_poche_e_svuotate_nei_file_fermi(tmp_path):
    c = tmp_path / "claude"
    (c / "p").mkdir(parents=True)
    f = c / "p" / "s.jsonl"
    f.write_text("".join(riga_claude(f"m{i}", f"r{i}", out=1) for i in range(300)), encoding="utf-8")
    t = OGGI.timestamp() - 600
    os.utime(f, (t, t))
    stato = costi.scansiona({}, [c], [], tz=UTC, now=OGGI)
    e = stato["file"][costi.chiave_file("claude", str(f))]
    assert len(e["seen"]) == costi.SEEN_MAX == 100
    assert len(stato["claude_chiavi"]) == 300
    dopo = OGGI + timedelta(hours=2)                          # fermo da oltre 1 ora
    stato = costi.scansiona(stato, [c], [], tz=UTC, now=dopo)
    assert stato["cambiato"] is True and stato["file"][costi.chiave_file("claude", str(f))]["seen"] == {}
    assert costi.scansiona(stato, [c], [], tz=UTC, now=dopo)["cambiato"] is False
    # Una riga già contata che ricompare nel file fermo non si conta di nuovo (chiavi globali).
    with f.open("a", encoding="utf-8", newline="\n") as g:
        g.write(riga_claude("m5", "r5", out=1))
    stato = costi.scansiona(stato, [c], [], tz=UTC, now=dopo)
    assert costi.rapporto(stato, dopo, 1.0, UTC)["oggi"] == pytest.approx(300 * 5 / 1e6)


def test_stesso_messaggio_in_due_file_contato_una_volta(tmp_path):
    c = tmp_path / "claude"
    (c / "uno").mkdir(parents=True)
    (c / "due").mkdir()
    (c / "uno" / "a.jsonl").write_text(riga_claude("msg_X", "req_X") + riga_claude("msg_Y", "req_Y"),
                                       encoding="utf-8")
    # sessione ripresa: Claude Code ricopia nel file nuovo le risposte già scritte
    (c / "due" / "b.jsonl").write_text(riga_claude("msg_X", "req_X") + riga_claude("msg_Z", "req_Z"),
                                       encoding="utf-8")
    stato = costi.scansiona({}, [c], [], tz=UTC, now=OGGI)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(3 * 1000 * 5 / 1e6)
    # anche se il secondo file arriva in una passata dopo, e dopo un salvataggio
    (c / "tre").mkdir()
    (c / "tre" / "c.jsonl").write_text(riga_claude("msg_Y", "req_Y"), encoding="utf-8")
    costi.salva_stato(tmp_path, stato)
    stato = costi.scansiona(costi.carica_stato(tmp_path), [c], [], tz=UTC, now=OGGI)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(3 * 1000 * 5 / 1e6)
    # un file riscritto da capo si riconta (le sue chiavi globali si tolgono), senza doppioni
    a = c / "uno" / "a.jsonl"
    a.write_text(riga_claude("msg_Y", "req_Y"), encoding="utf-8")
    stato = costi.scansiona(stato, [c], [], tz=UTC, now=OGGI)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(3 * 1000 * 5 / 1e6)


def test_chiavi_globali_limitate_e_compatte(tmp_path, monkeypatch):
    monkeypatch.setattr(costi, "CHIAVI_MAX", 50)
    c = tmp_path / "claude"
    (c / "p").mkdir(parents=True)
    (c / "p" / "s.jsonl").write_text("".join(riga_claude(f"m{i}", f"r{i}", out=1) for i in range(80)),
                                     encoding="utf-8")
    stato = costi.scansiona({}, [c], [], tz=UTC, now=OGGI)
    assert len(stato["claude_chiavi"]) == 50                   # le più vecchie si dimenticano (FIFO)
    costi.salva_stato(tmp_path, stato)
    raw = json.loads((tmp_path / "costi.json").read_text(encoding="utf-8"))
    assert isinstance(raw["claude_chiavi"], str) and len(raw["claude_chiavi"]) == 50 * 14


def test_costi_json_senza_percorsi_ne_id(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = scansiona({}, c, x)
    costi.salva_stato(tmp_path, stato)
    testo = (tmp_path / "costi.json").read_text(encoding="utf-8")
    for segreto in (str(tmp_path), "progetto-prova", "sessione-1", "rollout-2026", "msg_A", "req_A", "sess-1",
                    "path"):
        assert segreto not in testo


def test_stato_vecchio_convertito_senza_rileggere_ne_contare_due_volte(tmp_path):
    c, x = copia_dati(tmp_path)
    nuovo = scansiona({}, c, x)
    # Lo stesso stato nel formato 1: chiavi con il percorso, "path", chiavi dei doppioni in chiaro.
    vecchio = {"file": {}, "da_leggere": False}
    path_c = c / "progetto-prova" / "sessione-1.jsonl"
    path_x = next((x / "sessions").rglob("*.jsonl"))
    for k, p, tipo in ((f"claude:{path_c}", path_c, "claude"), (f"codex:{path_x.name}", path_x, "codex")):
        e = json.loads(json.dumps(nuovo["file"][costi.chiave_file(tipo, str(p) if tipo == "claude" else p.name)]))
        e["path"] = str(p)
        e["seen"] = {"msg_A|req_A": ["2026-11-30", "claude-sonnet-4-5-20250929", [100, 5000, 1000, 50, 0, 0, 0]]} \
            if tipo == "claude" else {}
        vecchio["file"][k] = e
    (tmp_path / "costi.json").write_text(json.dumps(vecchio), encoding="utf-8")
    app = SimpleNamespace(settings=Settings(cost_enabled=False), _stop=SimpleNamespace(is_set=lambda: False))
    costi.loop(app, wait=lambda s: True, folder=tmp_path)
    testo = (tmp_path / "costi.json").read_text(encoding="utf-8")
    assert str(tmp_path) not in testo and "msg_A" not in testo and '"versione":2' in testo   # riscritto subito
    stato = costi.carica_stato(tmp_path)
    assert set(stato["file"]) == set(nuovo["file"])
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD)
    # Una riga già contata, riscritta nel file, resta un doppione anche dopo la conversione.
    with path_c.open("a", encoding="utf-8", newline="\n") as f:
        f.write(path_c.read_text(encoding="utf-8").splitlines()[1] + "\n")
    stato = scansiona(stato, c, x)
    assert costi.rapporto(stato, OGGI, 1.0, UTC)["oggi"] == pytest.approx(CLAUDE_USD + CODEX_USD)


# ---------- testi e impostazioni ----------

def test_fmt_euro():
    assert costi.fmt_euro(4.2) == "4,20 €"
    assert costi.fmt_euro(18.4) == "18 €"
    assert costi.fmt_euro(0) == "0,00 €"
    assert costi.fmt_euro(1234.5) == "1.235 €"


def test_riga_del_menu_da_confermare(tmp_path):
    c, x = copia_dati(tmp_path)
    stato = costi.scansiona({}, [c], [x], tz=None, now=OGGI)
    # Le righe hanno la data del 30/11/2026: il menu usa «adesso», quindi qui si spostano su oggi.
    oggi = datetime.now(UTC).astimezone().date().isoformat()
    for e in stato["file"].values():
        e["agg"] = {oggi: {m: t for v in e["agg"].values() for m, t in v.items()}}
    app = SimpleNamespace(settings=Settings(eur_per_usd=1.0), _costi_stato=stato)
    tot = CLAUDE_USD + CODEX_USD
    assert costi.menu_lines(app) == [f"Oggi ≈ {costi.fmt_euro(tot)} in API · settimana ≈ {costi.fmt_euro(tot)} "
                                     "(prezzi mancanti)"]
    assert costi.menu_lines(app)[0].startswith("Oggi ≈ 1,09 € in API · settimana ≈ 1,09 €")
    app.settings.cost_enabled = False
    assert costi.menu_lines(app) == []
    assert costi.menu_lines(SimpleNamespace(settings=Settings(), _costi_stato={"file": {}})) == []


def test_loop_scansiona_e_si_ferma(tmp_path):
    c, x = copia_dati(tmp_path)
    app = SimpleNamespace(settings=Settings(), refreshed=0)
    app.refresh_tray = lambda: setattr(app, "refreshed", app.refreshed + 1)
    app._stop = SimpleNamespace(is_set=lambda: False)
    costi.loop(app, wait=lambda s: True, folder=tmp_path, cartelle=([c], [x]))
    assert app.refreshed == 1
    assert costi.carica_stato(tmp_path)["file"]
    assert app._costi_stato["file"]


def test_cambio_non_valido_torna_al_default(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    for bad in (5, "abc", True, float("nan"), 0.1):
        (storage.data_dir() / "config.json").write_text(
            json.dumps({"eur_per_usd": bad, "cost_enabled": "sì"}) if not (isinstance(bad, float) and math.isnan(bad))
            else '{"eur_per_usd": NaN}', encoding="utf-8")
        s = storage.load_settings()
        assert s.eur_per_usd == 0.92 and s.cost_enabled is True
    (storage.data_dir() / "config.json").write_text(json.dumps({"eur_per_usd": 0.95, "cost_enabled": False}),
                                                     encoding="utf-8")
    s = storage.load_settings()
    assert s.eur_per_usd == 0.95 and s.cost_enabled is False


def test_finestre_storico_e_costi_si_aprono_e_chiudono(tmp_path, monkeypatch):
    tk = pytest.importorskip("tkinter")
    finestre = []   # rev. 6 (Q-T3): (titolo, icona di UsageAI già messa) per ogni finestra
    vero_title, vera_icona = tk.Tk.title, tk.Tk.iconphoto

    def spia_title(self, *a):
        if a:
            finestre.append((a[0], getattr(self, "_spia_icona", False)))
        return vero_title(self, *a)

    def spia_icona(self, *a):
        self._spia_icona = True
        return vera_icona(self, *a)
    monkeypatch.setattr(tk.Tk, "title", spia_title)
    monkeypatch.setattr(tk.Tk, "iconphoto", spia_icona)
    from usageai.costi_ui import open_costi
    from usageai.storico_ui import open_storico
    c, x = copia_dati(tmp_path)
    r = costi.rapporto(scansiona({}, c, x), OGGI, 0.92, UTC)
    reset = NOW + timedelta(days=3)
    try:
        open_storico([win(reset)], [Punto(ts(NOW), "claude:seven_day", 10.0, ts(reset))], NOW, _autoclose_ms=300)
        open_storico([], [], NOW, _autoclose_ms=300)
        open_costi(r, 0.92, attivo=False, _autoclose_ms=300)
    except tk.TclError as e:  # nessun display (Linux senza X)
        pytest.skip(f"nessun display: {e}")
    assert finestre == [("UsageAI · Storico", True), ("UsageAI · Storico", True), ("UsageAI · Costo stimato", True)]
