"""Correzioni della revisione indipendente (mod. 32, 33, 59, 48, 47, 10), solo Windows."""
import threading
import time
from types import SimpleNamespace

import pytest

from usageai import riquadro
from usageai.core import Settings


# ---------- mod. 48: riquadro ----------

def _aspetta(condizione, max_s=10.0) -> bool:
    """Sondaggio ogni 50 ms fino a max_s secondi, al posto di un'attesa fissa (in CI lenta 1-2 s non bastano)."""
    fine = time.monotonic() + max_s
    while not condizione():
        if time.monotonic() >= fine:
            return False
        time.sleep(0.05)
    return True


def _riquadro_acceso(app, max_s=10.0):
    """Avvia il riquadro vero e aspetta che la finestra sia costruita; salta il test senza display.

    In app.aperture finisce il thread di ogni riquadro che ha letto le finestre (lo fa appena costruito)."""
    leggi = app.all_windows
    app.aperture = []

    def spia():
        app.aperture.append(threading.current_thread())
        return leggi()
    app.all_windows = spia
    riquadro.avvia(app)
    _aspetta(lambda: app.aperture or not app.settings.hud_enabled, max_s)
    if not app.settings.hud_enabled:   # nessun display: il riquadro si spegne da solo
        pytest.skip("nessun display")
    assert app.aperture and riquadro.attivo(), "riquadro non aperto entro il limite"


def _spegni_riquadro(app):
    app.settings.hud_enabled = False
    riquadro.ferma()
    t = riquadro._stato.get("thread")
    if t is not None:
        t.join(5)


def test_riquadro_non_resta_radice_predefinita_e_le_impostazioni_salvano(monkeypatch):
    """Con il riquadro acceso le variabili delle Impostazioni (altro thread) restano nella loro finestra: i campi
    mostrano i valori e «Salva» li legge (prima finivano nell'interprete del riquadro: campi vuoti, modifiche perse)."""
    tk = pytest.importorskip("tkinter")
    import gc
    gc.collect()
    from usageai import settings_ui
    from usageai.providers import PROVIDERS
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
    app = SimpleNamespace(settings=Settings(hud_enabled=True), all_windows=lambda: [])
    _riquadro_acceso(app)
    try:
        assert tk._default_root is None   # il Tk del riquadro non è la radice predefinita
        trovati: dict = {}
        vero_bottone = settings_ui.ttk.Button

        def spia_bottone(*a, **k):
            if k.get("text") == "Salva":
                trovati["salva"] = k["command"]
            return vero_bottone(*a, **k)
        monkeypatch.setattr(settings_ui.ttk, "Button", spia_bottone)
        vero_tk = tk.Tk

        class TkCheSalva(vero_tk):
            def mainloop(self, n=0):
                def guarda():
                    def giro(w):
                        for c in w.winfo_children():
                            if c.winfo_class() in ("TEntry", "Entry"):
                                trovati.setdefault("campi", []).append(c.get())
                            giro(c)
                    giro(self)
                    trovati["salva"]()
                self.after(300, guarda)
                super().mainloop(n)
        monkeypatch.setattr(settings_ui.tk, "Tk", TkCheSalva)
        monkeypatch.setattr(settings_ui.messagebox, "showerror", lambda *a, **k: trovati.setdefault("errori", a))
        salvate = []
        inizio = Settings(interval_min=7, server_port=9000, balance_low=3.0, forecast_enabled=False)

        def finestra():
            try:
                settings_ui.open_settings(inizio, PROVIDERS, {"claude": True}, {}, autostart=False,
                                          on_save=lambda s, c, a: salvate.append(s), _autoclose_ms=4000)
            finally:
                trovati.pop("salva", None)   # tiene in vita la finestra: va lasciato qui, non nel thread principale
                gc.collect()   # finestra e variabili si cancellano nel thread che le ha create
        t = threading.Thread(target=finestra)
        t.start()
        t.join(20)
        assert not t.is_alive()
        assert "errori" not in trovati
        assert "7" in trovati["campi"] and "9000" in trovati["campi"] and "3" in trovati["campi"]
        assert [(s.interval_min, s.server_port, s.balance_low, s.forecast_enabled) for s in salvate] == \
            [(7, 9000, 3.0, False)]
        assert ("UsageAI · Impostazioni", True) in finestre
        assert riquadro.attivo()   # il riquadro è rimasto acceso
    finally:
        _spegni_riquadro(app)


