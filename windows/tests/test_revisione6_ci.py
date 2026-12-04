"""Sesta tornata, CI (rev. 6 Q-CI1…11, D34): Sentinella, percorsi, pubblicazione solo se cambia l'app.
Si legge il testo dei file dalla radice della repo."""

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WF = ROOT / ".github" / "workflows"
WORKFLOWS = ("build-android.yml", "build-windows.yml", "sentinella.yml")


def leggi(nome: str) -> str:
    return (WF / nome).read_text(encoding="utf-8")








def test_pricing_json_nei_percorsi_di_build_windows_e_della_sentinella():
    w = leggi("build-windows.yml")
    push = re.search(r"push:\s*\n\s*branches:.*\n\s*paths:\s*(\[.*\])", w).group(1)
    pr = re.search(r"pull_request:\s*\n\s*paths:\s*(\[.*\])", w).group(1)
    assert '"pricing.json"' in push and '"pricing.json"' in pr
    s = leggi("sentinella.yml")
    assert 'check build-windows.yml "windows fixtures tools pricing.json .github/workflows/build-windows.yml"' in s
    # Android: gli stessi percorsi di build-android.yml (niente tools/, che non fa partire quella build).
    assert 'check build-android.yml "android fixtures .github/workflows/build-android.yml"' in s


def test_sentinella_non_rilancia_una_build_gia_fallita():
    s = leggi("sentinella.yml")
    assert "conclusion" in s and "già fallita" in s
    assert "--json headSha,status,conclusion" in s
    # Il controllo viene prima dell'avvio della build.
    assert s.index("già fallita") < s.index('gh workflow run "$workflow"')
    assert "di solito poche volte al giorno" in s




def test_pubblicazione_solo_se_cambia_l_app():
    for nome, file_json, job in (
        ("build-android.yml", "update-android.json", "firma-pubblica"),
        ("build-windows.yml", "update-windows.json", "pubblica"),
    ):
        w = leggi(nome)
        assert re.search(r"workflow_dispatch:\s*\n\s*inputs:\s*\n\s*forza:", w), nome
        assert "name: Serve pubblicare?" in w and "id: serve" in w, nome
        assert "fetch-depth: 0" in w, nome
        assert file_json in w.split("name: Serve pubblicare?")[1].split("- name:")[0], nome
        assert "pubblica: ${{ steps.serve.outputs.pubblica }}" in w, nome
        blocco_job = w.split(f"\n  {job}:\n")[1]
        # «if:» su una riga o piegato su più righe («if: >-» e le righe più rientrate sotto).
        condizione = re.search(r"\n    if: (.*(?:\n      .*)*)", blocco_job).group(1)
        assert "needs.build.outputs.pubblica != 'false'" in condizione, nome
