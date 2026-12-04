"""Sesta revisione, servizi (B1): ogni correzione ha qui il test che fallisce senza di essa."""
from __future__ import annotations

import http.cookiejar
import importlib
from datetime import datetime, timedelta, timezone

import pytest

from usageai import app as app_mod
from usageai import storage
from usageai.core import Window
from usageai.providers import Provider


# --- S1: cookie separati per servizio e account ---------------------------------------------------------------------

class _Risposta:
    status_code = 200
    text = "{}"


class _SessioneFinta:
    """Come curl_cffi: un archivio di cookie; ogni get rimanda i cookie salvati e ne riceve uno nuovo."""

    def __init__(self):
        self.cookies = http.cookiejar.CookieJar()
        self.mandati: list[list[str]] = []

    def get(self, url, headers=None, timeout=None):
        self.mandati.append(sorted(c.value for c in self.cookies))
        self.cookies.set_cookie(http.cookiejar.Cookie(
            0, "session-token", "MAIN", None, False, "chatgpt.com", True, False, "/", True, True, None, False,
            None, None, {}))
        return _Risposta()


def _sessioni():
    from usageai import sessioni
    return sessioni


def test_una_sessione_per_servizio_e_account_con_cookie_separati():
    sessioni = _sessioni()
    create: list[_SessioneFinta] = []

    def fabbrica():
        create.append(_SessioneFinta())
        return create[-1]

    s = sessioni.SessioniPerServizio(fabbrica)
    principale = s.per("codex")
    principale.get("https://chatgpt.com/api/auth/session")
    assert [c.value for c in principale.cookies] == ["MAIN"]
    account = s.per("codex:@2")
    assert account is not principale
    assert list(account.cookies) == []          # l'account non vede il cookie del principale
    di_nuovo = s.per("codex")
    assert di_nuovo is principale                # stessa sessione (connessioni riusate)...
    assert list(di_nuovo.cookies) == []          # ...ma archivio svuotato a ogni lettura
    di_nuovo.get("https://chatgpt.com/api/auth/session")
    assert di_nuovo.mandati[-1] == []            # il cookie vecchio non torna indietro
    assert len(create) == 2


def test_per_servizio_lascia_com_e_un_http_qualunque():
    sessioni = _sessioni()
    finto = object()
    assert sessioni.per_servizio(finto, "codex") is finto
    s = sessioni.SessioniPerServizio(_SessioneFinta)
    assert sessioni.per_servizio(s, "codex") is s.per("codex")


def test_svuotamento_che_fallisce_non_ferma_la_lettura():
    sessioni = _sessioni()

    class _Archivio:
        def clear(self):
            raise RuntimeError("no")

    class _S:
        cookies = _Archivio()

    s = sessioni.SessioniPerServizio(_S)
    assert isinstance(s.per("claude"), _S)


class _Registra(Provider):
    def __init__(self, pid):
        self.id, self.name, self.ricevuti = pid, pid, []

    def fetch(self, credential, http, cache):
        self.ricevuti.append(http)
        now = datetime.now(timezone.utc)
        return [Window(self.id, f"{self.id}:s", "Sessione", 10, now + timedelta(hours=2), timedelta(hours=5))]


class _Tray:
    def __init__(self):
        self.notes, self.icon, self.title = [], None, ""

    def notify(self, text, title):
        self.notes.append((title, text))

    def update_menu(self):
        pass


def test_app_passa_a_ogni_servizio_la_sua_sessione(tmp_path, monkeypatch):
    sessioni = _sessioni()
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: "cookie")
    principale, account = _Registra("codex"), _Registra("codex:@2")
    http = sessioni.SessioniPerServizio(_SessioneFinta)
    a = app_mod.UsageApp(providers=[principale, account], http=http, tray=_Tray())
    a.check_once()
    assert principale.ricevuti and account.ricevuti
    assert principale.ricevuti[0] is not account.ricevuti[0]
    assert principale.ricevuti[0] is http.per("codex")


