"""Sesta revisione, Windows core (B4): ogni test qui fallisce senza la sua correzione (rev. 6, W1…W11, Q)."""
from __future__ import annotations

import ast
import inspect
import os
import subprocess
import sys
import textwrap
from pathlib import Path

import pytest

USAGEAI = Path(__file__).resolve().parent.parent / "usageai"
WINDOWS = USAGEAI.parent


# ---------- 1. Tk: master su ogni variabile e NoDefaultRoot (W1, D3) ----------

TK_VARIABILI = {"StringVar", "BooleanVar", "IntVar", "DoubleVar", "Variable", "PhotoImage"}


def _variabili_senza_master() -> list[str]:
    trovate = []
    for path in sorted(USAGEAI.rglob("*.py")):
        albero = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
        for nodo in ast.walk(albero):
            if not isinstance(nodo, ast.Call):
                continue
            f = nodo.func
            nome = f.attr if isinstance(f, ast.Attribute) else f.id if isinstance(f, ast.Name) else None
            if nome not in TK_VARIABILI:
                continue
            if nodo.args or any(k.arg == "master" for k in nodo.keywords):
                continue
            trovate.append(f"{path.relative_to(WINDOWS)}:{nodo.lineno}")
    return trovate


def test_nessuna_variabile_tk_senza_master():
    """Una variabile senza master finisce nell'interprete di un'altra finestra (altro thread): valori persi e
    «Tcl_AsyncDelete» alla chiusura. Con NoDefaultRoot sarebbe un errore all'apertura."""
    assert _variabili_senza_master() == []


def test_run_spegne_la_radice_predefinita_prima_di_creare_l_app():
    from usageai import app
    src = inspect.getsource(app.run)
    assert "NoDefaultRoot()" in src
    assert src.index("NoDefaultRoot()") < src.index("UsageApp()")


def test_impostazioni_si_aprono_e_salvano_senza_radice_predefinita(tmp_path):
    """Come in run(): NoDefaultRoot, Storico aperto in un altro thread, poi Impostazioni con un account in più.
    La finestra si apre, «Salva» legge riserva, account e credenziale dell'account aggiunto."""
    pytest.importorskip("tkinter")
    script = textwrap.dedent("""
        import gc, sys, threading, time, tkinter as tk
        from datetime import datetime, timezone
        tkinter = tk
        tk.NoDefaultRoot()
        from usageai import settings_ui
        from usageai.storico_ui import open_storico
        from usageai.core import Settings
        from usageai.providers import PROVIDERS
        try:
            prova = tk.Tk(); prova.destroy()
        except tk.TclError as e:
            print("NODISPLAY", e); sys.exit(0)
        pronto = threading.Event()
        def storico():
            open_storico([], [], datetime.now(timezone.utc), _autoclose_ms=2500)
            gc.collect()
        ts = threading.Thread(target=storico); ts.start(); time.sleep(0.5)
        trovati = {}
        vero_bottone = settings_ui.ttk.Button
        def spia(*a, **k):
            if k.get("text") == "Salva":
                trovati["salva"] = k["command"]
            return vero_bottone(*a, **k)
        settings_ui.ttk.Button = spia
        vero_tk = tk.Tk
        class TkCheSalva(vero_tk):
            def mainloop(self, n=0):
                def fai():
                    def giro(w):
                        for c in w.winfo_children():
                            if c.winfo_class() == "TCombobox" and "Nessuna" in c.cget("values"):
                                c.set("20%")
                            giro(c)
                    giro(self)
                    trovati["salva"]()
                self.after(300, fai)
                super().mainloop(n)
        settings_ui.tk.Tk = TkCheSalva
        settings_ui.messagebox.showerror = lambda *a, **k: print("ERRORE", a)
        salvate = []
        inizio = Settings(reserve_pct=0, accounts=[{"service": "claude", "n": 2, "name": "Lavoro"}])
        settings_ui.open_settings(inizio, PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=lambda s, c, a: salvate.append((s, c)), _autoclose_ms=4000)
        trovati.clear(); gc.collect()
        ts.join(10)
        s, c = salvate[0]
        print("RISERVA", s.reserve_pct, "ACCOUNT", [a["name"] for a in s.accounts])
    """)
    env = dict(os.environ, PYTHONPATH=str(WINDOWS), APPDATA=str(tmp_path))
    r = subprocess.run([sys.executable, "-c", script], cwd=str(WINDOWS), env=env, capture_output=True,
                       text=True, timeout=60)
    if "NODISPLAY" in r.stdout:
        pytest.skip("nessun display")
    assert r.returncode == 0, r.stderr[-2000:]
    assert "ERRORE" not in r.stdout
    assert "RISERVA 20 ACCOUNT ['Lavoro']" in r.stdout


