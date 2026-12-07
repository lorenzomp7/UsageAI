"""Settima tornata, modifica 66 «Ritocchi dopo la sesta tornata»: punti 4 (Copilot, D46) e 7 (coda del silenzio, D49)."""
from __future__ import annotations

from pathlib import Path

from usageai.core import Settings

from test_app import FakeProvider
from test_conti_revisione import _app, _save
from test_revisione6_servizi import _copilot

README = Path(__file__).resolve().parents[2] / "README.md"


def _ov(a):
    """Chiavi degli avvisi «oltre i crediti» di un controllo."""
    return [k for k in (x.key for x in a.check_once()) if k.endswith(":overage")]


def _notif(a):
    return a.caches.get("saldi", {}).get("copilot_overage_notified")


# --- Punto 4 (M4, D46): credenziale di Copilot cambiata, anche incollata uguale, = account nuovo -------------------------

def test_reincollare_lo_stesso_token_copilot_avvisa_una_volta_di_nuovo(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [])
    assert _ov(a) == ["copilot:overage"]
    assert _ov(a) == []
    # Lo stesso token incollato di nuovo nelle Impostazioni: l'app non sa da quale account viene.
    _save(a, monkeypatch, Settings(), {"copilot": "t"})
    assert _notif(a) == []
    assert _ov(a) == ["copilot:overage"]   # un avviso in più
    assert _ov(a) == []   # una sola volta
    assert _notif(a) == ["copilot"]


def test_readme_copilot_credenziale_cambiata_conta_come_account_nuovo():
    riga = next(r for r in README.read_text(encoding="utf-8").splitlines() if "**Copilot oltre i compresi**" in r)
    assert riga.endswith(
        "Cambiare la credenziale di Copilot (incollare un token, anche lo stesso, o rifare «Accedi con GitHub») o "
        "spegnere e riaccendere Copilot conta come un account nuovo: se è già oltre i compresi l'avviso arriva "
        "un'altra volta, una sola. L'app non sa da quale account viene un token, e un avviso in più è meglio di uno "
        "perso.")


# --- Punto 7 (D49): silenzio.json bloccato all'avvio non vale più come coda vuota ----------------------------------------

LAVORO_CLAUDE = {"service": "claude", "n": 2, "name": "Lavoro"}
ACC = "claude:@2:Sessione 5 ore"
PRINC = "claude:Sessione 5 ore"


def _voce(key, title, at):
    return {"key": key, "title": title, "text": "", "at": at, "window": None, "resets_at": None, "expires_at": None}


def _titoli(coda):
    return [e["title"] for e in coda]


def _blocca(monkeypatch, volte=None, errore=None):
    """read_text di silenzio.json come con un antivirus o OneDrive che lo tengono aperto: PermissionError per le prime
    `volte` letture (None = finché stato["bloccato"]); con `errore` un altro errore di sistema."""
    import pathlib

    from usageai import quiet
    vera = pathlib.Path.read_text
    stato = {"letture": 0, "bloccato": True}

    def lettura(self, *a, **k):
        if self.name != quiet.QUEUE_FILE or not stato["bloccato"]:
            return vera(self, *a, **k)
        stato["letture"] += 1
        if volte is None or stato["letture"] <= volte:
            raise errore if errore is not None else PermissionError(13, "Access is denied")
        return vera(self, *a, **k)
    monkeypatch.setattr(pathlib.Path, "read_text", lettura)
    return stato


def _pause(monkeypatch):
    from usageai import quiet
    pause = []
    monkeypatch.setattr(quiet.time, "sleep", pause.append)
    return pause


def _silenzio(a, now):
    """Ore di silenzio che comprendono adesso, in qualunque fuso giri il test."""
    h = now.astimezone().hour
    a.settings.quiet_enabled, a.settings.quiet_start, a.settings.quiet_end = True, h, (h + 2) % 24


