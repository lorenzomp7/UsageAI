"""Mod. 32, 33, 59, 48 (solo Windows): controllo adattivo, server locale, pricing.json, riquadro."""
import os
from datetime import datetime, timedelta, timezone

import pytest

from usageai import adattivo, storage
from usageai import app as app_mod
from usageai.core import Settings, Window

NOW = datetime(2026, 11, 30, 12, 0, tzinfo=timezone.utc)


# ---------- mod. 32: controllo adattivo ----------

@pytest.mark.parametrize("minuti_fa, atteso", [
    (0, 2), (5, 2), (6, 5), (59, 5), (120, 15), (300, 30), (None, 30),
    (-10, 2),   # interazione nel futuro (orologio spostato): come appena fatta
])
def test_ritardo_tabella_interazione(minuti_fa, atteso):
    ultima = None if minuti_fa is None else NOW - timedelta(minutes=minuti_fa)
    assert adattivo.ritardo_min(NOW, ultima, None, False, 10.0) == atteso


def test_ritardo_batteria_e_inattivo_vincono():
    appena = NOW - timedelta(minutes=1)
    assert adattivo.ritardo_min(NOW, appena, NOW, True, 0.0) == 30
    assert adattivo.ritardo_min(NOW, appena, NOW, False, 3601.0) == 30
    assert adattivo.ritardo_min(NOW, appena, NOW, False, 3600.0) == 2   # «più di un'ora»
    assert adattivo.ritardo_min(NOW, appena, None, False, None) == 2    # inattività sconosciuta: si ignora


def test_ritardo_attivita_locale():
    vecchia = NOW - timedelta(hours=5)
    assert adattivo.ritardo_min(NOW, vecchia, NOW - timedelta(minutes=4), False, 0.0) == 5
    assert adattivo.ritardo_min(NOW, None, NOW - timedelta(minutes=4), False, 0.0) == 5
    assert adattivo.ritardo_min(NOW, vecchia, NOW - timedelta(minutes=6), False, 0.0) == 30
    # interazione fra 1 e 4 ore ma Claude Code al lavoro: vince l'attività (5 prima di 15)
    assert adattivo.ritardo_min(NOW, NOW - timedelta(hours=2), NOW - timedelta(minutes=1), False, 0.0) == 5
    # interazione recente: l'attività non rallenta
    assert adattivo.ritardo_min(NOW, NOW, NOW - timedelta(minutes=1), False, 0.0) == 2


def test_ritardo_sempre_fra_2_e_30():
    casi = [None, NOW, NOW - timedelta(minutes=3), NOW - timedelta(hours=3), NOW + timedelta(days=2),
            NOW - timedelta(days=30)]
    for ui in casi:
        for att in casi:
            for batt in (False, True):
                for inat in (None, 0.0, 7200.0):
                    assert 2 <= adattivo.ritardo_min(NOW, ui, att, batt, inat) <= 30


def _file(path, quando: datetime):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("contenuto che non si deve leggere", encoding="utf-8")
    ts = quando.timestamp()
    os.utime(path, (ts, ts))


def test_attivita_locale_solo_date(tmp_path, monkeypatch):
    claude = tmp_path / "claude" / "projects"
    codex = tmp_path / "codex"
    _file(claude / "progetto-a" / "s1.jsonl", NOW - timedelta(minutes=30))
    _file(claude / "progetto-b" / "s2.jsonl", NOW - timedelta(minutes=3))
    _file(claude / "progetto-b" / "note.txt", NOW)                       # non è un .jsonl
    _file(codex / "sessions" / "2026" / "11" / "29" / "r.jsonl", NOW - timedelta(hours=20))
    _file(codex / "sessions" / "2026" / "10" / "01" / "vecchio.jsonl", NOW)   # cartella non di oggi né di ieri
    letti = []
    vero_open = open

    def spia(*a, **k):
        letti.append(a[0])
        return vero_open(*a, **k)
    monkeypatch.setattr("builtins.open", spia)
    t = adattivo.attivita_locale(NOW, [claude], [codex], tz=timezone.utc)
    assert t is not None and abs((t - (NOW - timedelta(minutes=3))).total_seconds()) < 1
    assert not letti   # solo stat, nessun contenuto
    # solo Codex, con il file di ieri
    t2 = adattivo.attivita_locale(NOW, [], [codex], tz=timezone.utc)
    assert abs((t2 - (NOW - timedelta(hours=20))).total_seconds()) < 1