# ---------- aiuti comuni ----------

from datetime import datetime, timedelta, timezone   # noqa: E402

from usageai import app as app_mod   # noqa: E402
from usageai import storage   # noqa: E402
from usageai.core import Settings, Window   # noqa: E402
from usageai.providers import Provider   # noqa: E402


class TrayFinto:
    def __init__(self):
        self.notes, self.icon, self._title = [], None, ""

    def notify(self, text, title):
        self.notes.append((title, text))

    def update_menu(self):
        pass

    @property
    def title(self):
        return self._title

    @title.setter
    def title(self, v):
        self._title = v


class ServizioFinto(Provider):
    def __init__(self, pid, name, result=None, auto=None, auto_exc=None):
        self.id, self.name, self.result, self.auto, self.auto_exc = pid, name, result, auto, auto_exc

    def auto_credential(self):
        if self.auto_exc:
            raise self.auto_exc
        return self.auto

    def fetch(self, credential, http, cache):
        return self.result


def finestra(pid, label, util, hours=5):
    now = datetime.now(timezone.utc)
    length = timedelta(hours=hours)
    return Window(pid, f"{pid}:{label}", label, util, now + length / 2, length)


def app_finta(tmp_path, monkeypatch, providers, creds):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: creds.get(pid))
    tray = TrayFinto()
    a = app_mod.UsageApp(providers=providers, http=object(), tray=tray)
    a.settings = Settings(thresholds_short=[90])
    return a, tray


# ---------- 2. Stato salvato e consegna; scritture sicure (W2, W5, D4) ----------

def test_avvisi_partono_anche_se_lo_stato_non_si_salva(tmp_path, monkeypatch):
    a, tray = app_finta(tmp_path, monkeypatch, [ServizioFinto("claude", "Claude", [finestra("claude", "Sessione 5 ore", 95)])],
                        {"claude": "k"})

    def save_rotto(*_a, **_k):
        raise PermissionError("antivirus")
    monkeypatch.setattr(storage, "save_state", save_rotto)
    alerts = a.check_once()   # non lancia
    assert alerts
    assert any("Sessione 5 ore: 95%" in t for t, _ in tray.notes)


def test_avvisi_di_consumo_partono_anche_se_saldi_o_piu_lanciano(tmp_path, monkeypatch):
    from usageai import piu, saldi
    a, tray = app_finta(tmp_path, monkeypatch, [ServizioFinto("claude", "Claude", [finestra("claude", "Sessione 5 ore", 95)])],
                        {"claude": "k"})

    def rotto(*_a, **_k):
        raise RuntimeError("bug")
    monkeypatch.setattr(saldi, "avvisi", rotto)
    monkeypatch.setattr(piu, "avvisi", rotto)
    a.check_once()
    assert any("Sessione 5 ore: 95%" in t for t, _ in tray.notes)


def test_dimentica_servizio_e_account_non_lanciano_se_lo_stato_non_si_salva(tmp_path, monkeypatch):
    a, _ = app_finta(tmp_path, monkeypatch, [], {})

    def save_rotto(*_a, **_k):
        raise PermissionError("antivirus")
    monkeypatch.setattr(storage, "save_state", save_rotto)
    a.forget_provider("claude")
    a.forget_account("claude:@2")


def test_scritture_da_tre_thread_su_config_json(tmp_path, monkeypatch):
    import json
    import threading
    monkeypatch.setenv("APPDATA", str(tmp_path))
    errori = []

    def scrivi(n):
        for i in range(50):
            try:
                storage.save_settings(Settings(interval_min=1 + (n * 50 + i) % 60))
            except Exception as e:   # noqa: BLE001
                errori.append(e)
    ts = [threading.Thread(target=scrivi, args=(n,)) for n in range(3)]
    for t in ts:
        t.start()
    for t in ts:
        t.join(30)
    assert errori == []
    json.loads((storage.data_dir() / "config.json").read_text(encoding="utf-8"))
    assert not list(storage.data_dir().glob("*.tmp"))


