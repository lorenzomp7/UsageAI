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


def test_amp_zona_locale_e_un_fuso():
    from usageai.providers import amp
    assert amp._zona_locale().utcoffset(datetime.now()) is not None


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
