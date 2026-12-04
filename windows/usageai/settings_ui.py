"""Finestra Impostazioni (tkinter, incluso in Python): una scheda per gli avvisi e una per servizio.

Ogni avviso e ogni servizio ha il suo interruttore.
"""
from __future__ import annotations

import logging
import math
from dataclasses import replace

import tkinter as tk
from tkinter import messagebox, ttk

from . import tkicona
from .core import Settings, parse_thresholds
from .workdays import WORK_DAY_OPTIONS


def _claude_code_box(tab, row: int) -> None:
    """Mod. 9: «Collega a Claude Code» / «Scollega». Cambia ~/.claude/settings.json solo premendo i pulsanti."""
    from datetime import datetime, timezone

    from . import statusline, storage

    box = ttk.Frame(tab)
    box.grid(row=row, column=0, sticky="we", pady=(10, 0))
    ttk.Separator(box).grid(row=0, column=0, columnspan=2, sticky="we", pady=(0, 8))
    ttk.Label(box, text="Claude Code (facoltativo)", font=("Segoe UI", 9, "bold")).grid(
        row=1, column=0, columnspan=2, sticky="w")
    ttk.Label(box, text="Se usi Claude Code, UsageAI può leggere i limiti dalla sua barra di stato: si aggiornano "
                        "a ogni messaggio e restano visibili anche quando il sessionKey scade. Non usa il login di "
                        "Claude Code. La barra di prima continua a essere mostrata.",
              foreground="#444", wraplength=430, justify="left").grid(row=2, column=0, columnspan=2, sticky="w")
    status = tk.StringVar(master=box)

    def update_status():
        try:
            status.set("Stato: " + statusline.link_status(statusline.settings_file()))
        except Exception:
            status.set("Stato: sconosciuto")
    update_status()
    ttk.Label(box, textvariable=status).grid(row=3, column=0, columnspan=2, sticky="w", pady=(6, 0))

    def act(do):
        parent = tab.winfo_toplevel()
        try:
            msg = do()
        except (statusline.LinkError, ValueError, OSError) as e:
            messagebox.showerror("Claude Code", str(e), parent=parent)
        else:
            messagebox.showinfo("Claude Code", msg, parent=parent)
        update_status()

    def do_link():
        folder = storage.data_dir()
        command, bar = statusline.prepare_command(folder)   # copia l'exe piccolo della barra in %APPDATA%
        msg = statusline.link(statusline.settings_file(), folder, command, datetime.now(timezone.utc))
        if statusline.is_linked(statusline.settings_file(), folder):
            statusline.remove_old_bars(folder, keep=bar)
        return msg

    def do_unlink():
        return statusline.unlink(statusline.settings_file(), storage.data_dir())

    ttk.Button(box, text="Collega a Claude Code", command=lambda: act(do_link)).grid(
        row=4, column=0, sticky="w", pady=(6, 0))
    ttk.Button(box, text="Scollega", command=lambda: act(do_unlink)).grid(
        row=4, column=1, sticky="w", pady=(6, 0), padx=(8, 0))


