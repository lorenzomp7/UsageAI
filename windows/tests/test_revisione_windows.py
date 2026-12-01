"""Correzioni della revisione indipendente (mod. 32, 33, 59, 48, 47, 10), solo Windows."""
import threading
import time
from types import SimpleNamespace

import pytest

from usageai import riquadro
from usageai.core import Settings


# ---------- mod. 48: riquadro ----------

def _riquadro_acceso(app, attesa=1.0):
    """Avvia il riquadro vero e aspetta che sia aperto; salta il test senza display."""
    riquadro.avvia(app)
    time.sleep(attesa)
    if not app.settings.hud_enabled or not riquadro.attivo():   # nessun display: il riquadro si spegne da solo
        pytest.skip("nessun display")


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
        assert riquadro.attivo()   # il riquadro è rimasto acceso
    finally:
        _spegni_riquadro(app)


def test_riquadro_spento_e_riacceso_subito_resta_acceso():
    pytest.importorskip("tkinter")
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
        time.sleep(1.0)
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