def test_sessione_predefinita_e_per_servizio(monkeypatch):
    sessioni = _sessioni()
    pytest.importorskip("curl_cffi")
    assert isinstance(app_mod._default_http(), sessioni.SessioniPerServizio)


# --- S2 S4: taskkill con il percorso completo, anche per Codex -------------------------------------------------------

class _Proc:
    pid = 4242

    def __init__(self):
        self.killed = False

    def kill(self):
        self.killed = True


def test_kill_tree_usa_taskkill_con_il_percorso_assoluto(monkeypatch):
    import ntpath
    import subprocess

    from usageai.providers import base
    runs = []
    monkeypatch.setattr(base.sys, "platform", "win32")
    monkeypatch.setenv("SystemRoot", r"C:\Windows")
    monkeypatch.setattr(base.subprocess, "run", lambda args, **kw: runs.append((args, kw)))
    proc = _Proc()
    base.kill_tree(proc)
    (args, kw), = runs
    assert ntpath.isabs(args[0]) and args[0].endswith(r"System32\taskkill.exe")
    assert args[1:] == ["/T", "/F", "/PID", "4242"]
    assert kw["timeout"] == 5 and kw["stdin"] == subprocess.DEVNULL
    assert proc.killed


def test_kill_tree_senza_systemroot_usa_la_cartella_di_windows(monkeypatch):
    import ntpath

    from usageai.providers import base
    runs = []
    monkeypatch.setattr(base.sys, "platform", "win32")
    monkeypatch.delenv("SystemRoot", raising=False)
    monkeypatch.setattr(base.subprocess, "run", lambda args, **kw: runs.append(args))
    base.kill_tree(_Proc())
    assert runs[0][0] == r"C:\Windows\System32\taskkill.exe"


def test_amp_usa_il_kill_tree_comune():
    from usageai.providers import amp, base
    assert amp._kill_tree is base.kill_tree


def test_codex_app_server_chiuso_con_kill_tree(monkeypatch):
    from usageai.providers import ApiError, codex
    fermati, attese = [], []

    class _P:
        def __init__(self):
            self.stdin = self
            self.stdout = iter(())   # si chiude subito: nessuna risposta

        def write(self, t):
            pass

        def flush(self):
            pass

        def close(self):
            pass

        def wait(self, timeout=None):
            attese.append(timeout)
            return 0

    proc = _P()
    monkeypatch.setattr(codex, "kill_tree", lambda p: fermati.append(p), raising=False)
    with pytest.raises(ApiError):
        codex.read_with_app_server("codex", timeout=2, popen=lambda *a, **k: proc)
    assert fermati == [proc] and attese == [3]


# --- S5 S8: Amp, mesi nel fuso del dispositivo e «login» solo senza righe ----------------------------------------------

def test_amp_parola_login_in_un_nome_non_e_accesso_scaduto():
    from usageai.providers import amp
    now = datetime(2026, 1, 10, 12, tzinfo=timezone.utc)
    ws = amp.parse("Amp Free: $5/$10 remaining\nWorkspace Login Crew: $3 remaining", now, timezone.utc)
    assert [w.key for w in ws] == ["amp:free", "amp:ws:Login Crew"]


def test_amp_senza_righe_e_parola_di_login_e_accesso_scaduto():
    from usageai.providers import ApiError, AuthError, amp
    now = datetime(2026, 1, 10, 12, tzinfo=timezone.utc)
    with pytest.raises(AuthError):
        amp.parse("Not logged in. Run amp login.", now, timezone.utc)
    with pytest.raises(ApiError):   # «Signed in as» senza righe: formato cambiato, non accesso scaduto
        amp.parse("Signed in as utente\nlogin ok", now, timezone.utc)
    with pytest.raises(ApiError):
        amp.parse("qualcosa di nuovo", now, timezone.utc)