def test_replace_ritentato_su_permission_error(tmp_path, monkeypatch):
    monkeypatch.setattr(storage.time, "sleep", lambda s: None)
    vero = os.replace
    volte = {"n": 0}

    def replace_due_errori(a, b):
        volte["n"] += 1
        if volte["n"] <= 2:
            raise PermissionError("file aperto dall'antivirus")
        return vero(a, b)
    monkeypatch.setattr(storage.os, "replace", replace_due_errori)
    path = tmp_path / "config.json"
    storage._write_json(path, {"a": 1})
    assert path.read_text(encoding="utf-8").strip().startswith("{")
    assert volte["n"] == 3

    def replace_sempre(a, b):
        raise PermissionError("bloccato")
    monkeypatch.setattr(storage.os, "replace", replace_sempre)
    with pytest.raises(PermissionError):
        storage._write_json(tmp_path / "state.json", {"b": 2})
    assert not list(tmp_path.glob("*.tmp"))


# ---------- 3. Suggerimento dell'icona e ciclo protetto (W3, D5) ----------

def test_suggerimento_dell_icona_entro_127_unita_utf16(tmp_path, monkeypatch):
    servizi = [ServizioFinto(f"s{i}", f"Servizio {i} · Lavoro 🚀🚀🚀", [finestra(f"s{i}", "Sessione", 40)])
               for i in range(6)]
    a, _ = app_finta(tmp_path, monkeypatch, servizi, {f"s{i}": "k" for i in range(6)})
    a.check_once()
    t = a.tooltip()
    assert app_mod._utf16_len(t) <= 127
    assert t.endswith("…")
    a.windows.clear()
    a.general_error = "🚀" * 100
    assert app_mod._utf16_len(a.tooltip()) <= 127


def test_ciclo_dei_controlli_sopravvive_a_icona_e_attesa_rotte(tmp_path, monkeypatch):
    a, _ = app_finta(tmp_path, monkeypatch, [], {})

    class TrayRotto(TrayFinto):
        @property
        def title(self):
            return ""

        @title.setter
        def title(self, v):
            raise ValueError("string too long")
    a.tray = TrayRotto()
    controlli = []
    monkeypatch.setattr(a, "check_once", lambda: controlli.append(1))
    monkeypatch.setattr(a, "check_status", lambda: None)
    attese = []

    def next_wait_rotto():
        if len(attese) == 0:
            raise RuntimeError("bug")
        return 1.0
    monkeypatch.setattr(a, "next_wait", next_wait_rotto)

    class Sveglia:
        def wait(self, s):
            attese.append(s)
            if len(attese) >= 2:
                a._stop.set()

        def clear(self):
            pass

        def set(self):
            pass
    a._wake = Sveglia()
    a.loop()
    assert len(controlli) == 2
    assert attese[0] == 300.0


# ---------- 4. Impostazioni e active_providers (W4, W6, D6) ----------

def test_active_providers_salta_un_auto_credential_che_lancia(tmp_path, monkeypatch):
    servizi = [ServizioFinto("codex", "Codex", auto_exc=OSError("auth.json illeggibile")),
               ServizioFinto("claude", "Claude", auto="k")]
    a, _ = app_finta(tmp_path, monkeypatch, servizi, {})
    assert [p.id for p, _ in a.active_providers()] == ["claude"]


def _settings_ui_finto(monkeypatch, open_settings):
    """settings_ui finto (anche dove tkinter manca): _settings_thread lo importa al momento."""
    import types
    finto = types.ModuleType("usageai.settings_ui")
    finto.open_settings = open_settings
    monkeypatch.setitem(sys.modules, "usageai.settings_ui", finto)


def test_impostazioni_che_non_si_aprono_danno_un_fumetto(tmp_path, monkeypatch):
    servizi = [ServizioFinto("codex", "Codex", auto_exc=OSError("x"))]
    a, tray = app_finta(tmp_path, monkeypatch, servizi, {})

    def apri_rotta(*_a, **_k):
        raise RuntimeError("Tk rotto")
    _settings_ui_finto(monkeypatch, apri_rotta)
    a._settings_thread()
    assert ("UsageAI: Impostazioni non aperte", "Errore inatteso: i dettagli sono in usageai.log.") in tray.notes
    assert a._settings_open.acquire(blocking=False)   # lock rilasciato
    a._settings_open.release()


def test_impostazioni_auto_credential_che_lancia_non_ferma_la_finestra(tmp_path, monkeypatch):
    servizi = [ServizioFinto("codex", "Codex", auto_exc=OSError("x")), ServizioFinto("claude", "Claude", auto="k")]
    a, tray = app_finta(tmp_path, monkeypatch, servizi, {})
    visti = {}
    _settings_ui_finto(monkeypatch, lambda s, p, configured, auto, *r: visti.update(auto))
    a._settings_thread()
    assert visti == {"codex": False, "claude": True}
    assert tray.notes == []


