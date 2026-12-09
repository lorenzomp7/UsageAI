"""Nona tornata (D58–D62): pagina della release «ultima-build» rifatta da tools/pagina_release.py.

Le funzioni pure si provano direttamente; quelle che parlano con GitHub con un `gh` finto in memoria (GhFinto),
iniettato nella classe Gh: nessuna chiamata vera, gira anche su windows-latest. I dati di partenza sono quelli
reali della release il 2026-12-07 (letti con l'API REST).
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import pagina_release as pr  # noqa: E402

REPO = "lorenzomp7/UsageAI"
COMMIT = "0529f3bb7767575428fb78c3a083091f0ac56c8a"
TAG_VECCHIO = "b7cec35b1101b76a6e2f81f5cdf0946614cc26fd"
SHA_APK = "44068cdb6034f33498037e02354c849979e1fd07bf425c662c2678f811e23d5a"
SHA_WEAR = "c3c646e6317b199b024839e74638762ad4d332445ca8e368209ec7f90d378700"
SHA_EXE = "c435ef2e8c2d82437ddca628ac9a2447bad6a576cb7049d261394e68029bcff6"
NOTE = "Test Android: attese con un limite nei test della settima tornata, una regressione dà un rosso invece di bloccare la CI (mod. 67, N11)"


def json_android(numero=1089, commit="0529f3b", notes=NOTE, sha=SHA_APK, published="2026-12-07T12:52:01Z") -> bytes:
    return json.dumps({
        "versionCode": numero, "versionName": "2.5", "sha256": sha,
        "apk": f"https://github.com/{REPO}/releases/download/ultima-build/UsageAI-{numero}.apk",
        "commit": commit, "notes": notes, "published": published,
    }, ensure_ascii=False, indent=2).encode("utf-8")


def json_windows(numero=83, commit="0529f3b", notes=NOTE, sha=SHA_EXE, published="2026-12-07T12:51:12Z") -> bytes:
    return json.dumps({
        "build": numero, "sha256": sha,
        "exe": f"https://github.com/{REPO}/releases/download/ultima-build/UsageAI-{numero}.exe",
        "commit": commit, "notes": notes, "published": published,
    }, ensure_ascii=False, indent=2).encode("utf-8")


class GhFinto:
    """`gh api` finto con lo stato della release in memoria; registra ogni chiamata (argomenti e stdin)."""

    def __init__(self):
        self.token_usati = []
        self.chiamate: list[tuple[list[str], bytes | None]] = []
        self.release = {"id": 460342391, "name": "Ultima build", "body": "APK e EXE aggiornati automaticamente a ogni push su main."}
        self.asset: dict[str, dict] = {}
        self._id = 845551000
        for n in (1084, 1087, 1089):
            self.metti(f"UsageAI-{n}.apk", b"apk %d" % n)
        for n in (79, 81, 83):
            self.metti(f"UsageAI-{n}.exe", b"exe %d" % n)
        self.metti("update-android.json", json_android())
        self.metti("update-windows.json", json_windows())
        self.metti("UsageAI.apk", b"apk 1089", SHA_APK)
        self.metti("UsageAI-Wear.apk", b"wear", SHA_WEAR)
        self.metti("UsageAI.exe", b"exe 83", SHA_EXE)
        self.tag_sha, self.tag_tipo = TAG_VECCHIO, "commit"
        self.storia = [TAG_VECCHIO, COMMIT]   # commit in ordine di storia (lineare)
        self.divergenti: set[str] = set()
        self.errori: dict[tuple[str, str], str] = {}   # (metodo, inizio del percorso) → stderr
        self.dopo_patch_release = None   # funzione chiamata dopo ogni PATCH della release
        self.dopo_lettura_release = None   # funzione chiamata dopo ogni GET della release

    def metti(self, nome, dati, digest=None):
        self._id += 1
        self.asset[nome] = {"id": self._id, "name": nome, "dati": dati,
                            "digest": f"sha256:{digest}" if digest else f"sha256:{'0' * 63}{len(self.asset) % 10}"}

    def scritture(self):
        return [(a, s) for a, s in self.chiamate if "-X" in a and a[a.index("-X") + 1] in ("PATCH", "DELETE", "POST")]

    def _completo(self, corto):
        return next((c for c in self.storia if c.startswith(corto)), None)

    def __call__(self, args, stdin=None, token=None):
        self.chiamate.append((list(args), stdin))
        self.token_usati.append((args[-1], token))
        assert args[0] == "api", args
        metodo, campi, i = "GET", {}, 1
        while i < len(args) - 1:
            if args[i] == "-X":
                metodo = args[i + 1]; i += 2
            elif args[i] in ("-f", "-F"):
                k, v = args[i + 1].split("=", 1); campi[k] = v; i += 2
            elif args[i] == "-H":
                i += 2
            elif args[i] == "--input":
                i += 2
            else:
                raise AssertionError(f"argomento inatteso: {args}")
        percorso = args[-1]
        for (m, inizio), testo in self.errori.items():
            if m == metodo and percorso.startswith(inizio):
                return SimpleNamespace(returncode=1, stdout=b"", stderr=testo.encode())
        try:
            out = self._rispondi(metodo, percorso, campi, stdin)
        except KeyError as e:
            return SimpleNamespace(returncode=1, stdout=b"", stderr=f"gh: Not Found (HTTP 404) {e}\r\n".encode())
        if isinstance(out, bytes):
            return SimpleNamespace(returncode=0, stdout=out, stderr=b"")
        return SimpleNamespace(returncode=0, stdout=json.dumps(out).encode(), stderr=b"")

    def _rispondi(self, metodo, percorso, campi, stdin):
        r = f"repos/{REPO}/"
        assert percorso.startswith(r), percorso
        p = percorso[len(r):]
        if metodo == "GET" and p == "releases/tags/ultima-build":
            if self.release is None:
                raise KeyError(p)
            out = dict(self.release)
            if self.dopo_lettura_release:
                self.dopo_lettura_release(self)
            return out
        if metodo == "GET" and p == f"releases/{self.release['id']}/assets?per_page=100":
            return [{"id": a["id"], "name": a["name"], "digest": a["digest"]} for a in self.asset.values()]
        if metodo == "GET" and p.startswith("releases/assets/"):
            n = int(p.rsplit("/", 1)[1])
            return next(a["dati"] for a in self.asset.values() if a["id"] == n)
        if metodo == "PATCH" and p == f"releases/{self.release['id']}":
            dati = json.loads(stdin.decode("utf-8"))
            self.release.update(name=dati["name"], body=dati["body"])
            if self.dopo_patch_release:
                self.dopo_patch_release(self)
            return dict(self.release)
        if metodo == "DELETE" and p.startswith("releases/assets/"):
            n = int(p.rsplit("/", 1)[1])
            nome = next(a["name"] for a in self.asset.values() if a["id"] == n)
            del self.asset[nome]
            return b""
        if metodo == "GET" and p == "git/ref/tags/ultima-build":
            return {"ref": "refs/tags/ultima-build", "object": {"sha": self.tag_sha, "type": self.tag_tipo}}
        if metodo == "GET" and p.startswith("commits/"):
            c = self._completo(p.split("/", 1)[1])
            if c is None:
                raise KeyError(p)
            return {"sha": c}
        if metodo == "GET" and p.startswith("compare/"):
            a, b = p.split("/", 1)[1].split("...")
            a, b = self._completo(a), self._completo(b)
            if a in self.divergenti or b in self.divergenti:
                return {"status": "diverged"}
            ia, ib = self.storia.index(a), self.storia.index(b)
            return {"status": "identical" if ia == ib else "ahead" if ib > ia else "behind"}
        if metodo == "PATCH" and p == "git/refs/tags/ultima-build":
            assert campi.get("force") == "false", campi
            nuovo = campi["sha"]
            assert self.storia.index(nuovo) >= self.storia.index(self.tag_sha), "non fast-forward"
            self.tag_sha = nuovo
            return {"object": {"sha": nuovo, "type": "commit"}}
        raise AssertionError(f"percorso non previsto: {metodo} {percorso}")


def gh_finto(g=None):
    g = g or GhFinto()
    return g, pr.Gh(REPO, esegui=g)


# ---------- funzioni pure ----------

def test_leggi_pubblicato_android_e_windows():
    a = pr.leggi_pubblicato(json_android(), "android")
    assert a == {"numero": 1089, "sha256": SHA_APK, "commit": "0529f3b", "published": "2026-12-07T12:52:01Z",
                 "versione": "2.5", "file": "UsageAI-1089.apk"}
    w = pr.leggi_pubblicato(json_windows(), "windows")
    assert w["numero"] == 83 and w["file"] == "UsageAI-83.exe" and w["commit"] == "0529f3b" and w["versione"] == ""


def test_leggi_pubblicato_rifiuta():
    assert pr.leggi_pubblicato(None, "android") is None
    assert pr.leggi_pubblicato(b"non json", "android") is None
    assert pr.leggi_pubblicato(b"[1, 2]", "android") is None
    for numero in (True, "1089", 0, -3):
        dati = json.loads(json_android()); dati["versionCode"] = numero
        assert pr.leggi_pubblicato(json.dumps(dati).encode(), "android") is None, numero
    dati = json.loads(json_android()); dati["sha256"] = "abc"
    assert pr.leggi_pubblicato(json.dumps(dati).encode(), "android") is None
    dati = json.loads(json_windows()); dati["commit"] = "zzzzzzz"
    assert pr.leggi_pubblicato(json.dumps(dati).encode(), "windows") is None
    dati = json.loads(json_android()); dati["published"] = "ieri"; dati["versionName"] = "2.5 <b>"
    dati["apk"] = "https://example.com/strano.apk"
    a = pr.leggi_pubblicato(json.dumps(dati).encode(), "android")
    assert a["published"] is None and a["versione"] == "" and a["file"] is None
    # un exe nel JSON di Android non vale come file Android
    dati = json.loads(json_android()); dati["apk"] = f"https://github.com/{REPO}/releases/download/ultima-build/UsageAI-1089.exe"
    assert pr.leggi_pubblicato(json.dumps(dati).encode(), "android")["file"] is None


def test_data_italiana():
    assert pr.data_italiana("2026-12-07T12:52:01Z") == "7 dic 2026, 13:52"
    assert pr.data_italiana("2026-07-01T10:00:00Z") == "1 lug 2026, 12:00"   # ora legale
    assert pr.data_italiana(None) == "—"
    assert pr.data_italiana("storto") == "—"


def test_titolo():
    a, w = pr.leggi_pubblicato(json_android(), "android"), pr.leggi_pubblicato(json_windows(), "windows")
    assert pr.titolo(a, w) == "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows 83)"
    assert pr.titolo(a, None) == "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows –)"
    assert pr.titolo(None, None) == "Ultima build di UsageAI (Android – · Windows –)"


def test_titolo_data_della_build_piu_recente_in_ora_italiana():
    a = pr.leggi_pubblicato(json_android(published="2026-12-09T23:30:00Z"), "android")   # 10 dic, 00:30 in Italia
    w = pr.leggi_pubblicato(json_windows(published="2026-12-08T10:00:00Z"), "windows")
    assert pr.titolo(a, w) == "Ultima build di UsageAI · 10 dic 2026 (Android 1089 · Windows 83)"
    a = pr.leggi_pubblicato(json_android(published="data storta"), "android")   # data illeggibile: titolo senza
    assert pr.titolo(a, None) == "Ultima build di UsageAI (Android 1089 · Windows –)"
    assert pr.titolo(a, w) == "Ultima build di UsageAI · 8 dic 2026 (Android 1089 · Windows 83)"
    a = pr.leggi_pubblicato(json_android(published="2026-99-99T00:00:00Z"), "android")   # forma giusta, data impossibile
    assert pr.titolo(a, w) == "Ultima build di UsageAI · 8 dic 2026 (Android 1089 · Windows 83)"


def _descr(android=None, windows=None, digest=None):
    a = pr.leggi_pubblicato(android if android is not None else json_android(), "android")
    w = pr.leggi_pubblicato(windows if windows is not None else json_windows(), "windows")
    d = {"UsageAI.apk": SHA_APK, "UsageAI-Wear.apk": SHA_WEAR, "UsageAI.exe": SHA_EXE} if digest is None else digest
    return pr.descrizione(REPO, a, w, d)


def test_descrizione_tabella_e_link():
    t = _descr()
    righe = [r for r in t.splitlines() if r.startswith("| ") and "---" not in r]
    assert [r.split(" | ")[0] for r in righe] == ["| Dispositivo", "| Telefono Android", "| Orologio Wear OS", "| PC Windows"]
    base = f"https://github.com/{REPO}/releases/download/ultima-build/"
    assert f"[UsageAI.apk]({base}UsageAI.apk)" in righe[1]
    assert f"[UsageAI-Wear.apk]({base}UsageAI-Wear.apk)" in righe[2]
    assert f"[UsageAI.exe]({base}UsageAI.exe)" in righe[3]
    assert "| 2.5, build 1089 | 7 dic 2026, 13:52 | `44068cdb6034…` |" in righe[1]
    assert "| dalla build 1089 del telefono | 7 dic 2026, 13:52 | `c3c646e6317b…` |" in righe[2]
    assert "| build 83 | 7 dic 2026, 13:51 | `c435ef2e8c2d…` |" in righe[3]
    for r in righe[1:]:
        assert r.rstrip().endswith("|") and len(r.split(" | ")) == 6
    assert "fonti sconosciute" in righe[1] and "adb install" in righe[2] and "Esegui comunque" in righe[3]
    assert f"[README](https://github.com/{REPO}/blob/main/README.md)" in righe[2]
    assert "## Gli altri file" in t and "`UsageAI-1089.apk`, `UsageAI-83.exe`" in t
    assert "`update-android.json` e `update-windows.json`" in t and "Source code (zip)" in t
    assert "le 2 build precedenti" in t
    assert f"Telefono, orologio e PC: commit [0529f3b](https://github.com/{REPO}/commit/0529f3b)." in t
    assert "<details><summary>Impronte SHA-256 complete</summary>" in t
    for nome, sha in (("UsageAI.apk", SHA_APK), ("UsageAI-Wear.apk", SHA_WEAR), ("UsageAI.exe", SHA_EXE)):
        assert f"- `{nome}`: `{sha}`" in t
    assert t.startswith("Qui c'è sempre l'ultima versione di UsageAI.")
    assert t.rstrip().endswith("<sub>Pagina riscritta in automatico a ogni pubblicazione.</sub>")


def test_descrizione_senza_note_e_senza_menzioni():
    t = _descr(android=json_android(notes="grazie @qualcuno #12"), windows=json_windows(notes="grazie @qualcuno #12"))
    assert "@" not in t and "#12" not in t and "grazie" not in t
    assert NOTE not in _descr()


def test_descrizione_deterministica():
    assert _descr() == _descr()


def test_descrizione_sha_dal_digest_poi_dal_json():
    altro = "ab" * 32
    t = _descr(digest={"UsageAI.apk": altro, "UsageAI.exe": SHA_EXE})
    assert f"`{altro[:12]}…`" in t and f"- `UsageAI.apk`: `{altro}`" in t
    t = _descr(digest={})
    righe = [r for r in t.splitlines() if r.startswith("| ")]
    assert "`44068cdb6034…`" in righe[2] and "`c435ef2e8c2d…`" in righe[4]   # dal JSON
    assert "| — |" in righe[3]   # orologio: nessun digest e nessun JSON
    assert "- `UsageAI-Wear.apk`" not in t


def test_descrizione_commit_diversi():
    t = _descr(windows=json_windows(commit="b7cec35"))
    assert (f"Telefono e orologio: commit [0529f3b](https://github.com/{REPO}/commit/0529f3b). "
            f"PC: commit [b7cec35](https://github.com/{REPO}/commit/b7cec35).") in t


def test_descrizione_frase_del_tag():
    # Mod. 71: il tag segue main senza riscrivere la pagina, quindi la frase è sempre la stessa.
    assert "Il tag `ultima-build` segue l'ultimo commit di `main`: il codice dentro le app è quello dei commit qui sopra." in _descr()


def test_descrizione_piattaforma_mancante():
    a = pr.leggi_pubblicato(json_android(), "android")
    t = pr.descrizione(REPO, a, None, {"UsageAI.apk": SHA_APK, "UsageAI-Wear.apk": SHA_WEAR})
    pc = next(r for r in t.splitlines() if r.startswith("| PC Windows"))
    assert "[UsageAI.exe](" in pc and "| — | — | — |" in pc
    assert f"Telefono e orologio: commit [0529f3b](https://github.com/{REPO}/commit/0529f3b). PC: —." in t


# ---------- con il gh finto ----------

def test_gh_patch_della_release_usa_input_json():
    g, gh = gh_finto()
    gh.modifica(460342391, "Ultima build di UsageAI (Android 1089 · Windows 83)", "testo\ncon «virgolette» \"e\" a capo")
    args, stdin = g.chiamate[-1]
    assert args[:3] == ["api", "-X", "PATCH"] and "--input" in args and args[args.index("--input") + 1] == "-"
    assert args[-1] == f"repos/{REPO}/releases/460342391"
    dati = json.loads(stdin.decode("utf-8"))
    assert dati == {"name": "Ultima build di UsageAI (Android 1089 · Windows 83)", "body": "testo\ncon «virgolette» \"e\" a capo"}
    assert "·".encode("utf-8") in stdin


def test_gh_errore_con_il_testo_di_github():
    g, gh = gh_finto()
    g.errori[("GET", f"repos/{REPO}/releases/tags")] = "HTTP 404: Not Found\r\n"
    with pytest.raises(pr.GhErrore, match="HTTP 404: Not Found$"):
        gh.release()


def test_aggiorna_pagina_scrive_e_ricontrolla():
    g, gh = gh_finto()
    g.tag_sha = COMMIT
    dormite = []
    assert pr.aggiorna_pagina(gh, REPO, dormi=dormite.append) is True
    patch = [a for a, _ in g.scritture()]
    assert len(patch) == 1 and patch[0][-1] == f"repos/{REPO}/releases/460342391"
    assert g.release["name"] == "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows 83)"
    assert g.release["body"] == _descr()
    assert dormite == [5.0]


def test_aggiorna_pagina_converge_se_l_altro_json_cambia():
    g, gh = gh_finto()

    def windows_pubblica(stato):   # Windows carica il suo JSON dopo la prima scrittura di Android
        if stato.asset["update-windows.json"]["dati"] == json_windows():
            stato.asset["update-windows.json"]["dati"] = json_windows(85)
    g.dopo_patch_release = windows_pubblica
    assert pr.aggiorna_pagina(gh, REPO, dormi=lambda s: None) is True
    assert len(g.scritture()) == 2
    assert g.release["name"] == "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows 85)"
    assert "| build 85 |" in g.release["body"]


def test_aggiorna_pagina_niente_da_scrivere():
    g, gh = gh_finto()
    g.release["name"] = "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows 83)"
    g.release["body"] = _descr().replace("\n", "\r\n") + "\r\n"
    assert pr.aggiorna_pagina(gh, REPO, dormi=lambda s: pytest.fail("non deve aspettare")) is True
    assert g.scritture() == []


def test_aggiorna_pagina_si_arrende():
    g, gh = gh_finto()
    numeri = iter(range(100, 200))

    def cambia(stato):
        stato.asset["update-windows.json"]["dati"] = json_windows(next(numeri))
    g.dopo_lettura_release = cambia
    dormite = []
    assert pr.aggiorna_pagina(gh, REPO, tentativi=3, attesa=0.5, dormi=dormite.append) is False
    assert len(g.scritture()) == 3 and dormite == [0.5] * 3


def test_main_errore_di_rete_e_solo_un_avviso(capsys, monkeypatch):
    g = GhFinto()
    g.errori[("PATCH", f"repos/{REPO}/releases/")] = "error connecting to api.github.com"
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "android", "--repo", REPO], esegui=g) == 0
    out = capsys.readouterr().out
    assert "::warning::Pagina della release:" in out and "error connecting to api.github.com" in out
    assert g.release["name"] == "Ultima build"   # pagina com'era


def test_main_scrive_la_pagina(capsys, monkeypatch):
    g = GhFinto()
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "windows", "--repo", REPO], esegui=g) == 0
    assert g.release["name"] == "Ultima build di UsageAI · 7 dic 2026 (Android 1089 · Windows 83)"
    assert "::notice::Pagina della release:" in capsys.readouterr().out


def test_main_repo_non_valida():
    with pytest.raises(SystemExit) as e:
        pr.main(["--piattaforma", "android", "--repo", "non valida/x;y"], esegui=GhFinto())
    assert e.value.code == 2


def test_solo_rest():
    # GraphQL (gh release view, gh workflow run) non serve: lo script usa solo «gh api» con percorsi REST.
    src = (ROOT / "tools" / "pagina_release.py").read_text(encoding="utf-8")
    assert "graphql" not in src.lower()
    assert not re.search(r'\["(release|workflow|run)",', src)
    assert 'args = ["api"]' in src


# ---------- Punto 2 (D60): il tag segue il commit pubblicato, solo in avanti ----------

def _patch_tag(g):
    return [(a, s) for a, s in g.scritture() if a[-1] == f"repos/{REPO}/git/refs/tags/ultima-build"]


def test_sposta_tag_avanti():
    g, gh = gh_finto()
    a, w = pr.leggi_pubblicato(json_android(), "android"), pr.leggi_pubblicato(json_windows(), "windows")
    msg, problema = pr.sposta_tag(gh, a, w)
    assert problema is False and g.tag_sha == COMMIT
    (args, _), = _patch_tag(g)
    assert args[:3] == ["api", "-X", "PATCH"]
    assert args[args.index("-f") + 1] == f"sha={COMMIT}" and args[args.index("-F") + 1] == "force=false"
    assert any(c[0][-1] == f"repos/{REPO}/commits/0529f3b" for c in g.chiamate)   # commit corto completato
    assert "b7cec35" in msg and "0529f3b" in msg


def test_sposta_tag_con_token_personale_solo_per_il_tag():
    # mod. 70: il token personale serve solo alla PATCH del tag, le altre chiamate usano quello del workflow
    g = GhFinto()
    gh = pr.Gh(REPO, esegui=g, token_tag="tok-finto")
    a, w = pr.leggi_pubblicato(json_android(), "android"), pr.leggi_pubblicato(json_windows(), "windows")
    msg, problema = pr.sposta_tag(gh, a, w)
    assert problema is False and g.tag_sha == COMMIT
    con_token = [p for p, t in g.token_usati if t]
    assert con_token == [f"repos/{REPO}/git/refs/tags/ultima-build"]
    assert all(t in (None, "tok-finto") for _, t in g.token_usati)
    assert "tok-finto" not in msg


def test_sposta_tag_rifiutato_consiglia_il_secret_solo_senza_token():
    g, gh = gh_finto()
    g.errori[("PATCH", f"repos/{REPO}/git/refs/tags")] = "gh: Resource not accessible by integration (HTTP 403)"
    a = pr.leggi_pubblicato(json_android(), "android")
    msg, problema = pr.sposta_tag(gh, a, None)
    assert problema is True and "USAGEAI_TAG_TOKEN" in msg and g.tag_sha == TAG_VECCHIO
    g2 = GhFinto()
    g2.errori[("PATCH", f"repos/{REPO}/git/refs/tags")] = "gh: Bad credentials (HTTP 401)"
    msg, problema = pr.sposta_tag(pr.Gh(REPO, esegui=g2, token_tag="tok-finto"), a, None)
    assert problema is True and "USAGEAI_TAG_TOKEN" not in msg and "tok-finto" not in msg


def test_main_legge_il_token_del_tag_dall_ambiente(monkeypatch):
    g = GhFinto()
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    monkeypatch.setenv("USAGEAI_TAG_TOKEN", " tok-finto \n")
    assert pr.main(["--piattaforma", "tutte", "--repo", REPO], esegui=g) == 0
    assert (f"repos/{REPO}/git/refs/tags/ultima-build", "tok-finto") in g.token_usati
    monkeypatch.setenv("USAGEAI_TAG_TOKEN", "")
    g = GhFinto()
    assert pr.main(["--piattaforma", "tutte", "--repo", REPO], esegui=g) == 0
    assert all(t is None for _, t in g.token_usati)


def test_esegui_gh_passa_il_token_solo_se_c_e(monkeypatch):
    visti = []
    monkeypatch.setattr(pr.subprocess, "run", lambda cmd, **kw: visti.append(kw.get("env")))
    monkeypatch.setenv("GH_TOKEN", "del-workflow")
    pr._esegui_gh(["api", "x"], None)
    pr._esegui_gh(["api", "x"], None, "tok-finto")
    assert visti[0] is None
    assert visti[1]["GH_TOKEN"] == "tok-finto"


def test_sposta_tag_su_main_avanti_e_mai_indietro():
    g, gh = gh_finto()
    nuovo = "e" * 40
    g.storia = [TAG_VECCHIO, COMMIT, nuovo]
    msg, problema = pr.sposta_tag_su(gh, nuovo)
    assert problema is False and g.tag_sha == nuovo and "tag spostato" in msg
    msg, problema = pr.sposta_tag_su(gh, COMMIT)   # un push vecchio arrivato dopo: il tag non torna indietro
    assert problema is False and g.tag_sha == nuovo and "resta dov'è" in msg
    msg, problema = pr.sposta_tag_su(gh, nuovo)
    assert problema is False and "già sul commit" in msg


def test_main_solo_tag(capsys, monkeypatch):
    g = GhFinto()
    nuovo = "e" * 40
    g.storia = [TAG_VECCHIO, COMMIT, nuovo]
    monkeypatch.setenv("USAGEAI_TAG_TOKEN", "tok-finto")
    assert pr.main(["--solo-tag", nuovo, "--repo", REPO], esegui=g) == 0
    assert g.tag_sha == nuovo
    assert "::notice::Pagina della release: tag spostato" in capsys.readouterr().out
    scritte = [a for a, _ in g.scritture()]
    assert len(scritte) == 1 and scritte[0][-1] == f"repos/{REPO}/git/refs/tags/ultima-build"   # niente pagina né file
    assert (f"repos/{REPO}/git/refs/tags/ultima-build", "tok-finto") in g.token_usati


def test_main_solo_tag_argomenti():
    for argv in (["--solo-tag", "abc"], ["--solo-tag", "e" * 40, "--piattaforma", "android"],
                 ["--solo-tag", "e" * 40, "--numero", "5"], []):
        with pytest.raises(SystemExit):
            pr.main([*argv, "--repo", REPO], esegui=GhFinto())


def test_sposta_tag_non_torna_indietro():
    g, gh = gh_finto()
    g.storia = [TAG_VECCHIO, COMMIT, "c" * 40]
    g.tag_sha = "c" * 40
    msg, problema = pr.sposta_tag(gh, pr.leggi_pubblicato(json_android(), "android"), None)
    assert problema is False and "già più avanti" in msg
    assert g.scritture() == [] and g.tag_sha == "c" * 40


def test_sposta_tag_gia_sul_commit():
    g, gh = gh_finto()
    g.tag_sha = COMMIT
    msg, problema = pr.sposta_tag(gh, pr.leggi_pubblicato(json_android(), "android"), pr.leggi_pubblicato(json_windows(), "windows"))
    assert problema is False and "già sul commit" in msg
    assert g.scritture() == []


def test_sposta_tag_segue_il_piu_recente_dei_due():
    g, gh = gh_finto()
    piu_nuovo = "d" * 40
    g.storia = [TAG_VECCHIO, COMMIT, piu_nuovo]
    a = pr.leggi_pubblicato(json_android(), "android")
    w = pr.leggi_pubblicato(json_windows(commit="ddddddd"), "windows")
    assert pr.commit_piu_recente(gh, a, w) == piu_nuovo
    assert pr.commit_piu_recente(gh, pr.leggi_pubblicato(json_android(commit="ddddddd"), "android"),
                                 pr.leggi_pubblicato(json_windows(), "windows")) == piu_nuovo
    assert pr.commit_piu_recente(gh, a, None) == COMMIT
    assert pr.commit_piu_recente(gh, None, None) is None
    pr.sposta_tag(gh, a, w)
    assert g.tag_sha == piu_nuovo


def test_sposta_tag_divergente_o_annotato():
    g, gh = gh_finto()
    g.divergenti = {TAG_VECCHIO}
    msg, problema = pr.sposta_tag(gh, pr.leggi_pubblicato(json_android(), "android"), None)
    assert problema is True and g.scritture() == []
    g, gh = gh_finto()
    g.tag_tipo = "tag"
    msg, problema = pr.sposta_tag(gh, pr.leggi_pubblicato(json_android(), "android"), None)
    assert problema is True and "annotato" in msg and g.scritture() == []
    g, gh = gh_finto()
    msg, problema = pr.sposta_tag(gh, None, None)
    assert problema is True and g.scritture() == []
    # Due commit pubblicati su storie diverse: nessun bersaglio.
    g, gh = gh_finto()
    g.storia.append("e" * 40)
    g.divergenti = {"e" * 40}
    w = pr.leggi_pubblicato(json_windows(commit="eeeeeee"), "windows")
    assert pr.commit_piu_recente(gh, pr.leggi_pubblicato(json_android(), "android"), w) is None


RIFIUTO = ("gh: refusing to allow a GitHub App to create or update workflow `.github/workflows/build-android.yml` "
           "without `workflows` permission (HTTP 422)")


def test_sposta_tag_rifiutato_e_solo_un_avviso(capsys, monkeypatch):
    g = GhFinto()
    g.errori[("PATCH", f"repos/{REPO}/git/refs/tags")] = RIFIUTO
    msg, problema = pr.sposta_tag(pr.Gh(REPO, esegui=g), pr.leggi_pubblicato(json_android(), "android"), None)
    assert problema is True and "workflows" in msg and g.tag_sha == TAG_VECCHIO
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "android", "--repo", REPO], esegui=g) == 0
    out = capsys.readouterr().out
    assert "::warning::Pagina della release:" in out and "workflows" in out
    assert "segue l'ultimo commit di `main`" in g.release["body"]


def test_main_sposta_il_tag_prima_della_pagina(monkeypatch):
    g = GhFinto()
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "android", "--repo", REPO], esegui=g) == 0
    percorsi = [a[-1] for a, _ in g.scritture()]
    assert percorsi[0] == f"repos/{REPO}/git/refs/tags/ultima-build"
    assert percorsi[1] == f"repos/{REPO}/releases/460342391"
    assert g.tag_sha == COMMIT and "segue l'ultimo commit di `main`" in g.release["body"]


def test_mai_force_true():
    src = (ROOT / "tools" / "pagina_release.py").read_text(encoding="utf-8").replace(" ", "").lower()
    assert "force=true" not in src and '"force":true' not in src
    assert '("-f","force=false")' in src


# ---------- Punto 3 (D61): copie numerate potate nello script, mai il file del JSON ----------

NOMI_OGGI = ["update-android.json", "update-windows.json", "UsageAI-1084.apk", "UsageAI-1087.apk", "UsageAI-1089.apk",
             "UsageAI-79.exe", "UsageAI-81.exe", "UsageAI-83.exe", "UsageAI-Wear.apk", "UsageAI.apk", "UsageAI.exe"]


def test_da_cancellare_come_oggi():
    assert pr.da_cancellare(NOMI_OGGI + ["UsageAI-1092.apk"], "android", 1092) == ["UsageAI-1084.apk"]
    assert pr.da_cancellare(NOMI_OGGI + ["UsageAI-85.exe"], "windows", 85) == ["UsageAI-79.exe"]
    assert pr.da_cancellare(NOMI_OGGI, "android", 1089) == []   # oggi: ultima + 2, niente da togliere (D62)


def test_da_cancellare_non_tocca_altro():
    nomi = ["UsageAI.apk", "UsageAI-Wear.apk", "update-android.json", "UsageAI-1.exe", "UsageAI-2.exe", "UsageAI-3.exe",
            "UsageAI-1.apk\r", " UsageAI-2.apk", "UsageAI-3.apk", "UsageAI-x.apk", "altro-1.apk", "UsageAI-4.apk"]
    assert pr.da_cancellare(nomi, "android", 4) == ["UsageAI-1.apk"]
    assert pr.da_cancellare(nomi, "windows", 9) == ["UsageAI-1.exe"]


def test_da_cancellare_mai_il_corrente_ne_i_piu_alti():
    nomi = [f"UsageAI-{n}.apk" for n in (1080, 1081, 1082, 1083, 1092, 1093)]
    assert pr.da_cancellare(nomi, "android", 1092) == ["UsageAI-1080.apk", "UsageAI-1081.apk"]


def test_da_cancellare_mai_il_file_del_json():
    nomi = NOMI_OGGI + ["UsageAI-1092.apk"]
    assert pr.da_cancellare(nomi, "android", 1092, protetto="UsageAI-1084.apk") == []


def test_da_cancellare_precedenti_1():
    nomi = NOMI_OGGI + ["UsageAI-1092.apk"]
    assert pr.da_cancellare(nomi, "android", 1092, precedenti=1) == ["UsageAI-1084.apk", "UsageAI-1087.apk"]
    assert pr.da_cancellare(nomi, "android", 1092, precedenti=0) == ["UsageAI-1084.apk", "UsageAI-1087.apk", "UsageAI-1089.apk"]


def test_pota_cancella_per_id():
    g, gh = gh_finto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    id_1084 = g.asset["UsageAI-1084.apk"]["id"]
    assert pr.pota(gh, "android", 1092) == ["UsageAI-1084.apk"]
    (args, _), = g.scritture()
    assert args[:3] == ["api", "-X", "DELETE"] and args[-1] == f"repos/{REPO}/releases/assets/{id_1084}"
    assert "UsageAI-1084.apk" not in g.asset and "UsageAI-1087.apk" in g.asset


def test_pota_senza_numero_usa_il_json():
    g, gh = gh_finto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    g.asset["update-android.json"]["dati"] = json_android(1092)
    assert pr.pota(gh, "android") == ["UsageAI-1084.apk"]
    assert pr.pota(gh, "windows") == []
    g.asset["update-windows.json"]["dati"] = b"rotto"
    assert pr.pota(gh, "windows") is None   # numero ignoto: niente potatura


def test_pota_con_numero_e_json_rotto_non_cancella_niente():
    # mod. 69: con --numero ma senza un JSON leggibile non si sa quale file scaricano le app
    g, gh = gh_finto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    g.asset["update-android.json"]["dati"] = b"rotto"
    assert pr.pota(gh, "android", 1092) is None
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []
    assert "UsageAI-1084.apk" in g.asset


def test_pota_con_numero_e_json_assente_non_cancella_niente():
    g, gh = gh_finto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    del g.asset["update-android.json"]
    assert pr.pota(gh, "android", 1092) is None
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []
    assert "UsageAI-1084.apk" in g.asset


def test_main_tutte_senza_cancellare_niente_oggi(monkeypatch):
    g = GhFinto()
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "tutte", "--repo", REPO], esegui=g) == 0
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []
    assert len(g.asset) == 11   # i 13 della pagina meno i due «Source code», che non sono asset


def test_main_numero_pubblicato_ignoto_avvisa_e_non_pota(capsys, monkeypatch):
    g = GhFinto()
    g.asset["update-android.json"]["dati"] = b"rotto"
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)

    assert pr.main(["--piattaforma", "android", "--repo", REPO], esegui=g) == 0

    out = capsys.readouterr().out
    assert "::warning::Pagina della release: nessun numero pubblicato per android" in out
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []
    assert "UsageAI-1084.apk" in g.asset


def test_pota_con_json_senza_file_valido_non_cancella_niente():
    g, gh = gh_finto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    j = json.loads(json_android(1092))
    j["apk"] = "https://example.com/altro-nome.apk"
    g.asset["update-android.json"]["dati"] = json.dumps(j).encode("utf-8")
    assert pr.pota(gh, "android", 1092) is None
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []


def test_main_con_numero_e_json_rotto_avvisa_e_non_pota(capsys, monkeypatch):
    g = GhFinto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    g.asset["update-android.json"]["dati"] = b"rotto"
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)

    assert pr.main(["--piattaforma", "android", "--numero", "1092", "--repo", REPO], esegui=g) == 0

    out = capsys.readouterr().out
    assert "::warning::Pagina della release: nessun numero pubblicato per android (update-android.json" in out
    assert [a for a, _ in g.scritture() if "DELETE" in a] == []
    assert "UsageAI-1084.apk" in g.asset


def test_main_potatura_fallita_esce_1(capsys, monkeypatch):
    g = GhFinto()
    g.metti("UsageAI-1092.apk", b"apk 1092")
    g.errori[("DELETE", f"repos/{REPO}/releases/assets")] = "HTTP 500"
    monkeypatch.setattr(pr.time, "sleep", lambda s: None)
    assert pr.main(["--piattaforma", "android", "--numero", "1092", "--repo", REPO], esegui=g) == 1
    assert "::error::Pagina della release:" in capsys.readouterr().out
    # un errore del tag o della pagina invece no
    g = GhFinto()
    g.errori[("PATCH", f"repos/{REPO}/")] = "HTTP 500"
    assert pr.main(["--piattaforma", "android", "--numero", "1089", "--repo", REPO], esegui=g) == 0


def test_numero_solo_con_una_piattaforma():
    for argv in (["--piattaforma", "tutte", "--numero", "5"], ["--piattaforma", "android", "--numero", "0"]):
        with pytest.raises(SystemExit) as e:
            pr.main(argv + ["--repo", REPO], esegui=GhFinto())
        assert e.value.code == 2
