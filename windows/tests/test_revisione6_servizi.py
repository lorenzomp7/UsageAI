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