def test_salvataggio_che_fallisce_mostra_l_errore_e_lascia_la_finestra_aperta(monkeypatch):
    tk = pytest.importorskip("tkinter")
    import gc
    from usageai import settings_ui
    from usageai.providers import PROVIDERS
    trovati: dict = {}
    vero_bottone = settings_ui.ttk.Button

    def spia(*a, **k):
        if k.get("text") == "Salva":
            trovati["salva"] = k["command"]
        return vero_bottone(*a, **k)
    monkeypatch.setattr(settings_ui.ttk, "Button", spia)
    vero_tk = tk.Tk

    class TkCheSalva(vero_tk):
        def mainloop(self, n=0):
            self.after(100, trovati["salva"])
            self.after(400, lambda: trovati.__setitem__("aperta_dopo", bool(self.winfo_exists())))
            super().mainloop(n)
    monkeypatch.setattr(settings_ui.tk, "Tk", TkCheSalva)
    monkeypatch.setattr(settings_ui.messagebox, "showerror",
                        lambda title, msg, **k: trovati.setdefault("errori", []).append((title, msg)))

    def on_save(*_a):
        raise OSError("Gestione credenziali piena")
    try:
        settings_ui.open_settings(Settings(), PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=on_save, _autoclose_ms=1500)
    except tk.TclError as e:
        pytest.skip(f"nessun display: {e}")
    finally:
        trovati.pop("salva", None)
        gc.collect()
    assert trovati.get("errori") and trovati["errori"][0][0] == "Salvataggio non riuscito"
    assert "OSError: Gestione credenziali piena" in trovati["errori"][0][1]
    assert trovati.get("aperta_dopo") is True


# ---------- 5. Server locale (W7, D8) ----------

import socket   # noqa: E402
import threading   # noqa: E402
import time   # noqa: E402

from usageai import server_locale   # noqa: E402


def _porta_libera() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def test_server_locale_chiude_le_connessioni_oltre_il_limite(tmp_path, monkeypatch):
    monkeypatch.setattr(server_locale, "MAX_CONNESSIONI", 2, raising=False)
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    porta = _porta_libera()
    a.settings.server_enabled, a.settings.server_port = True, porta
    server_locale.applica(a)
    clienti = []
    try:
        for _ in range(3):
            c = socket.create_connection(("127.0.0.1", porta), timeout=5)
            clienti.append(c)
            time.sleep(0.2)
        clienti[2].settimeout(1)
        assert clienti[2].recv(10) == b""   # terza connessione: chiusa subito
        for c in clienti[:2]:
            c.settimeout(0.3)
            with pytest.raises(socket.timeout):   # le prime due restano aperte
                c.recv(10)
    finally:
        for c in clienti:
            c.close()
        server_locale.ferma()


def test_ferma_non_si_blocca_con_un_server_mai_partito(tmp_path, monkeypatch):
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    s = server_locale._Server(0, a)
    server_locale._attivo["server"] = s
    t = threading.Thread(target=server_locale.ferma, daemon=True)
    inizio = time.monotonic()
    t.start()
    t.join(5)
    vivo = t.is_alive()
    if vivo:   # senza la correzione: sblocca shutdown() per non fermare gli altri test
        threading.Thread(target=s.serve_forever, daemon=True).start()
        t.join(5)
    assert not vivo
    assert time.monotonic() - inizio < 3
    assert server_locale.porta_attiva() is None


@pytest.mark.skipif(not hasattr(socket, "SO_EXCLUSIVEADDRUSE"), reason="solo Windows")
def test_server_locale_porta_esclusiva_su_windows(tmp_path, monkeypatch):
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    s = server_locale._Server(0, a)
    try:
        assert s.socket.getsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE) != 0
    finally:
        s.server_close()


# ---------- 6. SHA-256 mostrato e aggiornamento nelle ore di silenzio (W8, D9, D12) ----------

from usageai import updater   # noqa: E402

SHA = "0123456789abcdef" * 4
EXE = "https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/UsageAI-{build}.exe"   # come il workflow


def _info(build=456):
    return updater.parse_update({"build": build, "sha256": SHA, "exe": EXE.format(build=build), "notes": ""})


def test_testo_impronta_ha_le_64_cifre_e_il_comando():
    titolo, testo = updater.testo_impronta(_info())
    assert titolo == "UsageAI: controlla il file scaricato"
    assert SHA in testo and "certutil -hashfile UsageAI-456.exe SHA256" in testo   # il nome del file scaricato
    assert "UsageAI-456.exe" in testo.split(":")[0]
    assert app_mod._utf16_len(testo) <= app_mod.TRAY_TEXT_MAX


