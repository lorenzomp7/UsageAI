"""Mod. 19: Antigravity su Windows, quote lette dall'app desktop aperta (D13–D16).

Fixture della risposta dai test di CodexBar (MIT); quella dei processi è costruita e da confermare.
"""
import http.server
import io
import json
import subprocess
import sys
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from usageai import conti, diag, sanifica
from usageai.core import PROVIDER_NAMES
from usageai.providers import BY_ID, PROVIDERS, ApiError
from usageai.providers import antigravity as ag
from usageai.providers import base

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures"
ADESSO = datetime(2026, 6, 15, 8, 0, tzinfo=timezone.utc)
CIM = (FIXTURES / "antigravity/cim-processi.costruita.json").read_text(encoding="utf-8")
TOKEN = ("csrf-finto-app", "csrf-finto-ext")


def fixture(path: str):
    return json.loads((FIXTURES / path).read_text(encoding="utf-8"))


def _testo(path: str) -> str:
    return (FIXTURES / path).read_text(encoding="utf-8")


@pytest.fixture(autouse=True)
def _senza_bersaglio():
    ag._BERSAGLIO.clear()
    yield
    ag._BERSAGLIO.clear()


# ---------- processi ----------

def test_classifica():
    app = r'"C:\Users\u\AppData\Local\Programs\Antigravity\resources\bin\language_server_windows_x64.exe" ' \
          r'--app_data_dir antigravity --csrf_token x'
    assert ag.classifica(app) == "app"
    assert ag.classifica(r"C:\x\Antigravity\language_server.exe --csrf_token x") == "app"   # solo \antigravity\
    assert ag.classifica(r"C:\x\language_server_windows_x64.exe --app_data_dir=antigravity-ide --csrf_token x") == "ide"
    assert ag.classifica(r"C:\x\Antigravity\resources\app\extensions\antigravity\bin\language_server.exe") == "ide"
    assert ag.classifica(r"C:\Users\u\AppData\Local\Programs\agy\agy.exe -p ciao") == "cli"
    assert ag.classifica("/usr/local/bin/antigravity-cli usage") == "cli"
    assert ag.classifica(r'"C:\x\Windsurf\resources\app\extensions\windsurf\bin\language_server_windows_x64.exe" '
                         r'--csrf_token y') is None
    assert ag.classifica(r"C:\x\Antigravity\notlanguage_server.exe --csrf_token x") is None
    assert ag.classifica("") is None and ag.classifica(None) is None


def test_flag():
    assert ag.flag("x --csrf_token abc --altro 1", "--csrf_token") == "abc"
    assert ag.flag("x --csrf_token=abc", "--csrf_token") == "abc"
    assert ag.flag('x --csrf_token "abc" --y', "--csrf_token") == "abc"
    assert ag.flag("x --CSRF_TOKEN abc", "--csrf_token") == "abc"
    assert ag.flag("x --extension_server_port   52101", "--extension_server_port") == "52101"
    assert ag.flag("x --altro 1", "--csrf_token") is None
    assert ag.flag('x --csrf_token ""', "--csrf_token") is None


def test_candidati_dalla_fixture():
    c = ag.candidati(CIM)
    assert len(c) == 1                                           # IDE, app senza token, Windsurf e _nota saltati
    assert (c[0].pid, c[0].csrf, c[0].porta_ext, c[0].csrf_ext) == (4120, "csrf-finto-app", 52101, "csrf-finto-ext")
    assert "csrf-finto" not in repr(c[0])                         # il token non finisce mai in un repr


def test_candidati_forme():
    cmd = r"C:\x\Antigravity\language_server.exe --app_data_dir antigravity --csrf_token t --extension_server_port 7"
    assert len(ag.candidati(json.dumps({"ProcessId": 1, "CommandLine": cmd}))) == 1        # oggetto singolo
    assert len(ag.candidati("\ufeff" + json.dumps([{"ProcessId": 1, "CommandLine": cmd}]))) == 1   # lista, con BOM
    assert ag.candidati("") == [] and ag.candidati("   ") == []
    assert ag.candidati("{rotto") == [] and ag.candidati("42") == []
    assert ag.candidati(json.dumps([{"ProcessId": 1, "CommandLine": None}, {"ProcessId": True, "CommandLine": cmd},
                                    {"ProcessId": 2}, "x"])) == []
    senza_token = cmd.replace("--csrf_token t ", "")
    assert ag.candidati(json.dumps({"ProcessId": 1, "CommandLine": senza_token})) == []
    ide = cmd.replace("antigravity --csrf", "antigravity-ide --csrf")
    assert ag.candidati(json.dumps({"ProcessId": 1, "CommandLine": ide})) == []
    porta_strana = cmd.replace("port 7", "port 99999")
    assert ag.candidati(json.dumps({"ProcessId": 1, "CommandLine": porta_strana}))[0].porta_ext is None