def test_attivita_locale_vecchia_assente_e_limite(tmp_path):
    claude = tmp_path / "projects"
    _file(claude / "p" / "vecchio.jsonl", NOW - timedelta(days=3))   # prima di ieri: non conta
    assert adattivo.attivita_locale(NOW, [claude], [], tz=timezone.utc) is None
    assert adattivo.attivita_locale(NOW, [tmp_path / "manca"], [tmp_path / "manca"]) is None
    for i in range(30):
        _file(claude / "p" / f"f{i:02d}.jsonl", NOW - timedelta(minutes=10))
    assert adattivo.attivita_locale(NOW, [claude], [], limite=0, tz=timezone.utc) is None
    assert adattivo.attivita_locale(NOW, [claude], [], limite=5, tz=timezone.utc) is not None


def test_stato_alimentazione_fuori_da_windows(monkeypatch):
    monkeypatch.setattr(adattivo.sys, "platform", "linux")
    assert adattivo.stato_alimentazione() == (False, None)


class _Tray:
    def __init__(self):
        self.notes = []

    def notify(self, text, title):
        self.notes.append((title, text))

    def update_menu(self):
        pass


def _app(tmp_path, monkeypatch, providers=(), creds=None):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: (creds or {}).get(pid))
    return app_mod.UsageApp(providers=list(providers), http=object(), tray=_Tray())


def test_next_wait_adattivo(tmp_path, monkeypatch):
    a = _app(tmp_path, monkeypatch)
    monkeypatch.setattr(adattivo, "stato_alimentazione", lambda: (False, 5.0))
    monkeypatch.setattr(adattivo, "attivita_locale", lambda *a, **k: None)
    a.settings.interval_min = 10
    assert a.next_wait() == 600.0                 # spento: l'intervallo fisso
    a.settings.interval_adaptive = True
    assert a.next_wait() == 30 * 60.0             # nessuna interazione
    a.refresh_now()                               # «Aggiorna ora» (o clic sull'icona)
    assert a.ultima_interazione is not None
    assert a.next_wait() == 2 * 60.0
    a.ultima_interazione = datetime.now(timezone.utc) - timedelta(hours=2)
    assert a.next_wait() == 15 * 60.0
    monkeypatch.setattr(adattivo, "stato_alimentazione", lambda: (True, 5.0))
    assert a.next_wait() == 30 * 60.0


class _Servizio:
    def __init__(self, pid, name, finestre=None):
        self.id, self.name, self.finestre = pid, name, finestre or []

    def auto_credential(self):
        return None

    def fetch(self, credential, http, cache):
        return self.finestre


def test_next_wait_adattivo_e_reset_vicino(tmp_path, monkeypatch):
    a = _app(tmp_path, monkeypatch, [_Servizio("claude", "Claude")])
    monkeypatch.setattr(adattivo, "stato_alimentazione", lambda: (False, 5.0))
    monkeypatch.setattr(adattivo, "attivita_locale", lambda *a, **k: None)
    a.settings.interval_adaptive = True
    a.settings.reset_alerts_enabled = True
    now = datetime.now(timezone.utc)
    win = Window("claude", "claude:five_hour", "Sessione 5 ore", 95.0, now + timedelta(minutes=4),
                 timedelta(hours=5))
    a.windows["claude"] = [win]
    wait = a.next_wait()
    assert 4 * 60 <= wait <= 6 * 60               # il minimo fra 30 minuti e il reset fra 4 minuti (+1)