def test_scarica_mostra_l_impronta(tmp_path, monkeypatch):
    a, tray = app_finta(tmp_path, monkeypatch, [], {})
    a.update_info = _info()
    aperti = []
    monkeypatch.setattr(app_mod.webbrowser, "open", aperti.append)
    a.open_update()
    assert aperti == [EXE.format(build=456)]
    assert [t for t, _ in tray.notes] == ["UsageAI: controlla il file scaricato"]
    assert SHA in tray.notes[0][1]


def test_nuova_versione_nelle_ore_di_silenzio_va_in_coda(tmp_path, monkeypatch):
    import json
    a, tray = app_finta(tmp_path, monkeypatch, [], {})
    a.settings.quiet_enabled, a.settings.quiet_start, a.settings.quiet_end = True, 23, 7
    notte = datetime(2026, 12, 4, 2, 0).astimezone()   # le 02:00 locali
    assert updater.check(a, tmp_path, lambda: _info(), current=400, now=notte)["build"] == 456
    assert tray.notes == []   # niente fumetto di notte
    coda = json.loads((storage.data_dir() / "silenzio.json").read_text(encoding="utf-8"))
    voci = coda if isinstance(coda, list) else coda.get("queue", coda.get("items", []))
    assert [e["key"] for e in voci] == ["aggiornamento:456"]
    # di giorno arriva subito
    b, tray_b = app_finta(tmp_path / "giorno", monkeypatch, [], {})
    giorno = datetime(2026, 12, 4, 12, 0).astimezone()
    updater.check(b, tmp_path / "giorno", lambda: _info(457), current=400, now=giorno)
    assert [t for t, _ in tray_b.notes] == ["UsageAI: nuova versione"]


# ---------- 7. Numeri nelle risposte salvate (W9, D13) ----------

def test_pulisci_toglie_numeri_identificativi_e_telefoni():
    from usageai import sanifica
    ids: dict = {}
    out = sanifica.pulisci({"user_id": 123456, "org_id": 123456, "account_id": 77, "phone": 393331234567,
                            "telefono": "+39 333 1234567", "limit": 50, "model": "x", "ok": True,
                            "display_name_id": 5, "used": 12.5}, ids)
    assert out["user_id"] == out["org_id"] and isinstance(out["user_id"], int) and out["user_id"] != 123456
    assert isinstance(out["account_id"], int) and out["account_id"] not in (77, out["user_id"])
    assert out["phone"] == "<rimosso>" and out["telefono"] == "<rimosso>"
    assert out["limit"] == 50 and out["model"] == "x" and out["ok"] is True and out["used"] == 12.5
    assert out["display_name_id"] == 5   # nome tecnico: resta
    # stesso numero in un'altra risposta (stessa tabella): stesso finto
    assert sanifica.pulisci({"customer_id": 123456}, ids)["customer_id"] == out["user_id"]
    assert isinstance(sanifica.pulisci({"account_id": 7.0}, ids)["account_id"], float)


# ---------- 8. CLAUDE_CONFIG_DIR e codice mai usato (W10, D10, D11) ----------

def test_claude_dir_con_piu_cartelle_usa_la_prima():
    from usageai import statusline
    assert statusline.claude_dir({"CLAUDE_CONFIG_DIR": "C:/a,C:/b"}, Path("H")) == Path("C:/a")
    assert statusline.claude_dir({"CLAUDE_CONFIG_DIR": " , C:/b"}, Path("H")) == Path("C:/b")
    assert statusline.claude_dir({"CLAUDE_CONFIG_DIR": ""}, Path("H")) == Path("H") / ".claude"
    assert statusline.claude_dir({}, Path("H")) == Path("H") / ".claude"


def test_codice_mai_usato_tolto():
    testo = "\n".join(p.read_text(encoding="utf-8") for p in USAGEAI.rglob("*.py"))
    for nome in ("open_prezzi_personali", "enrich_all", "owns_window"):
        assert nome not in testo, nome
    # restano (D10): gemelle delle funzioni Kotlin, aiuto dei test del server, usata da stato.py
    for nome in ("def critical_reason", "def forecast_short", "def porta_attiva", "def account_base"):
        assert nome in testo, nome


# ---------- 9. Credenziali lunghe (W11, D7) ----------

class KeyringFinto:
    """Gestione credenziali finta: come Windows, rifiuta un valore oltre 2560 byte (UTF-16)."""

    def __init__(self):
        self.voci: dict = {}

    def get_password(self, servizio, utente):
        return self.voci.get((servizio, utente))

    def set_password(self, servizio, utente, valore):
        if len(valore.encode("utf-16-le")) > 2560:
            raise OSError("CredWrite: (1783, 'The stub received bad data.')")
        self.voci[(servizio, utente)] = valore

    def delete_password(self, servizio, utente):
        if (servizio, utente) not in self.voci:
            raise KeyError(utente)
        del self.voci[(servizio, utente)]


