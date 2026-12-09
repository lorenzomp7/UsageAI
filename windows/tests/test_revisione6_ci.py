"""Sesta tornata, CI (rev. 6 Q-CI1…11, D34): Sentinella, percorsi, pubblicazione solo se cambia l'app, utf-8,
azioni fissate a uno SHA, .gitignore. Si legge il testo dei file dalla radice della repo."""

import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
WF = ROOT / ".github" / "workflows"
WORKFLOWS = ("build-android.yml", "build-windows.yml", "sentinella.yml", "pagina-release.yml", "tag-main.yml")


def leggi(nome: str) -> str:
    return (WF / nome).read_text(encoding="utf-8")


def righe_uses(nome: str) -> list[str]:
    return [r.strip() for r in leggi(nome).splitlines() if re.match(r"\s*(-\s+)?uses:", r)]


def test_azioni_fissate_a_uno_sha():
    for nome in WORKFLOWS:
        uses = righe_uses(nome)
        assert uses, nome
        for r in uses:
            # «uses: owner/azione@<40 cifre esadecimali> # vX.Y.Z»: la versione leggibile resta nel commento.
            assert re.search(r"@[0-9a-f]{40}\s+#\s*v\d+\.\d+\.\d+\s*$", r), f"{nome}: {r}"


def test_stesse_azioni_stesso_sha():
    # La stessa azione ha lo stesso SHA in tutti i workflow (si aggiornano insieme).
    visti: dict[str, str] = {}
    for nome in WORKFLOWS:
        for r in righe_uses(nome):
            azione, sha = re.search(r"uses:\s*([^@\s]+)@([0-9a-f]{40})", r).groups()
            assert visti.setdefault(azione, sha) == sha, f"{azione}: SHA diversi"
    assert visti["actions/checkout"] == "11d5960a326750d5838078e36cf38b85af677262"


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


def test_note_della_build_lette_in_utf8():
    for nome in ("build-android.yml", "build-windows.yml"):
        righe = [r for r in leggi(nome).splitlines() if 'subprocess.run(["git", "log"' in r]
        assert len(righe) == 1, nome
        assert 'encoding="utf-8"' in righe[0], nome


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