def test_bersagli():
    assert ag.bersagli(ag.Candidato(1, "a", 52101, "e")) == [(52101, "e"), (52101, "a")]
    assert ag.bersagli(ag.Candidato(1, "a", 52101, "a")) == [(52101, "a")]     # token uguali: uno solo
    assert ag.bersagli(ag.Candidato(1, "a", 52101, None)) == [(52101, "a")]
    assert ag.bersagli(ag.Candidato(1, "a", None, "e")) == []                  # senza porta


class _Bloccato:
    """stdout di un PowerShell che non finisce: read() aspetta finché il processo non viene fermato."""

    def __init__(self):
        self.via = threading.Event()

    def read(self, n=-1):
        self.via.wait(5)
        return b""


class _Proc:
    pid = 4321

    def __init__(self, fab):
        self.fab = fab
        self.stdout = _Bloccato() if fab.blocca else io.BytesIO(fab.stdout)

    def wait(self, timeout=None):
        if self.fab.attesa_scade:
            raise subprocess.TimeoutExpired("powershell", timeout)
        return self.fab.returncode

    def kill(self):
        self.fab.fermati += 1
        if isinstance(self.stdout, _Bloccato):
            self.stdout.via.set()


class _Popen:
    """subprocess.Popen finto per PowerShell."""

    def __init__(self, stdout=b"", returncode=0, errore=None, blocca=False, attesa_scade=False):
        self.stdout, self.returncode, self.errore = stdout, returncode, errore
        self.blocca, self.attesa_scade = blocca, attesa_scade
        self.calls, self.fermati = [], 0

    def __call__(self, args, **kw):
        self.calls.append((args, kw))
        if self.errore:
            raise self.errore
        return _Proc(self)


def test_elenca_processi_senza_shell_e_solo_la_sessione(monkeypatch):
    monkeypatch.setenv("SystemRoot", r"C:\Windows")
    run = _Popen(CIM.encode("utf-8"))
    assert ag.elenca_processi(run) == CIM
    (args, kw), = run.calls
    assert args[0].replace("/", "\\").endswith(r"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe")
    assert args[1:4] == ["-NoProfile", "-NonInteractive", "-Command"] and len(args) == 5
    assert "Get-CimInstance" in args[4] and "Win32_Process" in args[4] and "ConvertTo-Json" in args[4]
    assert '"' not in args[4]                                     # niente virgolette doppie da proteggere
    assert args[4] is ag._COMANDO                                 # costante: niente di variabile nel comando
    # solo i processi della sessione di Windows di PowerShell (cioè di chi usa UsageAI)
    assert "$sessione = (Get-Process -Id $PID).SessionId;" in args[4]
    assert args[4].index("Where-Object SessionId -eq $sessione") < args[4].index("Select-Object")
    assert kw["shell"] is False and kw["stdin"] == subprocess.DEVNULL
    assert kw["stdout"] == subprocess.PIPE and kw["stderr"] == subprocess.DEVNULL
    assert "timeout" not in kw                                    # il tempo lo controlla elenca_processi
    assert ag.elenca_processi(_Popen(b"")) == "" and ag.elenca_processi(_Popen(b"[]")) == "[]"


def test_elenca_processi_none_se_non_si_puo_leggere():
    assert ag.elenca_processi(_Popen(b"x", returncode=1)) is None                 # bloccato, criteri, errore
    assert ag.elenca_processi(_Popen(errore=FileNotFoundError("ps"))) is None     # PowerShell non c'è
    assert ag.elenca_processi(_Popen(errore=PermissionError("ps"))) is None       # avvio vietato
    lunga = _Popen(b"x" * (ag.MAX_USCITA + 5))
    assert ag.elenca_processi(lunga) is None and lunga.fermati == 1               # oltre il limite: fermato
    giusta = _Popen(b"x" * ag.MAX_USCITA)
    assert ag.elenca_processi(giusta) == "x" * ag.MAX_USCITA and giusta.fermati == 0
    ferma = _Popen(attesa_scade=True)
    assert ag.elenca_processi(ferma, timeout=0.05) is None and ferma.fermati == 1


