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
