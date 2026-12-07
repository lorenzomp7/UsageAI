"""App nella barra delle notifiche di Windows: controlla tutti i servizi configurati."""
from __future__ import annotations

import gc
import logging
import threading
import webbrowser
from datetime import datetime, timezone

from . import storage
from .core import (Window, evaluate, forget_last_util, format_reset, next_reset_check,   # mod. 4 e 57
                   round_pct, today_text)
from .critical import most_critical
from .forecast import forecast_text
from .history import enrich   # mod. 3 e 54
from .ritmo import pace_line   # mod. 2
from .icon import render
from . import saldi   # mod. 14 e 52
from . import dato_fermo, piu, prossimi_reset   # mod. 7, 43, 44, 49, 55, 58
from .providers import PROVIDERS, ApiError, AuthError
from . import quiet   # mod. 38
from . import stato   # mod. 8
from . import conti   # mod. 20 e 60
from .providers import base as providers_base
from .registra import Registratore
from . import diag, statusline, updater
from .icon_bars import bar_values, render_bars
from . import costi, storico   # mod. 12 e 21
from . import adattivo, prezzi, riquadro, server_locale   # mod. 32, 33, 59 e 48
from . import sessioni   # rev. 6: cookie separati per servizio e account

USAGE_PAGES = {
    "claude": "https://claude.ai/settings/usage",
    "codex": "https://chatgpt.com/codex/settings/usage",
    "gemini": "https://gemini.google.com/usage",
    "geminicli": "https://developers.google.com/gemini-code-assist/resources/quotas",   # mod. 10
    "antigravity": "https://antigravity.google",   # mod. 19, da confermare
    "cursor": "https://cursor.com/dashboard",
    "copilot": "https://github.com/settings/copilot",
    "opencode": "https://opencode.ai/console",
    "amp": "https://ampcode.com/settings",
    "windsurf": "https://windsurf.com/subscription/usage",   # da confermare
    "perplexity": "https://www.perplexity.ai/account/usage",
    "grok": "https://grok.com",
    "mistral": "https://admin.mistral.ai/subscription",
    "openrouter": "https://openrouter.ai/activity",
    "kimi": "https://www.kimi.com/code",
    "zai": "https://z.ai",
    "deepseek": "https://platform.deepseek.com",
    "moonshot": "https://platform.moonshot.ai/console",   # mod. 47
    "xai": "https://console.x.ai",
    "deepinfra": "https://deepinfra.com/dash/billing",
    "fal": "https://fal.ai/dashboard/billing",
}
log = logging.getLogger("usageai")


# Limiti del fumetto di Windows (NOTIFYICONDATA: szInfo WCHAR[256], szInfoTitle WCHAR[64]); oltre, pystray
# dà errore e la notifica non parte. Si contano le unità UTF-16, come fa Windows.
TRAY_TEXT_MAX = 255
TRAY_TITLE_MAX = 63
TRAY_TIP_MAX = 127   # szTip WCHAR[128], in unità UTF-16


def _utf16_len(s: str) -> int:
    return len(s.encode("utf-16-le")) // 2


def _fit(s: str, limit: int) -> str:
    """Taglia s a limit unità UTF-16, con «…» in fondo se serve."""
    if _utf16_len(s) <= limit:
        return s
    s = s[:limit]   # ogni carattere vale almeno 1 unità
    while s and _utf16_len(s) + 1 > limit:
        s = s[:-1]
    return s + "…"


def _default_http():
    from curl_cffi import requests as creq   # impronta TLS di Chrome: passa i controlli anti-bot
    return sessioni.SessioniPerServizio(lambda: creq.Session(impersonate="chrome"))   # rev. 6, S1


def _auto_credential(p):
    """auto_credential() che non ferma mai controlli, stato e Impostazioni (rev. 6)."""
    try:
        return p.auto_credential()
    except Exception:
        log.exception("%s: credenziale del PC non letta", getattr(p, "id", "?"))
        return None