def test_elenca_processi_scadenza_senza_communicate():
    """PowerShell che non chiude l'uscita: entro la scadenza si ferma, senza restare appesi."""
    p = _Popen(blocca=True)
    t0 = time.monotonic()
    assert ag.elenca_processi(p, timeout=0.1) is None
    assert time.monotonic() - t0 < 2 and p.fermati == 1


def test_elenca_processi_legge_al_massimo_il_limite_piu_uno(monkeypatch):
    letti = []

    class Flusso(io.BytesIO):
        def read(self, n=-1):
            letti.append(n)
            return super().read(n)

    class P(_Popen):
        def __call__(self, args, **kw):
            proc = super().__call__(args, **kw)
            proc.stdout = Flusso(b"[]")
            return proc

    assert ag.elenca_processi(P()) == "[]" and letti == [ag.MAX_USCITA + 1]


def test_processo_vivo():
    import ctypes

    class K32:
        def __init__(self, handle, codice=259, ok=True):
            self.handle, self.codice, self.ok, self.chiusi = handle, codice, ok, 0

        def OpenProcess(self, accesso, eredita, pid):
            assert accesso == 0x1000 and pid == 4120
            return self.handle

        def GetExitCodeProcess(self, h, ref):
            ref._obj.value = self.codice                           # ctypes.byref(c_ulong)
            return self.ok

        def CloseHandle(self, h):
            self.chiusi += 1

    k = K32(7)
    assert ag.processo_vivo(4120, k32=k) is True and k.chiusi == 1
    k = K32(7, codice=0)
    assert ag.processo_vivo(4120, k32=k) is False and k.chiusi == 1               # uscito
    assert ag.processo_vivo(4120, k32=K32(0), ultimo_errore=lambda: 87) is False  # nessun processo
    assert ag.processo_vivo(4120, k32=K32(0), ultimo_errore=lambda: 5) is True    # di un altro utente: si prova
    assert ag.processo_vivo(4120, k32=K32(7, ok=False)) is True
    assert ag.processo_vivo(0) is False and ag.processo_vivo(True) is False and ag.processo_vivo(None) is False
    if not hasattr(ctypes, "WinDLL"):
        assert ag.processo_vivo(4120) is True                     # senza kernel32 non si sa: si prova la richiesta


# ---------- risposta ----------

def test_parse_fixture():
    ws = ag.parse(fixture("antigravity/quota-summary.AntigravityQuotaSummaryTests_swift.json"), ADESSO)
    assert [(w.key, w.label, round(w.utilization)) for w in ws] == [
        ("antigravity:gemini-weekly", "Gemini · Settimana", 18),
        ("antigravity:gemini-5h", "Gemini · Sessione 5 ore", 9),
        ("antigravity:3p-weekly", "Claude e GPT · Settimana", 36),
        ("antigravity:3p-5h", "Claude e GPT · Sessione 5 ore", 27)]
    assert all(w.provider == "antigravity" and not w.is_info for w in ws)
    assert [w.length for w in ws] == [timedelta(days=7), timedelta(hours=5)] * 2
    assert ws[0].resets_at == datetime(2026, 6, 19, 8, 45, 39, tzinfo=timezone.utc)
    assert ws[1].resets_at == datetime(2026, 6, 15, 11, 39, 34, tzinfo=timezone.utc)
    assert ws[3].resets_at == datetime(2026, 6, 15, 12, 52, 10, tzinfo=timezone.utc)
    assert ws[1].utilization == 9.0


def _una(bucket: dict, gruppo="Gemini Models", **radice):
    return ag.parse({**radice, "response": {"groups": [{"displayName": gruppo, "buckets": [bucket]}]}}, ADESSO)


def test_parse_forme():
    b = {"bucketId": "gemini-5h", "remaining": {"case": "remainingFraction", "value": 0.5}}
    assert _una(b)[0].utilization == 50
    assert _una({"bucketId": "gemini-5h", "remainingFraction": 0.25})[0].utilization == 75   # alla radice
    assert _una({"bucketId": "gemini-5h", "remainingFraction": 1.3})[0].utilization == 0     # limitata
    assert _una({"bucketId": "gemini-5h", "remainingFraction": -0.2})[0].utilization == 100
    with pytest.raises(ApiError, match="non riporta quote misurate"):
        _una({"bucketId": "gemini-5h", "disabled": True, "remainingFraction": 0.5})
    with pytest.raises(ApiError, match="ha risposto con un errore"):
        _una({"bucketId": "gemini-5h", "remainingFraction": 0.5}, code=5)
    assert _una({"bucketId": "gemini-5h", "remainingFraction": 0.5}, code="OK")
    assert _una({"bucketId": "gemini-5h", "remainingFraction": 0.5}, code=0)
    with pytest.raises(ApiError, match="non riporta quote misurate"):
        ag.parse(fixture("antigravity/quota-summary-senza-quote.AntigravityQuotaSummaryTests_swift.json"), ADESSO)
    with pytest.raises(ApiError, match="cambiata"):
        ag.parse({"altro": 1}, ADESSO)
    with pytest.raises(ApiError, match="cambiata"):
        ag.parse([], ADESSO)