def test_riquadro_spento_e_riacceso_subito_resta_acceso(monkeypatch):
    pytest.importorskip("tkinter")
    monkeypatch.setattr(riquadro, "ATTESA_S", 10)   # in CI lenta il vecchio può metterci più di 2 s a chiudersi
    import gc
    gc.collect()
    app = SimpleNamespace(settings=Settings(hud_enabled=True), all_windows=lambda: [])
    _riquadro_acceso(app)
    try:
        primo = riquadro._stato["thread"]
        app.settings.hud_enabled = False   # doppio clic veloce sulla voce del menu
        riquadro.ferma()
        app.settings.hud_enabled = True
        riquadro.avvia(app)
        nuovo = riquadro._stato["thread"]
        _aspetta(lambda: nuovo in app.aperture or not app.settings.hud_enabled)   # il nuovo è costruito
        assert app.settings.hud_enabled is True and riquadro.attivo()
        assert not primo.is_alive() and riquadro._stato["thread"] is not primo   # il vecchio chiuso, uno nuovo
    finally:
        _spegni_riquadro(app)


def test_riquadro_avvia_con_il_vecchio_che_non_si_chiude(monkeypatch):
    """Se il riquadro vecchio non si chiude entro l'attesa, resta acceso (stop tolto) e non se ne apre un altro."""
    fermo, stop = threading.Event(), threading.Event()
    vecchio = threading.Thread(target=fermo.wait, daemon=True)
    vecchio.start()
    stop.set()
    monkeypatch.setattr(riquadro, "_stato", {"thread": vecchio, "stop": stop})
    monkeypatch.setattr(riquadro, "ATTESA_S", 0.05)
    nuovi = []
    monkeypatch.setattr(riquadro.threading, "Thread", lambda *a, **k: nuovi.append(k) or vecchio)
    riquadro.avvia(SimpleNamespace(settings=Settings(hud_enabled=True)))
    assert not stop.is_set() and nuovi == [] and riquadro._stato["thread"] is vecchio
    stop.clear()
    riquadro.avvia(SimpleNamespace(settings=Settings(hud_enabled=True)))   # acceso e non in chiusura: niente
    assert nuovi == []
    fermo.set()
    vecchio.join(2)


def test_limita_nello_schermo_virtuale():
    # monitor a sinistra del principale: schermo virtuale da x = -1920, largo 3840
    assert riquadro.limita(-1500, 40, 200, 80, 3840, 1080, -1920, 0) == (-1500, 40)
    assert riquadro.limita(-5000, -50, 200, 80, 3840, 1080, -1920, 0) == (-1920, 0)
    assert riquadro.limita(5000, 5000, 200, 80, 3840, 1080, -1920, 0) == (1720, 1000)
    # monitor sopra: y negativo
    assert riquadro.limita(10, -900, 200, 80, 1920, 2160, 0, -1080) == (10, -900)
    # senza area virtuale (altri sistemi): come prima
    assert riquadro.limita(5000, 5000, 200, 80, 1920, 1080) == (1720, 1000)


def test_schermo_virtuale_da_getsystemmetrics():
    metriche = {76: -1920, 77: -120, 78: 3840, 79: 1200}
    chiamate = []

    def metrica(i):
        chiamate.append(i)
        return metriche[i]
    assert riquadro.schermo_virtuale(1920, 1080, metrica) == (-1920, -120, 3840, 1200)
    assert chiamate == [76, 77, 78, 79]
    assert riquadro.schermo_virtuale(1920, 1080, lambda i: 0) == (0, 0, 1920, 1080)   # chiamata non riuscita

    def rotta(i):
        raise OSError("niente user32")
    assert riquadro.schermo_virtuale(1366, 768, rotta) == (0, 0, 1366, 768)
    if riquadro.sys.platform != "win32":
        assert riquadro.schermo_virtuale(1366, 768) == (0, 0, 1366, 768)   # altrove: lo schermo principale


# ---------- mod. 10: Gemini CLI solo con la spunta ----------