class UsageApp:
    def __init__(self, providers=None, http=None, tray=None):
        self.providers = providers if providers is not None else PROVIDERS
        self.settings = storage.load_settings()
        self.state, self.caches = storage.load_state()
        self._con_account = providers is None   # mod. 20 e 60: elenco con gli account in più
        if self._con_account:
            self.providers = conti.con_account(PROVIDERS, self.settings)
        self._http = http
        self.windows: dict[str, list[Window]] = {}
        self.errors: dict[str, str] = {}
        self.general_error: str | None = None
        self.last_check: datetime | None = None
        self.auth_warned: set[str] = set()
        self._wake = threading.Event()
        self._stop = threading.Event()
        self._settings_open = threading.Lock()
        # Un controllo alla volta; il cambio di credenziale (finestra Impostazioni) aspetta il controllo in corso.
        self._check_lock = threading.RLock()
        self.tray = tray
        self.claude_session_ok = False       # mod. 9: l'ultimo controllo col sessionKey è riuscito
        self.claude_session_windows = None   # mod. 9: finestre di Claude lette col sessionKey
        self.claude_session_time = None      # mod. 9: quando sono state lette
        self.update_info = None              # mod. 35: build nuova trovata in update-windows.json
        self.ultima_interazione = None   # mod. 32: ultimo clic sull'icona, «Aggiorna ora» o salvataggio

    def enable_recording(self, folder=None) -> Registratore:
        """Salva (pulite) le risposte con campi nuovi, finché l'impostazione è accesa."""
        rec = Registratore(folder or storage.data_dir() / "registrazioni")

        def observe(url, text):
            if self.settings.record_responses:
                rec(url, text)
        providers_base.OSSERVATORI.append(observe)
        self.recorder = rec
        return rec

    def open_recordings(self, *_):
        folder = storage.data_dir() / "registrazioni"
        folder.mkdir(parents=True, exist_ok=True)
        try:
            import os
            os.startfile(str(folder))   # solo Windows
        except (AttributeError, OSError):
            webbrowser.open(folder.as_uri())

    @property
    def http(self):
        if self._http is None:
            self._http = _default_http()
        return self._http

    def active_providers(self):
        out = []
        for p in self.providers:
            if p.id in self.settings.disabled_providers:
                continue
            cred = storage.get_credential(p.id) or _auto_credential(p)
            if cred:
                out.append((p, cred))
        return out

    # ---------- controllo ----------

    def check_once(self) -> list:
        with self._check_lock:
            return self._check_once()

    def _check_once(self) -> list:
        active = self.active_providers()
        active_ids = {p.id for p, _ in active}
        for pid in list(self.windows):
            if pid not in active_ids:
                self.windows.pop(pid, None)
                self.errors.pop(pid, None)
        if not active and not statusline.has_data(self):   # mod. 9: basta la barra di Claude Code
            self.general_error = "Nessun servizio attivo: apri Impostazioni."
            self.deliver([], datetime.now(timezone.utc))   # mod. 38: la coda delle ore di silenzio si svuota lo stesso
            return []
        self.general_error = None
        now = datetime.now(timezone.utc)
        fresh: list[Window] = []

        for p, cred in active:
            try:
                ws = dato_fermo.timbra(p.fetch(cred, sessioni.per_servizio(self.http, p.id), self.caches.setdefault(p.id, {})), now)   # mod. 7
                self.windows[p.id] = ws
                fresh.extend(ws)
                self.errors.pop(p.id, None)
                self.auth_warned.discard(p.id)
            except AuthError as e:
                self.errors[p.id] = str(e)
                if p.id not in self.auth_warned:
                    self.auth_warned.add(p.id)
                    if self.settings.auth_alerts_enabled:
                        self.notify(f"UsageAI: accesso a {p.name} scaduto", str(e))
            except ApiError as e:
                self.errors[p.id] = str(e)
                log.warning("%s: %s", p.id, e)
            except Exception as e:
                self.errors[p.id] = f"Errore inatteso: {type(e).__name__}"
                log.exception("%s: errore inatteso", p.id)

        fresh = statusline.merge_into_app(self, fresh, now)   # mod. 9
        self.last_check = now
        storico.registra(storage.data_dir(), fresh, now)   # mod. 21
        alerts, self.state = evaluate(fresh, self.settings, self.state, now)
        try:
            alerts = alerts + saldi.avvisi(self, now)   # mod. 52
        except Exception:
            log.exception("avvisi dei saldi non calcolati")
        try:
            alerts = alerts + piu.avvisi(self, now)   # mod. 43, 44, 55, 58
        except Exception:
            log.exception("avvisi in più non calcolati")
        try:
            storage.save_state(self.state, self.caches)
        except OSError:
            log.exception("stato non salvato: gli avvisi partono lo stesso")
        self.deliver(alerts, now)   # mod. 5, 38
        return alerts

    def loop(self):
        while not self._stop.is_set():
            try:
                self.check_once()
                self.check_status()   # mod. 8
            except Exception:
                log.exception("errore inatteso")
                self.general_error = "Errore inatteso: vedi usageai.log"
            try:
                self.refresh_tray()
            except Exception:
                log.exception("icona non aggiornata")
            try:
                wait = self.next_wait()
            except Exception:
                log.exception("attesa non calcolata: riprovo fra 5 minuti")
                wait = 300.0
            self._wake.wait(wait)
            self._wake.clear()

    def next_wait(self) -> float:
        """Secondi fino al prossimo controllo. Con l'avviso di reset acceso (mod. 57) il controllo
        parte subito dopo il reset di una finestra quasi esaurita, invece di aspettare l'intervallo."""
        wait = adattivo.attesa_s(self, datetime.now(timezone.utc)) if self.settings.interval_adaptive else float(self.settings.interval_min * 60)   # mod. 32
        if self.settings.reset_alerts_enabled and self.settings.notifications_enabled:
            now = datetime.now(timezone.utc)
            at = next_reset_check(self.all_windows(), now, self.state)
            if at is not None:
                wait = min(wait, max(30.0, (at - now).total_seconds()))
        return wait

    def forget_provider(self, pid: str) -> None:
        """Credenziale cambiata (forse un altro account): dimentica le finestre mostrate e l'ultimo consumo
        del servizio, così il calo dal vecchio account non sembra un reset (mod. 4). Il resto dello stato resta.
        Per Claude dimentica anche i dati del sessionKey vecchio (mod. 9), sotto lo stesso lock di apply_live:
        un record della barra che arriva subito dopo non rimette le finestre del vecchio account. Per Copilot (e i
        suoi account) toglie pid dai già avvisati «oltre i crediti»: i proprietari configurati vengono dalle
        impostazioni (saldi._copilot_attivi), quindi è questo il momento in cui una credenziale tolta esce."""
        with self._check_lock:
            self.state = forget_last_util(self.state, pid)
            self.windows.pop(pid, None)
            if pid == "claude":
                statusline.forget_session(self)
            if conti.account_base(pid) == "copilot":   # credenziale di Copilot tolta o cambiata: forse un altro account
                saldi.dimentica_copilot(self.caches, {pid})
            try:
                storage.save_state(self.state, self.caches)
            except OSError:
                log.exception("stato non salvato")

    def forget_account(self, pid: str) -> None:
        """Account in più tolto o nuovo (mod. 20 e 60): dimentica stato, finestre, errore, storico, avvisi in coda
        delle ore di silenzio e «già avvisato» di Copilot oltre i crediti di pid, così un account aggiunto dopo con lo
        stesso numero non li eredita. Su Windows le notifiche sono fumetti dell'icona: non restano aperte, non c'è
        niente da cancellare."""
        if not conti.is_account_id(pid):
            return
        with self._check_lock:
            self.state = conti.senza_account(self.state, pid)
            self.windows.pop(pid, None)
            self.errors.pop(pid, None)
            self.auth_warned.discard(pid)
            # Copilot oltre i crediti: un account nuovo con lo stesso numero, anche nello stesso «Salva», ha il suo avviso
            saldi.dimentica_copilot(self.caches, {pid})
            storico.togli(storage.data_dir(), lambda k: conti.is_account_key(k, pid))
            queue, da_salvare = self._coda_silenzio()
            if getattr(self, "_quiet_non_letta", False):
                # rev. 7: silenzio.json non letto: le sue voci dell'account si tolgono alla prima lettura riuscita
                self._quiet_tolti = getattr(self, "_quiet_tolti", set()) | {pid}
            kept = [e for e in queue if not conti.is_account_key(e["key"], pid)]
            self._quiet_queue = kept
            if kept != queue or da_salvare:
                self._salva_coda_silenzio(kept)
            try:
                storage.save_state(self.state, self.caches)
            except OSError:
                log.exception("stato non salvato")

    def deliver(self, alerts: list, now: datetime) -> None:
        """Mostra gli avvisi di un controllo (mod. 38): nelle ore di silenzio solo quelli critici, gli altri
        restano in coda (silenzio.json) e alla fine arriva un solo riassunto. L'accesso scaduto non passa
        di qui: arriva subito. Con le notifiche spente non si mette in coda nulla."""
        if not self.settings.notifications_enabled:
            return
        queue, da_salvare = self._coda_silenzio()
        windows = [w for ws in self.windows.values() for w in ws]
        post, new_queue, flushed = quiet.route(alerts, queue, now, self.settings, windows=windows)
        for a in post:
            self.notify(a.title, a.text)
        s = quiet.summary(quiet.drop_stale(flushed, now))
        if s is not None and not self.notify(*s):
            new_queue = flushed   # riassunto non partito: la coda resta e si riprova al prossimo controllo
        self._quiet_queue = new_queue
        if new_queue != queue or da_salvare:
            self._salva_coda_silenzio(new_queue)

    # Rev. 7 (D49): coda delle ore di silenzio con silenzio.json che può non leggersi (antivirus, OneDrive all'avvio).
    # Da chiamare con _check_lock preso (deliver e forget_account). _quiet_queue e gli attributi «_quiet_…» (anche
    # _quiet_falliti, mod. 67) si leggono con getattr: alcuni test costruiscono l'app senza __init__.

    def _leggi_coda_silenzio(self) -> tuple[list[dict], bool]:
        """(silenzio.json senza le voci degli account tolti mentre non si leggeva, se ne ha tolte). Toglie il segno
        «non letta». CodaNonLetta se ancora non si legge."""
        dal_file = quiet.load_queue(storage.data_dir())
        tolti = getattr(self, "_quiet_tolti", set())
        pulita = [e for e in dal_file if not any(conti.is_account_key(e["key"], pid) for pid in tolti)]
        self._quiet_non_letta = False
        self._quiet_tolti = set()
        return pulita, pulita != dal_file

    def _coda_silenzio(self) -> tuple[list[dict], bool]:
        """(coda da usare adesso, se va salvata anche se il controllo non la cambia). Con la coda in memoria già letta
        la usa; altrimenti legge il file. Se non si legge la memoria resta marcata «non letta» e si riprova al
        controllo dopo; quando si legge le due code si uniscono (a parità di chiave vince la memoria). Dopo un
        salvataggio fallito (_quiet_da_salvare, revisione della rev. 7, P3) va salvata comunque."""
        da_rifare = getattr(self, "_quiet_da_salvare", False)
        memoria = getattr(self, "_quiet_queue", None)
        if memoria is not None and not getattr(self, "_quiet_non_letta", False):
            return memoria, da_rifare
        try:
            dal_file, ripulita = self._leggi_coda_silenzio()
        except quiet.CodaNonLetta as e:
            log.warning("coda delle ore di silenzio non letta, riprovo al prossimo controllo: %s", e)
            self._quiet_non_letta = True
            return list(memoria or []), False
        unita = quiet.unisci_coda(dal_file, memoria or [])
        return unita, da_rifare or ripulita or unita != dal_file

    def _salva_coda_silenzio(self, queue: list[dict]) -> None:
        """Salva la coda, ma mai sopra un silenzio.json che non è stato letto: prima lo rilegge e unisce; se ancora non
        si legge non scrive niente (la coda resta in memoria e si riprova al controllo dopo)."""
        if getattr(self, "_quiet_non_letta", False):
            try:
                dal_file, _ = self._leggi_coda_silenzio()
            except quiet.CodaNonLetta as e:
                log.warning("coda delle ore di silenzio non salvata, il file non si legge ancora: %s", e)
                return
            queue = quiet.unisci_coda(dal_file, queue)
            self._quiet_queue = queue
        falliti = getattr(self, "_quiet_falliti", 0)   # mod. 67 (N10): salvataggi falliti di fila
        try:
            quiet.save_queue(storage.data_dir(), queue)
        except OSError:
            if quiet.registro_salvataggio(falliti, riuscito=False) == "errore":
                log.exception("coda delle ore di silenzio non salvata: riprovo a ogni controllo, "
                              "nel registro solo questa volta e quando torna a funzionare")
            self._quiet_falliti = falliti + 1
            # Revisione della rev. 7 (P3): il file può avere ancora voci tolte (account tolto, avvisi già usciti):
            # si riprova al controllo dopo anche se la coda non cambia.
            self._quiet_da_salvare = True
            return
        if quiet.registro_salvataggio(falliti, riuscito=True) == "ripreso":
            log.info("coda delle ore di silenzio salvata di nuovo, dopo %d salvataggi non riusciti", falliti)
        self._quiet_falliti = 0
        self._quiet_da_salvare = False

    def check_status(self):
        """Mod. 8: stato dei servizi dalle pagine di stato pubbliche, senza credenziali. Non ferma mai il controllo."""
        try:
            stato.aggiorna(self, datetime.now(timezone.utc))
        except Exception:
            log.exception("stato dei servizi non aggiornato")

    def status_items(self, pystray):
        """Mod. 8: «Stato di Claude: <descrizione>» per ogni servizio con problemi in corso; apre la pagina di stato."""
        for p in self.providers:
            s = getattr(self, "status", {}).get(p.id)
            text = stato.voce_menu(p.name, s)
            if text:
                yield pystray.MenuItem(text, lambda *_, page=s.page: webbrowser.open(page))

    def refresh_now(self, *_):
        self.ultima_interazione = datetime.now(timezone.utc)   # mod. 32
        self._wake.set()

    # ---------- interfaccia ----------

    def notify(self, title: str, text: str) -> bool:
        """Mostra il fumetto; True se è partito. Testo e titolo si tagliano ai limiti di Windows (pystray)."""
        log.info("notifica: %s | %s", title, text)
        if not self.settings.notifications_enabled:
            return False
        if self.tray is None:
            return False
        try:
            self.tray.notify(_fit(text, TRAY_TEXT_MAX), _fit(title, TRAY_TITLE_MAX))
            return True
        except Exception:
            log.exception("notifica non mostrata")
            return False

    def all_windows(self) -> list[Window]:
        """Solo le finestre con una percentuale (le righe informative restano fuori), con giorni di uso e ritmo
        recente (mod. 3 e 54)."""
        now = datetime.now(timezone.utc)
        return [enrich(w, self.state.get(w.key), self.settings.work_days, now)
                for p in self.providers for w in self.windows.get(p.id, []) if not w.is_info]

    def headline(self) -> tuple[float | None, float | None]:
        """(numero sull'icona, valore per il colore): la finestra più critica (mod. 6) e il massimo assoluto."""
        ws = self.all_windows()
        if not ws:
            return None, None
        crit = most_critical(ws, datetime.now(timezone.utc))
        worst = max(w.utilization for w in ws)
        return (crit.utilization if crit else worst), worst

    def tooltip(self) -> str:
        parts = []
        for p in self.providers:
            ws = [w for w in self.windows.get(p.id, []) if not w.is_info]
            if ws:
                parts.append(f"{p.name} {round_pct(max(w.utilization for w in ws))}%")
            elif p.id in self.errors:
                parts.append(f"{p.name} ⚠")
        if not parts:
            return _fit(f"UsageAI · {self.general_error}", TRAY_TIP_MAX) if self.general_error else "UsageAI"
        return _fit("UsageAI · " + " · ".join(parts), TRAY_TIP_MAX)

    def menu_lines(self) -> list[str]:
        now = datetime.now(timezone.utc)
        lines = []
        for p in self.providers:
            ws = self.windows.get(p.id, [])
            err = self.errors.get(p.id)
            if not ws and not err:
                continue
            lines.append(p.name + stato.suffisso(getattr(self, "status", {}).get(p.id)))   # mod. 8
            for w in ws:
                if w.is_info:
                    lines.append(f"   {'⚠ ' if saldi.is_low_balance(w, self.settings.balance_low) else ''}{w.label}: {w.note}")
                    continue
                w = enrich(w, self.state.get(w.key), self.settings.work_days, now)   # mod. 3 e 54
                fermo = dato_fermo.testo(w.fetched_at, now, dato_fermo.min_age(self.settings.interval_min)) \
                    if dato_fermo.ha_errore(w, self.errors) else None   # mod. 7
                lines.append(f"   {w.label}: {round_pct(w.utilization)}% · {format_reset(w.resets_at, now)}"
                             + (f" ({fermo})" if fermo else ""))
                ft = forecast_text(w, now)
                if ft:
                    lines.append(f"      {ft}")
                rng = getattr(self, "intervalli", {}).get(w.key) if w.is_long else None   # mod. 55
                if rng:
                    lines.append(f"      {piu.forecast_range_text(rng)}")
                if w.is_long:   # mod. 2: riserva o deficit e budget, sempre
                    pt = pace_line(w, now)
                    if pt:
                        lines.append(f"      Ritmo: {pt}")
                rl = piu.reserve_line(w, self.settings.reserve_pct)   # mod. 43
                if rl:
                    lines.append(f"      {rl}")
                if w.is_long:
                    tt = today_text(w, self.state.get(w.key))
                    if tt:
                        lines.append(f"      Oggi: {tt.removeprefix('oggi ')}")
            if err:
                lines.append(f"   ⚠ {err}")
        lines += costi.menu_lines(self)   # mod. 12
        if self.general_error:
            lines.append(f"⚠ {self.general_error}")
        if self.last_check:
            lines.append(f"Ultimo controllo: {self.last_check.astimezone():%H:%M}")
        return lines or ["Nessun dato ancora"]

    def refresh_tray(self):
        if self.tray is None:
            return
        if self.settings.icon_style == "barrette":   # mod. 31: sessione sopra, settimana sotto
            self.tray.icon = render_bars(*bar_values(self.all_windows()))
        else:
            number, worst = self.headline()
            self.tray.icon = render(number, worst)
        self.tray.title = self.tooltip()
        try:
            self.tray.update_menu()
        except Exception:
            pass

    def toggle_notifications(self, *_):
        self.settings.notifications_enabled = not self.settings.notifications_enabled
        storage.save_settings(self.settings)

    def open_settings(self, *_):
        threading.Thread(target=self._settings_thread, daemon=True).start()

    def _settings_thread(self):
        if not self._settings_open.acquire(blocking=False):
            return  # già aperta
        try:
            from .settings_ui import open_settings

            def on_save(new_settings, credentials: dict, autostart: bool):
                for value in credentials.values():   # rev. 6: prima di cambiare qualcosa, niente salvataggio a metà
                    if value:
                        storage.controlla_credenziale(value)
                cambiati = conti.account_cambiati(self.settings.accounts, new_settings.accounts)   # mod. 20 e 60
                self.settings = new_settings
                if self._con_account:   # mod. 20 e 60: account aggiunti o tolti
                    self.providers = conti.con_account(PROVIDERS, new_settings)
                storage.save_settings(new_settings)
                with self._check_lock:   # nessun controllo a metà fra credenziale vecchia e nuova
                    for pid, value in credentials.items():
                        storage.set_credential(pid, value)   # None = rimuovi
                        self.caches.pop(pid, None)
                        self.forget_provider(pid)
                        self.auth_warned.discard(pid)
                    for pid in cambiati:   # un numero riusato non eredita stato, storico e avvisi in coda
                        self.forget_account(pid)
                    # Copilot spento (anche se era l'unico servizio: il controllo esce prima degli avvisi) o account
                    # tolto: esce subito dai già avvisati, e lo stato si salva anche se il controllo non lo fa.
                    if saldi.pota_copilot(self):
                        try:
                            storage.save_state(self.state, self.caches)
                        except OSError:
                            log.exception("stato non salvato")
                try:
                    storage.set_autostart(autostart)
                except OSError:
                    log.exception("avvio automatico non impostato")
                self.refresh_tray()   # mod. 31: lo stile dell'icona cambia subito
                server_locale.applica(self)   # mod. 33: acceso, spento o sulla porta nuova
                self.refresh_now()

            configured = {p.id: storage.get_credential(p.id) is not None for p in self.providers}
            auto = {p.id: _auto_credential(p) is not None for p in self.providers}
            open_settings(self.settings, self.providers, configured, auto,
                          storage.autostart_enabled(), on_save)
        except Exception:
            log.exception("Impostazioni non aperte")
            self.notify("UsageAI: Impostazioni non aperte", "Errore inatteso: i dettagli sono in usageai.log.")
        finally:
            gc.collect()   # Variable e cicli di Tk si cancellano in questo thread, non in quello del riquadro
            self._settings_open.release()

    def quit(self, *_):
        self._stop.set()
        self._wake.set()
        for ferma in (riquadro.ferma, server_locale.ferma):   # mod. 48 e 33: riquadro e porta chiusi subito
            try:
                ferma()
            except Exception:
                log.exception("chiusura non completa")
        if self.tray is not None:
            self.tray.stop()

    # ---------- aggiornamenti (mod. 35) ----------

    def update_menu_text(self) -> str | None:
        return updater.menu_text(self.update_info)

    def open_update(self, *_):
        if self.update_info:
            webbrowser.open(self.update_info["exe"])
            log.info("impronta attesa %s", self.update_info["sha256"])
            self.notify(*updater.testo_impronta(self.update_info))   # rev. 6, D9

    # ---------- registro diagnostico (mod. 41) ----------

    diag = None   # diag.Registro, impostato da run()

    def open_diag(self, *_):
        path = storage.data_dir() / "diagnosi.log"
        try:
            path.touch(exist_ok=True)
        except OSError:
            pass
        try:
            import os
            os.startfile(str(path))   # solo Windows: si apre nell'editor di testo predefinito
        except (AttributeError, OSError):
            webbrowser.open(path.as_uri())

    def clear_diag(self, *_):
        if self.diag is not None:
            self.diag.clear()
            self.notify("UsageAI", "Registro cancellato")

    # ---------- storico (mod. 21) e costo stimato (mod. 12) ----------

    _storico_open = threading.Lock()
    _costi_open = threading.Lock()

    def open_storico(self, *_):
        threading.Thread(target=self._storico_thread, daemon=True).start()

    def _storico_thread(self):
        if not self._storico_open.acquire(blocking=False):
            return  # già aperta
        try:
            from .storico_ui import open_storico
            now = datetime.now(timezone.utc)
            open_storico(self.all_windows(), storico.punti(storage.data_dir()), now)
        except Exception:
            log.exception("finestra Storico non aperta")
        finally:
            gc.collect()   # Variable e cicli di Tk si cancellano in questo thread, non in quello del riquadro
            self._storico_open.release()

    def open_costi(self, *_):
        threading.Thread(target=self._costi_thread, daemon=True).start()

    def _costi_thread(self):
        if not self._costi_open.acquire(blocking=False):
            return  # già aperta
        try:
            from .costi_ui import open_costi
            stato = getattr(self, "_costi_stato", None) or costi.carica_stato(storage.data_dir())
            r = costi.rapporto(stato, datetime.now(timezone.utc), self.settings.eur_per_usd)
            open_costi(r, self.settings.eur_per_usd, self.settings.cost_enabled)
        except Exception:
            log.exception("finestra Costo stimato non aperta")
        finally:
            gc.collect()   # Variable e cicli di Tk si cancellano in questo thread, non in quello del riquadro
            self._costi_open.release()

    # ---------- prezzi del costo stimato (mod. 59) ----------

    def aggiorna_prezzi(self) -> bool:
        """Scarica pricing.json dalla repo (al massimo ogni 6 ore); lo chiama costi.loop prima della scansione."""
        return prezzi.aggiorna(storage.data_dir())

    # ---------- riquadro sempre in primo piano (mod. 48) ----------

    def toggle_riquadro(self, *_):
        self.settings.hud_enabled = not self.settings.hud_enabled
        storage.save_settings(self.settings)
        if self.settings.hud_enabled:
            riquadro.avvia(self)
        else:
            riquadro.ferma()