def _copilot_login_box(tab, row: int, cred_var, client_id: str | None = None, post=None, start=None):
    """Mod. 11: «Accedi con GitHub» (codice di GitHub, device flow). Il token arriva nel campo della scheda e si
    salva cifrato con «Salva», come quello incollato. Senza client_id dell'OAuth App il riquadro non compare."""
    import threading
    import webbrowser

    from . import copilot_login

    cid = copilot_login.COPILOT_CLIENT_ID if client_id is None else client_id
    if not cid:
        return None
    box = ttk.Frame(tab)
    box.grid(row=row, column=0, sticky="we", pady=(10, 0))
    ttk.Separator(box).grid(row=0, column=0, columnspan=2, sticky="we", pady=(0, 8))
    ttk.Label(box, text="Accesso con il codice di GitHub", font=("Segoe UI", 9, "bold")).grid(
        row=1, column=0, columnspan=2, sticky="w")
    ttk.Label(box, text="Apri la pagina di GitHub, accedi e inserisci il codice. UsageAI riceve un token che legge "
                        "solo il tuo profilo (permesso read:user) e lo salva cifrato.",
              foreground="#444", wraplength=430, justify="left").grid(row=2, column=0, columnspan=2, sticky="w")
    outcome = tk.StringVar(master=box)
    ttk.Label(box, textvariable=outcome).grid(row=4, column=0, columnspan=2, sticky="w", pady=(6, 0))
    run = start or (lambda f: threading.Thread(target=f, daemon=True).start())

    def open_dialog():
        cancel = threading.Event()
        win = tk.Toplevel(box)
        win.title("Copilot: accesso con GitHub")
        win.resizable(False, False)
        code_var = tk.StringVar(master=win, value="Codice: …")
        state = tk.StringVar(master=win, value="Richiesta del codice a GitHub…")
        uri = {"url": "https://github.com/login/device", "code": ""}
        ttk.Label(win, textvariable=code_var, font=("Segoe UI", 14, "bold")).grid(
            row=0, column=0, columnspan=3, padx=12, pady=(12, 4))
        ttk.Label(win, textvariable=state, wraplength=360).grid(row=1, column=0, columnspan=3, padx=12, pady=4)

        def copy_code():
            if uri["code"]:
                win.clipboard_clear()
                win.clipboard_append(uri["code"])

        def close():
            cancel.set()
            win.destroy()

        def on_destroy(event):
            # Anche quando si chiude tutta la finestra Impostazioni: l'attesa nel thread si ferma.
            if event.widget is win:
                cancel.set()

        ttk.Button(win, text="Apri la pagina", command=lambda: webbrowser.open(uri["url"])).grid(
            row=2, column=0, padx=(12, 4), pady=12)
        ttk.Button(win, text="Copia codice", command=copy_code).grid(row=2, column=1, padx=4, pady=12)
        ttk.Button(win, text="Annulla", command=close).grid(row=2, column=2, padx=(4, 12), pady=12)
        win.protocol("WM_DELETE_WINDOW", close)
        win.bind("<Destroy>", on_destroy, add="+")

        def ui(f):
            """Aggiorna l'interfaccia dal thread dell'attesa; niente dopo la chiusura della finestra."""
            def safe():
                if cancel.is_set():
                    return
                try:
                    f()
                except tk.TclError:
                    pass   # finestra chiusa nel frattempo
            if cancel.is_set():
                return
            try:
                box.after(0, safe)
            except (RuntimeError, tk.TclError):
                pass   # finestra già chiusa

        def show_code(code):
            def f():
                uri["url"], uri["code"] = code.verification_uri, code.user_code
                if win.winfo_exists():
                    code_var.set(f"Codice: {code.user_code}")
                    state.set("In attesa della conferma…")
            ui(f)

        def done(token):
            def f():
                cred_var.set(token)
                outcome.set("Accesso fatto: premi Salva per salvare il token")
                if win.winfo_exists():
                    win.destroy()
            ui(f)

        def failed(message):
            def f():
                outcome.set(message)
                if win.winfo_exists():
                    state.set(message)
            ui(f)

        def work():
            try:
                token = copilot_login.login(cid, post=post or copilot_login.post_form, on_code=show_code,
                                            cancelled=cancel.is_set)
            except copilot_login.LoginError as e:
                failed(str(e))
            except Exception as e:   # mai un errore non gestito nel thread
                failed(f"Accesso non riuscito: {type(e).__name__}")
            else:
                if token:
                    done(token)

        run(work)

    ttk.Button(box, text="Accedi con GitHub", command=open_dialog).grid(row=3, column=0, sticky="w", pady=(6, 0))
    return box