class _Tray:
    def __init__(self):
        self.notes = []

    def notify(self, text, title):
        self.notes.append((title, text))

    def update_menu(self):
        pass

    def stop(self):
        pass


def _creds_cli(home, scaduto=False):
    import json
    from datetime import datetime, timedelta, timezone
    scade = datetime.now(timezone.utc) + (timedelta(hours=-1) if scaduto else timedelta(hours=1))
    p = home / ".gemini" / "oauth_creds.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps({"access_token": "ya29.finto", "expiry_date": int(scade.timestamp() * 1000)}),
                 encoding="utf-8")
    return p


def _app_gemini_cli(tmp_path, monkeypatch, creds):
    from usageai import app as app_mod
    from usageai import storage
    from usageai.providers import BY_ID
    from usageai.providers import gemini_cli as gc
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(gc.Path, "home", classmethod(lambda cls: tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: creds.get(pid))
    return app_mod.UsageApp(providers=[BY_ID["geminicli"]], http=object(), tray=_Tray())


def test_gemini_cli_non_si_attiva_da_solo(tmp_path, monkeypatch):
    from usageai.providers import gemini_cli as gc
    _creds_cli(tmp_path)                                   # Gemini CLI collegata su questo PC
    a = _app_gemini_cli(tmp_path, monkeypatch, {})
    assert a.active_providers() == []                      # senza la spunta non si controlla
    a = _app_gemini_cli(tmp_path, monkeypatch, {"geminicli": gc.AUTO})
    assert [(p.id, c) for p, c in a.active_providers()] == [("geminicli", gc.AUTO)]
    # una credenziale incollata prima (qualsiasi valore) resta valida: si usa sempre il login della CLI
    a = _app_gemini_cli(tmp_path, monkeypatch, {"geminicli": "incollata prima"})
    assert [p.id for p, _ in a.active_providers()] == ["geminicli"]


def test_gemini_cli_token_scaduto_senza_notifica(tmp_path, monkeypatch):
    from usageai.providers import gemini_cli as gc
    _creds_cli(tmp_path, scaduto=True)
    a = _app_gemini_cli(tmp_path, monkeypatch, {"geminicli": gc.AUTO})
    a.settings.auth_alerts_enabled = True
    a.check_once()
    assert a.errors["geminicli"] == gc.SCADUTO
    assert not any("accesso" in t.lower() for t, _ in a.tray.notes)   # niente «accesso a Gemini CLI scaduto»
    assert "geminicli" not in a.auth_warned


def _impostazioni_gemini_cli(monkeypatch, configured, spunta):
    """Apre le Impostazioni, mette o toglie la spunta di Gemini CLI se serve e salva; le credenziali di on_save."""
    tk = pytest.importorskip("tkinter")
    import gc as gcmod
    from usageai import settings_ui
    from usageai.providers import PROVIDERS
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
    trovati: dict = {}
    vero_bottone, vero_check = settings_ui.ttk.Button, settings_ui.ttk.Checkbutton

    def spia_bottone(*a, **k):
        if k.get("text") == "Salva":
            trovati["salva"] = k["command"]
        return vero_bottone(*a, **k)

    def spia_check(*a, **k):
        if k.get("text") == "Usa il login di Gemini CLI di questo PC":
            trovati["spunta"] = k["variable"]
        return vero_check(*a, **k)
    monkeypatch.setattr(settings_ui.ttk, "Button", spia_bottone)
    monkeypatch.setattr(settings_ui.ttk, "Checkbutton", spia_check)
    vero_tk = tk.Tk

    class TkCheSalva(vero_tk):
        def mainloop(self, n=0):
            def fai():
                trovati["iniziale"] = trovati["spunta"].get()
                if spunta is not None:
                    trovati["spunta"].set(spunta)
                trovati["salva"]()
            self.after(200, fai)
            super().mainloop(n)
    monkeypatch.setattr(settings_ui.tk, "Tk", TkCheSalva)
    salvate = []
    try:
        settings_ui.open_settings(Settings(), PROVIDERS, configured, {}, autostart=False,
                                  on_save=lambda s, c, a: salvate.append(c), _autoclose_ms=4000)
    except tk.TclError as e:   # nessun display
        pytest.skip(f"nessun display: {e}")
    finally:
        trovati.pop("salva", None)
        trovati.pop("spunta", None)
        gcmod.collect()
    assert ("UsageAI · Impostazioni", True) in finestre
    return trovati.get("iniziale"), salvate


def test_impostazioni_spunta_gemini_cli(monkeypatch):
    from usageai.providers import gemini_cli as gc
    iniziale, salvate = _impostazioni_gemini_cli(monkeypatch, {"claude": True}, None)
    assert iniziale is False and salvate == [{}]                       # spenta di default, nulla cambia
    iniziale, salvate = _impostazioni_gemini_cli(monkeypatch, {"claude": True}, True)
    assert salvate == [{"geminicli": gc.AUTO}]                          # spunta messa: si attiva
    iniziale, salvate = _impostazioni_gemini_cli(monkeypatch, {"geminicli": True}, None)
    assert iniziale is True and salvate == [{}]                         # già attiva: resta com'è
    iniziale, salvate = _impostazioni_gemini_cli(monkeypatch, {"geminicli": True}, False)
    assert salvate == [{"geminicli": None}]                             # spunta tolta: credenziale cancellata


# ---------- mod. 33: server locale ----------

def test_server_chiude_le_connessioni_mute(monkeypatch):
    import socket
    from usageai import server_locale
    assert server_locale._Gestore.timeout == 10
    monkeypatch.setattr(server_locale._Gestore, "timeout", 0.5)   # 10 s nell'app: qui mezzo secondo
    for _ in range(3):   # la porta «libera» può essere presa da altri prima di applica: si riprova con un'altra
        s = socket.socket()
        s.bind(("127.0.0.1", 0))
        porta = s.getsockname()[1]
        s.close()
        app = SimpleNamespace(settings=Settings(server_enabled=True, server_port=porta), windows={}, errors={},
                              providers=[], last_check=None, general_error=None, notify=lambda *a: None)
        server_locale.applica(app)
        if server_locale.porta_attiva() is not None:
            break
    try:
        assert server_locale.porta_attiva() == porta
        muta = socket.create_connection(("127.0.0.1", porta))
        muta.settimeout(10)
        inizio = time.monotonic()
        try:
            dati = muta.recv(100)           # il server chiude senza rispondere
        except (ConnectionResetError, ConnectionAbortedError):   # Windows: anche WinError 10053
            dati = b""
        assert dati == b"" and time.monotonic() - inizio < 8
        muta.close()
    finally:
        server_locale.ferma()
    assert server_locale.porta_attiva() is None


# ---------- chiusura dell'app ----------

def test_esci_ferma_riquadro_e_server(tmp_path, monkeypatch):
    from usageai import app as app_mod
    from usageai import server_locale
    monkeypatch.setenv("APPDATA", str(tmp_path))
    fermati = []

    def ferma_rotto():
        fermati.append("riquadro")
        raise RuntimeError("tkinter")
    monkeypatch.setattr(riquadro, "ferma", ferma_rotto)
    monkeypatch.setattr(server_locale, "ferma", lambda: fermati.append("server"))
    tray = _Tray()
    tray.stop = lambda: fermati.append("icona")
    a = app_mod.UsageApp(providers=[], http=object(), tray=tray)
    a.quit()
    assert fermati == ["riquadro", "server", "icona"]   # un errore del primo non blocca gli altri
    assert a._stop.is_set()


# ---------- mod. 59: prezzi ----------

class _RispostaPrezzi:
    def __init__(self, corpo: bytes, url):
        self.corpo, self.url = corpo, url

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def read(self, n=-1):
        return self.corpo if n < 0 else self.corpo[:n]


def test_pricing_json_rifiuta_i_redirect_fuori_da_https(tmp_path, monkeypatch):
    import json
    from datetime import datetime, timezone
    from usageai import prezzi
    monkeypatch.setattr(prezzi, "_tentativi", {})
    buono = json.dumps({"aggiornato": "01/12/2026", "prezzi": {"claude-x-1": [1, 1, 1, 1]}}).encode()
    t = datetime(2026, 12, 1, 8, 0, tzinfo=timezone.utc)
    for finale in ("http://raw.githubusercontent.com/lorenzomp7/UsageAI/main/pricing.json", "ftp://x", None):
        prezzi._tentativi.clear()
        r = _RispostaPrezzi(buono, finale)
        if finale is None:
            del r.url   # risposta senza geturl: rifiutata anche lei
        else:
            r.geturl = lambda u=finale: u
        assert prezzi.aggiorna(tmp_path, lambda req, timeout=None: r, t) is False
        assert not (tmp_path / prezzi.FILE_REMOTI).exists()
    prezzi._tentativi.clear()
    r = _RispostaPrezzi(buono, None)
    r.geturl = lambda: "https://raw.githubusercontent.com/lorenzomp7/UsageAI/main/pricing.json"
    try:
        assert prezzi.aggiorna(tmp_path, lambda req, timeout=None: r, t) is True
    finally:
        prezzi.carica_locali(tmp_path / "manca")   # niente prezzi remoti per gli altri test


def test_prezzi_personali_scarta_solo_le_voci_non_valide_e_avvisa_una_volta(tmp_path, caplog):
    import json
    import logging
    from usageai import prezzi
    path = tmp_path / prezzi.FILE_PERSONALI
    contenuto = {"_nota": "x", "prezzi": {"claude-mio-1": [2, 0.2, 2.5, 10], "claude-rotto-1": [1, 2, 3],
                                         "gpt-negativo": [-1, 0, 0, 0], "gpt-buono": [1, 0.1, 0, 4]}}
    path.write_text(json.dumps(contenuto), encoding="utf-8")
    try:
        with caplog.at_level(logging.WARNING, logger="usageai"):
            for _ in range(3):   # una passata del costo stimato dopo l'altra
                _, personali = prezzi.carica_locali(tmp_path)
        assert personali == {"claude-mio-1": (2.0, 0.2, 2.5, 10.0), "gpt-buono": (1.0, 0.1, 0.0, 4.0)}
        assert prezzi.prezzo("claude-mio-1") == (2.0, 0.2, 2.5, 10.0)
        righe = [r.getMessage() for r in caplog.records if "prezzi personali" in r.getMessage()]
        assert len(righe) == 1 and "2 voci non valide" in righe[0] and "claude-rotto-1" in righe[0]
        caplog.clear()
        path.write_text("{non json", encoding="utf-8")   # contenuto nuovo: un'altra riga, una sola
        with caplog.at_level(logging.WARNING, logger="usageai"):
            prezzi.carica_locali(tmp_path)
            _, personali = prezzi.carica_locali(tmp_path)
        assert personali == {}
        righe = [r.getMessage() for r in caplog.records if "prezzi personali" in r.getMessage()]
        assert righe == [f"prezzi personali non validi: {prezzi.FILE_PERSONALI} ignorato"]
        caplog.clear()
        contenuto["prezzi"] = {"claude-mio-1": [2, 0.2, 2.5, 10]}   # tutto a posto: nessuna riga
        path.write_text(json.dumps(contenuto), encoding="utf-8")
        with caplog.at_level(logging.WARNING, logger="usageai"):
            prezzi.carica_locali(tmp_path)
        assert not [r for r in caplog.records if "prezzi personali" in r.getMessage()]
        assert prezzi.valida({"prezzi": {"x": [1, 2]}}) is None   # pricing.json della repo: tutto o niente
        assert prezzi.valida({"prezzi": {"x": [1, 2]}}, scarta_voci=True) == \
            {"aggiornato": None, "prezzi": {}, "scartate": ["x"]}
    finally:
        prezzi.carica_locali(tmp_path / "manca")


# ---------- mod. 32: controllo adattivo con tanti progetti ----------

def _log(path, quando):
    import os
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("{}", encoding="utf-8")
    os.utime(path, (quando.timestamp(), quando.timestamp()))


def _data_cartella(d, quando):
    import os
    os.utime(d, (quando.timestamp(), quando.timestamp()))


def test_attivita_locale_oltre_200_progetti_codex_non_resta_senza_controllo(tmp_path):
    from datetime import datetime, timedelta, timezone
    from usageai import adattivo
    adesso = datetime(2026, 12, 1, 12, 0, tzinfo=timezone.utc)
    claude, codex = tmp_path / "projects", tmp_path / "codex"
    for i in range(250):   # più progetti del limite, con log vecchi (prima di ieri)
        _log(claude / f"p{i:03d}" / "s.jsonl", adesso - timedelta(days=5))
    _log(codex / "sessions" / "2026" / "12" / "01" / "r.jsonl", adesso - timedelta(minutes=3))
    t = adattivo.attivita_locale(adesso, [claude], [codex], tz=timezone.utc, memoria={})
    assert t is not None and abs((t - (adesso - timedelta(minutes=3))).total_seconds()) < 1


def test_attivita_locale_ordina_per_data_dei_file_non_della_cartella(tmp_path):
    from datetime import datetime, timedelta, timezone
    from usageai import adattivo
    adesso = datetime(2026, 12, 1, 12, 0, tzinfo=timezone.utc)
    claude = tmp_path / "projects"
    for i in range(250):
        _log(claude / f"p{i:03d}" / "s.jsonl", adesso - timedelta(hours=3))
        _data_cartella(claude / f"p{i:03d}", adesso - timedelta(hours=3))
    attivo = claude / "p-attivo" / "sessione.jsonl"
    _log(attivo, adesso - timedelta(minutes=30))
    _data_cartella(attivo.parent, adesso - timedelta(minutes=30))   # sessione appena creata: cartella recente
    memoria: dict = {}
    t = adattivo.attivita_locale(adesso, [claude], [], tz=timezone.utc, memoria=memoria)
    assert abs((t - (adesso - timedelta(minutes=30))).total_seconds()) < 1
    assert memoria[str(attivo.parent)] == pytest.approx((adesso - timedelta(minutes=30)).timestamp())
    # Dopo: la sessione continua (il file cresce, la cartella resta vecchia) e le cartelle degli altri progetti
    # cambiano data (file tolti o rinominati). Con l'ordine per data della cartella p-attivo finirebbe oltre il
    # limite; con la data del suo .jsonl visto al controllo prima resta in testa.
    dopo = adesso + timedelta(minutes=20)
    _log(attivo, dopo - timedelta(minutes=1))
    _data_cartella(attivo.parent, adesso - timedelta(days=3))
    for i in range(250):
        _data_cartella(claude / f"p{i:03d}", adesso - timedelta(hours=1))
    t = adattivo.attivita_locale(dopo, [claude], [], tz=timezone.utc, memoria=memoria)
    assert abs((t - (dopo - timedelta(minutes=1))).total_seconds()) < 1
    senza_memoria = adattivo.attivita_locale(dopo, [claude], [], tz=timezone.utc, memoria={})
    assert senza_memoria is not None and senza_memoria < dopo - timedelta(hours=1)   # la prova: serve la memoria
    # la memoria tiene solo i progetti che ci sono ancora
    import shutil
    shutil.rmtree(attivo.parent)
    adattivo.attivita_locale(dopo, [claude], [], tz=timezone.utc, memoria=memoria)
    assert str(attivo.parent) not in memoria and len(memoria) <= 250


def test_attivita_locale_limite_per_claude_e_per_codex(tmp_path):
    from datetime import datetime, timedelta, timezone
    from usageai import adattivo
    adesso = datetime(2026, 12, 1, 12, 0, tzinfo=timezone.utc)
    claude, codex = tmp_path / "projects", tmp_path / "codex"
    for i in range(10):
        _log(claude / "p" / f"s{i}.jsonl", adesso - timedelta(hours=1))
        _log(codex / "sessions" / "2026" / "12" / "01" / f"r{i}.jsonl", adesso - timedelta(hours=2))
    assert adattivo.attivita_locale(adesso, [claude], [codex], limite=0, tz=timezone.utc, memoria={}) is None
    # limite 3: 3 file di Claude Code e 3 di Codex
    t = adattivo.attivita_locale(adesso, [], [codex], limite=3, tz=timezone.utc, memoria={})
    assert abs((t - (adesso - timedelta(hours=2))).total_seconds()) < 1
    t = adattivo.attivita_locale(adesso, [claude], [codex], limite=3, tz=timezone.utc, memoria={})
    assert abs((t - (adesso - timedelta(hours=1))).total_seconds()) < 1