def test_amp_mesi_sommati_nel_fuso_del_dispositivo(monkeypatch):
    zoneinfo = pytest.importorskip("zoneinfo")
    try:
        roma = zoneinfo.ZoneInfo("Europe/Rome")
    except Exception:
        pytest.skip("tzdata assente")
    from usageai.providers import amp
    monkeypatch.setattr(amp, "_zona_locale", lambda: roma, raising=False)
    now = datetime(2026, 1, 30, 23, 30, tzinfo=timezone.utc)   # 31 gennaio 00:30 a Roma
    (w,) = amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $5 of $10 remaining - resets upon renewal "
                     "in 1 month", now)
    assert w.resets_at == datetime(2026, 2, 27, 23, 30, tzinfo=timezone.utc)   # 28 febbraio 00:30 a Roma
    (s,) = amp.parse("Signed in as utente\nSubscription Megawatt: 68% other usage and 97% orb usage remaining - "
                     "resets upon renewal in 1 month", now)
    assert s.resets_at == datetime(2026, 2, 27, 23, 30, tzinfo=timezone.utc)
    (u,) = amp.parse("Signed in as utente\nAmp Pro Tier: agent usage $5 of $10 remaining - resets upon renewal "
                     "in 1 month", now, timezone.utc)   # fuso esplicito: vale quello
    assert u.resets_at == datetime(2026, 2, 28, 23, 30, tzinfo=timezone.utc)


@pytest.fixture
def _fuso_di_roma(monkeypatch):
    """Fuso del processo = Europe/Rome (senza sostituire _zona_locale), ripristinato dopo. Non su Windows."""
    import os
    import time
    if not hasattr(time, "tzset"):
        pytest.skip("time.tzset non c'è (Windows)")
    prima = os.environ.get("TZ")
    monkeypatch.setenv("TZ", "Europe/Rome")
    time.tzset()
    try:
        yield
    finally:
        monkeypatch.undo()   # TZ com'era prima (o assente), anche se era già Europe/Rome
        time.tzset()
        assert os.environ.get("TZ") == prima


@pytest.mark.parametrize("adesso, atteso", [
    (datetime(2026, 3, 20, 23, 30, tzinfo=timezone.utc), datetime(2026, 4, 20, 22, 30, tzinfo=timezone.utc)),
    (datetime(2026, 10, 20, 23, 30, tzinfo=timezone.utc), datetime(2026, 11, 21, 0, 30, tzinfo=timezone.utc)),
    (datetime(2026, 1, 30, 23, 30, tzinfo=timezone.utc), datetime(2026, 2, 27, 23, 30, tzinfo=timezone.utc)),
])
def test_amp_mesi_nel_fuso_del_sistema_con_l_ora_legale(_fuso_di_roma, adesso, atteso):
    """Revisione di B1, punto 2: il fuso del sistema con l'ora legale, come ZonedDateTime.plusMonths su Android."""
    from usageai.providers import amp
    for testo in ("Amp Pro Tier: agent usage $5 of $10 remaining - resets upon renewal in 1 month",
                  "Subscription Megawatt: 68% other usage and 97% orb usage remaining - resets upon renewal in 1 month"):
        (w,) = amp.parse("Signed in as utente\n" + testo, adesso)
        assert w.resets_at == atteso, testo


# --- S6 S7: importi arrotondati uguali sulle due app, date senza fuso in UTC ------------------------------------------

@pytest.mark.parametrize("v, atteso", [
    (0.125, "0,13 $"), (1.005, "1,01 $"), (2.675, "2,68 $"), (-0.125, "-0,13 $"), (49.585, "49,59 $"),
    (0.005, "0,01 $"), (-0.004, "0,00 $"), (1e16, "10000000000000000,00 $"),
    (1e30, "1000000000000000000000000000000,00 $"), (1e308, "1" + "0" * 308 + ",00 $"), (4.2, "4,20 $"),
    (0, "0,00 $"), (1.7976931348623157e308, "17976931348623157" + "0" * 292 + ",00 $"),
])
def test_money_text_mezzo_per_eccesso_sul_numero_decimale(v, atteso):
    from usageai.saldi import money_text
    assert money_text(v, "USD") == atteso


def test_money_text_valori_non_finiti_non_lanciano():
    from usageai.saldi import money_text
    assert money_text(float("nan"), "EUR") == "nan EUR"
    assert money_text(float("inf"), "USD") == "inf $"