def test_impostazioni_adattivo_salvate(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    assert Settings().interval_adaptive is False   # spento di default
    s = Settings(interval_adaptive=True)
    storage.save_settings(s)
    assert storage.load_settings().interval_adaptive is True
    (tmp_path / "UsageAI" / "config.json").write_text('{"interval_adaptive": "sì"}', encoding="utf-8")
    assert storage.load_settings().interval_adaptive is False


# ---------- mod. 33: server locale ----------

import http.client   # noqa: E402
import json   # noqa: E402
import socket   # noqa: E402

from usageai import server_locale   # noqa: E402


@pytest.mark.parametrize("host, ok", [
    ("127.0.0.1:8787", True), ("localhost:8787", True), ("LocalHost:8787", True),
    ("evil.com", False), ("evil.com:8787", False), ("127.0.0.1:9999", False), ("192.168.1.5:8787", False),
    ("127.0.0.1", False), ("", False), (None, False), ("localhost.evil.com:8787", False),
])
def test_host_valido(host, ok):
    assert server_locale.host_valido(host, 8787) is ok


def _porta_libera() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


SEGRETO = "sk-segreto-che-non-deve-uscire-1234567890"


def _app_server(tmp_path, monkeypatch, porta):
    now = datetime.now(timezone.utc)
    claude = _Servizio("claude", "Claude")
    deep = _Servizio("deepseek", "DeepSeek")
    a = _app(tmp_path, monkeypatch, [claude, deep], {"claude": SEGRETO})
    a.windows["claude"] = [Window("claude", "claude:five_hour", "Sessione 5 ore", 82.04, now + timedelta(hours=1),
                                  timedelta(hours=5))]
    a.windows["deepseek"] = [Window("deepseek", "deepseek:balance", "Saldo", 0.0, None, None, note="4,20 $",
                                    amount=4.2)]
    a.errors["codex"] = "Accesso scaduto o non valido: aggiorna la credenziale nelle impostazioni."
    a.last_check = now
    a.settings.server_enabled = True
    a.settings.server_port = porta
    return a


def _get(porta, path="/usage", host=None, method="GET"):
    c = http.client.HTTPConnection("127.0.0.1", porta, timeout=5)
    try:
        headers = {"Host": host} if host is not None else {}
        c.request(method, path, headers=headers)
        r = c.getresponse()
        return r.status, dict(r.getheaders()), r.read().decode("utf-8")
    finally:
        c.close()


def test_server_vero(tmp_path, monkeypatch):
    porta = _porta_libera()
    a = _app_server(tmp_path, monkeypatch, porta)
    server_locale.applica(a)
    try:
        assert server_locale.porta_attiva() == porta
        assert server_locale._attivo["server"].server_address[0] == "127.0.0.1"
        status, headers, body = _get(porta, host=f"127.0.0.1:{porta}")
        assert status == 200
        assert headers["Content-Type"].startswith("application/json")
        assert not any(k.lower().startswith("access-control-") for k in headers)
        data = json.loads(body)
        assert data["app"] == "UsageAI" and data["updated_at"].endswith("Z")
        assert data["windows"][0] == {
            "service": "claude", "service_name": "Claude", "key": "claude:five_hour", "label": "Sessione 5 ore",
            "percent": 82.0, "resets_at": data["windows"][0]["resets_at"], "info": None}
        assert data["windows"][1]["percent"] is None and data["windows"][1]["info"] == "4,20 $"
        assert data["errors"]["codex"].startswith("Accesso scaduto")
        assert SEGRETO not in body
        status, _, body = _get(porta, "/health", host=f"localhost:{porta}")
        assert status == 200 and json.loads(body) == {"status": "ok"}
        status, headers, _ = _get(porta, host="evil.com")
        assert status == 403 and not any(k.lower().startswith("access-control-") for k in headers)
        assert _get(porta, host=f"evil.com:{porta}")[0] == 403
        assert _get(porta, "/x", host=f"127.0.0.1:{porta}")[0] == 404
        status, headers, _ = _get(porta, host=f"127.0.0.1:{porta}", method="POST")
        assert status == 405 and headers.get("Allow") == "GET"
        assert _get(porta, host=f"127.0.0.1:{porta}", method="DELETE")[0] == 405
        assert _get(porta, "/usage?x=1", host=f"127.0.0.1:{porta}")[0] == 200
    finally:
        a.settings.server_enabled = False
        server_locale.applica(a)
    assert server_locale.porta_attiva() is None


def test_server_cambio_porta_e_porta_occupata(tmp_path, monkeypatch):
    p1, p2 = _porta_libera(), _porta_libera()
    a = _app_server(tmp_path, monkeypatch, p1)
    tray = a.tray
    try:
        server_locale.applica(a)
        assert server_locale.porta_attiva() == p1
        a.settings.server_port = p2
        server_locale.applica(a)              # riavvio sulla porta nuova
        assert server_locale.porta_attiva() == p2
        assert _get(p2, "/health", host=f"127.0.0.1:{p2}")[0] == 200
        server_locale.ferma()
        with socket.socket() as occupata:
            occupata.bind(("127.0.0.1", 0))
            occupata.listen(1)
            p3 = occupata.getsockname()[1]
            a.settings.server_port = p3
            server_locale.applica(a)
            assert server_locale.porta_attiva() is None
            assert any(f"porta {p3} è occupata" in t for t, _ in tray.notes)
    finally:
        server_locale.ferma()


def test_server_spento_di_default(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    s = Settings()
    assert s.server_enabled is False and s.server_port == 8787
    storage.save_settings(Settings(server_enabled=True, server_port=9000))
    assert (storage.load_settings().server_enabled, storage.load_settings().server_port) == (True, 9000)
    (tmp_path / "UsageAI" / "config.json").write_text('{"server_port": 80}', encoding="utf-8")
    assert storage.load_settings().server_port == 8787


# ---------- mod. 59: pricing.json e prezzi personali ----------

import math as _math   # noqa: E402
from pathlib import Path   # noqa: E402

from usageai import costi, prezzi   # noqa: E402

REPO = Path(__file__).resolve().parents[2]


@pytest.fixture
def prezzi_puliti(tmp_path):
    vuota = tmp_path / "vuota"
    vuota.mkdir()
    prezzi.carica_locali(vuota)
    prezzi._tentativi.clear()
    yield
    prezzi.carica_locali(vuota)
    prezzi._tentativi.clear()


def _pj(prezzi_dict, agg="01/12/2026"):
    return {"aggiornato": agg, "fonte": "prova", "prezzi": prezzi_dict}


def test_valida():
    ok = prezzi.valida(_pj({"Claude-X-1": [1, 0.1, 1.25, 5], "gpt-y": [0, 0, 0, 0]}))
    assert ok == {"aggiornato": "01/12/2026", "prezzi": {"claude-x-1": (1.0, 0.1, 1.25, 5.0),
                                                          "gpt-y": (0.0, 0.0, 0.0, 0.0)}}
    for male in (
        _pj({"m": [_math.nan, 0, 0, 0]}), _pj({"m": [_math.inf, 0, 0, 0]}), _pj({"m": [-1, 0, 0, 0]}),
        _pj({"m": [10000.5, 0, 0, 0]}), _pj({"m": [1, 2, 3]}), _pj({"m": [1, 2, 3, 4, 5]}),
        _pj({"m": [True, 0, 0, 0]}), _pj({"m": ["1", 0, 0, 0]}), _pj({"m": {"a": 1}}),
        {1: [1, 1, 1, 1]}, _pj({"": [1, 1, 1, 1]}), _pj({f"m{i}": [1, 1, 1, 1] for i in range(501)}),
        _pj([]), {"aggiornato": "x"}, [], None, "testo",
    ):
        assert prezzi.valida(male) is None, male
    assert prezzi.valida({"prezzi": {1: [1, 1, 1, 1]}}) is None   # chiave non stringa
    assert prezzi.valida(_pj({f"m{i}": [1, 1, 1, 1] for i in range(500)})) is not None
    assert prezzi.valida(_pj({"m": [10000, 0, 0, 0]})) is not None


class _Risposta:
    def __init__(self, corpo: bytes, url: str = prezzi.URL_PREZZI):
        self.corpo, self.url = corpo, url

    def geturl(self):
        return self.url

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def read(self, n=-1):
        return self.corpo if n < 0 else self.corpo[:n]


def _finto(corpi):
    chiamate = []

    def urlopen(req, timeout=None):
        chiamate.append((req.full_url, timeout))
        c = corpi.pop(0)
        if isinstance(c, Exception):
            raise c
        return _Risposta(c)
    return urlopen, chiamate


def test_aggiorna_ogni_6_ore_e_file_non_valido(tmp_path, prezzi_puliti):
    t0 = datetime(2026, 12, 1, 8, 0, tzinfo=timezone.utc)
    buono = json.dumps(_pj({"claude-opus-5-5": [9, 0.9, 9, 90]})).encode()
    urlopen, chiamate = _finto([buono, b"{non json", json.dumps(_pj({"m": [-1, 0, 0, 0]})).encode(),
                                b"x" * (256 * 1024 + 1), OSError("rete")])
    assert prezzi.aggiorna(tmp_path, urlopen, t0) is True
    assert chiamate == [(prezzi.URL_PREZZI, 10)] and prezzi.URL_PREZZI.startswith("https://")
    salvato = json.loads((tmp_path / "prezzi.json").read_text(encoding="utf-8"))
    assert salvato["prezzi"]["claude-opus-5-5"] == [9, 0.9, 9, 90]
    assert prezzi.prezzo("claude-opus-5-5-20261201") == (9, 0.9, 9, 90)
    assert prezzi.aggiorna(tmp_path, urlopen, t0 + timedelta(hours=1)) is False   # dopo 1 h non scarica
    assert len(chiamate) == 1
    prezzi._tentativi.clear()   # anche dopo un riavvio vale la data della copia locale
    assert prezzi.aggiorna(tmp_path, urlopen, t0 + timedelta(hours=5)) is False
    assert len(chiamate) == 1
    for ore in (6, 12, 18, 24):   # JSON rotto, prezzo negativo, oltre 256 KB, rete: il file vecchio resta
        assert prezzi.aggiorna(tmp_path, urlopen, t0 + timedelta(hours=ore)) is False
        assert json.loads((tmp_path / "prezzi.json").read_text(encoding="utf-8"))["prezzi"] == salvato["prezzi"]
    assert len(chiamate) == 5
    assert prezzi.prezzo("claude-opus-5-5") == (9, 0.9, 9, 90)


def test_priorita_e_origine(tmp_path, prezzi_puliti):
    assert prezzi.origine() == f"predefiniti del {prezzi.AGGIORNATO}"
    assert prezzi.prezzo("claude-opus-5-5") == prezzi.PREZZI["claude-opus-5-5"]
    (tmp_path / "prezzi.json").write_text(json.dumps(_pj({"claude-opus-5-5": [7, 0.7, 7, 70],
                                                         "claude-nuovo-6": [1, 1, 1, 1]}, "30/11/2026")),
                                          encoding="utf-8")
    prezzi.carica_locali(tmp_path)
    assert prezzi.origine() == "dalla repo, aggiornati al 30/11/2026"
    assert prezzi.prezzo("claude-opus-5-5") == (7, 0.7, 7, 70)                  # remoti > predefiniti
    assert prezzi.prezzo("claude-nuovo-6") == (1, 1, 1, 1)
    assert prezzi.prezzo("gpt-5") == prezzi.PREZZI["gpt-5"]                     # il resto resta
    path = prezzi.crea_personali(tmp_path)
    modello = json.loads(path.read_text(encoding="utf-8"))
    assert "_nota" in modello and modello["prezzi"] == {}
    prezzi.carica_locali(tmp_path)
    assert prezzi.prezzo("claude-opus-5-5") == (7, 0.7, 7, 70)                  # l'esempio non vale come prezzo
    assert prezzi.origine() == "dalla repo, aggiornati al 30/11/2026"
    modello["prezzi"] = {"claude-opus-5-5": [1, 0.1, 1, 10], "anthropic/claude-mio-1-20260101": [2, 2, 2, 2]}
    path.write_text(json.dumps(modello), encoding="utf-8")
    prezzi.carica_locali(tmp_path)
    assert prezzi.prezzo("claude-opus-5-5") == (1, 0.1, 1, 10)                  # personali > remoti
    assert prezzi.prezzo("claude-mio-1") == (2, 2, 2, 2)
    assert prezzi.origine() == "dalla repo, aggiornati al 30/11/2026 (+ 2 personali)"
    modello["prezzi"] = {"claude-opus-5-5": [1, 0.1, 1, 10]}
    path.write_text(json.dumps(modello), encoding="utf-8")
    prezzi.carica_locali(tmp_path)
    assert prezzi.origine().endswith("(+ 1 personale)")
    path.write_text('{"prezzi": {"x": [1, 2]}}', encoding="utf-8")              # non valido: ignorato
    prezzi.carica_locali(tmp_path)
    assert prezzi.prezzo("claude-opus-5-5") == (7, 0.7, 7, 70)
    crea_di_nuovo = prezzi.crea_personali(tmp_path)                            # il file esistente non si tocca
    assert crea_di_nuovo.read_text(encoding="utf-8") == '{"prezzi": {"x": [1, 2]}}'


def test_pricing_json_della_repo_uguale_a_prezzi(prezzi_puliti):
    data = json.loads((REPO / "pricing.json").read_text(encoding="utf-8"))
    v = prezzi.valida(data)
    assert v is not None and v["aggiornato"] == prezzi.AGGIORNATO
    assert v["prezzi"] == {k: tuple(float(x) for x in p) for k, p in prezzi.PREZZI.items()}
    assert len((REPO / "pricing.json").read_bytes()) <= prezzi.BYTE_MAX


def test_costi_loop_carica_i_prezzi_e_scarica_solo_con_l_app_vera(tmp_path, prezzi_puliti):
    from types import SimpleNamespace
    (tmp_path / "prezzi_personali.json").write_text(json.dumps({"prezzi": {"claude-opus-5-5": [3, 3, 3, 3]}}),
                                                    encoding="utf-8")
    scaricati = []
    app = SimpleNamespace(settings=Settings(), refresh_tray=lambda: None, aggiorna_prezzi=lambda: scaricati.append(1),
                          _stop=SimpleNamespace(is_set=lambda: False))
    costi.loop(app, wait=lambda s: True, folder=tmp_path, cartelle=([], []))
    assert scaricati == [1] and prezzi.prezzo("claude-opus-5-5") == (3, 3, 3, 3)
    del app.aggiorna_prezzi                     # i test e le app finte non scaricano mai
    costi.loop(app, wait=lambda s: True, folder=tmp_path, cartelle=([], []))
    assert scaricati == [1]


# ---------- mod. 48: riquadro sempre in primo piano ----------

from usageai import riquadro   # noqa: E402
from usageai.critical import critical_first   # noqa: E402


def _w(pid, label, util, resets_in, hours):
    return Window(pid, f"{pid}:{label}", label, util, NOW + resets_in, timedelta(hours=hours))


def test_righe_le_tre_piu_critiche():
    ws = [
        _w("claude", "Sessione 5 ore", 82.0, timedelta(hours=1, minutes=5), 5),
        _w("codex", "Settimana", 63.0, timedelta(days=3, hours=21), 168),   # ven 4/12 09:00 UTC
        _w("gemini", "Settimana", 10.0, timedelta(days=5), 168),
        _w("cursor", "Mese", 100.0, timedelta(days=12), 720),               # esaurita: prima
        _w("copilot", "Finestra 3 ore", 30.0, timedelta(minutes=42), 3),
        Window("deepseek", "deepseek:balance", "Saldo", 0.0, None, None, note="4,20 $", amount=4.2),
    ]
    attese = [riquadro.riga(w, NOW, timezone.utc) for w in critical_first(ws, NOW)[:3]]
    out = riquadro.righe(ws, NOW, tz=timezone.utc)
    assert out == attese and len(out) == 3
    assert out[0] == "Cursor mese · 100% · 12/12"
    assert "Claude 5 h · 82% · 1 h 05" in out
    assert "ChatGPT/Codex sett. · 63% · ven 09:00" in out
    assert not any("DeepSeek" in r for r in out)
    assert riquadro.righe(ws, NOW, n=5, tz=timezone.utc)[3:] == [riquadro.riga(w, NOW, timezone.utc)
                                                                 for w in critical_first(ws, NOW)[3:5]]


def test_righe_senza_dati_e_testi():
    assert riquadro.righe([], NOW) == ["UsageAI · nessun dato"]
    info = Window("deepseek", "deepseek:balance", "Saldo", 0.0, None, None, note="4,20 $")
    assert riquadro.righe([info], NOW) == ["UsageAI · nessun dato"]
    assert riquadro.quando(None, NOW) is None
    assert riquadro.quando(NOW - timedelta(seconds=1), NOW) == "reset in corso"
    assert riquadro.quando(NOW + timedelta(minutes=42, seconds=30), NOW) == "42 min"
    assert riquadro.quando(NOW + timedelta(hours=23, minutes=59), NOW) == "23 h 59"
    assert riquadro.quando(NOW + timedelta(days=7), NOW, timezone.utc) == "07/12"
    assert riquadro.etichetta_breve("Finestra 3 ore") == "3 h"
    assert riquadro.etichetta_breve("Finestra 2 giorni") == "2 g"
    assert riquadro.etichetta_breve("Uso incluso nel mese di Cursor") == "Uso incluso nel m…"
    senza_reset = Window("grok", "grok:x", "Settimana", 40.0, None, timedelta(days=7))
    assert riquadro.riga(senza_reset, NOW) == "Grok sett. · 40%"


def test_limita_allo_schermo():
    assert riquadro.limita(100, 50, 200, 80, 1920, 1080) == (100, 50)
    assert riquadro.limita(-30, -5, 200, 80, 1920, 1080) == (0, 0)
    assert riquadro.limita(5000, 5000, 200, 80, 1920, 1080) == (1720, 1000)
    assert riquadro.limita(10, 10, 3000, 80, 1920, 1080) == (0, 10)


def test_riquadro_impostazioni_e_menu(tmp_path, monkeypatch):
    a = _app(tmp_path, monkeypatch)
    assert a.settings.hud_enabled is False                 # spento di default
    avviati, fermati = [], []
    monkeypatch.setattr(riquadro, "avvia", lambda app: avviati.append(app))
    monkeypatch.setattr(riquadro, "ferma", lambda: fermati.append(1))
    a.toggle_riquadro()
    assert a.settings.hud_enabled is True and avviati == [a] and storage.load_settings().hud_enabled is True
    a.toggle_riquadro()
    assert a.settings.hud_enabled is False and fermati == [1]
    storage.save_settings(Settings(hud_enabled=True, hud_x=-40, hud_y=300))
    s = storage.load_settings()
    assert (s.hud_enabled, s.hud_x, s.hud_y) == (True, -40, 300)
    (tmp_path / "UsageAI" / "config.json").write_text('{"hud_x": true, "hud_y": "3"}', encoding="utf-8")
    assert (storage.load_settings().hud_x, storage.load_settings().hud_y) == (None, None)


def test_riquadro_si_apre_e_si_chiude(tmp_path, monkeypatch):
    pytest.importorskip("tkinter")
    import gc
    # Le variabili tkinter lasciate dai test delle Impostazioni (create nel thread principale) vanno raccolte qui:
    # raccolte dal thread del riquadro aspetterebbero 1 secondo l'una il mainloop del thread principale.
    gc.collect()
    a = _app(tmp_path, monkeypatch, [_Servizio("claude", "Claude")])
    a.windows["claude"] = [_w("claude", "Sessione 5 ore", 82.0, timedelta(hours=1), 5)]
    a.settings.hud_enabled = True
    errori = []
    monkeypatch.setattr(riquadro.log, "exception", lambda *x, **k: errori.append(x))
    riquadro.avvia(a, _autoclose_ms=400)
    t = riquadro._stato["thread"]
    t.join(10)
    assert not t.is_alive()
    if errori:   # nessun display (Linux senza X): il riquadro si spegne da solo con una riga nel registro
        assert a.settings.hud_enabled is False
        pytest.skip("nessun display")
    assert a.settings.hud_enabled is True
