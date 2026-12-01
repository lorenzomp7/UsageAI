"""Mod. 47: saldi prepagati di Moonshot, xAI, DeepInfra e fal. Stessi casi di SaldiApiTest.kt.

Le fixture sono costruite sulla forma dei plugin di CodexBar: da confermare con una registrazione vera.
"""
import json
from pathlib import Path

import pytest

from usageai import diag, sanifica
from usageai.core import PROVIDER_NAMES
from usageai.providers import BY_ID, PROVIDERS, ApiError, AuthError
from usageai.providers import saldi_api as sa
from usageai.saldi import is_low_balance

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures"


def fixture(path: str):
    return json.loads((FIXTURES / path).read_text(encoding="utf-8"))


# ---------- Moonshot ----------

def test_moonshot_target():
    assert sa.moonshot_target("sk-abc") == ("https://api.moonshot.ai/v1/users/me/balance", "sk-abc")
    assert sa.moonshot_target(" CN: sk-abc ") == ("https://api.moonshot.cn/v1/users/me/balance", "sk-abc")
    assert sa.moonshot_currency(sa.moonshot_target("cn:x")[0]) == "CNY"
    assert sa.moonshot_currency(sa.moonshot_target("x")[0]) == "USD"


def test_moonshot_fixture_e_debito():
    w = sa.moonshot_balance(fixture("moonshot/balance.costruita.json"), "USD")
    assert (w.provider, w.key, w.label, w.is_info, w.amount) == ("moonshot", "moonshot:balance", "Saldo", True, 4.2)
    assert w.note == "4,20 $ (contanti 3,00 $ · buoni 1,20 $)"
    d = sa.moonshot_balance(fixture("moonshot/balance-debito.costruita.json"), "CNY")
    assert d.note == "50,00 CNY · debito 1,00 CNY" and d.amount == 50
    zero = sa.moonshot_balance({"code": 0, "scode": "0x0", "status": True,
                                "data": {"available_balance": 0, "voucher_balance": 0, "cash_balance": 0}}, "USD")
    assert zero.note == "0,00 $: ricarica il credito"


@pytest.mark.parametrize("data", [
    {}, [], {"code": 0, "scode": "", "status": True},
    {"code": 0, "scode": "", "status": True, "data": {"available_balance": "4", "voucher_balance": 0,
                                                       "cash_balance": 0}},
    {"code": 0, "scode": "", "status": True, "data": {"available_balance": 4, "cash_balance": 0}},
    {"code": True, "scode": "", "status": True, "data": {"available_balance": 4, "voucher_balance": 0,
                                                          "cash_balance": 0}},
])
def test_moonshot_risposta_cambiata(data):
    with pytest.raises(ApiError, match="Risposta di Moonshot \\(API\\) cambiata"):
        sa.moonshot_balance(data, "USD")


def test_moonshot_codice_di_errore():
    data = {"code": 5, "scode": "0x5", "status": False,
            "data": {"available_balance": 4, "voucher_balance": 0, "cash_balance": 4}}
    with pytest.raises(ApiError, match="Moonshot \\(API\\) non ha dato il saldo questa volta"):
        sa.moonshot_balance(data, "USD")


# ---------- xAI ----------

def test_xai_parts():
    assert sa.xai_parts("team key") == ("team", "key")
    assert sa.xai_parts(" team-1\nchiave-gestione ") == ("team-1", "chiave-gestione")
    assert sa.xai_parts("solochiave") is None
    assert sa.xai_parts("a b c") is None
    assert sa.xai_parts("te/am key") is None
    assert sa.xai_parts(".. key") is None


def test_xai_balance():
    w = sa.xai_balance(fixture("xai/prepaid-balance.costruita.json"))
    assert w.note == "10,00 $" and w.amount == 10.0 and w.key == "xai:balance"
    assert sa.xai_balance({"total": {"val": "-333"}}).amount == pytest.approx(3.33)
    assert sa.xai_balance({"total": {"val": "0"}}).note == "0,00 $: ricarica il credito"
    debito = sa.xai_balance({"total": {"val": "2500"}})
    assert debito.amount == -25.0 and debito.note == "-25,00 $: ricarica il credito"
    for male in ({"total": {"val": "n/a"}}, {"total": {"val": -1000}}, {"total": {}}, {}, [],
                 {"total": {"val": "-" + "9" * 400}}):   # centinaia di cifre: infinito, rifiutato
        with pytest.raises(ApiError, match="Risposta di xAI \\(API\\) cambiata"):
            sa.xai_balance(male)