@pytest.mark.parametrize("testo, atteso", [
    ("2026-12-05T10:00:00", datetime(2026, 12, 5, 10, tzinfo=timezone.utc)),
    ("2026-12-05 10:00:00", datetime(2026, 12, 5, 10, tzinfo=timezone.utc)),
    ("2026-12-05", datetime(2026, 12, 5, tzinfo=timezone.utc)),
    ("2026-12-05T10:00:00+02:00", datetime(2026, 12, 5, 8, tzinfo=timezone.utc)),
    ("2026-12-05T10:00:00Z", datetime(2026, 12, 5, 10, tzinfo=timezone.utc)),
    ("ieri", None),
])
def test_date_senza_fuso_sono_utc_come_su_android(testo, atteso):
    from usageai.core import parse_datetime
    assert parse_datetime(testo) == atteso


def test_codex_scadenza_dei_reset_senza_fuso():
    from usageai.providers import codex
    now = datetime(2026, 4, 30, 23, 30, tzinfo=timezone.utc)
    data = {"available_count": 1, "credits": [{"status": "available", "expires_at": "2026-05-03T10:00:00"}]}
    assert codex.reset_first_expiry(data, now) == datetime(2026, 5, 3, 10, tzinfo=timezone.utc)


# --- S9 S10 e preesistente: tipi strani allineati, .hex controllati, limits di Claude non lista ------------------------

def test_numeri_con_il_trattino_basso_non_sono_numeri():
    from usageai.providers.base import number
    assert number("1_000") is None and number("1_0.5") is None
    assert number("1000") == 1000.0 and number(" 12.5 ") == 12.5


def test_deepseek_saldo_con_il_trattino_basso_come_su_android():
    from usageai.providers import ApiError, deepseek
    with pytest.raises(ApiError):
        deepseek.parse({"balance_infos": [{"currency": "USD", "total_balance": "1_000"}]})


def test_zai_success_falso_solo_se_booleano():
    from usageai.providers import ApiError, zai
    now = datetime(2026, 4, 30, 12, tzinfo=timezone.utc)
    limiti = {"limits": [{"type": "TOKENS_LIMIT", "percentage": 42, "unit": 3, "number": 5}]}
    (w,) = zai.parse({"success": "false", "msg": "x", "data": limiti}, now)
    assert w.utilization == 42
    with pytest.raises(ApiError):
        zai.parse({"success": False, "msg": "x", "data": limiti}, now)


def test_windsurf_un_booleano_non_e_un_token():
    from usageai.providers import windsurf
    assert windsurf.auth('{"devin_session_token": true, "devin_auth1_token": "a", "devin_account_id": "b", '
                         '"devin_primary_org_id": "c"}') is None


@pytest.mark.parametrize("testo, atteso", [
    ("team chiave", ("team", "chiave")), ("team\nchiave", ("team", "chiave")), ("team chiave", ("team", "chiave")),
    ("team\t  chiave", ("team", "chiave")), ("team chiave", None), ("team　chiave", None),
    ("team\x1cchiave", None),
])
def test_xai_separatori_uguali_sulle_due_app(testo, atteso):
    from usageai.providers.saldi_api import xai_parts
    assert xai_parts(testo) == atteso


def _strumento():
    import sys
    from pathlib import Path
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
    return importlib.import_module("controlla_fixture")


def test_controlla_fixture_legge_i_hex(tmp_path):
    cf = _strumento()
    jwt = "ey" + "JhbGciOiJIUzI1NiJ9.ey" + "JzdWIiOiIxMjM0NTY3ODkwIn0.firma"   # spezzato: niente scansioni di GitHub
    corpo = b"\x00\x00\x00\x00\x40\x0a\x3e" + jwt.encode() + b"\xff"
    esadecimale = " ".join(f"{b:02x}" for b in corpo)
    d = tmp_path / "fixtures" / "windsurf"
    d.mkdir(parents=True)
    (d / "x.hex").write_text("# risposta finta\n# di prova\n" + esadecimale[:40] + "\n" + esadecimale[40:] + "\n",
                             encoding="utf-8")
    (d / "pulita.hex").write_text("# niente\n00 00 00 00 05 0a 03 61 62 63\n", encoding="utf-8")
    assert jwt in cf.decodifica_hex((d / "x.hex").read_text(encoding="utf-8"))
    problemi = cf.controlla(tmp_path / "fixtures")
    assert problemi == ["fixtures/windsurf/x.hex (decodificato): sembra un token JWT"] or \
        problemi == ["fixtures\\windsurf\\x.hex (decodificato): sembra un token JWT"]