def run():
    import pystray
    import tkinter
    tkinter.NoDefaultRoot()   # rev. 6: ogni Var e immagine ha il suo master (finestre in thread diversi)

    logging.basicConfig(
        filename=storage.data_dir() / "usageai.log", level=logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
    )
    app = UsageApp()
    app.enable_recording()
    app.diag = diag.install(storage.data_dir())   # mod. 41

    def open_page(pid):
        return lambda *_: webbrowser.open(USAGE_PAGES[pid])

    def dynamic_items():
        for line in app.menu_lines():
            yield pystray.MenuItem(line, None, enabled=False)
        yield pystray.Menu.SEPARATOR
        if app.update_info:   # mod. 35
            yield pystray.MenuItem(app.update_menu_text(), app.open_update)
        yield pystray.MenuItem("Aggiorna ora", app.refresh_now, default=True)
        yield pystray.MenuItem("Notifiche attive", app.toggle_notifications,
                               checked=lambda _item: app.settings.notifications_enabled)
        pages = [pystray.MenuItem(p.name, open_page(p.id)) for p in app.providers if p.id in USAGE_PAGES]
        yield pystray.MenuItem("Apri pagina consumo", pystray.Menu(*pages))
        yield pystray.MenuItem("Prossimi reset", pystray.Menu(lambda: prossimi_reset.voci(app, pystray)))   # mod. 49
        yield from app.status_items(pystray)   # mod. 8
        yield pystray.MenuItem("Impostazioni…", app.open_settings)
        yield pystray.MenuItem("Cartella delle risposte salvate", app.open_recordings)
        yield pystray.MenuItem("Storico…", app.open_storico)   # mod. 21
        yield pystray.MenuItem("Costo stimato…", app.open_costi)   # mod. 12
        yield pystray.MenuItem("Riquadro sempre in primo piano", app.toggle_riquadro, checked=lambda _i: app.settings.hud_enabled)   # mod. 48
        yield pystray.MenuItem("Apri il registro", app.open_diag)   # mod. 41
        yield pystray.MenuItem("Cancella il registro", app.clear_diag)
        yield pystray.MenuItem("Esci", app.quit)

    first = render_bars(None, None) if app.settings.icon_style == "barrette" else render(None)   # mod. 31
    tray = pystray.Icon("UsageAI", first, "UsageAI", menu=pystray.Menu(dynamic_items))
    app.tray = tray

    def setup(icon):
        icon.visible = True
        if not app.active_providers() and not statusline.has_data(app):   # mod. 9
            app.open_settings()
        threading.Thread(target=app.loop, daemon=True).start()
        # mod. 9: menu aggiornato appena Claude Code scrive un record; mod. 35: controllo aggiornamenti
        threading.Thread(target=statusline.watch, args=(app, storage.data_dir(), app._stop), daemon=True).start()
        threading.Thread(target=updater.loop, args=(app,), daemon=True).start()
        threading.Thread(target=costi.loop, args=(app,), daemon=True).start()   # mod. 12
        server_locale.applica(app)   # mod. 33
        riquadro.avvia_se_acceso(app)   # mod. 48

    tray.run(setup=setup)