@pytest.fixture
def keyring_finto(monkeypatch):
    k = KeyringFinto()
    monkeypatch.setitem(sys.modules, "keyring", k)
    return k


def test_credenziale_lunga_divisa_in_parti(keyring_finto):
    cookie = "".join(chr(ord("a") + i % 26) for i in range(5000))
    storage.set_credential("codex", cookie)
    assert storage.get_credential("codex") == cookie
    utenti = sorted(u for _, u in keyring_finto.voci)
    assert utenti == ["cred:codex", "cred:codex#1", "cred:codex#2", "cred:codex#3", "cred:codex#4", "cred:codex#5"]
    # riscritta corta: le parti vecchie spariscono
    storage.set_credential("codex", "corta")
    assert storage.get_credential("codex") == "corta"
    assert [u for _, u in keyring_finto.voci] == ["cred:codex"]
    # di nuovo lunga e poi più corta ma sempre divisa: le parti in più spariscono
    storage.set_credential("codex", cookie)
    storage.set_credential("codex", cookie[:2500])
    assert storage.get_credential("codex") == cookie[:2500]
    assert sorted(u for _, u in keyring_finto.voci) == ["cred:codex", "cred:codex#1", "cred:codex#2", "cred:codex#3"]
    # cancellata: non resta niente
    storage.set_credential("codex", None)
    assert keyring_finto.voci == {} and storage.get_credential("codex") is None


def test_credenziale_con_una_parte_mancante_non_si_legge(keyring_finto):
    storage.set_credential("gemini", "x" * 2500)
    del keyring_finto.voci[("UsageAI", "cred:gemini#2")]
    assert storage.get_credential("gemini") is None


def test_dividi_credenziale():
    assert storage.dividi_credenziale("a" * 2401) == ["a" * 1200, "a" * 1200, "a"]
    assert storage.dividi_credenziale("a" + "😀" * 600) == ["a" + "😀" * 599, "😀"]   # coppie surrogate intere
    assert storage._utente("codex") == "cred:codex" and storage._utente("codex", 3) == "cred:codex#3"


# ---------- 10. Icona nelle finestre Tk e testo dell'icona (Q-CI11, Q-mod 6/31, D14) ----------

def test_imposta_icona_non_lancia_mai():
    from usageai import tkicona

    class RootRotta:
        def iconphoto(self, *a):
            raise RuntimeError("niente Tk")
    tkicona.imposta_icona(RootRotta())
    tkicona.imposta_icona(None)


def test_finestre_impostazioni_storico_e_costi_hanno_l_icona(monkeypatch):
    tk = pytest.importorskip("tkinter")
    import gc
    from usageai import costi, settings_ui
    from usageai.costi_ui import open_costi
    from usageai.providers import PROVIDERS
    from usageai.storico_ui import open_storico
    from spia_tk import spia_finestre
    finestre = spia_finestre(monkeypatch, tk)
    now = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)
    try:
        settings_ui.open_settings(Settings(), PROVIDERS, {"claude": True}, {}, autostart=False,
                                  on_save=lambda *a: None, _autoclose_ms=300)
        open_storico([], [], now, _autoclose_ms=300)
        open_costi(costi.rapporto({}, now, 0.92), 0.92, attivo=False, _autoclose_ms=300)
    except tk.TclError as e:
        pytest.skip(f"nessun display: {e}")
    finally:
        gc.collect()
    assert finestre == [("UsageAI · Impostazioni", True), ("UsageAI · Storico", True), ("UsageAI · Costo stimato", True)]


def test_testi_dell_icona_e_del_riepilogo_del_lunedi():
    src = (USAGEAI / "settings_ui.py").read_text(encoding="utf-8")
    assert '"numero": "Numero: % della finestra più critica"' in src
    assert "Numero: la finestra più critica (prima l'esaurita, poi quella che finisce prima del reset" in src
    assert "colore dalla finestra più consumata (arancione dal 60%, rosso dall'85%)" in src
    assert 'check("Riepilogo del lunedì (dalle 8)"' in src
    assert "periodo lungo più consumato" not in src and "fra le 8 e le 10" not in src
    readme = (WINDOWS.parent / "README.md").read_text(encoding="utf-8")
    assert "Il numero è la % della **finestra più critica**" in readme


