"""Settima tornata, modifica 66 «Ritocchi dopo la sesta tornata»: punti 4 (Copilot, D46) e 7 (coda del silenzio, D49)."""
from __future__ import annotations

from pathlib import Path

from usageai.core import Settings

from test_app import FakeProvider
from test_conti_revisione import _app, _save
from test_revisione6_servizi import _copilot

README = Path(__file__).resolve().parents[2] / "README.md"


def _ov(a):
    """Chiavi degli avvisi «oltre i crediti» di un controllo."""
    return [k for k in (x.key for x in a.check_once()) if k.endswith(":overage")]


def _notif(a):
    return a.caches.get("saldi", {}).get("copilot_overage_notified")


# --- Punto 4 (M4, D46): credenziale di Copilot cambiata, anche incollata uguale, = account nuovo -------------------------

def test_reincollare_lo_stesso_token_copilot_avvisa_una_volta_di_nuovo(tmp_path, monkeypatch):
    cop = FakeProvider("copilot", "Copilot", _copilot(300, 420))
    creds = {"copilot": "t"}
    a = _app(tmp_path, monkeypatch, [cop], creds, [])
    assert _ov(a) == ["copilot:overage"]
    assert _ov(a) == []
    # Lo stesso token incollato di nuovo nelle Impostazioni: l'app non sa da quale account viene.
    _save(a, monkeypatch, Settings(), {"copilot": "t"})
    assert _notif(a) == []
    assert _ov(a) == ["copilot:overage"]   # un avviso in più
    assert _ov(a) == []   # una sola volta
    assert _notif(a) == ["copilot"]


def test_readme_copilot_credenziale_cambiata_conta_come_account_nuovo():
    riga = next(r for r in README.read_text(encoding="utf-8").splitlines() if "**Copilot oltre i compresi**" in r)
    assert riga.endswith(
        "Cambiare la credenziale di Copilot (incollare un token, anche lo stesso, o rifare «Accedi con GitHub») o "
        "spegnere e riaccendere Copilot conta come un account nuovo: se è già oltre i compresi l'avviso arriva "
        "un'altra volta, una sola. L'app non sa da quale account viene un token, e un avviso in più è meglio di uno "
        "perso.")
