"""Riquadro sempre in primo piano (mod. 48, solo Windows): le 3 finestre più critiche in un piccolo riquadro scuro.

Idea di Token View («HUD»). Un thread con il suo tk.Tk() (come le altre finestre dell'app), senza bordi, sopra
alle altre finestre, trasparente al 90%. Ogni 5 secondi rilegge app.all_windows() (nessun aggancio al ciclo dei
controlli). Si trascina con il mouse e la posizione resta (hud_x, hud_y); doppio clic su una riga apre la pagina
del consumo di quel servizio. Nessuna credenziale: solo nomi, percentuali e reset.
"""
from __future__ import annotations

import logging
import sys
import threading
import webbrowser
from datetime import datetime, timezone

from .core import PROVIDER_NAMES, Window, round_pct
from .critical import critical_first

log = logging.getLogger("usageai")

TITOLO = "UsageAI · riquadro"
NESSUN_DATO = "UsageAI · nessun dato"
OGNI_MS = 5000
_TICK_MS = 250
ATTESA_S = 2.0   # spegni e riaccendi: quanto aspettare la chiusura del riquadro vecchio
_GIORNI = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]
_BREVI = {"Sessione 5 ore": "5 h", "Settimana": "sett.", "Mese": "mese"}


def etichetta_breve(label: str) -> str:
    """«Sessione 5 ore» → «5 h», «Settimana» → «sett.», «Mese» → «mese», «Finestra 3 ore» → «3 h»,
    «Finestra 2 giorni» → «2 g»; le altre restano (al massimo 18 caratteri)."""
    if label in _BREVI:
        return _BREVI[label]
    parti = label.split()
    if len(parti) == 3 and parti[0] == "Finestra" and parti[1].isdigit() and parti[2] in ("ore", "giorni"):
        return f"{parti[1]} {'h' if parti[2] == 'ore' else 'g'}"
    return label if len(label) <= 18 else label[:17] + "…"


def quando(resets_at: datetime | None, now: datetime, tz=None) -> str | None:
    """Il reset in breve: «42 min», «1 h 05» entro un giorno, «ven 09:00» entro 6 giorni, poi «05/12»."""
    if resets_at is None:
        return None
    s = int((resets_at - now).total_seconds())
    if s <= 0:
        return "reset in corso"
    h, m = s // 3600, s % 3600 // 60
    if h == 0:
        return f"{m} min"
    if h < 24:
        return f"{h} h {m:02d}"
    local = resets_at.astimezone(tz)
    if h < 24 * 6:
        return f"{_GIORNI[local.weekday()]} {local:%H:%M}"
    return f"{local.day:02d}/{local.month:02d}"


def scelte(windows: list[Window], now: datetime, n: int = 3) -> list[Window]:
    """Le n finestre più critiche (stesso ordine dell'icona: critical_first), senza righe informative."""
    return critical_first(windows, now)[:max(0, n)]


def riga(w: Window, now: datetime, tz=None) -> str:
    parti = [f"{PROVIDER_NAMES.get(w.provider, w.provider)} {etichetta_breve(w.label)}", f"{round_pct(w.utilization)}%"]
    q = quando(w.resets_at, now, tz)
    if q:
        parti.append(q)
    return " · ".join(parti)


def righe(windows: list[Window], now: datetime, n: int = 3, tz=None) -> list[str]:
    """Le righe del riquadro: «Claude 5 h · 82% · 1 h 05», «ChatGPT/Codex sett. · 63% · ven 09:00»;
    senza dati una sola riga «UsageAI · nessun dato»."""
    ws = scelte(windows, now, n)
    return [riga(w, now, tz) for w in ws] if ws else [NESSUN_DATO]


def limita(x: int, y: int, larghezza: int, altezza: int, schermo_l: int, schermo_a: int,
           schermo_x: int = 0, schermo_y: int = 0) -> tuple[int, int]:
    """Posizione dentro l'area (schermo_x, schermo_y, schermo_l, schermo_a): il riquadro resta tutto visibile.
    Con lo schermo virtuale di Windows l'area comprende tutti i monitor (anche a sinistra: x negativo)."""
    x = max(schermo_x, min(int(x), schermo_x + max(0, schermo_l - larghezza)))
    y = max(schermo_y, min(int(y), schermo_y + max(0, schermo_a - altezza)))
    return x, y


SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN, SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN = 76, 77, 78, 79


def schermo_virtuale(larghezza: int, altezza: int, metrica=None) -> tuple[int, int, int, int]:
    """(x, y, larghezza, altezza) dell'area di tutti i monitor: su Windows da GetSystemMetrics (SM_XVIRTUALSCREEN,
    SM_YVIRTUALSCREEN, SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN); altrove, o se la chiamata non riesce, lo schermo
    principale (0, 0, larghezza, altezza). `metrica` = GetSystemMetrics (per i test)."""
    if metrica is None and sys.platform == "win32":
        try:
            import ctypes
            metrica = ctypes.windll.user32.GetSystemMetrics
        except (AttributeError, OSError):
            metrica = None
    if metrica is not None:
        try:
            vx, vy, vl, va = (int(metrica(i)) for i in (SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN,
                                                        SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN))
            if vl > 0 and va > 0:
                return vx, vy, vl, va
        except Exception:
            pass
    return 0, 0, int(larghezza), int(altezza)


# ---------- finestra (tkinter) ----------

_lock = threading.Lock()
_stato: dict = {}   # {"thread": Thread, "stop": Event}


def attivo() -> bool:
    t = _stato.get("thread")
    return t is not None and t.is_alive()


def avvia_se_acceso(app) -> None:
    if getattr(app.settings, "hud_enabled", False):
        avvia(app)


def avvia(app, _autoclose_ms: int | None = None) -> None:
    with _lock:
        if attivo():
            vecchio, stop = _stato.get("thread"), _stato.get("stop")
            if stop is None or not stop.is_set():
                return
            # Spento e riacceso entro un tick (250 ms): il riquadro vecchio si sta chiudendo. Aspetto che finisca
            # e ne apro uno nuovo; se non finisce in tempo lo tengo acceso (stop tolto).
            vecchio.join(ATTESA_S)
            if vecchio.is_alive():
                stop.clear()
                return
        stop = threading.Event()
        t = threading.Thread(target=_thread, args=(app, stop, _autoclose_ms), name="usageai-riquadro", daemon=True)
        _stato.update(thread=t, stop=stop)
        t.start()


def ferma() -> None:
    with _lock:
        stop = _stato.get("stop")
        if stop is not None:
            stop.set()


def _apri_pagina(provider: str) -> None:
    from .app import USAGE_PAGES   # qui dentro: app.py importa questo modulo
    url = USAGE_PAGES.get(provider)
    if url:
        webbrowser.open(url)


def _thread(app, stop: threading.Event, _autoclose_ms: int | None) -> None:
    import gc
    try:
        _finestra(app, stop, _autoclose_ms)
    except Exception:
        log.exception("riquadro: errore, lo spengo")
        try:
            app.settings.hud_enabled = False
            from . import storage
            storage.save_settings(app.settings)
        except Exception:
            pass
    finally:
        # Tk va cancellato nel thread che l'ha creato (altrimenti «Tcl_AsyncDelete … wrong thread»): i cicli di
        # riferimenti fra la finestra e le sue funzioni si raccolgono qui, non nel thread principale.
        gc.collect()