# ---------- 11. Test più solidi (Q-T2, Q-T3, Q-T4) ----------

def test_tkinter_presente_in_ci():
    """Su GitHub Actions tkinter deve esserci: altrimenti i test delle finestre si saltano in silenzio."""
    if os.environ.get("GITHUB_ACTIONS") != "true":
        pytest.skip("solo su GitHub Actions")
    import tkinter   # noqa: F401


def test_readme_dice_le_novita_di_windows():
    readme = (WINDOWS.parent / "README.md").read_text(encoding="utf-8")
    for frase in ("certutil -hashfile UsageAI-<N>.exe SHA256", "Nelle ore di silenzio l'avviso aspetta la fine.",
                  "`cred:<servizio>#1`", "la barra usa la prima e il costo stimato le legge tutte",
                  "Al massimo 8 connessioni insieme: le altre si chiudono subito."):
        assert frase in readme, frase


# ---------- revisione di B4: correzioni chieste dal revisore ----------

def test_avviso_di_nuova_versione_aspetta_il_controllo_in_corso(tmp_path, monkeypatch):
    """La coda delle ore di silenzio (_quiet_queue, silenzio.json) la cambia solo chi ha _check_lock: l'updater gira
    in un altro thread e deve aspettare il controllo in corso, o un avviso in coda si perde."""
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    consegne = []
    monkeypatch.setattr(a, "deliver", lambda alerts, now: consegne.append(threading.current_thread()))
    with a._check_lock:
        t = threading.Thread(target=updater.check, args=(a, tmp_path, lambda: _info(), 400), daemon=True)
        t.start()
        t.join(0.5)
        assert consegne == []   # aspetta il lock
    t.join(5)
    assert not t.is_alive() and len(consegne) == 1


def test_coda_del_silenzio_scritta_da_piu_thread(tmp_path):
    from usageai import quiet
    errori = []

    def scrivi(n):
        for i in range(50):
            try:
                quiet.save_queue(tmp_path, [{"key": f"k{n}:{i}", "title": "t", "text": "", "at": 1.0}])
            except Exception as e:   # noqa: BLE001
                errori.append(e)
    ts = [threading.Thread(target=scrivi, args=(n,)) for n in range(3)]
    for t in ts:
        t.start()
    for t in ts:
        t.join(30)
    assert errori == []
    assert len(quiet.load_queue(tmp_path)) == 1
    assert not list(tmp_path.glob("*.tmp"))


def _come_windows(monkeypatch, quiet):
    """os.replace e la lettura di silenzio.json come su Windows: PermissionError se un'altra scrittura o lettura dello
    stesso file è in corso (sul runner il nome unico del temporaneo non bastava)."""
    import pathlib
    occupato = threading.Lock()
    vero_replace, vera_lettura = os.replace, pathlib.Path.read_text

    def replace(a, b):
        if not occupato.acquire(blocking=False):
            raise PermissionError(13, "Access is denied")
        try:
            time.sleep(0.001)
            return vero_replace(a, b)
        finally:
            occupato.release()

    def lettura(self, *a, **k):
        if self.name != quiet.QUEUE_FILE:
            return vera_lettura(self, *a, **k)
        if not occupato.acquire(blocking=False):
            raise PermissionError(13, "Access is denied")
        try:
            time.sleep(0.001)
            return vera_lettura(self, *a, **k)
        finally:
            occupato.release()
    monkeypatch.setattr(quiet.os, "replace", replace)
    monkeypatch.setattr(pathlib.Path, "read_text", lettura)


def test_coda_del_silenzio_da_piu_thread_come_su_windows(tmp_path, monkeypatch):
    from usageai import quiet
    _come_windows(monkeypatch, quiet)
    quiet.save_queue(tmp_path, [{"key": "k", "title": "t", "text": "", "at": 1.0}])
    errori, vuote = [], []

    def scrivi(n):
        for i in range(50):
            try:
                quiet.save_queue(tmp_path, [{"key": f"k{n}:{i}", "title": "t", "text": "", "at": 1.0}])
            except Exception as e:   # noqa: BLE001
                errori.append(e)

    def leggi():
        for _ in range(100):
            if quiet.load_queue(tmp_path) == []:
                vuote.append(1)   # una coda letta vuota per errore si riscriverebbe vuota: avvisi persi
    ts = [threading.Thread(target=scrivi, args=(n,)) for n in range(3)] + [threading.Thread(target=leggi)]
    for t in ts:
        t.start()
    for t in ts:
        t.join(30)
    assert errori == [] and vuote == []
    assert len(quiet.load_queue(tmp_path)) == 1
    assert not list(tmp_path.glob("*.tmp"))