def test_load_queue_ritenta_se_il_file_e_bloccato(tmp_path, monkeypatch):
    from usageai import quiet
    quiet.save_queue(tmp_path, [_voce("k", "t", 1.0)])
    pause = _pause(monkeypatch)
    stato = _blocca(monkeypatch, volte=3)
    assert [e["key"] for e in quiet.load_queue(tmp_path)] == ["k"]
    assert stato["letture"] == 4
    assert pause == [0.05] * 3


def test_load_queue_bloccato_sempre_coda_non_letta(tmp_path, monkeypatch):
    import pytest

    from usageai import quiet
    quiet.save_queue(tmp_path, [_voce("k", "t", 1.0)])
    pause = _pause(monkeypatch)
    stato = _blocca(monkeypatch)
    with pytest.raises(quiet.CodaNonLetta) as e:
        quiet.load_queue(tmp_path)
    assert isinstance(e.value, OSError) and isinstance(e.value.__cause__, PermissionError)
    assert stato["letture"] == 5 and pause == [0.05] * 4   # 5 tentativi, 4 pause da 50 ms
    stato["bloccato"] = False
    # Come prima: file rovinato o mancante = coda vuota.
    f = tmp_path / quiet.QUEUE_FILE
    f.write_text("{rotto", encoding="utf-8")
    assert quiet.load_queue(tmp_path) == []
    f.write_bytes(b"\xff\xfe\x00 non utf-8")
    assert quiet.load_queue(tmp_path) == []
    f.unlink()
    assert quiet.load_queue(tmp_path) == []


def test_load_queue_altro_errore_di_sistema_non_e_vuota(tmp_path, monkeypatch):
    import pytest

    from usageai import quiet
    quiet.save_queue(tmp_path, [_voce("k", "t", 1.0)])
    pause = _pause(monkeypatch)
    stato = _blocca(monkeypatch, errore=OSError(5, "Input/output error"))
    with pytest.raises(quiet.CodaNonLetta):
        quiet.load_queue(tmp_path)
    assert stato["letture"] == 1 and pause == []   # subito, senza ritentare


def test_unisci_coda_vince_la_memoria():
    from usageai import quiet
    dal_file = [_voce("a", "file a", 1.0), _voce("b", "file b", 2.0)]
    in_memoria = [_voce("b", "memoria b", 3.0), _voce("c", "memoria c", 4.0)]
    assert _titoli(quiet.unisci_coda(dal_file, in_memoria)) == ["file a", "memoria b", "memoria c"]
    assert quiet.unisci_coda([], in_memoria) == in_memoria
    assert quiet.unisci_coda(dal_file, []) == dal_file


def test_avvio_con_coda_bloccata_non_perde_gli_avvisi_in_attesa(tmp_path, monkeypatch):
    from datetime import datetime, timezone

    from usageai import quiet, storage
    from usageai.core import Alert
    a = _app(tmp_path, monkeypatch, [], {}, [])
    now = datetime.now(timezone.utc)
    quiet.save_queue(storage.data_dir(), [_voce("codex:Settimana:pace", "In attesa da ieri sera", now.timestamp() - 3600)])
    _pause(monkeypatch)
    stato = _blocca(monkeypatch)   # all'avvio silenzio.json è aperto da un altro programma
    _silenzio(a, now)
    a.deliver([Alert("claude:Sessione 5 ore:pace", "Nuovo", "")], now)
    assert _titoli(a._quiet_queue) == ["Nuovo"]
    stato["bloccato"] = False
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["In attesa da ieri sera"]   # mai sovrascritto
    # Controllo dopo, file di nuovo leggibile: le due code si uniscono e si salvano.
    a.deliver([], now)
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["In attesa da ieri sera", "Nuovo"]
    # Fine del silenzio: un solo riassunto con tutti e due.
    a.settings.quiet_enabled = False
    note = []
    monkeypatch.setattr(a, "notify", lambda t, x: note.append((t, x)) or True)
    a.deliver([], now)
    assert note == [("UsageAI: 2 avvisi durante le ore di silenzio", "In attesa da ieri sera\nNuovo")]
    assert quiet.load_queue(storage.data_dir()) == []