# ---------- DeepInfra ----------

def test_deepinfra_balance():
    w = sa.deepinfra_balance(fixture("deepinfra/checklist.costruita.json"))
    assert w.note == "10,00 $" and w.amount == 10.0
    s = sa.deepinfra_balance(fixture("deepinfra/checklist-sospeso.costruita.json"))
    assert s.note == "0,00 $ · 2,00 $ da pagare · sospeso: Payment review" and s.amount == 0.0
    assert sa.deepinfra_balance({"stripe_balance": 0, "recent": -1}).note == "0,00 $: ricarica il credito"
    assert sa.deepinfra_balance({"stripe_balance": -5, "recent": 1, "suspended": True}).note == "4,00 $ · sospeso"
    for male in ({"stripe_balance": "5", "recent": 1}, {"recent": 1}, {"stripe_balance": -5}, []):
        with pytest.raises(ApiError, match="Risposta di DeepInfra cambiata"):
            sa.deepinfra_balance(male)


# ---------- fal ----------

def test_fal_balance():
    w = sa.fal_balance(fixture("fal/billing.costruita.json"))
    assert w.note == "4,20 $" and w.amount == 4.2 and w.key == "fal:balance"
    assert sa.fal_balance({"credits": {"current_balance": 7, "currency": "EUR"}}).note == "7,00 EUR"
    assert sa.fal_balance({"credits": {"current_balance": 3, "currency": "usd-ish"}}).note == "3,00 $"
    assert sa.fal_balance({"credits": {"current_balance": " 12.75 "}}).amount == 12.75
    with pytest.raises(ApiError, match="fal non ha dato il saldo questa volta"):
        sa.fal_balance(fixture("fal/billing-senza-credits.costruita.json"))
    for raw in (None, "abc", [1], True, "1e3", "9" * 400, "-" + "9" * 400):   # infinito: rifiutato
        with pytest.raises(ApiError, match="Risposta di fal cambiata"):
            sa.fal_balance({"credits": {"current_balance": raw}})


def test_saldo_basso_sulla_riga():
    w = sa.fal_balance(fixture("fal/billing.costruita.json"))
    assert is_low_balance(w, 5.0) and not is_low_balance(w, 4.0)
    assert not is_low_balance(sa.deepinfra_balance(fixture("deepinfra/checklist.costruita.json")), 5.0)


# ---------- servizi con http finto ----------

class R:
    def __init__(self, status, text):
        self.status_code, self.text = status, text


class Http:
    def __init__(self, status=200, text="{}"):
        self.status, self.text, self.calls = status, text, []

    def get(self, url, headers=None, timeout=None):
        self.calls.append((url, headers))
        return R(self.status, self.text)


def test_servizi_registrati_con_i_nomi():
    for pid, nome in (("moonshot", "Moonshot (API)"), ("xai", "xAI (API)"), ("deepinfra", "DeepInfra"),
                      ("fal", "fal")):
        assert PROVIDER_NAMES[pid] == nome and BY_ID[pid].name == nome
    ids = [p.id for p in PROVIDERS]
    assert ids[ids.index("deepseek") + 1:ids.index("deepseek") + 5] == ["moonshot", "xai", "deepinfra", "fal"]
    from usageai.app import USAGE_PAGES
    assert all(USAGE_PAGES[p].startswith("https://") for p in ("moonshot", "xai", "deepinfra", "fal"))


def test_moonshot_fetch_intestazioni_e_cn():
    http = Http(text=json.dumps(fixture("moonshot/balance.costruita.json")))
    [w] = BY_ID["moonshot"].fetch("cn:sk-segreta", http, {})
    url, headers = http.calls[0]
    assert url == "https://api.moonshot.cn/v1/users/me/balance"
    assert headers["Authorization"] == "Bearer sk-segreta" and w.note.startswith("4,20 CNY")
    with pytest.raises(AuthError, match="La chiave di Moonshot \\(API\\) non è valida"):
        BY_ID["moonshot"].fetch("k", Http(401), {})