def test_coda_del_silenzio_ritenta_se_il_file_e_bloccato(tmp_path, monkeypatch):
    """Antivirus o OneDrive tengono aperto silenzio.json per un attimo: replace ritentato, come storage._write_json."""
    from usageai import quiet
    monkeypatch.setattr(quiet.time, "sleep", lambda s: None, raising=False)
    vero, volte = os.replace, {"n": 0}

    def replace(a, b):
        volte["n"] += 1
        if volte["n"] <= 2:
            raise PermissionError(13, "Access is denied")
        return vero(a, b)
    monkeypatch.setattr(quiet.os, "replace", replace)
    quiet.save_queue(tmp_path, [{"key": "k", "title": "t", "text": "", "at": 1.0}])
    assert [e["key"] for e in quiet.load_queue(tmp_path)] == ["k"] and volte["n"] == 3
    monkeypatch.setattr(quiet.os, "replace", lambda a, b: (_ for _ in ()).throw(PermissionError(13, "x")))
    with pytest.raises(PermissionError):
        quiet.save_queue(tmp_path, [])
    assert not list(tmp_path.glob("*.tmp"))


def test_credenziale_vecchio_formato_a_voce_singola(keyring_finto):
    keyring_finto.voci[("UsageAI", "cred:codex")] = "x" * 1200   # salvata prima della divisione
    assert storage.get_credential("codex") == "x" * 1200
    keyring_finto.voci[("UsageAI", "claude.ai sessionKey")] = "legacy"
    assert storage.get_credential("claude") == "legacy"


def test_credenziale_divisa_in_unita_utf16(keyring_finto):
    emoji = "😀" * 1500   # 3000 unità UTF-16: parti da 1000 caratteri sarebbero 4000 byte
    storage.set_credential("gemini", emoji)
    assert storage.get_credential("gemini") == emoji
    for (_, utente), valore in keyring_finto.voci.items():
        assert len(valore.encode("utf-16-le")) <= 2400, utente


def test_credenziale_scritta_a_meta_non_lascia_resti(keyring_finto, monkeypatch):
    vero = keyring_finto.set_password

    def rotta(servizio, utente, valore):
        if utente == "cred:codex#3":
            raise OSError("Gestione credenziali piena")
        vero(servizio, utente, valore)
    monkeypatch.setattr(keyring_finto, "set_password", rotta)
    with pytest.raises(OSError):
        storage.set_credential("codex", "c" * 5000)
    assert keyring_finto.voci == {}
    assert storage.get_credential("codex") is None


def test_togli_cancella_anche_le_parti_orfane(keyring_finto):
    for i in (1, 2, 3):   # parti rimaste da un primo salvataggio fallito, senza testa
        keyring_finto.voci[("UsageAI", f"cred:codex#{i}")] = "p"
    storage.set_credential("codex", None)
    assert keyring_finto.voci == {}
    for i in (1, 2):
        keyring_finto.voci[("UsageAI", f"cred:codex#{i}")] = "p"
    storage.set_credential("codex", "corta")   # anche una scrittura nuova le toglie
    assert list(keyring_finto.voci) == [("UsageAI", "cred:codex")]


def test_credenziale_troppo_lunga_non_cambia_le_impostazioni(tmp_path, monkeypatch):
    """on_save controlla le credenziali prima di toccare impostazioni e account: niente salvataggio a metà."""
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    prima = a.settings
    salvate = []
    monkeypatch.setattr(storage, "save_settings", salvate.append)
    monkeypatch.setattr(storage, "set_credential", lambda *x: pytest.fail("credenziale scritta"))
    esiti = []

    def apri(settings, providers, configured, auto, autostart, on_save):
        try:
            on_save(Settings(interval_min=42), {"codex": "q" * 200_000}, False)
        except ValueError as e:
            esiti.append(str(e))
    _settings_ui_finto(monkeypatch, apri)
    a._settings_thread()
    assert esiti and "troppo lunga" in esiti[0]
    assert a.settings is prima and salvate == []


def test_ferma_entro_5_secondi_anche_se_shutdown_si_blocca(tmp_path, monkeypatch):
    a, _ = app_finta(tmp_path, monkeypatch, [], {})
    s = server_locale._Server(0, a)
    monkeypatch.setattr(s, "shutdown", lambda: time.sleep(10))
    threading.Timer(1.5, s.avviato.set).start()   # serve_forever parte tardi
    server_locale._attivo["server"] = s
    inizio = time.monotonic()
    server_locale.ferma()
    assert time.monotonic() - inizio < 5.4
