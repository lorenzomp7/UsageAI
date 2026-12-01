"""Correzioni dell'unione della quarta tornata: CLI cercate solo in PATH, Gemini CLI senza account in più."""
import os

from usageai import conti
from usageai.providers import base, codex


def test_codex_executable_ignores_the_current_folder(monkeypatch, tmp_path):
    here, bin_dir = tmp_path / "download", tmp_path / "bin"
    here.mkdir()
    bin_dir.mkdir()
    exe_name = "codex.cmd" if os.name == "nt" else "codex"
    for d in (here, bin_dir):
        exe = d / exe_name
        exe.write_text("#!/bin/sh\n", encoding="utf-8")
        exe.chmod(0o755)
    monkeypatch.chdir(here)
    monkeypatch.setenv("PATH", os.pathsep.join([".", "", str(here)]))
    assert codex.codex_executable() is None
    monkeypatch.setenv("PATH", os.pathsep.join([".", "relativa", str(bin_dir)]))
    assert os.path.normcase(codex.codex_executable()) == os.path.normcase(str(bin_dir / exe_name))


def test_path_executable_needs_an_executable_file(monkeypatch, tmp_path):
    monkeypatch.chdir(tmp_path)
    folder = tmp_path / "bin"
    folder.mkdir()
    (folder / "codex").mkdir()   # una cartella con quel nome non è un programma
    monkeypatch.setenv("PATH", str(folder))
    assert base.path_executable("codex") is None


def test_gemini_cli_has_no_extra_accounts():
    raw = [{"service": "geminicli", "n": 2, "name": "Lavoro"}, {"service": "claude", "n": 2, "name": "Lavoro"}]
    assert [a["service"] for a in conti.parse_accounts(raw)] == ["claude"]
    assert conti.next_account_number([], "geminicli") is None
    assert conti.next_account_number([], "claude") == 2