def test_xai_fetch():
    http = Http(text='{"total": {"val": "-1000"}}')
    [w] = BY_ID["xai"].fetch("team-1 chiave", http, {})
    assert http.calls[0][0] == "https://management-api.x.ai/v1/billing/teams/team-1/prepaid/balance"
    assert http.calls[0][1]["Authorization"] == "Bearer chiave" and w.amount == 10.0
    with pytest.raises(ApiError, match="scrivi il team ID, uno spazio e la chiave di gestione"):
        BY_ID["xai"].fetch("chiave", Http(), {})
    with pytest.raises(ApiError, match="xAI non trova questo team"):
        BY_ID["xai"].fetch("team chiave", Http(404), {})
    with pytest.raises(AuthError, match="La chiave di xAI \\(API\\) non è valida"):
        BY_ID["xai"].fetch("team chiave", Http(403), {})
    with pytest.raises(ApiError, match="429"):
        BY_ID["xai"].fetch("team chiave", Http(429), {})


def test_deepinfra_e_fal_fetch():
    http = Http(text='{"stripe_balance": -12.5, "recent": 2.5}')
    [w] = BY_ID["deepinfra"].fetch(" dik ", http, {})
    assert http.calls[0] == ("https://api.deepinfra.com/payment/checklist?compute_owed=true",
                             {"Authorization": "Bearer dik", "Accept": "application/json"})
    assert w.amount == 10.0
    http = Http(text='{"credits": {"current_balance": 4.2}}')
    BY_ID["fal"].fetch("fk", http, {})
    assert http.calls[0][0] == "https://api.fal.ai/v1/account/billing?expand=credits"
    assert http.calls[0][1]["Authorization"] == "Key fk"
    with pytest.raises(ApiError, match="fal: alla chiave manca il permesso di lettura della fatturazione"):
        BY_ID["fal"].fetch("fk", Http(403), {})
    with pytest.raises(AuthError, match="La chiave di fal non è valida"):
        BY_ID["fal"].fetch("fk", Http(401), {})


# ---------- diagnosi e risposte salvate ----------

def test_diagnosi_e_sanifica():
    assert diag.servizio("https://management-api.x.ai/v1/billing/teams/t/prepaid/balance") == "xai"
    assert diag.servizio("https://api.x.ai/v1/x") == "grok"
    assert diag.servizio("https://cli-chat-proxy.grok.com/v1/billing") == "grok"
    assert diag.servizio("https://api.moonshot.ai/v1/users/me/balance") == "moonshot"
    assert diag.servizio("https://api.kimi.com/coding/v1/usages") == "kimi"
    assert diag.servizio("https://api.deepinfra.com/payment/checklist") == "deepinfra"
    assert diag.servizio("https://api.fal.ai/v1/account/billing") == "fal"
    assert sanifica.servizio_di("https://api.moonshot.cn/v1/users/me/balance") == ("moonshot", "balance")
    assert sanifica.servizio_di("https://management-api.x.ai/v1/billing/teams/t/prepaid/balance") == \
        ("xai", "prepaid-balance")
    assert sanifica.servizio_di("https://api.deepinfra.com/payment/checklist?compute_owed=true") == \
        ("deepinfra", "checklist")
    assert sanifica.servizio_di("https://api.fal.ai/v1/account/billing?expand=credits") == ("fal", "billing")
    pulito = sanifica.pulisci({"username": "mario-rossi", "credits": {"current_balance": 4.2}}, {})
    assert pulito["username"].startswith("id-") and pulito["credits"]["current_balance"] == 4.2


# ---------- mod. 10: Gemini CLI (solo Windows) ----------

import base64   # noqa: E402
from datetime import datetime, timedelta, timezone   # noqa: E402

from usageai.providers import gemini_cli as gc   # noqa: E402

ADESSO = datetime(2026, 12, 1, 8, 0, tzinfo=timezone.utc)


def _creds(tmp_path, scade_tra=timedelta(hours=1), hd=None, token="ya29.token-finto"):
    claims = {"email": "utente@example.com", **({"hd": hd} if hd else {})}
    parte = base64.urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip("=")
    data = {"access_token": token, "refresh_token": "1//rinnovo", "id_token": f"aaa.{parte}.bbb",
            "expiry_date": int((ADESSO + scade_tra).timestamp() * 1000)}
    p = tmp_path / ".gemini" / "oauth_creds.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(data), encoding="utf-8")
    return p