def test_parse_nomi_cadenze_e_radici():
    w, = _una({"bucketId": "g-x", "displayName": "Daily Limit", "remainingFraction": 0.9}, gruppo="Gemini 4 Argon Models")
    assert w.label == "Gemini 4 Argon · Daily Limit" and w.length is None and w.resets_at is None
    w, = _una({"id": "Strano Id/€", "window": "WEEKLY", "remainingFraction": 0.9}, gruppo="GPT models")
    assert w.key == "antigravity:strano-id" and w.label == "Claude e GPT · Settimana"
    w, = _una({"bucketId": "b" * 60, "displayName": "Five Hour Limit", "remainingFraction": 0.9}, gruppo="Altro")
    assert len(w.key) == len("antigravity:") + 40 and w.label == "Altro · Sessione 5 ore"
    w, = _una({"bucketId": "x", "remainingFraction": 0.9, "resetTime": "1781513979"})       # secondi
    assert w.resets_at == datetime.fromtimestamp(1781513979, tz=timezone.utc)
    gruppi = [{"name": "Gemini Models", "buckets": [{"bucketId": "gemini-5h", "remainingFraction": 0.9}]}]
    assert ag.parse({"summary": {"groups": gruppi}}, ADESSO)[0].label == "Gemini · Sessione 5 ore"
    assert ag.parse({"groups": gruppi}, ADESSO)[0].key == "antigravity:gemini-5h"


def test_cadenza_come_codexbar():
    def etichetta(b, gruppo="Gemini Models"):
        w, = _una({"remainingFraction": 0.5, **b}, gruppo=gruppo)
        return w.label, w.length
    sessione, settimana = timedelta(hours=5), timedelta(days=7)
    for bid in ("gemini-session", "gemini-5h", "gemini_5h", "g-5-hour", "g-five-hour", "session", "5H"):
        assert etichetta({"bucketId": bid}) == ("Gemini · Sessione 5 ore", sessione), bid
    for bid in ("gemini-weekly", "3p_weekly", "WEEKLY"):
        assert etichetta({"bucketId": bid}) == ("Gemini · Settimana", settimana), bid
    # alias solo come suffisso dopo un trattino o come valore intero: niente corrispondenze a metà
    for bid in ("gemini-5hx", "weekly-gemini", "gemini5h", "biweekly", "gemini-weeks"):
        assert etichetta({"bucketId": bid})[1] is None, bid
    assert etichetta({"bucketId": "x", "displayName": "Five Hour Limit"}) == ("Gemini · Sessione 5 ore", sessione)
    assert etichetta({"bucketId": "x", "displayName": "Weekly limit"}) == ("Gemini · Settimana", settimana)
    assert etichetta({"bucketId": "x", "name": "five-hour"}) == ("Gemini · Sessione 5 ore", sessione)
    # `window` esplicito prevale su bucketId e displayName
    assert etichetta({"bucketId": "gemini-x", "window": "session"}) == ("Gemini · Sessione 5 ore", sessione)
    assert etichetta({"bucketId": "gemini-5h", "window": "daily"}) == ("Gemini · gemini-5h", None)
    assert etichetta({"bucketId": "gemini-5h", "window": "daily", "displayName": "Giorno"}) == ("Gemini · Giorno", None)
    assert etichetta({"bucketId": "gemini-weekly", "window": " 5h "})[1] == sessione
    assert etichetta({"bucketId": "gemini-weekly", "window": "  "})[1] == settimana   # vuoto: come se mancasse


