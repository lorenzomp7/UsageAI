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