def test_gemini_cli_file_e_token(tmp_path):
    assert gc.creds_file(tmp_path) == tmp_path / ".gemini" / "oauth_creds.json"
    p = _creds(tmp_path)
    assert gc.leggi_token(p, ADESSO) == "ya29.token-finto"
    # errori normali (ApiError), mai AuthError: niente notifica «accesso scaduto» (decisione della revisione)
    with pytest.raises(ApiError, match="Accesso di Gemini CLI scaduto: apri Gemini CLI"):
        gc.leggi_token(_creds(tmp_path, scade_tra=-timedelta(seconds=1)), ADESSO)
    with pytest.raises(ApiError, match="Gemini CLI non è collegata su questo PC"):
        gc.leggi_token(tmp_path / "manca.json", ADESSO)
    with pytest.raises(ApiError, match="non è collegata"):
        gc.leggi_token(_creds(tmp_path, token=""), ADESSO)
    assert gc.dominio(_creds(tmp_path, hd="azienda.it")) == "azienda.it"
    assert gc.dominio(_creds(tmp_path)) is None


def test_gemini_cli_parse_quota():
    ws = gc.parse_quota(fixture("geminicli/retrieveUserQuota.costruita.json"), ADESSO)
    assert [(w.key, w.label) for w in ws] == [("geminicli:pro", "Modelli Pro"), ("geminicli:flash", "Modelli Flash"),
                                              ("geminicli:flash-lite", "Modelli Flash Lite")]
    pro, flash, lite = ws
    assert pro.utilization == pytest.approx(70.0)          # due bucket Pro: 0,3 e 0,5 → vince 0,3
    assert pro.resets_at == datetime(2026, 12, 2, 9, 0, tzinfo=timezone.utc) and pro.length is None
    assert flash.utilization == pytest.approx(60.0)        # stesso modello due volte: vince 0,4
    assert flash.resets_at == datetime(2026, 12, 2, 7, 0, tzinfo=timezone.utc)
    assert lite.utilization == 0.0
    solo_flash = gc.parse_quota({"buckets": [{"modelId": "gemini-2.5-flash", "remainingFraction": 0.25}]})
    assert [w.key for w in solo_flash] == ["geminicli:flash"] and solo_flash[0].resets_at is None
    with pytest.raises(ApiError, match="non riporta quote"):
        gc.parse_quota({"buckets": []})
    with pytest.raises(ApiError, match="Risposta di Gemini CLI cambiata"):
        gc.parse_quota({})


def test_gemini_cli_load_code_assist():
    unsupported = fixture("geminicli/loadCodeAssist-unsupported.costruita.json")
    assert gc.ineleggibile(unsupported) is True
    assert gc.ineleggibile(unsupported, "azienda.it") is False            # Workspace: fuori dal blocco
    assert gc.ineleggibile({**unsupported, "paidTier": {"name": "Gemini Code Assist Standard"}}) is False
    assert gc.ineleggibile({"currentTier": {"id": "free-tier"}}) is False
    assert gc.progetto({"cloudaicompanionProject": " progetto-1 "}) == "progetto-1"
    assert gc.progetto({"cloudaicompanionProject": {"id": "p2"}}) == "p2"
    assert gc.progetto({"cloudaicompanionProject": {"projectId": "p3"}}) == "p3"
    assert gc.progetto({}) is None
    assert gc.piano({"paidTier": {"name": " Code Assist Standard "}, "currentTier": {"id": "free-tier"}}) == \
        "Code Assist Standard"
    assert gc.piano({"currentTier": {"id": "standard-tier"}}) == "A pagamento"
    assert gc.piano({"currentTier": {"id": "free-tier"}}, "azienda.it") == "Workspace"
    assert gc.piano({"currentTier": {"id": "free-tier"}}) == "Gratuito"
    assert gc.piano({}) is None


class HttpPost:
    def __init__(self, risposte):
        self.risposte, self.calls = list(risposte), []

    def post(self, url, headers=None, data=None, timeout=None):
        self.calls.append((url, headers, json.loads(data)))
        status, body = self.risposte.pop(0)
        return R(status, body if isinstance(body, str) else json.dumps(body))