def test_famiglia_come_codexbar():
    assert ag._famiglia("Gemini Models") == "Gemini"
    assert ag._famiglia("Gemini Pro") == "Gemini"                       # niente cifre: la famiglia Gemini
    assert ag._famiglia("gemini flash models") == "Gemini"
    assert ag._famiglia("Gemini 3 Pro Models") == "Gemini 3 Pro"        # una versione: quota a sé
    assert ag._famiglia("Gemini 4 Argon Models") == "Gemini 4 Argon"
    assert ag._famiglia("Gemini 2.5") == "Gemini 2.5"
    assert ag._famiglia("Claude and GPT models") == "Claude e GPT"
    assert ag._famiglia("GPT-OSS") == "Claude e GPT" and ag._famiglia("GPT 5 Models") == "Claude e GPT"
    assert ag._famiglia("Altro Models") == "Altro" and ag._famiglia("Altro") == "Altro"
    assert ag._famiglia(None) == "Quota" and ag._famiglia("") == "Quota"


# ---------- provider ----------

class _R:
    def __init__(self, status, text):
        self.status_code, self.text = status, text


class _Locale:
    """Server locale finto: risposta per token (gli altri token → 403)."""

    def __init__(self, per_token: dict, rete=False):
        self.per_token, self.rete = per_token, rete
        self.calls = []

    def post(self, url, headers, data, timeout=20):
        self.calls.append((url, dict(headers), data))
        if self.rete:
            raise ConnectionRefusedError("rifiutata")
        status, body = self.per_token.get(headers["X-Codeium-Csrf-Token"], (403, "csrf non valido"))
        return _R(status, body)


OK = _testo("antigravity/quota-summary.AntigravityQuotaSummaryTests_swift.json")


@pytest.fixture
def win(monkeypatch):
    monkeypatch.setattr(sys, "platform", "win32")
    # i pid delle fixture non esistono: sul runner Windows kernel32 direbbe «processo uscito» e farebbe ripartire
    # la ricerca. Qui il processo è sempre vivo; i test che lo vogliono morto passano vivo=… esplicito.
    monkeypatch.setattr(ag, "processo_vivo", lambda pid, *a, **k: True)


def test_provider_registrato():
    prov = BY_ID["antigravity"]
    assert prov.name == "Antigravity" == PROVIDER_NAMES["antigravity"]
    ids = [p.id for p in PROVIDERS]
    assert ids.index("antigravity") == ids.index("geminicli") + 1
    assert prov.su_richiesta == ag.AUTO and prov.auto_credential() is None
    assert prov.su_richiesta_testo == "Leggi le quote dall'app Antigravity aperta su questo PC"
    assert "non usa `agy`" in prov.help and "non tocca l'accesso Google" in prov.help
    from usageai.app import USAGE_PAGES
    assert USAGE_PAGES["antigravity"].startswith("https://")


def test_provider_prima_e_seconda_lettura(win, monkeypatch):
    prov = BY_ID["antigravity"]
    salvate, diagnosi = [], []
    monkeypatch.setattr(base, "OSSERVATORI", [lambda url, text: salvate.append((url, text))])
    monkeypatch.setattr(base, "DIAGNOSI", [lambda url, status, text: diagnosi.append((url, status, text))])
    run, loc, cache = _Popen(CIM.encode("utf-8")), _Locale({"csrf-finto-ext": (200, OK)}), {}
    ws = prov.fetch(ag.AUTO, object(), cache, now=ADESSO, popen=run, http_locale=loc)
    assert len(ws) == 4 and len(run.calls) == 1 and len(loc.calls) == 1
    url, headers, corpo = loc.calls[0]
    assert url == "http://127.0.0.1:52101/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary"
    assert headers["X-Codeium-Csrf-Token"] == "csrf-finto-ext" and headers["Connect-Protocol-Version"] == "1"
    assert headers["Content-Type"] == "application/json" and json.loads(corpo) == {"forceRefresh": True}
    # seconda lettura: il bersaglio è in memoria, niente PowerShell
    prov.fetch(ag.AUTO, object(), cache, now=ADESSO, popen=run, http_locale=loc)
    assert len(run.calls) == 1 and len(loc.calls) == 2
    assert cache == {}                                            # niente in state.json
    assert [u for u, _ in salvate] == [url, url]
    assert all(s == 200 for _, s, _ in diagnosi)
    tutto = json.dumps([salvate, diagnosi, cache])
    assert not any(t in tutto for t in TOKEN)