def test_decodifica_hex_salta_i_commenti_e_tollera_cifre_dispari():
    cf = _strumento()
    assert cf.decodifica_hex("# 41 42\n  # c\n61 62\n63 6") == "abc"
    assert cf.decodifica_hex("") == ""


@pytest.mark.parametrize("limits", [5, True, {"a": 1}, "testo", 1.5])
def test_claude_limits_che_non_e_una_lista_non_lancia(limits):
    from usageai.providers import claude
    now = datetime(2026, 4, 30, 12, tzinfo=timezone.utc)
    ws = claude.parse({"limits": limits, "five_hour": {"utilization": 30, "resets_at": "2026-04-30T15:00:00Z"}}, now)
    assert [w.key for w in ws] == ["claude:five_hour"]


# --- Mod. 50: Copilot, avviso quando si supera il compreso dei crediti AI ----------------------------------------------

def _copilot(entitlement, usati):
    import json
    from pathlib import Path

    from usageai.providers import copilot
    f = Path(__file__).resolve().parents[2] / "fixtures" / "copilot" / "user-credits.CopilotUsageModelsTests_swift.json"
    dati = json.loads(f.read_text(encoding="utf-8"))
    p = dati["quota_snapshots"]["premium_interactions"]
    p.update({"unlimited": False, "entitlement": entitlement, "remaining": 0, "percent_remaining": 0.0,
              "credits_used": usati})
    return copilot.parse(dati)


def test_copilot_overage_un_avviso_finche_la_riga_resta():
    from usageai.saldi import copilot_overage_alerts
    oltre = _copilot(300, 420)
    assert any(w.key == "copilot:overage" for w in oltre)
    (a,), notificati = copilot_overage_alerts(oltre, set())
    assert a.key == "copilot:overage" and a.title == "Copilot: oltre i crediti compresi" and not a.critical
    assert a.text.startswith("120 crediti oltre i compresi") and a.text.endswith(
        ". Da qui l'uso in più si paga a parte, se hai un budget su GitHub.")
    assert notificati == {"copilot"}
    assert copilot_overage_alerts(oltre, notificati) == ([], {"copilot"})        # secondo giro: niente
    sotto = _copilot(300, 100)
    assert not any(w.key == "copilot:overage" for w in sotto)
    assert copilot_overage_alerts(sotto, notificati) == ([], set())              # riga sparita: si riattiva
    (b,), _ = copilot_overage_alerts(oltre, set())                               # tornata: di nuovo
    assert b.key == "copilot:overage"


def test_copilot_overage_account_separato_dal_principale():
    from usageai import conti
    from usageai.saldi import copilot_overage_alerts
    principale = _copilot(300, 420)
    account = conti.account_windows(_copilot(50, 80), {"service": "copilot", "n": 2, "name": "Lavoro"})
    avvisi, notificati = copilot_overage_alerts(principale + account, set())
    assert [(a.key, a.title) for a in avvisi] == [
        ("copilot:overage", "Copilot: oltre i crediti compresi"),
        ("copilot:@2:overage", "Copilot · Lavoro: oltre i crediti compresi")]
    assert avvisi[1].text.startswith("30 crediti oltre i compresi")
    assert notificati == {"copilot", "copilot:@2"}
    solo_account, dopo = copilot_overage_alerts(_copilot(300, 100) + account, {"copilot"})
    assert [a.key for a in solo_account] == ["copilot:@2:overage"] and dopo == {"copilot:@2"}
    # una riga con un'altra chiave o di un altro servizio non conta
    altre = [Window("cursor", "cursor:overage", "Uso aggiuntivo in corso", 0, None, None, note="x"),
             Window("copilot", "copilot:credits_used", "Crediti AI", 0, None, None, note="x")]
    assert copilot_overage_alerts(altre, set()) == ([], set())