def open_settings(settings: Settings, providers, configured: dict, auto: dict, autostart: bool,
                  on_save, _autoclose_ms: int | None = None) -> None:
    """Blocca finché la finestra è aperta.

    on_save(settings, credentials, autostart): credentials = {id_servizio: valore nuovo, o None per rimuovere}
    con dentro solo i servizi modificati. I servizi spenti stanno in settings.disabled_providers.
    """
    root = tk.Tk()
    tkicona.imposta_icona(root)   # rev. 6: icona di UsageAI, non la piuma di Tk
    if _autoclose_ms:          # solo per il test automatico su GitHub Actions
        root.after(_autoclose_ms, root.destroy)
    root.title("UsageAI · Impostazioni")
    root.resizable(False, False)
    try:
        root.attributes("-topmost", True)
    except tk.TclError:
        pass

    outer = ttk.Frame(root, padding=10)
    outer.grid()
    nb = ttk.Notebook(outer)
    nb.grid(row=0, column=0, sticky="nsew")

    # ---- scheda Avvisi ----
    alerts = ttk.Frame(nb, padding=12)
    nb.add(alerts, text="Avvisi")
    r = 0

    def check(text, value, pad=8):
        nonlocal r
        var = tk.BooleanVar(master=root, value=value)
        ttk.Checkbutton(alerts, text=text, variable=var).grid(row=r, column=0, columnspan=2, sticky="w", pady=(pad, 0))
        r += 1
        return var

    def entry(label, value):
        nonlocal r
        ttk.Label(alerts, text=label).grid(row=r, column=0, sticky="w", pady=2, padx=(24, 0))
        var = tk.StringVar(master=root, value=value)
        ttk.Entry(alerts, textvariable=var, width=16).grid(row=r, column=1, sticky="w", pady=2, padx=(8, 0))
        r += 1
        return var

    def note(text):
        nonlocal r
        ttk.Label(alerts, text=text, foreground="#666", wraplength=440).grid(
            row=r, column=0, columnspan=2, sticky="w", padx=(24, 0))
        r += 1

    def pair(label1, value1, label2, value2):
        """Due campi sulla stessa riga (mod. 5 e 38): la finestra non si ridimensiona e così resta bassa."""
        nonlocal r
        row = ttk.Frame(alerts)
        row.grid(row=r, column=0, columnspan=2, sticky="w", pady=2, padx=(24, 0))
        v1, v2 = tk.StringVar(master=root, value=value1), tk.StringVar(master=root, value=value2)
        ttk.Label(row, text=label1).grid(row=0, column=0, sticky="w")
        ttk.Entry(row, textvariable=v1, width=5).grid(row=0, column=1, sticky="w", padx=(6, 16))
        ttk.Label(row, text=label2).grid(row=0, column=2, sticky="w")
        ttk.Entry(row, textvariable=v2, width=5).grid(row=0, column=3, sticky="w", padx=(6, 0))
        r += 1
        return v1, v2

    notif_var = check("Notifiche attive (interruttore generale)", settings.notifications_enabled, pad=0)
    short_var = check("Soglie delle sessioni brevi (es. 5 ore)", settings.short_enabled)
    ts = entry("Soglie (%)", ", ".join(map(str, settings.thresholds_short)))
    long_var = check("Soglie dei periodi lunghi (settimana o mese)", settings.long_enabled)
    tl = entry("Soglie (%)", ", ".join(map(str, settings.thresholds_long)))
    note("Più soglie separate da virgola, es. 50, 75, 90.")
    pace_var = check("Avviso sul ritmo: periodo lungo consumato più veloce del tempo passato", settings.pace_enabled)
    margin = entry("…oltre quanti punti di anticipo (vale anche per la Previsione)", str(settings.pace_margin))
    forecast_var = check("Previsione: avviso quando al ritmo attuale finisci prima del reset (periodi lunghi)",
                         settings.forecast_enabled)
    # mod. 3: giorni di uso a settimana
    ttk.Label(alerts, text="Giorni di uso a settimana").grid(row=r, column=0, sticky="w", pady=(8, 0))
    wd_labels = [label for _, label in WORK_DAY_OPTIONS]
    wd_values = [n for n, _ in WORK_DAY_OPTIONS]
    work_days_var = tk.StringVar(master=root, value=wd_labels[wd_values.index(settings.work_days)]
                                 if settings.work_days in wd_values else wd_labels[0])
    ttk.Combobox(alerts, textvariable=work_days_var, values=wd_labels, state="readonly", width=18).grid(
        row=r, column=1, sticky="w", pady=(8, 0), padx=(8, 0))
    r += 1
    note("Ritmo, previsione e quota giornaliera dei periodi lunghi contano solo questi giorni.")
    daily_var = check("Quota giornaliera: 100% / giorni (di uso) del periodo (settimana = 14,29% al giorno, "
                      "lun-ven = 20%)",
                      settings.daily_enabled)
    auth_var = check("Avviso quando l'accesso a un servizio scade", settings.auth_alerts_enabled)
    expiry_var = check("Crediti in scadenza: avviso 3 giorni prima (Perplexity, reset di Codex e Grok)",
                       settings.expiry_alerts_enabled)   # mod. 52, 46 e 53
    balance_low = entry("Saldo prepagato basso sotto", f"{settings.balance_low:g}".replace(".", ","))   # mod. 14
    # mod. 43: riserva dei periodi lunghi, una per tutti i servizi
    ttk.Label(alerts, text="Riserva settimanale (periodi lunghi)").grid(row=r, column=0, sticky="w", pady=(8, 0))
    reserve_labels = {0: "Nessuna", 10: "10%", 20: "20%", 30: "30%"}
    reserve_var = tk.StringVar(master=root, value=reserve_labels.get(settings.reserve_pct, "Nessuna"))
    ttk.Combobox(alerts, textvariable=reserve_var, values=list(reserve_labels.values()), state="readonly",
                 width=18).grid(row=r, column=1, sticky="w", pady=(8, 0), padx=(8, 0))
    r += 1
    note("Avviso quando mancano 5 punti alla riserva e quando ci entri.")
    roomy_var = check("Molto spazio nella sessione: avviso a metà sessione se sei sotto il 15%",
                      settings.roomy_alerts_enabled)   # mod. 58
    weekly_var = check("Riepilogo del lunedì (dalle 8)", settings.weekly_summary_enabled)   # mod. 44
    reset_var = check("Avviso di reset: una finestra quasi esaurita è di nuovo disponibile",
                      settings.reset_alerts_enabled)
    status_var = check("Stato dei servizi: pallino giallo o rosso quando un servizio ha problemi in corso",
                       settings.status_enabled)   # mod. 8
    status_alert_var = check("Notifica quando inizia un disservizio grave", settings.status_alerts_enabled)
    # Quota non usata prima del reset (mod. 5) e ore di silenzio (mod. 38)
    unused_var = check("Quota non usata: avviso quando una finestra sta per azzerarsi con molta quota libera",
                       settings.unused_alerts_enabled)
    unused_long_h, unused_long_pct = pair("Settimana o mese: ore prima del reset", str(settings.unused_long_hours),
                                          "Settimana o mese: avvisa se resta più del (%)", str(settings.unused_long_pct))
    unused_short_min, unused_short_pct = pair("Sessione: minuti prima del reset", str(settings.unused_short_minutes),
                                              "Sessione: avvisa se resta più del (%)", str(settings.unused_short_pct))
    quiet_var = check("Ore di silenzio: di notte niente notifiche (tranne accesso scaduto ed esaurimento entro 1 ora)",
                      settings.quiet_enabled)
    quiet_start, quiet_end = pair("Dalle ore (0-23)", str(settings.quiet_start),
                                  "Alle ore (0-23)", str(settings.quiet_end))
    note("Gli avvisi della notte arrivano tutti insieme alla fine.")
    ttk.Separator(alerts).grid(row=r, column=0, columnspan=2, sticky="we", pady=10)
    r += 1
    ttk.Label(alerts, text="Controlla ogni (minuti)").grid(row=r, column=0, sticky="w")
    interval = tk.StringVar(master=root, value=str(settings.interval_min))
    ttk.Entry(alerts, textvariable=interval, width=16).grid(row=r, column=1, sticky="w", padx=(8, 0))
    r += 1
    adaptive_var = check("Adattivo: da 2 a 30 minuti secondo l'uso (al posto del numero qui sopra)",
                         settings.interval_adaptive, pad=4)   # mod. 32
    note("2 min dopo un clic sull'icona o «Aggiorna ora», 5 min nell'ora dopo o se Claude Code o Codex stanno "
         "lavorando, 15 min fino a 4 ore, poi 30 min; 30 min anche a batteria o con il PC inattivo da più di un'ora.")
    server_var = check(f"Server locale: valori in JSON su http://127.0.0.1:{settings.server_port}/usage "
                       "(solo questo PC)", settings.server_enabled)   # mod. 33
    server_port = entry("Porta", str(settings.server_port))
    note("Nessuna credenziale nel JSON. Il server risponde solo a programmi su questo PC.")

    def prezzi_personali():   # mod. 59
        from . import prezzi, storage
        try:
            prezzi.apri_personali(storage.data_dir())
        except OSError as e:
            messagebox.showerror("Prezzi personalizzati", str(e), parent=root)
    ttk.Button(alerts, text="Prezzi personalizzati…", command=prezzi_personali).grid(
        row=r, column=0, sticky="w", pady=(6, 0), padx=(24, 0))
    r += 1
    note("Costo stimato: i prezzi arrivano dalla repo (pricing.json) ogni 6 ore; i tuoi in prezzi_personali.json "
         "valgono prima. Per tornare ai predefiniti cancella il file.")
    auto_var = check("Avvia con Windows", autostart)
    record_var = check("Salva le risposte dei servizi con campi nuovi (pulite da token ed email) "
                       "per migliorare l'app", settings.record_responses)
    # mod. 31: icona con il numero oppure con due barrette (sessione sopra, periodo lungo sotto)
    icon_styles = {"numero": "Numero: % della finestra più critica",
                   "barrette": "Due barrette: sessione sopra, periodo lungo sotto"}
    ttk.Label(alerts, text="Icona nella barra").grid(row=r, column=0, sticky="w", pady=(8, 0))
    icon_var = tk.StringVar(master=root, value=icon_styles.get(settings.icon_style, icon_styles["numero"]))
    ttk.Combobox(alerts, textvariable=icon_var, values=list(icon_styles.values()), state="readonly",
                 width=48).grid(row=r, column=1, sticky="w", pady=(8, 0), padx=(8, 0))
    r += 1
    note("Numero: la finestra più critica (prima l'esaurita, poi quella che finisce prima del reset, poi la più "
         "alta); colore dalla finestra più consumata (arancione dal 60%, rosso dall'85%). Barrette: "
         "periodo lungo = settimana o mese; verde sotto il 50%, arancione dal 50%, rosso dall'80%.")
    # mod. 12: costo stimato dai log locali e cambio $/€
    cost_var = check("Costo stimato dai log di Claude Code e Codex (solo su questo PC)", settings.cost_enabled)
    cambio = entry("Cambio: 1 $ = … €", f"{settings.eur_per_usd:g}".replace(".", ","))

    def cambio_valore() -> float:
        try:
            return float(cambio.get().strip().replace(",", "."))
        except ValueError:
            raise ValueError("Cambio: un numero fra 0,5 e 2") from None

    # ---- una scheda per servizio ----
    cred_vars: dict[str, tk.StringVar] = {}
    remove_vars: dict[str, tk.BooleanVar] = {}
    enabled_vars: dict[str, tk.BooleanVar] = {}
    richiesta_vars: dict[str, tuple] = {}   # mod. 10: servizi attivati solo dalla spunta (Gemini CLI)
    for p in providers:
        has = configured.get(p.id) or auto.get(p.id)
        on = p.id not in settings.disabled_providers
        tab = ttk.Frame(nb, padding=12)
        nb.add(tab, text=p.name + (" ✓" if has and on else (" ⏸" if has else "")))
        ev = tk.BooleanVar(master=root, value=on)
        ttk.Checkbutton(tab, text=f"Controlla {p.name}", variable=ev).grid(row=0, column=0, sticky="w")
        enabled_vars[p.id] = ev
        su_richiesta = getattr(p, "su_richiesta", None)
        if su_richiesta:
            status = ("Attivo: usa il login trovato su questo PC." if configured.get(p.id)
                      else "Spento: metti la spunta qui sotto per attivarlo.")
        elif configured.get(p.id):
            status = "Configurato. Lascia vuoto il campo per non cambiare la credenziale."
        elif auto.get(p.id):
            status = "Trovato da solo su questo PC: non serve fare nulla."
        else:
            status = "Non configurato: incolla la credenziale per attivarlo."
        ttk.Label(tab, text=status, foreground="#2e7d32" if has else "#666").grid(
            row=1, column=0, sticky="w", pady=(6, 0))
        if su_richiesta:   # mod. 10: niente da incollare, solo la spunta (spenta di default)
            sv = tk.BooleanVar(master=root, value=bool(configured.get(p.id)))
            ttk.Checkbutton(tab, text=getattr(p, "su_richiesta_testo", "Attiva"), variable=sv).grid(
                row=3, column=0, sticky="w", pady=(10, 0))
            richiesta_vars[p.id] = (sv, su_richiesta)
        else:
            ttk.Label(tab, text=p.credential_label).grid(row=2, column=0, sticky="w", pady=(10, 0))
            var = tk.StringVar(master=root)
            ttk.Entry(tab, textvariable=var, show="•", width=56).grid(row=3, column=0, sticky="we", pady=2)
            cred_vars[p.id] = var
        ttk.Label(tab, text=p.help, foreground="#444", justify="left", wraplength=430).grid(
            row=4, column=0, sticky="w", pady=(6, 0))
        if configured.get(p.id) and not su_richiesta:
            rv = tk.BooleanVar(master=root, value=False)
            ttk.Checkbutton(tab, text="Cancella la credenziale salvata", variable=rv).grid(
                row=5, column=0, sticky="w", pady=(10, 0))
            remove_vars[p.id] = rv
        ttk.Label(tab, text="Togliendo la spunta in alto il servizio non viene più controllato, ma la credenziale "
                            "resta salvata. La credenziale sta nella Gestione credenziali di Windows e viene "
                            "mandata solo al sito del servizio.",
                  foreground="#888", wraplength=430).grid(row=6, column=0, sticky="w", pady=(10, 0))
        if p.id == "claude":
            _claude_code_box(tab, 7)   # mod. 9
        if p.id == "copilot":
            _copilot_login_box(tab, 8, cred_vars[p.id])   # mod. 11

    # ---- scheda Account (mod. 20 e 60, D14): account in più dello stesso servizio ----
    from . import conti
    acc_tab = ttk.Frame(nb, padding=12)
    nb.add(acc_tab, text="Account")
    ttk.Label(acc_tab, text=f"Account in più dello stesso servizio (es. Claude «Lavoro»): fino a {conti.MAX_ACCOUNTS} "
                            "per servizio, compreso il principale. Ognuno ha poi una sua scheda, dove si cambia la "
                            "credenziale. Le credenziali stanno nella Gestione credenziali di Windows.",
              wraplength=430, justify="left").grid(row=0, column=0, columnspan=2, sticky="w")
    nomi = {p.id: p.name for p in providers}
    togli_vars: dict[str, tk.BooleanVar] = {}
    acc_row = 1
    for acc in conti.parse_accounts(settings.accounts):
        pid = conti.account_id(acc["service"], acc["n"])
        tv = tk.BooleanVar(master=root, value=False)
        ttk.Checkbutton(acc_tab, text=f"Togli «{nomi.get(acc['service'], acc['service'])} · {acc['name']}»",
                        variable=tv).grid(row=acc_row, column=0, columnspan=2, sticky="w", pady=(6, 0))
        togli_vars[pid] = tv
        acc_row += 1
    if not togli_vars:
        ttk.Label(acc_tab, text="Nessun account in più.", foreground="#666").grid(
            row=acc_row, column=0, columnspan=2, sticky="w", pady=(6, 0))
        acc_row += 1
    ttk.Separator(acc_tab).grid(row=acc_row, column=0, columnspan=2, sticky="we", pady=10)
    ttk.Label(acc_tab, text="Aggiungi un account").grid(row=acc_row + 1, column=0, columnspan=2, sticky="w")
    # Solo i servizi che hanno già una credenziale (salvata o trovata sul PC).
    servizi_acc = [(p.name, p.id) for p in providers
                   if not conti.is_account_id(p.id) and p.id not in conti.SENZA_ACCOUNT
                   and (configured.get(p.id) or auto.get(p.id))]
    acc_service_var = tk.StringVar(master=root, value=servizi_acc[0][0] if servizi_acc else "")
    acc_name_var, acc_cred_var = tk.StringVar(master=root), tk.StringVar(master=root)
    for i, (label, widget) in enumerate((
            ("Servizio", ttk.Combobox(acc_tab, textvariable=acc_service_var, values=[n for n, _ in servizi_acc],
                                      state="readonly", width=30)),
            ("Nome (es. Lavoro)", ttk.Entry(acc_tab, textvariable=acc_name_var, width=32)),
            ("Credenziale", ttk.Entry(acc_tab, textvariable=acc_cred_var, show="•", width=32)))):
        ttk.Label(acc_tab, text=label).grid(row=acc_row + 2 + i, column=0, sticky="w", pady=2)
        widget.grid(row=acc_row + 2 + i, column=1, sticky="w", pady=2, padx=(8, 0))
    ttk.Label(acc_tab, text="Nome: da 1 a 20 caratteri, senza : ; , =. L'account si aggiunge con «Salva». "
                            "Il login trovato sul PC (CLI) vale solo per il principale: per un account in più "
                            "incolla la sua credenziale.",
              foreground="#888", wraplength=430, justify="left").grid(
        row=acc_row + 5, column=0, columnspan=2, sticky="w", pady=(10, 0))
    account_creds: dict = {}

    def scheda_account() -> list[dict]:
        """Account dopo «Salva» (ValueError con il messaggio se i dati non vanno); le credenziali in account_creds."""
        sid = next((pid for name, pid in servizi_acc if name == acc_service_var.get()), None)
        nuovi, c = conti.applica_scheda(settings.accounts, {pid for pid, v in togli_vars.items() if v.get()},
                                        sid, acc_name_var.get(), acc_cred_var.get())
        account_creds.clear()
        account_creds.update(c)
        return nuovi

    def save():
        try:
            # replace: i campi che questa finestra non mostra restano come sono (es. reset_alerts_enabled).
            new = replace(
                settings,
                notifications_enabled=notif_var.get(),
                short_enabled=short_var.get(),
                thresholds_short=parse_thresholds(ts.get()),
                long_enabled=long_var.get(),
                thresholds_long=parse_thresholds(tl.get()),
                pace_enabled=pace_var.get(),
                pace_margin=int(margin.get()),
                forecast_enabled=forecast_var.get(),
                work_days=wd_values[wd_labels.index(work_days_var.get())] if work_days_var.get() in wd_labels else 7,
                daily_enabled=daily_var.get(),
                auth_alerts_enabled=auth_var.get(),
                expiry_alerts_enabled=expiry_var.get(),   # mod. 52
                balance_low=_decimal(balance_low.get()),   # mod. 14
                reserve_pct=next((k for k, v in reserve_labels.items() if v == reserve_var.get()), -1),   # mod. 43
                roomy_alerts_enabled=roomy_var.get(),   # mod. 58
                weekly_summary_enabled=weekly_var.get(),   # mod. 44
                reset_alerts_enabled=reset_var.get(),
                status_enabled=status_var.get(),   # mod. 8
                status_alerts_enabled=status_alert_var.get(),
                unused_alerts_enabled=unused_var.get(),
                unused_long_hours=int(unused_long_h.get()),
                unused_long_pct=int(unused_long_pct.get()),
                unused_short_minutes=int(unused_short_min.get()),
                unused_short_pct=int(unused_short_pct.get()),
                quiet_enabled=quiet_var.get(),
                quiet_start=int(quiet_start.get()),
                quiet_end=int(quiet_end.get()),
                disabled_providers=sorted(pid for pid, v in enabled_vars.items() if not v.get()),
                interval_min=int(interval.get()),
                interval_adaptive=adaptive_var.get(),   # mod. 32
                server_enabled=server_var.get(),   # mod. 33
                server_port=int(server_port.get()) if server_port.get().strip().isdigit() else 0,
                record_responses=record_var.get(),
                icon_style=next((k for k, v in icon_styles.items() if v == icon_var.get()), "numero"),
                cost_enabled=cost_var.get(),   # mod. 12
                eur_per_usd=cambio_valore(),
                accounts=scheda_account(),   # mod. 20 e 60
            )
            if not 1 <= new.pace_margin <= 50:
                raise ValueError("Il margine sul ritmo va da 1 a 50 punti.")
            if not 1 <= new.interval_min <= 60:
                raise ValueError("L'intervallo va da 1 a 60 minuti.")
            if not 1024 <= new.server_port <= 65535:   # mod. 33
                raise ValueError("Porta: un numero da 1024 a 65535")
            if not 0.5 <= new.eur_per_usd <= 2:   # mod. 12 (anche NaN e infinito)
                raise ValueError("Cambio: un numero fra 0,5 e 2")
            if not 1 <= new.unused_long_hours <= 48:
                raise ValueError("Ore prima del reset: da 1 a 48")
            if not (1 <= new.unused_long_pct <= 99 and 1 <= new.unused_short_pct <= 99):
                raise ValueError("Percentuale libera: da 1 a 99")
            if not 5 <= new.unused_short_minutes <= 240:
                raise ValueError("Minuti prima del reset: da 5 a 240")
            if not (0 <= new.quiet_start <= 23 and 0 <= new.quiet_end <= 23 and new.quiet_start != new.quiet_end):
                raise ValueError("Ore di silenzio: ore da 0 a 23, inizio diverso dalla fine")
            if not (math.isfinite(new.balance_low) and 0 <= new.balance_low <= 10000):   # mod. 14
                raise ValueError("Saldo basso: un numero da 0 a 10000")
            if new.reserve_pct not in (0, 10, 20, 30):   # mod. 43
                raise ValueError("Riserva: 0, 10, 20 o 30")
        except ValueError as e:
            msg = str(e) if "invalid literal" not in str(e) else "Usa solo numeri interi."
            messagebox.showerror("Valore non valido", msg, parent=root)
            return
        creds: dict[str, str | None] = {}
        for pid, (sv, valore) in richiesta_vars.items():   # mod. 10: spunta messa (salva) o tolta (cancella)
            if sv.get() != bool(configured.get(pid)):
                creds[pid] = valore if sv.get() else None
        for pid, var in cred_vars.items():
            value = var.get().strip()
            if value:
                creds[pid] = value
            elif pid in remove_vars and remove_vars[pid].get():
                creds[pid] = None
        creds.update(account_creds)   # mod. 20 e 60: credenziali degli account aggiunti (None = account tolto)
        try:
            on_save(new, creds, auto_var.get())
        except Exception as e:
            logging.getLogger("usageai").exception("salvataggio delle Impostazioni non riuscito")
            messagebox.showerror("Salvataggio non riuscito",
                                 f"{type(e).__name__}: {e}\nI dettagli sono in usageai.log.", parent=root)
            return
        root.destroy()

    btns = ttk.Frame(outer)
    btns.grid(row=1, column=0, sticky="e", pady=(10, 0))
    ttk.Button(btns, text="Annulla", command=root.destroy).grid(row=0, column=0, padx=4)
    ttk.Button(btns, text="Salva", command=save).grid(row=0, column=1)
    root.bind("<Return>", lambda _e: save())
    # Al primo avvio apro direttamente la scheda di Claude.
    if not any(configured.values()) and not any(auto.values()):
        nb.select(1)
    root.mainloop()


def _decimal(text: str) -> float:
    """Numero scritto con la virgola o con il punto (mod. 14); NaN se non è un numero, così la convalida lo rifiuta."""
    try:
        return float(text.strip().replace(",", "."))
    except ValueError:
        return math.nan