def test_provider_403_nuova_scoperta_e_altro_token(win, monkeypatch):
    prov = BY_ID["antigravity"]
    diagnosi = []
    monkeypatch.setattr(base, "DIAGNOSI", [lambda url, status, text: diagnosi.append((url, status, text))])
    run = _Popen(CIM.encode("utf-8"))
    prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({"csrf-finto-ext": (200, OK)}))
    # l'app ora vuole l'altro token (e ripete il token rifiutato nel corpo dell'errore)
    loc = _Locale({"csrf-finto-ext": (403, "token csrf-finto-ext non valido"), "csrf-finto-app": (200, OK)})
    ws = prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
    assert len(ws) == 4 and len(run.calls) == 2                   # una sola nuova scoperta
    assert [h["X-Codeium-Csrf-Token"] for _, h, _ in loc.calls] == ["csrf-finto-ext", "csrf-finto-ext",
                                                                    "csrf-finto-app"]
    assert ag._BERSAGLIO["token"] == "csrf-finto-app"
    assert not any(t in json.dumps(diagnosi) for t in TOKEN)      # il corpo dell'errore arriva senza token
    assert any(s == 403 and "<rimosso>" in x for _, s, x in diagnosi)


def test_provider_tutti_rifiutati_e_rete(win):
    prov = BY_ID["antigravity"]
    run = _Popen(CIM.encode("utf-8"))
    with pytest.raises(ApiError) as e:
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({}))
    assert str(e.value) == ag.RIFIUTATA and e.value.body == "" and not ag._BERSAGLIO
    with pytest.raises(ApiError) as e:
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({}, rete=True))
    assert str(e.value) == ag.NON_RISPONDE
    assert not any(t in str(e.value) for t in TOKEN)


def test_provider_app_chiusa_e_senza_porta(win):
    prov = BY_ID["antigravity"]
    for uscita in (b"", b"[]"):
        with pytest.raises(ApiError, match="non è aperta su questo PC"):
            prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=_Popen(uscita), http_locale=_Locale({}))
    cmd = r"C:\x\Antigravity\language_server.exe --app_data_dir antigravity --csrf_token t"
    with pytest.raises(ApiError, match="non indica la porta locale"):
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=_Popen(json.dumps({"ProcessId": 3, "CommandLine": cmd})
                                                                .encode()), http_locale=_Locale({}))


def test_provider_app_chiusa_dopo_una_lettura(win):
    """Bersaglio in memoria che non risponde più: una sola scoperta, poi «non è aperta» e il bersaglio dimenticato."""
    prov = BY_ID["antigravity"]
    prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=_Popen(CIM.encode()), http_locale=_Locale({"csrf-finto-ext": (200, OK)}))
    run = _Popen(b"")
    with pytest.raises(ApiError, match="non è aperta"):
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({}, rete=True))
    assert len(run.calls) == 1 and not ag._BERSAGLIO


def test_provider_risposta_senza_quote_tiene_il_bersaglio(win):
    prov = BY_ID["antigravity"]
    senza = _testo("antigravity/quota-summary-senza-quote.AntigravityQuotaSummaryTests_swift.json")
    run, loc = _Popen(CIM.encode()), _Locale({"csrf-finto-ext": (200, senza)})
    for _ in range(2):
        with pytest.raises(ApiError, match="non riporta quote misurate"):
            prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
    assert len(run.calls) == 1                                    # niente PowerShell a ogni controllo


def test_provider_errore_dal_server_giusto_tiene_il_bersaglio(win):
    prov = BY_ID["antigravity"]
    errore = json.dumps({"code": 5, "response": {"groups": []}})
    run, loc = _Popen(CIM.encode()), _Locale({"csrf-finto-ext": (200, errore)})
    for _ in range(2):
        with pytest.raises(ApiError) as e:
            prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
        assert str(e.value) == ag.ERRORE
    assert len(run.calls) == 1 and ag._BERSAGLIO["token"] == "csrf-finto-ext"


def test_scoperta_salta_il_200_illeggibile(win):
    """Un 200 che non è la risposta delle quote (altro programma sulla porta, JSON rotto) non ferma la ricerca e
    non resta in memoria: vale il bersaglio successivo."""
    prov = BY_ID["antigravity"]
    for illeggibile in ("<html>altro server</html>", "{}", "[]", '{"response": {"x": 1}}'):
        ag._BERSAGLIO.clear()
        run = _Popen(CIM.encode())
        loc = _Locale({"csrf-finto-ext": (200, illeggibile), "csrf-finto-app": (200, OK)})
        ws = prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
        assert len(ws) == 4 and ag._BERSAGLIO["token"] == "csrf-finto-app", illeggibile
        assert [h["X-Codeium-Csrf-Token"] for _, h, _ in loc.calls] == ["csrf-finto-ext", "csrf-finto-app"]