def test_saldi_avvisi_comprende_copilot_e_ricorda_gli_avvisati():
    from types import SimpleNamespace

    from usageai import saldi
    app = SimpleNamespace(caches={}, windows={"copilot": _copilot(300, 420)},
                          settings=SimpleNamespace(expiry_alerts_enabled=False))
    now = datetime(2026, 8, 20, 12, tzinfo=timezone.utc)
    (a,) = saldi.avvisi(app, now)
    assert a.key == "copilot:overage"
    assert app.caches["saldi"]["copilot_overage_notified"] == ["copilot"]
    assert saldi.avvisi(app, now) == []
    app.caches["saldi"]["copilot_overage_notified"] = "rotto"   # valore strano in state.json: si riparte
    assert [x.key for x in saldi.avvisi(app, now)] == ["copilot:overage"]


# --- Revisione di B1, punto 1: l'avviso Copilot non torna dopo una lettura fallita -------------------------------------

def test_copilot_overage_lettura_fallita_non_dimentica_gli_avvisati():
    from usageai import conti
    from usageai.saldi import copilot_overage_alerts
    oltre = _copilot(300, 420)
    _, notificati = copilot_overage_alerts(oltre, set())
    # avvio con la prima lettura fallita: nessuna finestra di Copilot (app.windows vuoto)
    avvisi, dopo = copilot_overage_alerts([], notificati)
    assert avvisi == [] and dopo == {"copilot"}
    assert copilot_overage_alerts(oltre, dopo) == ([], {"copilot"})   # il giro buono dopo: niente doppione
    # account: lettura dell'account fallita, principale letto senza riga → esce solo il principale
    account = conti.account_windows(_copilot(50, 80), {"service": "copilot", "n": 2, "name": "Lavoro"})
    _, entrambi = copilot_overage_alerts(oltre + account, set())
    assert copilot_overage_alerts(_copilot(300, 100), entrambi) == ([], {"copilot:@2"})


def test_copilot_overage_riga_sparita_con_altre_righe_si_riattiva():
    from usageai.saldi import copilot_overage_alerts
    oltre, sotto = _copilot(300, 420), _copilot(300, 100)
    assert any(w.provider == "copilot" for w in sotto)
    assert copilot_overage_alerts(sotto, {"copilot"}) == ([], set())
    (a,), _ = copilot_overage_alerts(oltre, set())
    assert a.key == "copilot:overage"


def test_saldi_avvisi_copilot_dopo_avvio_con_lettura_fallita():
    from types import SimpleNamespace

    from usageai import saldi
    app = SimpleNamespace(caches={}, windows={"copilot": _copilot(300, 420)},
                          settings=SimpleNamespace(expiry_alerts_enabled=False))
    now = datetime(2026, 8, 20, 12, tzinfo=timezone.utc)
    assert [a.key for a in saldi.avvisi(app, now)] == ["copilot:overage"]
    app.windows = {}                                   # riavvio, prima lettura fallita
    assert saldi.avvisi(app, now) == []
    assert app.caches["saldi"]["copilot_overage_notified"] == ["copilot"]
    app.windows = {"copilot": _copilot(300, 420)}      # giro buono
    assert saldi.avvisi(app, now) == []