def test_forget_account_con_coda_non_letta_non_cancella_il_principale(tmp_path, monkeypatch):
    from datetime import datetime, timezone

    from usageai import quiet, storage
    from usageai.core import Alert
    a = _app(tmp_path, monkeypatch, [], {}, [LAVORO_CLAUDE])
    now = datetime.now(timezone.utc)
    t = now.timestamp() - 3600
    quiet.save_queue(storage.data_dir(), [_voce(ACC + ":pace", "Lavoro, da ieri", t), _voce(PRINC + ":pace", "Principale, da ieri", t)])
    _pause(monkeypatch)
    stato = _blocca(monkeypatch)
    _silenzio(a, now)
    a.deliver([Alert(ACC + ":80", "Lavoro, nuovo", "")], now)
    a.forget_account("claude:@2")   # in memoria c'era solo l'avviso dell'account: la coda cambia
    assert a._quiet_queue == []
    stato["bloccato"] = False
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Lavoro, da ieri", "Principale, da ieri"]   # intatto


def test_account_tolto_con_coda_non_letta_esce_alla_rilettura(tmp_path, monkeypatch):
    """Scelta in più rispetto al piano: le voci dell'account tolto mentre silenzio.json non si leggeva non tornano
    con la prima lettura riuscita (un numero riusato non eredita gli avvisi in coda)."""
    from datetime import datetime, timezone

    from usageai import quiet, storage
    a = _app(tmp_path, monkeypatch, [], {}, [LAVORO_CLAUDE])
    now = datetime.now(timezone.utc)
    t = now.timestamp() - 3600
    quiet.save_queue(storage.data_dir(), [_voce(ACC + ":pace", "Lavoro, da ieri", t), _voce(PRINC + ":pace", "Principale, da ieri", t)])
    _pause(monkeypatch)
    stato = _blocca(monkeypatch)
    a.forget_account("claude:@2")
    stato["bloccato"] = False
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Lavoro, da ieri", "Principale, da ieri"]
    _silenzio(a, now)
    a.deliver([], now)
    assert _titoli(a._quiet_queue) == ["Principale, da ieri"]
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Principale, da ieri"]


# --- Revisione della rev. 7, P3: salvataggio fallito dopo la rilettura, si riprova al controllo dopo ------------------

def test_salvataggio_fallito_dopo_la_rilettura_si_riprova_al_controllo_dopo(tmp_path, monkeypatch):
    import os
    from datetime import datetime, timezone

    from usageai import app as app_mod, quiet, storage
    a = _app(tmp_path, monkeypatch, [], {}, [LAVORO_CLAUDE])
    now = datetime.now(timezone.utc)
    t = now.timestamp() - 3600
    quiet.save_queue(storage.data_dir(), [_voce(ACC + ":pace", "Lavoro vecchio", t), _voce(PRINC + ":pace", "Principale", t)])
    _pause(monkeypatch)
    stato = _blocca(monkeypatch)
    a.forget_account("claude:@2")   # file bloccato: le voci dell'account si tolgono alla prima lettura riuscita
    stato["bloccato"] = False
    vero = os.replace
    monkeypatch.setattr(quiet.os, "replace", lambda s, d: (_ for _ in ()).throw(PermissionError(13, "x")))
    _silenzio(a, now)
    a.deliver([], now)   # riletto e ripulito in memoria, ma il salvataggio fallisce
    assert _titoli(a._quiet_queue) == ["Principale"]
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Lavoro vecchio", "Principale"]
    monkeypatch.setattr(quiet.os, "replace", vero)
    a.deliver([], now)   # controllo dopo, la coda non cambia: si salva lo stesso
    assert _titoli(quiet.load_queue(storage.data_dir())) == ["Principale"]
    # Riavvio: l'account tolto non torna.
    b = app_mod.UsageApp(http=object(), tray=a.tray)
    b.settings = a.settings
    b.deliver([], now)
    assert _titoli(b._quiet_queue) == ["Principale"]