def test_scoperta_tutti_illeggibili(win):
    prov = BY_ID["antigravity"]
    run = _Popen(CIM.encode())
    loc = _Locale({"csrf-finto-ext": (200, "<html>"), "csrf-finto-app": (200, "non json")})
    with pytest.raises(ApiError) as e:
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
    assert str(e.value) == ag.CAMBIATA and not ag._BERSAGLIO and len(loc.calls) == 2
    # un 200 illeggibile e un 403: vale «cambiata»
    loc = _Locale({"csrf-finto-ext": (200, "<html>")})
    with pytest.raises(ApiError, match="cambiata"):
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
    assert not ag._BERSAGLIO


def test_bersaglio_che_risponde_illeggibile_si_dimentica(win):
    """Il bersaglio in memoria risponde 200 ma con un'altra forma (porta riusata da un altro programma): si dimentica
    e si rifà la scoperta, che non lo rimette in memoria finché la risposta non torna leggibile."""
    prov = BY_ID["antigravity"]
    run = _Popen(CIM.encode())
    prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({"csrf-finto-ext": (200, OK)}))
    assert ag._BERSAGLIO["token"] == "csrf-finto-ext"
    html = _Locale({"csrf-finto-ext": (200, "<html>altro</html>"), "csrf-finto-app": (403, "no")})
    for giro in range(2):
        with pytest.raises(ApiError, match="cambiata"):
            prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=html)
        assert not ag._BERSAGLIO and len(run.calls) == 2 + giro   # ogni volta una nuova scoperta
    # la scoperta trova l'altro token che risponde bene
    loc = _Locale({"csrf-finto-ext": (200, "<html>"), "csrf-finto-app": (200, OK)})
    assert len(prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)) == 4
    assert ag._BERSAGLIO["token"] == "csrf-finto-app"


def test_bersaglio_con_processo_chiuso_non_riceve_il_token(win):
    prov = BY_ID["antigravity"]
    run = _Popen(CIM.encode())
    prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({"csrf-finto-ext": (200, OK)}))
    visti = []
    # processo vivo: si riusa il bersaglio, niente PowerShell
    loc = _Locale({"csrf-finto-ext": (200, OK)})
    prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc,
               vivo=lambda pid: visti.append(pid) or True)
    assert visti == [4120] and len(run.calls) == 1 and len(loc.calls) == 1
    # processo chiuso: il bersaglio si dimentica prima di qualsiasi richiesta; la scoperta non trova l'app
    chiusa, loc = _Popen(b""), _Locale({"csrf-finto-ext": (200, OK)})
    with pytest.raises(ApiError, match="non è aperta"):
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=chiusa, http_locale=loc, vivo=lambda pid: False)
    assert loc.calls == [] and not ag._BERSAGLIO and len(chiusa.calls) == 1


def test_provider_processi_illeggibili_messaggio_distinto(win):
    prov = BY_ID["antigravity"]
    for run in (_Popen(errore=FileNotFoundError("ps")), _Popen(b"x", returncode=1),
                _Popen(b"x" * (ag.MAX_USCITA + 1))):
        loc = _Locale({})
        with pytest.raises(ApiError) as e:
            prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=loc)
        assert str(e.value) == ag.NON_LEGGO == "Non riesco a leggere i processi di Windows per trovare Antigravity."
        assert loc.calls == []
    with pytest.raises(ApiError, match="non è aperta"):                 # uscita vuota: l'app non c'è davvero
        prov.fetch(ag.AUTO, object(), {}, now=ADESSO, popen=_Popen(b""), http_locale=_Locale({}))


def test_provider_solo_windows(monkeypatch):
    monkeypatch.setattr(sys, "platform", "linux")
    run = _Popen(CIM.encode())
    with pytest.raises(ApiError, match="solo su Windows"):
        BY_ID["antigravity"].fetch(ag.AUTO, object(), {}, now=ADESSO, popen=run, http_locale=_Locale({}))
    assert run.calls == []


# ---------- client locale vero (127.0.0.1, senza proxy, senza redirezioni) ----------

class _Gestore(http.server.BaseHTTPRequestHandler):
    visti: list = []

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        type(self).visti.append((self.path, self.headers.get("X-Codeium-Csrf-Token"), self.rfile.read(n)))
        if self.headers.get("X-Codeium-Csrf-Token") == "vai-altrove":
            self.send_response(302)
            self.send_header("Location", "http://example.com/")
            self.end_headers()
            return
        corpo = OK.encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(corpo)))
        self.end_headers()
        self.wfile.write(corpo)

    def log_message(self, *a):
        pass