def test_gemini_cli_provider(tmp_path, monkeypatch):
    p = _creds(tmp_path)
    prov = BY_ID["geminicli"]
    assert prov.name == "Gemini CLI" and PROVIDER_NAMES["geminicli"] == "Gemini CLI"
    ids = [x.id for x in PROVIDERS]
    assert ids.index("geminicli") == ids.index("gemini") + 1
    salvate = []
    monkeypatch.setattr(gc.base, "OSSERVATORI", [lambda url, text: salvate.append(url)])
    http = HttpPost([(200, {"cloudaicompanionProject": "progetto-1", "currentTier": {"id": "standard-tier"}}),
                     (200, fixture("geminicli/retrieveUserQuota.costruita.json"))])
    ws = prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p)
    assert [w.key for w in ws] == ["geminicli:pro", "geminicli:flash", "geminicli:flash-lite", "geminicli:plan"]
    assert ws[-1].note == "A pagamento" and ws[-1].is_info
    (u1, h1, b1), (u2, h2, b2) = http.calls
    assert u1 == gc.LOAD_URL and b1 == {"metadata": {"ideType": "GEMINI_CLI", "pluginType": "GEMINI"}}
    assert u2 == gc.QUOTA_URL and b2 == {"project": "progetto-1"}
    assert h1["Authorization"] == "Bearer ya29.token-finto" == h2["Authorization"]
    assert salvate == [gc.QUOTA_URL]                            # loadCodeAssist non si salva mai
    # senza progetto: corpo vuoto
    http = HttpPost([(500, "{}"), (200, {"buckets": [{"modelId": "gemini-2.5-pro", "remainingFraction": 1}]})])
    prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p)
    assert http.calls[1][2] == {}


def test_gemini_cli_fuori_da_google_dal_18_06_2026(tmp_path):
    prov = BY_ID["geminicli"]
    p = _creds(tmp_path)
    unsupported = fixture("geminicli/loadCodeAssist-unsupported.costruita.json")
    http = HttpPost([(200, unsupported)])                       # nessun currentTier: subito il messaggio
    with pytest.raises(ApiError, match="dal 18/06/2026.*scheda «Gemini»"):
        prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p)
    assert len(http.calls) == 1
    vietato = {"error": {"code": 403, "status": "PERMISSION_DENIED",
                         "details": [{"reason": "SUBSCRIPTION_REQUIRED"}]}}
    http = HttpPost([(200, {**unsupported, "currentTier": {"id": "free-tier"}}), (403, vietato)])
    with pytest.raises(ApiError, match="dal 18/06/2026"):         # 403 dopo UNSUPPORTED_CLIENT
        prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p)
    http = HttpPost([(200, {"currentTier": {"id": "standard-tier"}}), (403, vietato)])
    with pytest.raises(ApiError, match="HTTP 403") as e:          # account con licenza: errore normale
        prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p)
    assert "18/06" not in str(e.value)
    p_ws = _creds(tmp_path, hd="azienda.it")                     # Workspace: niente messaggio
    http = HttpPost([(200, unsupported), (200, {"buckets": [{"modelId": "gemini-2.5-pro", "remainingFraction": 1}]})])
    assert prov.fetch(gc.AUTO, http, {}, now=ADESSO, path=p_ws)[0].key == "geminicli:pro"
    with pytest.raises(ApiError, match="Accesso di Gemini CLI scaduto"):
        prov.fetch(gc.AUTO, HttpPost([(401, "{}")]), {}, now=ADESSO, path=p)
    with pytest.raises(ApiError, match="Accesso di Gemini CLI scaduto"):            # 401 su retrieveUserQuota
        prov.fetch(gc.AUTO, HttpPost([(200, {"currentTier": {"id": "standard-tier"}}), (401, "{}")]), {},
                   now=ADESSO, path=p)
    with pytest.raises(ApiError, match="scaduto"):
        prov.fetch(gc.AUTO, HttpPost([]), {}, now=ADESSO, path=_creds(tmp_path, scade_tra=-timedelta(hours=1)))


def test_gemini_cli_auto_e_registro(tmp_path, monkeypatch):
    monkeypatch.setattr(gc.Path, "home", classmethod(lambda cls: tmp_path))
    assert BY_ID["geminicli"].auto_credential() is None
    _creds(tmp_path)
    assert BY_ID["geminicli"].auto_credential() is None   # mai da solo: solo con la spunta nelle Impostazioni
    assert BY_ID["geminicli"].su_richiesta == gc.AUTO
    assert diag.servizio(gc.QUOTA_URL) == "geminicli" and diag.servizio(gc.LOAD_URL) == "geminicli"
    assert diag.servizio("https://gemini.google.com/_/x") == "gemini"
    assert sanifica.servizio_di(gc.QUOTA_URL) == ("geminicli", "retrieveUserQuota")
    assert sanifica.servizio_di(gc.LOAD_URL) is None
    from usageai.app import USAGE_PAGES
    assert USAGE_PAGES["geminicli"].startswith("https://")