# --- Revisione di B1, punto 3: date con la stessa grammatica sulle due app ------------------------------------------
# Stesso elenco in RevisioneSestaServiziTest.parseInstant_stessaGrammaticaDiWindows. Uscita in UTC; None = non è una data.
_DATE_COMUNI = [
    ('2026-12-05T10:00:00', '2026-12-05T10:00:00Z'),
    ('2026-12-05 10:00:00', '2026-12-05T10:00:00Z'),
    ('2026-12-05', '2026-12-05T00:00:00Z'),
    ('2026-12-05T10:00:00+02:00', '2026-12-05T08:00:00Z'),
    ('2026-12-05T10:00:00Z', '2026-12-05T10:00:00Z'),
    ('2026-12-05 10:00:00+00:00', '2026-12-05T10:00:00Z'),
    ('2026-12-05 10:00:00Z', '2026-12-05T10:00:00Z'),
    ('2026-12-05T10:00:00+0000', '2026-12-05T10:00:00Z'),
    ('2026-12-05T10:00:00+01', '2026-12-05T09:00:00Z'),
    ('2026-12-05T10:00:00-00:00', '2026-12-05T10:00:00Z'),
    ('2026-12-05T10:00:00+18:00', '2026-12-04T16:00:00Z'),
    ('2026-12-05Z', '2026-12-05T00:00:00Z'),
    ('2026-12-05+01:00', '2026-12-04T23:00:00Z'),
    ('2026-12-05T10:00Z', '2026-12-05T10:00:00Z'),
    ('2026-12-05T10:00:00.5', '2026-12-05T10:00:00.500Z'),
    ('2026-12-05T10:00:00.123456789Z', '2026-12-05T10:00:00.123456Z'),
    ('2026-12-05T10:00:00.123456+00:00', '2026-12-05T10:00:00.123456Z'),
    (' 2026-12-05T10:00:00Z ', '2026-12-05T10:00:00Z'),
    ('2026-12-05T10:00:00.1234567891Z', None),
    ('2026-12-05T10:00:00z', None),
    ('2026-12-05T10Z', None),
    ('2026-12-05T10:00:00,5Z', None),
    ('2026-12-05T10:00:00+01:00:30', None),
    ('2026-12-05T10:00:00+18:30', None),
    ('2026-12-05T10:00:00+19:00', None),
    ('2026-12-05 10:00:00 +01:00', None),
    ('2026-12-05T10:00:00+01:00[Europe/Rome]', None),
    ('2026-12-05T24:00:00', None),
    ('2026-12-05T10:00:60Z', None),
    ('2026-02-30', None),
    ('0000-01-01T00:00:00Z', None),
    ('20261205', None),
    ('20261205T100000Z', None),
    ('2026-W49-1', None),
    ('２０２６-12-05', None),
    ('ieri', None),
]


@pytest.mark.parametrize("testo, atteso", _DATE_COMUNI)
def test_date_stessa_grammatica_di_android(testo, atteso):
    from usageai.core import parse_datetime
    d = parse_datetime(testo)
    if atteso is None:
        assert d is None
    else:
        assert d == datetime.fromisoformat(atteso.replace("Z", "+00:00"))


# --- Seconda revisione di B1, punto 1: account tolto o Copilot spento escono dai già avvisati -------------------------

def test_copilot_overage_account_tolto_e_riaggiunto_avvisa_di_nuovo():
    from usageai import conti
    from usageai.saldi import copilot_overage_alerts
    principale = _copilot(300, 420)
    account = conti.account_windows(_copilot(50, 80), {"service": "copilot", "n": 2, "name": "Lavoro"})
    _, notificati = copilot_overage_alerts(principale + account, set(), {"copilot", "copilot:@2"})
    assert notificati == {"copilot", "copilot:@2"}
    # account tolto: niente righe e non più configurato → esce
    _, dopo = copilot_overage_alerts(principale, notificati, {"copilot"})
    assert dopo == {"copilot"}
    # un altro account riprende il numero 2, già oltre i compresi → un avviso
    nuovo = conti.account_windows(_copilot(40, 90), {"service": "copilot", "n": 2, "name": "Casa"})
    avvisi, _ = copilot_overage_alerts(principale + nuovo, dopo, {"copilot", "copilot:@2"})
    assert [(a.key, a.title) for a in avvisi] == [("copilot:@2:overage", "Copilot · Casa: oltre i crediti compresi")]


