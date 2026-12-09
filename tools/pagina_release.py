#!/usr/bin/env python3
"""Pagina della release «ultima-build» di UsageAI (nona tornata, D58–D63).

Compone titolo e descrizione dallo stato remoto della release (i due JSON pubblicati, il digest dei file a nome fisso
e il tag) e li scrive con l'API REST di GitHub, ricontrollando finché il testo non cambia più: i due workflow possono
pubblicare insieme senza togliersi le righe a vicenda. Gira dai job che pubblicano (build-android.yml,
build-windows.yml) e dal workflow «Pagina della release».

Prima sposta il tag «ultima-build» sul commit pubblicato più recente, solo in avanti (D60). Di solito il tag è già
più avanti: il workflow «Tag ultima-build su main» lo porta sull'ultimo commit di main a ogni push (mod. 71).

Per ultime toglie le copie numerate vecchie (D61): tiene quella appena pubblicata e le 2 precedenti, mai il file
indicato dal JSON pubblicato.

Uso: python3 tools/pagina_release.py --piattaforma {android,windows,tutte} [--numero N] [--repo owner/nome]
                                     [--tentativi 5] [--attesa 5]
     python3 tools/pagina_release.py --solo-tag SHA [--repo owner/nome]   (mod. 71: solo il tag, su main)

Solo libreria standard. Parla con GitHub solo con «gh api» e i percorsi REST. Un errore del tag o della pagina è
solo un avviso (::warning::): le app si aggiornano lo stesso. Un errore della potatura dà exit 1, come prima.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone

TAG = "ultima-build"
PRECEDENTI = 2   # copie numerate tenute oltre a quella appena pubblicata, per piattaforma (D61)
# piattaforma → (file JSON, campo del numero, campo dell'URL, nome della copia numerata)
PIATTAFORME = {
    "android": ("update-android.json", "versionCode", "apk", r"UsageAI-(\d+)\.apk"),
    "windows": ("update-windows.json", "build", "exe", r"UsageAI-(\d+)\.exe"),
}
APK, WEAR, EXE = "UsageAI.apk", "UsageAI-Wear.apk", "UsageAI.exe"   # file a nome fisso, per lo scaricamento a mano
_MESI = "gen feb mar apr mag giu lug ago set ott nov dic".split()
_REPO = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
_PREFISSO = "Pagina della release: "


class GhErrore(Exception):
    """Un comando «gh api» non è riuscito: il messaggio è il testo di GitHub (o di gh)."""


def _esegui_gh(args: list[str], stdin: bytes | None, token: str | None = None):
    env = None
    if token:   # mod. 70: solo per lo spostamento del tag, il token personale al posto di quello del workflow
        env = dict(os.environ, GH_TOKEN=token)
    return subprocess.run(["gh", *args], input=stdin, capture_output=True, env=env)


class Gh:
    """Le chiamate REST che servono, tutte con «gh api». [esegui] riceve gli argomenti di gh e lo stdin e dà un
    oggetto con returncode, stdout e stderr in byte (nei test un gh finto)."""

    def __init__(self, repo: str, esegui=None, token_tag: str | None = None):
        self.repo = repo
        self._esegui = esegui or _esegui_gh
        self.token_tag = token_tag or None   # mod. 70: secret USAGEAI_TAG_TOKEN, solo per avanza_tag

    def api(self, percorso: str, metodo: str = "GET", campi=(), stdin: bytes | None = None,
            accetta: str | None = None, token: str | None = None) -> bytes:
        args = ["api"]
        if metodo != "GET":
            args += ["-X", metodo]
        if accetta:
            args += ["-H", f"Accept: {accetta}"]
        for opzione, valore in campi:   # («-f», «chiave=valore») per le stringhe, («-F», …) per bool e numeri
            args += [opzione, valore]
        if stdin is not None:
            args += ["--input", "-"]
        args.append(percorso)
        r = self._esegui(args, stdin, token) if token else self._esegui(args, stdin)
        if r.returncode != 0:
            testo = (r.stderr or b"").decode("utf-8", "replace").replace("\r", "").strip()
            raise GhErrore(testo or f"gh api {percorso}: uscita {r.returncode}")
        return r.stdout or b""

    def _json(self, percorso: str):
        try:
            return json.loads(self.api(percorso).decode("utf-8"))
        except (UnicodeDecodeError, ValueError) as e:
            raise GhErrore(f"risposta non valida da {percorso}: {e}") from e

    def release(self) -> dict:
        r = self._json(f"repos/{self.repo}/releases/tags/{TAG}")
        if not isinstance(r, dict) or not isinstance(r.get("id"), int):
            raise GhErrore("release senza id")
        return r

    def asset(self, release_id: int) -> list[dict]:
        a = self._json(f"repos/{self.repo}/releases/{release_id}/assets?per_page=100")
        if not isinstance(a, list):
            raise GhErrore("elenco dei file non valido")
        return [x for x in a if isinstance(x, dict) and isinstance(x.get("id"), int) and isinstance(x.get("name"), str)]

    def scarica(self, asset_id: int) -> bytes:
        return self.api(f"repos/{self.repo}/releases/assets/{asset_id}", accetta="application/octet-stream")

    def modifica(self, release_id: int, nome: str, corpo: str) -> None:
        dati = json.dumps({"name": nome, "body": corpo}, ensure_ascii=False).encode("utf-8")
        self.api(f"repos/{self.repo}/releases/{release_id}", metodo="PATCH", stdin=dati)

    def cancella(self, asset_id: int) -> None:
        self.api(f"repos/{self.repo}/releases/assets/{asset_id}", metodo="DELETE")

    def tag(self) -> tuple[str, str]:
        r = self._json(f"repos/{self.repo}/git/ref/tags/{TAG}")
        try:
            return str(r["object"]["sha"]), str(r["object"]["type"])
        except (KeyError, TypeError) as e:
            raise GhErrore(f"tag non valido: {e}") from e

    def commit_completo(self, corto: str) -> str:
        sha = (self._json(f"repos/{self.repo}/commits/{corto}") or {}).get("sha")
        if not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{40}", sha):
            raise GhErrore(f"commit {corto} non trovato")
        return sha

    def confronta(self, base: str, testa: str) -> str:
        """«ahead» se [testa] viene dopo [base], «behind» se prima, «identical» o «diverged»."""
        return str((self._json(f"repos/{self.repo}/compare/{base}...{testa}") or {}).get("status", ""))

    def avanza_tag(self, sha: str) -> None:
        """D60: solo in avanti. Con force=false GitHub accetta solo un avanzamento (fast-forward), in modo atomico.
        Mod. 70: con il token personale (permesso «Workflows») anche quando i commit nuovi cambiano i workflow."""
        self.api(f"repos/{self.repo}/git/refs/tags/{TAG}", metodo="PATCH", campi=(("-f", f"sha={sha}"), ("-F", "force=false")),
                 token=self.token_tag)


# ---------- funzioni pure ----------

def leggi_pubblicato(dati: bytes | None, piattaforma: str) -> dict | None:
    """Il JSON pubblicato di [piattaforma], validato: {numero, sha256, commit, published, versione, file} o None.
    Un campo facoltativo storto diventa None («versione» ""), senza scartare tutto. «notes» non si legge (D58)."""
    if dati is None:
        return None
    try:
        j = json.loads(dati.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return None
    if not isinstance(j, dict):
        return None
    _, campo_numero, campo_url, regola = PIATTAFORME[piattaforma]
    numero, sha, commit = j.get(campo_numero), j.get("sha256"), j.get("commit")
    if not isinstance(numero, int) or isinstance(numero, bool) or numero <= 0:
        return None
    if not isinstance(sha, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", sha):
        return None
    if not isinstance(commit, str) or not re.fullmatch(r"[0-9a-f]{7,40}", commit):
        return None
    pubblicato = j.get("published")
    if not isinstance(pubblicato, str) or not re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", pubblicato):
        pubblicato = None
    versione = j.get("versionName") if piattaforma == "android" else ""
    if not isinstance(versione, str) or not re.fullmatch(r"[0-9A-Za-z.+-]{1,20}", versione):
        versione = ""
    url = j.get(campo_url)
    file = url.rsplit("/", 1)[-1] if isinstance(url, str) else ""
    return {"numero": numero, "sha256": sha.lower(), "commit": commit, "published": pubblicato,
            "versione": versione, "file": file if re.fullmatch(regola, file) else None}


def _ora_italiana(iso: str | None):
    """(ora in Italia, suffisso): senza fusi orari l'ora resta UTC con il suffisso « UTC»; niente o storto → None."""
    if not iso:
        return None
    try:
        t = datetime.strptime(iso, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    except ValueError:
        return None
    suffisso = ""
    try:
        from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
        try:
            t = t.astimezone(ZoneInfo("Europe/Rome"))
        except ZoneInfoNotFoundError:
            suffisso = " UTC"
    except ImportError:
        suffisso = " UTC"
    return t, suffisso


def data_italiana(iso: str | None) -> str:
    """«7 dic 2026, 13:52» in ora italiana; senza fusi orari «… UTC»; niente o storto → «—»."""
    o = _ora_italiana(iso)
    if o is None:
        return "—"
    t, suffisso = o
    return f"{t.day} {_MESI[t.month - 1]} {t.year}, {t:%H:%M}{suffisso}"


def titolo(android: dict | None, windows: dict | None) -> str:
    """«Ultima build di UsageAI · 7 dic 2026 (Android N · Windows M)»: il giorno è quello della build più recente
    delle due, in ora italiana. GitHub accanto mostra la data della prima pubblicazione della release, che non cambia."""
    a = android["numero"] if android else "–"
    w = windows["numero"] if windows else "–"
    date = [x["published"] for x in (android, windows) if x and _ora_italiana(x.get("published")) is not None]
    o = _ora_italiana(max(date)) if date else None
    giorno = f" · {o[0].day} {_MESI[o[0].month - 1]} {o[0].year}" if o else ""
    return f"Ultima build di UsageAI{giorno} (Android {a} · Windows {w})"


def _breve(sha: str | None) -> str:
    return f"`{sha[:12]}…`" if sha else "—"


def _commit(repo: str, p: dict | None) -> str:
    return f"commit [{p['commit']}](https://github.com/{repo}/commit/{p['commit']})" if p else "—"


def descrizione(repo: str, android: dict | None, windows: dict | None, digest: dict[str, str]) -> str:
    """Il Markdown della pagina, sempre uguale per lo stesso stato (nessun «adesso» dentro). Ogni valore inserito
    è già validato (numeri, esadecimali, date, nome della repo): niente da scappare."""
    scarica = f"https://github.com/{repo}/releases/download/{TAG}/"
    sha = {
        APK: digest.get(APK) or (android["sha256"] if android else None),
        WEAR: digest.get(WEAR),
        EXE: digest.get(EXE) or (windows["sha256"] if windows else None),
    }
    if android:
        v_tel = f"{android['versione']}, build {android['numero']}" if android["versione"] else f"build {android['numero']}"
        v_oro = f"dalla build {android['numero']} del telefono"
        d_tel = data_italiana(android["published"])
    else:
        v_tel = v_oro = d_tel = "—"
    v_pc, d_pc = (f"build {windows['numero']}", data_italiana(windows["published"])) if windows else ("—", "—")
    righe = [
        ("Telefono Android", APK, v_tel, d_tel,
         "Aprilo dal telefono e conferma. La prima volta Android chiede di consentire le app da fonti sconosciute."),
        ("Orologio Wear OS", WEAR, v_oro, d_tel,
         "Solo per l'orologio (sul telefono non si installa): con il debug wireless e `adb install`, vedi «Orologio "
         f"Wear OS» nel [README](https://github.com/{repo}/blob/main/README.md)."),
        ("PC Windows", EXE, v_pc, d_pc,
         "Scaricalo e avvialo. Se SmartScreen avvisa: «Ulteriori informazioni» → «Esegui comunque»."),
    ]
    t = [
        "Qui c'è sempre l'ultima versione di UsageAI. Scarica **solo il file del tuo dispositivo**.",
        "",
        "## Cosa scaricare",
        "",
        "| Dispositivo | File da scaricare | Versione | Pubblicato | SHA-256 | Come si installa |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for dispositivo, file, versione, data, come in righe:
        t.append(f"| {dispositivo} | [{file}]({scarica}{file}) | {versione} | {data} | {_breve(sha[file])} | {come} |")
    es_apk = (android or {}).get("file") or "UsageAI-1089.apk"
    es_exe = (windows or {}).get("file") or "UsageAI-83.exe"
    t += [
        "",
        "App già installata? Non serve tornare qui: le versioni nuove le segnala l'app (Android: notifica e pulsante "
        "«Installa»; Windows: «Nuova versione disponibile» nel menu dell'icona).",
        "",
        "## Gli altri file",
        "",
        "Non vanno scaricati a mano:",
        "",
        f"- **File con un numero** (`{es_apk}`, `{es_exe}` e simili): copie dell'app con il numero della build. Le "
        f"scarica l'app quando si aggiorna; restano anche le {PRECEDENTI} build precedenti, per gli aggiornamenti già "
        "iniziati.",
        "- **`update-android.json` e `update-windows.json`**: le app li leggono per sapere se c'è una versione nuova.",
        "- **«Source code (zip)» e «Source code (tar.gz)»**: li aggiunge GitHub a ogni release. È il codice sorgente: "
        "non serve per usare le app.",
        "",
        "## Da quale codice",
        "",
    ]
    if android and windows and android["commit"] == windows["commit"]:
        t.append(f"Telefono, orologio e PC: {_commit(repo, android)}.")
    else:
        t.append(f"Telefono e orologio: {_commit(repo, android)}. PC: {_commit(repo, windows)}.")
    # Mod. 71: il tag segue main a ogni push senza riscrivere la pagina, quindi la frase non dipende da dov'è il tag.
    t.append(f"Il tag `{TAG}` segue l'ultimo commit di `main`: il codice dentro le app è quello dei commit qui sopra. "
             "Fanno fede i numeri di build della tabella.")
    impronte = [f"- `{file}`: `{sha[file]}`" for file in (APK, WEAR, EXE) if sha[file]]
    if impronte:
        t += ["", "<details><summary>Impronte SHA-256 complete</summary>", "", *impronte, "",
              f"Su Windows si controlla con `certutil -hashfile {EXE} SHA256`.", "", "</details>"]
    t += ["", "<sub>Pagina riscritta in automatico a ogni pubblicazione.</sub>"]
    return "\n".join(t)


# ---------- con GitHub ----------

def leggi_stato(gh: Gh) -> dict:
    """Release, file, i due JSON pubblicati (scaricati dalla release: mai quello locale), digest dei file fissi."""
    rel = gh.release()
    asset = gh.asset(rel["id"])
    per_nome = {a["name"].strip(): a for a in asset}
    stato = {"release": rel, "asset": asset}
    for p, (file_json, *_) in PIATTAFORME.items():
        a = per_nome.get(file_json)
        stato[p] = leggi_pubblicato(gh.scarica(a["id"]), p) if a else None
    digest = {}
    for file in (APK, WEAR, EXE):
        d = (per_nome.get(file) or {}).get("digest")
        if isinstance(d, str) and re.fullmatch(r"sha256:[0-9a-f]{64}", d):
            digest[file] = d[len("sha256:"):]
    stato["digest"] = digest
    return stato


def _normale(s) -> str:
    return (s or "").replace("\r\n", "\n").rstrip() if isinstance(s, str) or s is None else ""


def aggiorna_pagina(gh: Gh, repo: str, tentativi: int = 5, attesa: float = 5.0, dormi=None) -> bool:
    """D58: scrive e ricontrolla. A ogni giro compone titolo e descrizione dallo stato remoto; se sono quelli scritti
    al giro prima ha finito. Al primo giro non scrive se la pagina è già giusta. Vero se il testo è stabile."""
    dormi = dormi or time.sleep
    scritto = None
    for giro in range(tentativi):
        stato = leggi_stato(gh)
        voluto = (titolo(stato["android"], stato["windows"]),
                  descrizione(repo, stato["android"], stato["windows"], stato["digest"]))
        if voluto == scritto:
            return True
        rel = stato["release"]
        if giro == 0 and _normale(rel.get("name")) == voluto[0] and _normale(rel.get("body")) == voluto[1]:
            return True
        gh.modifica(rel["id"], *voluto)
        scritto = voluto
        dormi(attesa)
    return False


def commit_piu_recente(gh: Gh, android: dict | None, windows: dict | None) -> str | None:
    """Il commit completo più recente fra quelli dei due JSON; None se non ce n'è o se le storie divergono."""
    commit = [gh.commit_completo(p["commit"]) for p in (android, windows) if p]
    if not commit:
        return None
    if len(commit) == 1 or commit[0] == commit[1]:
        return commit[0]
    stato = gh.confronta(commit[0], commit[1])
    if stato == "ahead":
        return commit[1]
    if stato in ("behind", "identical"):
        return commit[0]
    return None


def sposta_tag(gh: Gh, android: dict | None, windows: dict | None) -> tuple[str, bool]:
    """D60: porta il tag sul commit pubblicato più recente, solo in avanti (mai indietro, mai forzato). Dà
    (messaggio, problema): un problema è solo un avviso, il tag resta dov'era."""
    try:
        bersaglio = commit_piu_recente(gh, android, windows)
        if bersaglio is None:
            return "tag non spostato: nessun commit pubblicato da seguire.", True
    except GhErrore as e:
        return _tag_non_spostato(gh, e)
    return _avanza_fino_a(gh, bersaglio, "del commit pubblicato")


def sposta_tag_su(gh: Gh, sha: str) -> tuple[str, bool]:
    """Mod. 71: porta il tag sull'ultimo commit di main [sha] (workflow «Tag ultima-build su main», a ogni push),
    così «… commits to main since this release» resta a zero. Solo in avanti, mai forzato, come sposta_tag."""
    return _avanza_fino_a(gh, sha, "dell'ultimo commit di main")


def _tag_non_spostato(gh: Gh, e: Exception) -> tuple[str, bool]:
    consiglio = ("" if gh.token_tag else
                 " Se i commit nuovi cambiano i workflow serve il secret USAGEAI_TAG_TOKEN (vedi il README).")
    return f"tag non spostato: {_riga(e).rstrip('.')}{'.' + consiglio if consiglio else ''}", True


def _avanza_fino_a(gh: Gh, bersaglio: str, cosa: str) -> tuple[str, bool]:
    try:
        sha, tipo = gh.tag()
        if tipo != "commit":
            return f"tag non spostato: «{TAG}» è un tag annotato ({tipo}), va sistemato a mano.", True
        if sha == bersaglio:
            return f"il tag è già sul commit {bersaglio[:7]}.", False
        stato = gh.confronta(sha, bersaglio)
        if stato in ("behind", "identical"):
            return f"il tag ({sha[:7]}) è già più avanti {cosa} {bersaglio[:7]}: resta dov'è.", False
        if stato != "ahead":
            return (f"tag non spostato: {sha[:7]} non è un antenato {cosa} {bersaglio[:7]} ({stato}); "
                    "lo script lo sposta solo in avanti, va controllato a mano."), True
        gh.avanza_tag(bersaglio)
        return f"tag spostato da {sha[:7]} a {bersaglio[:7]}.", False
    except GhErrore as e:
        return _tag_non_spostato(gh, e)


def da_cancellare(nomi, piattaforma: str, corrente: int, protetto: str | None = None,
                  precedenti: int = PRECEDENTI) -> list[str]:
    """D61: le copie numerate di [piattaforma] da togliere: solo numeri più bassi di [corrente], tenendo le ultime
    [precedenti], mai [protetto] (il file indicato dal JSON pubblicato). In ordine crescente."""
    regola = PIATTAFORME[piattaforma][3]
    per_numero = {}
    for n in nomi:
        n = n.strip()
        m = re.fullmatch(regola, n)
        if m:
            per_numero[int(m.group(1))] = n
    sotto = sorted(k for k in per_numero if k < corrente)
    via = sotto[:len(sotto) - precedenti] if precedenti > 0 else sotto
    return [per_numero[k] for k in via if per_numero[k] != protetto]


def pota(gh: Gh, piattaforma: str, numero: int | None = None) -> list[str] | None:
    """Toglie dalla release le copie numerate vecchie di [piattaforma] (da_cancellare) e dà i loro nomi. Senza
    [numero] usa quello del JSON pubblicato. Se il JSON pubblicato manca o non si legge non tocca niente e dà None,
    anche con [numero], e lo stesso se il JSON non indica un file valido: senza saperlo non si sa quale file scaricano
    le app, e quello non va mai cancellato (mod. 69).
    Un errore risale."""
    rel = gh.release()
    per_nome = {a["name"].strip(): a for a in gh.asset(rel["id"])}
    a = per_nome.get(PIATTAFORME[piattaforma][0])
    pubblicato = leggi_pubblicato(gh.scarica(a["id"]), piattaforma) if a else None
    if pubblicato is None or pubblicato["file"] is None:
        return None
    corrente = numero or pubblicato["numero"]
    via = da_cancellare(list(per_nome), piattaforma, corrente, pubblicato["file"])
    for nome in via:
        gh.cancella(per_nome[nome]["id"])
    return via


def _riga(testo: str) -> str:
    return " ".join(str(testo).split())


def main(argv: list[str] | None = None, esegui=None) -> int:
    p = argparse.ArgumentParser(description="Titolo e descrizione della release «ultima-build» di UsageAI.")
    p.add_argument("--piattaforma", choices=("android", "windows", "tutte"))
    p.add_argument("--solo-tag", metavar="SHA", help="mod. 71: sposta solo il tag su questo commit di main (40 cifre)")
    p.add_argument("--numero", type=int, help="numero appena pubblicato (solo con una piattaforma)")
    p.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""))
    p.add_argument("--tentativi", type=int, default=5)
    p.add_argument("--attesa", type=float, default=5.0)
    a = p.parse_args(argv)
    if not _REPO.fullmatch(a.repo or ""):
        p.error("--repo (o GITHUB_REPOSITORY) deve essere owner/nome")
    if a.solo_tag is not None:
        if a.piattaforma or a.numero is not None or not re.fullmatch(r"[0-9a-f]{40}", a.solo_tag):
            p.error("--solo-tag vuole lo SHA completo di un commit (40 cifre) e nient'altro")
    elif not a.piattaforma:
        p.error("serve --piattaforma (oppure --solo-tag)")
    if a.numero is not None and (a.piattaforma == "tutte" or a.numero <= 0):
        p.error("--numero va con una piattaforma sola ed è un numero positivo")
    if a.tentativi < 1 or a.attesa < 0:
        p.error("--tentativi almeno 1, --attesa non negativa")
    gh = Gh(a.repo, esegui, os.environ.get("USAGEAI_TAG_TOKEN", "").strip() or None)
    if a.solo_tag is not None:
        messaggio, problema = sposta_tag_su(gh, a.solo_tag)
        print(f"::{'warning' if problema else 'notice'}::{_PREFISSO}{messaggio}")
        return 0
    # (1) il tag, prima della pagina: così la descrizione vede il tag già spostato
    try:
        stato = leggi_stato(gh)
        messaggio, problema = sposta_tag(gh, stato["android"], stato["windows"])
        print(f"::{'warning' if problema else 'notice'}::{_PREFISSO}{messaggio}")
    except Exception as e:   # noqa: BLE001 — solo un avviso
        print(f"::warning::{_PREFISSO}tag non spostato: {_riga(e)}")
    # (2) titolo e descrizione
    try:
        if aggiorna_pagina(gh, a.repo, a.tentativi, a.attesa):
            print(f"::notice::{_PREFISSO}titolo e descrizione aggiornati.")
        else:
            print(f"::warning::{_PREFISSO}il testo cambiava ancora dopo {a.tentativi} giri: lo rifà la prossima "
                  "pubblicazione o il workflow «Pagina della release».")
    except Exception as e:   # noqa: BLE001 — qui un errore è solo un avviso: le app si aggiornano lo stesso
        print(f"::warning::{_PREFISSO}titolo e descrizione non aggiornati: {_riga(e)}")
    # (3) copie numerate vecchie: un errore qui fa fallire il passo, come prima (D61)
    uscita = 0
    for piattaforma in (("android", "windows") if a.piattaforma == "tutte" else (a.piattaforma,)):
        try:
            via = pota(gh, piattaforma, a.numero)
        except Exception as e:   # noqa: BLE001
            print(f"::error::{_PREFISSO}copie numerate di {piattaforma} non potate: {_riga(e)}")
            uscita = 1
            continue
        if via is None:
            print(f"::warning::{_PREFISSO}nessun numero pubblicato per {piattaforma} ({PIATTAFORME[piattaforma][0]} "
                  "assente o illeggibile): copie numerate non potate.")
        elif via:
            print(f"::notice::{_PREFISSO}copie numerate tolte: {', '.join(via)}.")
        else:
            print(f"Copie numerate di {piattaforma}: niente da togliere.")
    return uscita


if __name__ == "__main__":
    sys.exit(main())
