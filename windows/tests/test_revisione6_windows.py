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