def _finestra(app, stop: threading.Event, _autoclose_ms: int | None) -> None:
    import tkinter as tk

    from . import storage

    fondo, testo, tenue = "#1e1e1e", "#f0f0f0", "#9a9a9a"
    root = tk.Tk()
    # Il primo tk.Tk() diventa tkinter._default_root: le variabili senza master delle altre finestre (Impostazioni,
    # Storico, altro thread) finirebbero nell'interprete del riquadro e perderebbero le modifiche. Qui ogni widget
    # ha root come master, quindi la radice predefinita non serve.
    if getattr(tk, "_default_root", None) is root:
        tk._default_root = None
    root.title(TITOLO)
    root.overrideredirect(True)
    root.attributes("-topmost", True)
    try:
        root.attributes("-alpha", 0.9)
    except tk.TclError:
        pass
    root.configure(bg=fondo)
    if _autoclose_ms:          # solo per i test
        root.after(_autoclose_ms, stop.set)
    icona = None
    try:
        from PIL import ImageTk

        from .icon import render
        icona = ImageTk.PhotoImage(render(None, size=16), master=root)
        root.iconphoto(False, icona)
    except Exception:
        icona = None
    testa = tk.Label(root, text=" UsageAI", image=icona, compound="left", bg=fondo, fg=tenue,
                     font=("Segoe UI", 8, "bold"), anchor="w")
    testa.image = icona   # il riferimento resta, o tkinter la cancella
    testa.pack(fill="x", padx=8, pady=(4, 0))
    etichette = [tk.Label(root, text="", bg=fondo, fg=testo, font=("Segoe UI", 9), anchor="w") for _ in range(3)]
    for e in etichette:
        e.pack(fill="x", padx=8)
    tk.Frame(root, height=4, bg=fondo).pack()
    mostrate: list[Window] = []

    def aggiorna():
        nonlocal mostrate
        now = datetime.now(timezone.utc)
        try:
            ws = app.all_windows()
        except Exception:
            ws = []
        mostrate = scelte(ws, now)
        testi = righe(ws, now)
        for i, e in enumerate(etichette):
            if i < len(testi):
                e.configure(text=testi[i])
                e.pack(fill="x", padx=8)
            else:
                e.pack_forget()

    # posizione salvata (o in alto a destra), sempre dentro lo schermo
    aggiorna()
    root.update_idletasks()
    sl, sa = root.winfo_screenwidth(), root.winfo_screenheight()
    lw, la = root.winfo_reqwidth(), root.winfo_reqheight()
    x, y = getattr(app.settings, "hud_x", None), getattr(app.settings, "hud_y", None)
    if x is None or y is None:
        x, y = sl - lw - 24, 24   # in alto a destra dello schermo principale
    area = schermo_virtuale(sl, sa)   # (x, y, l, a) di tutti i monitor
    x, y = limita(x, y, lw, la, area[2], area[3], area[0], area[1])
    root.geometry(f"+{x}+{y}")

    presa = {"dx": 0, "dy": 0, "mosso": False}

    def premi(ev):
        presa["dx"], presa["dy"] = ev.x_root - root.winfo_x(), ev.y_root - root.winfo_y()
        presa["mosso"] = False

    def trascina(ev):
        presa["mosso"] = True
        vx, vy, vl, va = schermo_virtuale(root.winfo_screenwidth(), root.winfo_screenheight())
        nx, ny = limita(ev.x_root - presa["dx"], ev.y_root - presa["dy"], root.winfo_width(),
                        root.winfo_height(), vl, va, vx, vy)
        root.geometry(f"+{nx}+{ny}")

    def rilascia(_ev):
        if not presa["mosso"]:
            return
        app.settings.hud_x, app.settings.hud_y = root.winfo_x(), root.winfo_y()
        try:
            storage.save_settings(app.settings)
        except OSError:
            log.exception("riquadro: posizione non salvata")

    def doppio(i):
        def f(_ev):
            if i < len(mostrate):
                _apri_pagina(mostrate[i].provider)
        return f

    for wdg in [root, testa] + etichette:
        wdg.bind("<ButtonPress-1>", premi)
        wdg.bind("<B1-Motion>", trascina)
        wdg.bind("<ButtonRelease-1>", rilascia)
    for i, e in enumerate(etichette):
        e.bind("<Double-Button-1>", doppio(i))

    conta = {"ms": 0}

    def tick():
        if stop.is_set() or not getattr(app.settings, "hud_enabled", False):
            root.destroy()
            return
        conta["ms"] += _TICK_MS
        if conta["ms"] >= OGNI_MS:
            conta["ms"] = 0
            aggiorna()
        root.after(_TICK_MS, tick)

    root.after(_TICK_MS, tick)
    root.mainloop()