def test_client_locale_vero(monkeypatch):
    for v in ("http_proxy", "HTTP_PROXY", "all_proxy", "ALL_PROXY"):
        monkeypatch.setenv(v, "http://10.255.255.1:9")          # un proxy che non risponde: non va usato
    monkeypatch.delenv("no_proxy", raising=False)
    monkeypatch.delenv("NO_PROXY", raising=False)
    srv = http.server.HTTPServer(("127.0.0.1", 0), _Gestore)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        _Gestore.visti = []
        porta = srv.server_address[1]
        status, text = ag._richiesta(ag._HttpLocale(), porta, "tok-locale")
        assert status == 200 and ag.parse(json.loads(text), ADESSO)
        assert _Gestore.visti == [(ag.PERCORSO, "tok-locale", ag.CORPO.encode())]
        status, _ = ag._richiesta(ag._HttpLocale(), porta, "vai-altrove")
        assert status == 302 and len(_Gestore.visti) == 2         # la redirezione non si segue
    finally:
        srv.shutdown()
        srv.server_close()
    with pytest.raises(ValueError):
        ag._HttpLocale().post("http://example.com:80/x", {}, "{}")


# ---------- diagnostica, risposte salvate, account ----------

def test_diag_e_sanifica():
    url = "http://127.0.0.1:52101" + ag.PERCORSO
    assert diag.servizio(url) == "antigravity"
    riga = diag.riga(ADESSO, url, 403, "csrf non valido")
    assert "127.0.0.1/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary" in riga
    nomi = [(s, n) for s, n, rx in sanifica.SERVIZI if rx.search(url)]
    assert nomi == [("antigravity", "quota-summary")]


def test_niente_account_in_piu():
    raw = [{"service": "antigravity", "n": 2, "name": "Lavoro"}, {"service": "claude", "n": 2, "name": "Lavoro"}]
    assert [a["service"] for a in conti.parse_accounts(raw)] == ["claude"]
    assert conti.next_account_number([], "antigravity") is None


class _Tray:
    def __init__(self):
        self.notes = []

    def notify(self, text, title):
        self.notes.append((title, text))

    def __getattr__(self, name):
        return lambda *a, **k: None


def _app(tmp_path, monkeypatch, creds):
    from usageai import app as app_mod
    from usageai import storage
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: creds.get(pid))
    return app_mod.UsageApp(providers=[BY_ID["antigravity"]], http=object(), tray=_Tray())


def test_app_solo_con_la_spunta_e_mai_accesso_scaduto(tmp_path, monkeypatch):
    assert _app(tmp_path, monkeypatch, {}).active_providers() == []
    a = _app(tmp_path, monkeypatch, {"antigravity": ag.AUTO})
    assert [(p.id, c) for p, c in a.active_providers()] == [("antigravity", ag.AUTO)]
    monkeypatch.setattr(sys, "platform", "linux")
    a.settings.auth_alerts_enabled = True
    a.check_once()
    assert a.errors["antigravity"] == ag.SOLO_WINDOWS
    assert "antigravity" not in a.auth_warned
    assert not any("accesso" in t.lower() for t, _ in a.tray.notes)


def _impostazioni(monkeypatch, configured, spunta):
    """Apre le Impostazioni, mette o toglie la spunta di Antigravity se serve e salva; le credenziali di on_save."""
    tk = pytest.importorskip("tkinter")
    import gc as gcmod
    from usageai import settings_ui
    from usageai.core import Settings
    trovati: dict = {}
    vero_bottone, vero_check = settings_ui.ttk.Button, settings_ui.ttk.Checkbutton

    def spia_bottone(*a, **k):
        if k.get("text") == "Salva":
            trovati["salva"] = k["command"]
        return vero_bottone(*a, **k)

    def spia_check(*a, **k):
        if k.get("text") == "Leggi le quote dall'app Antigravity aperta su questo PC":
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


def test_impostazioni_spunta_antigravity(monkeypatch):
    iniziale, salvate = _impostazioni(monkeypatch, {"claude": True}, None)
    assert iniziale is False and salvate == [{}]                       # spenta di default, nulla cambia
    iniziale, salvate = _impostazioni(monkeypatch, {"claude": True}, True)
    assert salvate == [{"antigravity": ag.AUTO}]                        # spunta messa: si attiva
    iniziale, salvate = _impostazioni(monkeypatch, {"antigravity": True}, False)
    assert iniziale is True and salvate == [{"antigravity": None}]      # spunta tolta: credenziale cancellata