def test_copilot_overage_servizio_spento_e_riacceso_avvisa_di_nuovo():
    from usageai.saldi import copilot_overage_alerts
    oltre = _copilot(300, 420)
    _, notificati = copilot_overage_alerts(oltre, set(), {"copilot"})
    assert copilot_overage_alerts([], notificati, set()) == ([], set())          # Copilot spento
    (a,), _ = copilot_overage_alerts(oltre, set(), {"copilot"})                    # riacceso, già oltre
    assert a.key == "copilot:overage"
    # configurato ma lettura fallita: resta (prima correzione)
    assert copilot_overage_alerts([], notificati, {"copilot"}) == ([], {"copilot"})


def test_saldi_avvisi_copilot_usa_i_servizi_attivi():
    from types import SimpleNamespace

    from usageai import saldi
    # Terza revisione di B1, problema 2: i proprietari configurati vengono dalle impostazioni (servizi e account
    # dell'app, meno gli spenti), non dal Gestore credenziali.
    settings = SimpleNamespace(expiry_alerts_enabled=False, disabled_providers=[])
    app = SimpleNamespace(caches={}, windows={"copilot": _copilot(300, 420)}, settings=settings,
                          providers=[SimpleNamespace(id="claude"), SimpleNamespace(id="copilot")])
    now = datetime(2026, 8, 20, 12, tzinfo=timezone.utc)
    assert [a.key for a in saldi.avvisi(app, now)] == ["copilot:overage"]
    settings.disabled_providers = ["copilot"]   # Copilot spento: le sue finestre spariscono e lui esce dall'insieme
    app.windows = {}
    assert saldi.avvisi(app, now) == []
    assert app.caches["saldi"]["copilot_overage_notified"] == []
    settings.disabled_providers = []            # riacceso, già oltre
    app.windows = {"copilot": _copilot(300, 420)}
    assert [a.key for a in saldi.avvisi(app, now)] == ["copilot:overage"]
    del app.providers                           # elenco sconosciuto: si tengono tutti (nessun doppione)
    app.windows = {}
    assert saldi.avvisi(app, now) == [] and app.caches["saldi"]["copilot_overage_notified"] == ["copilot"]


def test_kill_tree_senza_pid_non_chiama_taskkill(monkeypatch):
    """CI Windows: un processo finto senza pid non deve rompere kill_tree (e non si dà mai un pid finto: taskkill
    ucciderebbe davvero un processo con quel numero)."""
    from usageai.providers import base
    runs = []
    monkeypatch.setattr(base.sys, "platform", "win32")
    monkeypatch.setattr(base.subprocess, "run", lambda args, **kw: runs.append(args))

    class SenzaPid:
        killed = False

        def kill(self):
            self.killed = True
    for pid in (None, 0, -1, "4242", True):
        p = SenzaPid()
        if pid is not None:
            p.pid = pid
        base.kill_tree(p)
        assert p.killed, pid
    assert runs == []
    p = SenzaPid()
    p.pid = 4242
    base.kill_tree(p)
    assert runs and runs[0][-2:] == ["/PID", "4242"] and p.killed


def test_app_server_di_codex_su_windows_con_un_processo_finto(monkeypatch):
    """Gli stessi test di test_integrazioni.py con sys.platform = win32 (come sul runner di GitHub Actions)."""
    import pytest as _pytest

    from test_integrazioni import FakeProc, fixture
    from usageai.providers import AuthError, base
    from usageai.providers import codex
    runs = []
    monkeypatch.setattr(base.sys, "platform", "win32")
    monkeypatch.setattr(base.subprocess, "run", lambda args, **kw: runs.append(args))
    result = fixture("codex/app-server-rateLimits-read.rate_limits_rs.json")
    proc = FakeProc(result)
    assert codex.read_with_app_server("codex", timeout=5, popen=lambda *a, **k: proc) == result
    assert proc.terminated
    with _pytest.raises(AuthError):
        codex.read_with_app_server("codex", timeout=5, popen=lambda *a, **k: FakeProc(
            None, error={"code": -32000, "message": "not logged in: run codex login"}))
    assert runs == []   # nessun pid: taskkill mai chiamato