def test_gitignore_orologio_e_debug_keystore():
    gi = (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
    assert "android/wear/build/" in gi
    assert gi.index("android/wear/build/") == gi.index("android/app/build/") + 1
    if shutil.which("git") is None or not (ROOT / ".git").exists():
        pytest.skip("git non disponibile")
    r = subprocess.run(["git", "check-ignore", "-q", "android/app/debug.keystore"], cwd=ROOT)
    assert r.returncode == 1, "debug.keystore non deve essere ignorato (serve per le prove e per DEBUG_CERT_SHA256)"


def comandi_sostituiti(nome: str) -> list[str]:
    """Ogni «$(gh …)» e «$(python …)» di un workflow, con le righe di continuazione («\\» a fine riga)."""
    righe = leggi(nome).splitlines()
    out = []
    for i, r in enumerate(righe):
        if re.search(r"\$\((gh|python3?)\s", r):
            cmd = [r]
            while cmd[-1].rstrip().endswith("\\") and i + len(cmd) < len(righe):
                cmd.append(righe[i + len(cmd)])
            out.append("\n".join(cmd))
    return out


def test_sostituzioni_senza_ritorno_a_capo_di_windows():
    # Revisione B3, punto 1: su windows-latest python.exe (e gh) scrivono "\r\n" e la bash di Git non toglie "\r":
    # «abc1234\r» non è un commit e «Serve pubblicare?» pubblicava sempre. Ogni $(…) toglie il "\r".
    trovati = 0
    for nome in WORKFLOWS:
        for cmd in comandi_sostituiti(nome):
            trovati += 1
            assert "tr -d '\\r'" in cmd, f"{nome}: {cmd}"
            if "python" in cmd.split("$(", 1)[1][:10]:
                assert "print(" not in cmd and "sys.stdout.write(" in cmd, f"{nome}: {cmd}"
    assert trovati >= 5


# ---------- Nona tornata (D58–D63): pagina della release «ultima-build» ----------

PUBBLICAZIONE = (("build-android.yml", "android", "firma-pubblica"), ("build-windows.yml", "windows", "pubblica"))


def passo(nome_wf: str, nome_passo: str) -> str:
    """Il testo di un passo («- name: …») fino al passo dopo o alla fine del job."""
    w = leggi(nome_wf)
    i = w.index(f"- name: {nome_passo}\n")
    fine = re.search(r"\n      - (name|uses):|\n  [A-Za-z]", w[i + 1:])
    return w[i:i + 1 + fine.start()] if fine else w[i:]


def test_pagina_della_release_dopo_la_pubblicazione():
    for nome, piattaforma, _ in PUBBLICAZIONE:
        w = leggi(nome)
        assert w.index("- name: Pubblica nella release «ultima-build»") < w.index("- name: Aggiorna la pagina della release"), nome
        p = passo(nome, "Aggiorna la pagina della release")
        assert "GH_TOKEN: ${{ github.token }}" in p, nome
        assert f"python3 ../tools/pagina_release.py --piattaforma {piattaforma}" in p, nome
        # mod. 70: l'unico secret del passo è il token facoltativo per spostare il tag
        assert re.findall(r"secrets\.[A-Z_]+", p) == ["secrets.USAGEAI_TAG_TOKEN"], nome


def test_release_creata_con_titolo_nuovo_e_target():
    for nome, _, _ in PUBBLICAZIONE:
        p = passo(nome, "Pubblica nella release «ultima-build»")
        crea = p[p.index("gh release create ultima-build"):].split("|| true")[0]
        assert '--target "$GITHUB_SHA"' in crea and '--title "Ultima build di UsageAI"' in crea, nome
        assert "APK e EXE aggiornati automaticamente" not in leggi(nome), nome


def test_nessuna_concurrency_condivisa():
    # D58: in un gruppo condiviso GitHub annullerebbe una pubblicazione in attesa; la pagina si ricontrolla da sola.
    for nome, _, job in PUBBLICAZIONE:
        w = leggi(nome)
        blocco_job = w.split(f"\n  {job}:\n")[1].split("\n  # ")[0]
        assert "concurrency:" not in blocco_job, nome
        assert w.count("concurrency:") == 1, nome
        assert "group: ${{ github.workflow }}-${{ github.ref }}" in w, nome


def test_potatura_solo_nello_script():
    # D61: le copie numerate vecchie le toglie tools/pagina_release.py (mai il file indicato dal JSON).
    for nome, piattaforma, _ in PUBBLICAZIONE:
        w = leggi(nome)
        for vecchio in ("delete-asset", "nums[:-2]", "vecchi.txt"):
            assert vecchio not in w, f"{nome}: {vecchio}"
        numero = "$USAGEAI_VERSION_CODE" if piattaforma == "android" else "$GITHUB_RUN_NUMBER"
        p = passo(nome, "Aggiorna la pagina della release")
        assert f'python3 ../tools/pagina_release.py --piattaforma {piattaforma} --numero "{numero}"' in p, nome
        # Ordine dei caricamenti invariato: numerato → JSON → nome fisso (il JSON indica sempre un file che c'è).
        pub = passo(nome, "Pubblica nella release «ultima-build»")
        su = [m.start() for m in re.finditer(r"gh release upload ultima-build ", pub)]
        file = [pub[i:].split("\n")[0] for i in su]
        assert "UsageAI-${" in file[0] and "update-" in file[1] and all("UsageAI-${" not in f for f in file[2:]), file


def test_workflow_pagina_release():
    # D63: rifà la pagina senza una build nuova; solo a mano e solo su main.
    w = leggi("pagina-release.yml")
    trigger = w.split("\non:\n")[1].split("\n\n")[0]
    assert "workflow_dispatch:" in trigger
    for altro in ("push", "schedule", "pull_request", "workflow_run", "release"):
        assert altro not in trigger, altro
    cima, job = w.split("\njobs:\n")
    assert "permissions:\n  contents: read" in cima and "write" not in cima
    assert "    permissions:\n      contents: write" in job
    assert "if: github.ref == 'refs/heads/main'" in job
    assert "python3 tools/pagina_release.py --piattaforma tutte" in job
    assert "--numero" not in w and re.findall(r"secrets\.[A-Z_]+", w) == ["secrets.USAGEAI_TAG_TOKEN"]
    assert "group: pagina-release" in w and "cancel-in-progress: false" in w
    assert "GH_TOKEN: ${{ github.token }}" in job


def test_workflow_tag_su_main():
    # Mod. 71: a ogni push su main il tag segue l'ultimo commit di main; solo il tag, niente pagina né file.
    w = leggi("tag-main.yml")
    trigger = w.split("\non:\n")[1].split("\n\n")[0]
    assert "push:\n    branches: [main]" in trigger
    for altro in ("pull_request", "schedule", "workflow_run", "release", "paths"):
        assert altro not in trigger, altro
    cima, job = w.split("\njobs:\n")
    assert "permissions:\n  contents: read" in cima and "write" not in cima
    assert "    permissions:\n      contents: write" in job
    assert "if: github.ref == 'refs/heads/main'" in job
    assert 'python3 tools/pagina_release.py --solo-tag "$GITHUB_SHA"' in job
    assert "--piattaforma" not in w and "gh release" not in w
    assert re.findall(r"secrets\.[A-Z_]+", w) == ["secrets.USAGEAI_TAG_TOKEN"]
    assert "group: tag-main" in w and "cancel-in-progress: false" in w
    assert "GH_TOKEN: ${{ github.token }}" in job


def test_token_del_tag_solo_in_job_con_environment_firma():
    # Mod. 73: USAGEAI_TAG_TOKEN sta nell'Environment «firma» (limitato a main), non tra i secret della repo.
    for nome in WORKFLOWS:
        w = leggi(nome)
        for job in re.split(r"\n  (?=[a-z][a-z-]*:\n)", w.split("\njobs:\n")[1]):
            if "secrets.USAGEAI_TAG_TOKEN" in job:
                assert "\n    environment: firma" in job, f"{nome}: {job.splitlines()[0]}"
                assert "github.ref == 'refs/heads/main'" in job, nome
    # Windows: nell'Environment c'è anche la chiave, ma il job della pubblicazione non la legge.
    pub = leggi("build-windows.yml").split("\n  pubblica:\n")[1]
    assert re.findall(r"secrets\.[A-Z_]+", pub) == ["secrets.USAGEAI_TAG_TOKEN"]


def test_sentinella_non_avvia_la_pagina():
    assert "pagina-release" not in leggi("sentinella.yml")


def test_commento_degli_sha_uguale_in_tutti_i_workflow():
    for nome in WORKFLOWS:
        w = leggi(nome)
        assert "uguali nei workflow, con lo SHA del tag" in w and "nei tre workflow" not in w, nome
