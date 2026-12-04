"""Mod. 9: limiti di Claude dalla barra di stato di Claude Code (deterministici con now e tmp_path)."""
import json
from dataclasses import replace
import os
import shutil
import subprocess
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from usageai import statusline as sl
from usageai.core import Window

NOW = datetime(2026, 11, 30, 10, 0, tzinfo=timezone.utc)
FUT5 = int((NOW + timedelta(hours=2)).timestamp())
FUT7 = int((NOW + timedelta(days=3)).timestamp())
PAST = int((NOW - timedelta(minutes=1)).timestamp())
MAIN = Path(__file__).resolve().parent.parent / "main.py"


def claude_input(five=23.5, week=41.2, five_reset=FUT5, week_reset=FUT7):
    return {
        "session_id": "segreto", "cwd": "C:/progetti/x", "transcript_path": "C:/Users/me/.claude/t.jsonl",
        "model": {"display_name": "Opus"},
        "rate_limits": {
            "five_hour": {"used_percentage": five, "resets_at": five_reset},
            "seven_day": {"used_percentage": week, "resets_at": week_reset},
            "spend_limit": {"used_percentage": 99, "resets_at": FUT7},
        },
    }


def session_windows(five=10.0, week=20.0):
    return [
        Window("claude", "claude:five_hour", "Sessione 5 ore", five, NOW + timedelta(hours=4), sl.FIVE_HOURS),
        Window("claude", "claude:seven_day", "Settimana", week, NOW + timedelta(days=5), sl.WEEK),
        Window("claude", "claude:seven_day_fable", "Settimana Fable", 5.0, NOW + timedelta(days=5), sl.WEEK),
        Window("claude", "claude:resets", "Reset dei limiti disponibili", 0.0, None, None, note="1"),
    ]


# ---------- record ----------

def test_record_from_input_keeps_only_limits():
    rec = sl.record_from_input(claude_input(), NOW)
    assert rec == {"ts": NOW.isoformat(),
                   "five_hour": {"used_percentage": 23.5, "resets_at": FUT5},
                   "seven_day": {"used_percentage": 41.2, "resets_at": FUT7}}
    text = json.dumps(rec)
    for secret in ("segreto", "progetti", "transcript", "Opus", "spend"):
        assert secret not in text


def test_record_from_input_rejects_bad_data():
    assert sl.record_from_input({"model": {}}, NOW) is None
    assert sl.record_from_input({"rate_limits": None}, NOW) is None
    assert sl.record_from_input({"rate_limits": {"spend_limit": {"used_percentage": 3}}}, NOW) is None
    assert sl.record_from_input({"rate_limits": {"five_hour": {"used_percentage": True}}}, NOW) is None
    rec = sl.record_from_input({"rate_limits": {"five_hour": {"used_percentage": 7, "resets_at": False},
                                                "seven_day": {"used_percentage": "9"}}}, NOW)
    assert rec == {"ts": NOW.isoformat(), "five_hour": {"used_percentage": 7.0, "resets_at": None}}
    assert sl.record_from_input(["x"], NOW) is None


def test_append_record_rotates_and_read_latest_skips_broken(tmp_path):
    def rec(i):
        return {"ts": NOW.isoformat(), "five_hour": {"used_percentage": i, "resets_at": FUT5}}
    stale = tmp_path / f".{sl.RECORD_FILE}.999.tmp"
    stale.write_text("vecchio")
    os.utime(stale, (0, 0))
    for i in range(400):
        sl.append_record(tmp_path, rec(i))
    assert len((tmp_path / sl.RECORD_FILE).read_text().splitlines()) == 400   # sotto 2 × 200: niente rotazione
    assert stale.exists()
    sl.append_record(tmp_path, rec(400))
    lines = (tmp_path / sl.RECORD_FILE).read_text().splitlines()
    assert len(lines) == 200 and json.loads(lines[0])["five_hour"]["used_percentage"] == 201
    assert not stale.exists() and not list(tmp_path.glob("*.tmp"))
    with open(tmp_path / sl.RECORD_FILE, "a") as f:
        f.write('{"ts": "2026-11-30T10:00:00+00:00", "five_hour": {"used_perc\n{rotto\n')
    assert sl.read_latest(tmp_path)["five_hour"]["used_percentage"] == 400
    assert sl.read_latest(tmp_path / "manca") is None
    sl.append_record(tmp_path / "file.txt" / "no", {"ts": "x"})   # cartella impossibile: nessuna eccezione


def test_windows_from_record_drops_past_resets():
    rec = sl.record_from_input(claude_input(five_reset=PAST), NOW)
    ws = sl.windows_from_record(rec, NOW)
    assert [w.key for w in ws] == ["claude:seven_day"]
    assert ws[0].label == "Settimana" and ws[0].utilization == 41.2 and ws[0].length == timedelta(days=7)
    assert ws[0].resets_at == datetime.fromtimestamp(FUT7, tz=timezone.utc)


# ---------- unione con il sessionKey ----------

def test_merge_newer_session_wins():
    rec = sl.record_from_input(claude_input(), NOW - timedelta(minutes=5))
    session = session_windows()
    assert sl.merge(session, rec, NOW, NOW) == session
    assert sl.merge(session, None, NOW, NOW) == session
    assert sl.merge(None, None, None, NOW) == []


def test_merge_same_window_keeps_highest_percentage():
    five_reset = int((NOW + timedelta(hours=4)).timestamp())     # stesso reset della sessione
    week_reset = int((NOW + timedelta(days=5)).timestamp())
    session = session_windows(five=30.0, week=20.0)
    # record più vecchio ma con % più alta nella stessa finestra: vale la % più alta
    old = sl.record_from_input(claude_input(five=35, week=10, five_reset=five_reset, week_reset=week_reset),
                               NOW - timedelta(minutes=10))
    by = {w.key: w for w in sl.merge(session, old, NOW, NOW)}
    assert by["claude:five_hour"].utilization == 35 and by["claude:seven_day"].utilization == 20
    # record più recente ma con % più bassa nella stessa finestra (dato vecchio): resta il sessionKey
    newer = sl.record_from_input(claude_input(five=12, week=10, five_reset=five_reset, week_reset=week_reset), NOW)
    by = {w.key: w for w in sl.merge(session, newer, NOW - timedelta(minutes=3), NOW)}
    assert by["claude:five_hour"].utilization == 30 and by["claude:seven_day"].utilization == 20
    assert by["claude:five_hour"].resets_at == session[0].resets_at


def test_merge_newer_record_overwrites_only_five_hour_and_week():
    rec = sl.record_from_input(claude_input(), NOW)     # reset diversi: finestra nuova
    session = session_windows()
    out = sl.merge(session, rec, NOW - timedelta(minutes=3), NOW)
    by = {w.key: w for w in out}
    assert [w.key for w in out] == [w.key for w in session]
    assert by["claude:five_hour"].utilization == 23.5
    assert by["claude:five_hour"].resets_at == datetime.fromtimestamp(FUT5, tz=timezone.utc)
    assert by["claude:five_hour"].label == "Sessione 5 ore"
    assert by["claude:seven_day"].utilization == 41.2
    assert by["claude:seven_day_fable"] == session[2] and by["claude:resets"] == session[3]


def test_merge_without_session_adds_note():
    rec = sl.record_from_input(claude_input(), NOW)
    out = sl.merge(None, rec, None, NOW)
    assert [w.key for w in out] == ["claude:five_hour", "claude:seven_day", "claude:statusline"]
    note = out[-1]
    assert note.is_info and note.label == "Fonte" and "solo mentre usi Claude Code" in note.note
    assert f"{NOW.astimezone():%H:%M}" in note.note
    expired = sl.record_from_input(claude_input(five_reset=PAST, week_reset=PAST), NOW)
    assert sl.merge(None, expired, None, NOW) == []


# ---------- Collega / Scollega ----------

def settings_dir(tmp_path, content=None):
    d = tmp_path / ".claude"
    d.mkdir(parents=True)
    if content is not None:
        (d / "settings.json").write_text(content if isinstance(content, str) else json.dumps(content), encoding="utf-8")
    return d / "settings.json"


CMD = "C:/UsageAI/UsageAI.exe --statusline"


def test_link_and_unlink_restore_original_exactly(tmp_path):
    original = {"model": "opus", "statusLine": {"type": "command", "command": "bash ~/.claude/sl.sh", "padding": 2},
                "env": {"A": "1"}}
    path = settings_dir(tmp_path, original)
    data = tmp_path / "data"
    assert not sl.is_linked(path, data)
    msg = sl.link(path, data, CMD, NOW)
    assert msg.startswith("Collegato.") and "Copia di sicurezza" in msg
    backups = list(path.parent.glob("settings.json.usageai-*.bak"))
    assert len(backups) == 1 and json.loads(backups[0].read_text()) == original
    linked = json.loads(path.read_text(encoding="utf-8"))
    assert linked["statusLine"] == {"type": "command", "command": CMD, "padding": 2}
    assert linked["model"] == "opus" and linked["env"] == {"A": "1"}
    assert sl.is_linked(path, data)
    # un secondo «Collega» non perde la barra originale
    assert sl.link(path, data, CMD, NOW + timedelta(seconds=1)).startswith("Già collegato")
    sl.link(path, data, "D:/Nuovo/UsageAI.exe --statusline", NOW + timedelta(seconds=2))
    assert json.loads(path.read_text())["statusLine"]["command"] == "D:/Nuovo/UsageAI.exe --statusline"
    assert sl.read_original(data)["status_line"] == original["statusLine"]
    assert sl.unlink(path, data, NOW) == sl.MSG_UNLINKED
    assert json.loads(path.read_text(encoding="utf-8")) == original
    assert not sl.is_linked(path, data)
    # le copie di sicurezza non si sovrascrivono: la prima resta quella di partenza
    assert json.loads(backups[0].read_text()) == original
    assert len(list(path.parent.glob("settings.json.usageai-*.bak"))) == 3


def test_link_and_unlink_without_previous_status_line(tmp_path):
    path = settings_dir(tmp_path, {"theme": "dark"})
    data = tmp_path / "data"
    sl.link(path, data, CMD, NOW)
    assert json.loads(path.read_text())["statusLine"] == {"type": "command", "command": CMD}
    sl.unlink(path, data)
    assert json.loads(path.read_text()) == {"theme": "dark"}
    assert sl.unlink(path, data) == sl.MSG_NOT_LINKED


def test_link_creates_settings_when_missing(tmp_path):
    path = settings_dir(tmp_path)
    msg = sl.link(path, tmp_path / "data", CMD, NOW)
    assert "nessuna" in msg and sl.is_linked(path, tmp_path / "data")
    sl.unlink(path, tmp_path / "data")
    assert json.loads(path.read_text()) == {}


def test_link_refuses_invalid_json_and_foreign_status_line(tmp_path):
    path = settings_dir(tmp_path, '{"statusLine": ')
    with pytest.raises(sl.LinkError, match="non è un JSON valido"):
        sl.link(path, tmp_path / "data", CMD, NOW)
    assert path.read_text() == '{"statusLine": '
    assert not list(path.parent.glob("*.bak"))
    with pytest.raises(sl.LinkError, match="non è un JSON valido"):
        sl.unlink(path, tmp_path / "data")

    other = settings_dir(tmp_path / "b", {"statusLine": {"type": "command", "command": "altro.sh"}})
    with pytest.raises(sl.LinkError, match="non è quella di UsageAI"):
        sl.unlink(other, tmp_path / "data")
    with pytest.raises(sl.LinkError, match="Claude Code non trovato"):
        sl.link(tmp_path / "manca" / "settings.json", tmp_path / "data", CMD, NOW)
    assert sl.link_status(tmp_path / "manca" / "settings.json") == "Claude Code non trovato"
    assert sl.link_status(other) == "Non collegato"


def test_build_command_accepts_only_safe_paths():
    assert sl.build_command("C:\\X\\UsageAI.exe") == "C:/X/UsageAI.exe --statusline"
    assert sl.build_command("C:/PROGRA~1/USAGEAI/USAGEAI.EXE") == "C:/PROGRA~1/USAGEAI/USAGEAI.EXE --statusline"
    for bad in ("C:\\Program Files\\UsageAI\\UsageAI.exe", "C:/Users/Nicolò/UsageAI.exe", "C:/X/a&b.exe",
                "C:/X/UsageAI (1).exe", 'C:/X/"a".exe'):
        with pytest.raises(ValueError, match="spazi o caratteri speciali"):
            sl.build_command(bad)


def test_command_for_path_falls_back_to_home(monkeypatch, tmp_path):
    """Senza nome corto 8.3 (disattivato sul disco) resta il ripiego ~/…."""
    home = tmp_path / "Lorenzo M"
    monkeypatch.setattr(sl.Path, "home", classmethod(lambda cls: home))
    monkeypatch.setattr(sl, "_short_path", lambda path: path)
    exe = home / "AppData" / "Roaming" / "UsageAI" / "barra-57" / sl.BAR_EXE
    exe.parent.mkdir(parents=True)
    exe.write_bytes(b"")
    cmd = sl.command_for_path(str(exe))
    assert cmd == "~/AppData/Roaming/UsageAI/barra-57/usageai-barra.exe --statusline"
    assert sl.is_ours(cmd, data_folder=home / "AppData" / "Roaming" / "UsageAI")
    with pytest.raises(ValueError, match="spazi o caratteri speciali"):
        sl.command_for_path(str(tmp_path / "altro posto" / "UsageAI.exe"))


def test_command_for_path_prefers_short_name(monkeypatch, tmp_path):
    """Con il nome corto 8.3 disponibile si usa quello: contiene solo caratteri ammessi."""
    home = tmp_path / "Lorenzo M"
    monkeypatch.setattr(sl.Path, "home", classmethod(lambda cls: home))
    data = home / "AppData" / "Roaming" / "UsageAI"
    exe = data / "barra-57" / sl.BAR_EXE
    exe.parent.mkdir(parents=True)
    exe.write_bytes(b"")
    short = "C:/Users/LORENZ~1/AppData/Roaming/UsageAI/barra-57/USAGEA~1.EXE"
    monkeypatch.setattr(sl, "_short_path", lambda path: short if path == str(exe) else path)
    monkeypatch.setattr(sl, "_long_path", lambda path: exe.as_posix() if path.lower() == short.lower() else path)
    cmd = sl.command_for_path(str(exe))
    assert cmd == f"{short} --statusline"
    assert sl.is_ours(cmd, data_folder=data)
    # un percorso senza spazi resta com'è
    plain = tmp_path / "UsageAI" / "UsageAI.exe"
    assert sl.command_for_path(str(plain)) == f"{plain.as_posix()} --statusline"


def test_is_ours(tmp_path):
    data = tmp_path / "data"
    bar = f"{data.as_posix()}/barra-57/{sl.BAR_EXE} --statusline"
    assert sl.is_ours(bar, data_folder=data)
    assert sl.is_ours(bar.replace("barra-57", "barra-12"), data_folder=data)
    assert sl.is_ours("C:/X/UsageAI-2.5.exe --statusline", known=["C:\\X\\UsageAI-2.5.exe --statusline"],
                      data_folder=data)
    # un altro programma che finisce con main.py --statusline non è UsageAI
    assert not sl.is_ours("C:/Python312/python.exe C:/altro/main.py --statusline", data_folder=data)
    assert not sl.is_ours("C:/X/UsageAI.exe --statusline", data_folder=data)    # exe non conosciuto
    assert not sl.is_ours(f"{data.as_posix()}/altro.exe --statusline", data_folder=data)
    assert not sl.is_ours("bash ~/.claude/statusline.sh", data_folder=data)
    assert not sl.is_ours(bar.removesuffix(" --statusline"), data_folder=data)
    assert not sl.is_ours(None)
    try:
        cmd = sl.command_for_this_app()
    except ValueError as e:      # percorsi con spazi e senza nomi corti 8.3
        assert "spazi o caratteri speciali" in str(e)
    else:
        assert sl.is_ours(cmd, sl._known(data), data)


def test_renamed_exe_second_link_keeps_original(tmp_path):
    original = {"statusLine": {"type": "command", "command": "bash ~/.claude/sl.sh"}}
    path = settings_dir(tmp_path, original)
    data = tmp_path / "data"
    renamed = "C:/X/UsageAI-2.5.exe --statusline"
    sl.link(path, data, renamed, NOW)
    assert sl.link(path, data, renamed, NOW).startswith("Già collegato")
    sl.link(path, data, "C:/X/UsageAI-2.6.exe --statusline", NOW)    # il nostro comando non diventa «originale»
    assert sl.read_original(data)["status_line"] == original["statusLine"]
    assert sl.read_original(data)["our_command"] == "C:/X/UsageAI-2.6.exe --statusline"
    sl.unlink(path, data, NOW)
    assert json.loads(path.read_text()) == original


def test_link_limits_inherited_refresh_interval(tmp_path):
    for given, expected in ((1, 30), (45, 45), ("x", None)):
        path = settings_dir(tmp_path / str(given),
                            {"statusLine": {"type": "command", "command": "orologio.sh", "refreshInterval": given}})
        sl.link(path, tmp_path / str(given) / "data", CMD, NOW)
        new = json.loads(path.read_text())["statusLine"]
        assert new.get("refreshInterval") == expected
        sl.unlink(path, tmp_path / str(given) / "data", NOW)
        assert json.loads(path.read_text())["statusLine"]["refreshInterval"] == given


def test_unlink_without_saved_original_does_not_touch_settings(tmp_path):
    path = settings_dir(tmp_path, {"statusLine": {"type": "command", "command": "bash ~/.claude/sl.sh"}})
    data = tmp_path / "data"
    sl.link(path, data, f"{data.as_posix()}/barra-57/{sl.BAR_EXE} --statusline", NOW)
    (data / sl.ORIGINAL_FILE).unlink()
    before = path.read_bytes()
    with pytest.raises(sl.LinkError) as e:
        sl.unlink(path, data, NOW)
    assert "non tocco settings.json" in str(e.value) and "settings.json.usageai-" in str(e.value)
    assert path.read_bytes() == before


def test_settings_encodings_and_symlink(tmp_path):
    path = settings_dir(tmp_path)
    path.write_bytes("{}".encode("utf-16"))
    with pytest.raises(sl.LinkError, match="non è un JSON valido"):
        sl.link(path, tmp_path / "data", CMD, NOW)
    assert path.read_bytes() == "{}".encode("utf-16")
    # BOM UTF-8: accettato e conservato
    path.write_bytes(b"\xef\xbb\xbf" + json.dumps({"theme": "dark"}).encode())
    sl.link(path, tmp_path / "data", CMD, NOW)
    raw = path.read_bytes()
    assert raw.startswith(b"\xef\xbb\xbf") and json.loads(raw[3:])["statusLine"]["command"] == CMD
    # collegamento simbolico: si scrive sul file vero, il collegamento resta
    real = tmp_path / "vero.json"
    real.write_text(json.dumps({"a": 1}))
    link_dir = tmp_path / "s" / ".claude"
    link_dir.mkdir(parents=True)
    try:
        (link_dir / "settings.json").symlink_to(real)
    except OSError:
        pytest.skip("collegamenti simbolici non disponibili")
    sl.link(link_dir / "settings.json", tmp_path / "s" / "data", CMD, NOW)
    assert (link_dir / "settings.json").is_symlink()
    assert json.loads(real.read_text())["statusLine"]["command"] == CMD


def test_install_bar_once_per_build(tmp_path):
    source = tmp_path / "bundle"
    (source / "_internal").mkdir(parents=True)
    (source / sl.BAR_EXE).write_bytes(b"exe")
    (source / "_internal" / "python312.dll").write_bytes(b"dll")
    data = tmp_path / "data"
    exe = sl.install_bar(data, source, "57")
    assert exe == data / "barra-57" / sl.BAR_EXE and exe.read_bytes() == b"exe"
    assert (data / "barra-57" / "_internal" / "python312.dll").exists()
    (source / sl.BAR_EXE).write_bytes(b"nuovo")
    assert sl.install_bar(data, source, "57").read_bytes() == b"exe"     # già copiato: non lo tocco
    # copia rimasta a metà (manca il segno di copia completa) e cartella temporanea vecchia: si rifà
    (data / "barra-57" / sl.BAR_DONE).unlink()
    (data / ".barra-57.1234.tmp" / "x").mkdir(parents=True)
    os.utime(data / ".barra-57.1234.tmp", (0, 0))                     # vecchia: si toglie
    (data / ".barra-57.999.tmp").mkdir()                              # recente (copia in corso): resta
    adesso = time.time()
    os.utime(data / ".barra-57.999.tmp", (adesso, adesso))           # rev. 6: «recente» non dipende dal disco
    assert sl.install_bar(data, source, "57").read_bytes() == b"nuovo"
    assert not (data / ".barra-57.1234.tmp").exists()
    assert (data / ".barra-57.999.tmp").exists()
    shutil.rmtree(data / ".barra-57.999.tmp")
    exe58 = sl.install_bar(data, source, "58")
    sl.remove_old_bars(data, keep=exe58.parent)
    assert not (data / "barra-57").exists() and exe58.exists()
    assert not list(data.glob(".barra-*"))
    assert sl.prepare_command(data)[1] is None      # fuori dall'exe: niente exe piccolo


def test_claude_dir_respects_env(monkeypatch, tmp_path):
    monkeypatch.setenv("CLAUDE_CONFIG_DIR", str(tmp_path))
    assert sl.claude_dir() == tmp_path
    monkeypatch.delenv("CLAUDE_CONFIG_DIR")
    assert sl.claude_dir() == Path.home() / ".claude"


# ---------- comando --statusline ----------

class FakeRunner:
    def __init__(self, stdout=b"barra di prima", exc=None):
        self.calls, self.stdout, self.exc = [], stdout, exc

    def __call__(self, args, **kw):
        self.calls.append((args, kw))
        if self.exc:
            raise self.exc
        return subprocess.CompletedProcess(args, 0, self.stdout, b"")


def test_run_statusline_runs_original_with_same_stdin(tmp_path):
    path = settings_dir(tmp_path, {"statusLine": {"type": "command", "command": "bash ~/.claude/sl.sh"}})
    data = tmp_path / "data"
    sl.link(path, data, CMD, NOW)
    stdin = json.dumps(claude_input()).encode()
    runner = FakeRunner()
    out = sl.run_statusline(stdin, data, NOW, runner=runner, env={"MSYSTEM": "MINGW64", "PATH": os.environ["PATH"]})
    assert out == b"barra di prima"
    args, kw = runner.calls[0]
    assert args[-2:] == ["-c", "bash ~/.claude/sl.sh"] or args[-2:] == ["-Command", "bash ~/.claude/sl.sh"]
    assert kw["input"] == stdin and kw["timeout"] == sl.RUN_TIMEOUT and kw["capture_output"]
    assert sl.read_latest(data)["five_hour"]["used_percentage"] == 23.5
    # se il comando originale non va, resta almeno la riga di UsageAI
    out = sl.run_statusline(stdin, data, NOW, runner=FakeRunner(exc=subprocess.TimeoutExpired("x", 8)), env={})
    assert out.decode() == "UsageAI · 5 ore 24% · settimana 41%"


def test_run_statusline_never_runs_itself(tmp_path):
    data = tmp_path / "data"
    stdin = json.dumps(claude_input()).encode()
    # originale rovinato che contiene il nostro stesso comando: non va eseguito
    data.mkdir()
    (data / sl.ORIGINAL_FILE).write_text(json.dumps({
        "had_status_line": True, "our_command": CMD,
        "status_line": {"type": "command", "command": CMD}}))
    runner = FakeRunner()
    assert sl.run_statusline(stdin, data, NOW, runner=runner, env={}).decode().startswith("UsageAI · ")
    assert runner.calls == []
    # comando non riconosciuto ma lanciato da una barra di UsageAI: il contatore ferma la ricorsione
    (data / sl.ORIGINAL_FILE).write_text(json.dumps({
        "had_status_line": True, "status_line": {"type": "command", "command": "altro.sh"}}))
    assert sl.run_statusline(stdin, data, NOW, runner=runner, env={sl.DEPTH_ENV: "1"}).startswith(b"UsageAI")
    assert runner.calls == []
    sl.run_statusline(stdin, data, NOW, runner=runner,
                      env={"_PYI_APPLICATION_HOME_DIR": "x", "_MEIPASS2": "y", "TENUTA": "1"})
    child_env = runner.calls[0][1]["env"]
    assert child_env == {"TENUTA": "1", sl.DEPTH_ENV: "1"}


def test_run_statusline_without_original(tmp_path):
    runner = FakeRunner()
    stdin = json.dumps({"rate_limits": {"five_hour": {"used_percentage": 23, "resets_at": FUT5}}}).encode()
    assert sl.run_statusline(stdin, tmp_path, NOW, runner=runner).decode() == "UsageAI · 5 ore 23%"
    assert runner.calls == []
    assert sl.run_statusline(b"non json", tmp_path, NOW, runner=runner) == b""
    assert sl.run_statusline(b"", tmp_path, NOW, runner=runner) == b""


def test_shell_choice(tmp_path, monkeypatch):
    fake = tmp_path / "bin" / ("bash.exe" if sys.platform == "win32" else "bash")
    fake.parent.mkdir()
    fake.write_text("#!/bin/sh\n")
    fake.chmod(0o755)
    def same(args):     # su Windows shutil.which può dare «bash.EXE» (estensione da PATHEXT)
        return os.path.normcase(args[0]) == os.path.normcase(str(fake)) and args[1:] == ["-c", "x"]
    # SHELL che punta a bash: si usa quello
    assert same(sl._shell_args("x", {"SHELL": str(fake)}))
    # Git Bash (MSYSTEM): bash cercato nel PATH di Claude Code
    assert same(sl._shell_args("x", {"MSYSTEM": "MINGW64", "PATH": str(fake.parent)}))
    # nessuna bash su Windows: PowerShell
    monkeypatch.setattr(sl.sys, "platform", "win32")
    assert sl._shell_args("x", {"PATH": str(tmp_path / "vuota")}) == ["powershell", "-NoProfile", "-Command", "x"]


@pytest.mark.parametrize("script", ["main.py", "barra.py"])
def test_full_command_line(tmp_path, script):
    """Come la lancia Claude Code: main.py --statusline (o l'exe piccolo barra.py) con il JSON su stdin."""
    env = {**os.environ, "APPDATA": str(tmp_path)}
    env.pop(sl.DEPTH_ENV, None)
    stdin = b'{"rate_limits":{"five_hour":{"used_percentage":12,"resets_at":4102444800}}}'
    r = subprocess.run([sys.executable, str(MAIN.parent / script), "--statusline"], input=stdin,
                       capture_output=True, env=env, cwd=str(MAIN.parent), timeout=60)
    assert r.returncode == 0
    assert "12%" in r.stdout.decode("utf-8")
    assert (tmp_path / "UsageAI" / sl.RECORD_FILE).exists()


@pytest.mark.parametrize("script", ["main.py", "barra.py"])
def test_statusline_branch_does_not_import_gui(tmp_path, script):
    code = (f"import runpy, sys; sys.argv = ['{script}', '--statusline']\n"
            "try:\n    runpy.run_path(sys.argv[0], run_name='__main__')\nexcept SystemExit:\n    pass\n"
            "bad = [m for m in ('pystray', 'PIL', 'curl_cffi', 'usageai.app', 'tkinter') if m in sys.modules]\n"
            "sys.stderr.write(repr(bad))\nassert not bad, bad\n")
    env = {**os.environ, "APPDATA": str(tmp_path)}
    r = subprocess.run([sys.executable, "-c", code], input=b"{}", capture_output=True, env=env,
                       cwd=str(MAIN.parent), timeout=60)
    assert r.returncode == 0, r.stderr.decode()


# ---------- dentro l'app ----------

class FakeApp:
    def __init__(self, disabled=()):
        from usageai.core import Settings
        self.settings = Settings(disabled_providers=list(disabled))
        self.windows, self.errors = {}, {}
        self.refreshed = 0

    def refresh_tray(self):
        self.refreshed += 1


def test_merge_into_app_and_apply_live(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    from usageai import storage
    folder = storage.data_dir()
    sl.append_record(folder, sl.record_from_input(claude_input(), NOW - timedelta(minutes=1)))
    app = FakeApp()
    other = Window("cursor", "cursor:mese", "Mese", 5.0, None, None)
    # sessionKey riuscito adesso: vince il sessionKey
    app.windows["claude"] = session_windows()
    out = sl.merge_into_app(app, session_windows() + [other], NOW)
    assert app.claude_session_ok and app.windows["claude"] == session_windows()
    assert other in out and [w.utilization for w in out if w.key == "claude:five_hour"] == [10.0]
    # poi arriva un record nuovo dalla barra: cambia solo quello che si vede
    sl.append_record(folder, sl.record_from_input(claude_input(five=77), NOW + timedelta(minutes=1)))
    sl.apply_live(app, NOW + timedelta(minutes=1))
    assert app.refreshed == 1
    assert {w.key: w.utilization for w in app.windows["claude"]}["claude:five_hour"] == 77
    # sessionKey scaduto: Claude resta visibile con la nota
    app.errors["claude"] = "scaduta"
    app.auth_warned = {"claude"}
    out = sl.merge_into_app(app, [other], NOW + timedelta(minutes=2))
    assert not app.claude_session_ok
    assert any(w.key == "claude:statusline" for w in app.windows["claude"])
    assert [w.utilization for w in out if w.key == "claude:five_hour"] == [77]
    # Claude spento: niente dalla barra
    off = FakeApp(disabled=["claude"])
    assert sl.merge_into_app(off, [other], NOW) == [other] and "claude" not in off.windows
    sl.apply_live(off, NOW)
    assert off.refreshed == 0


def test_source_after_errors(tmp_path, monkeypatch):
    """Errore di rete: ultimi dati del sessionKey uniti alla barra (le righe del solo sessionKey restano),
    per al massimo 3 intervalli di controllo. sessionKey scaduto (AuthError): la barra, anche se più vecchia."""
    monkeypatch.setenv("APPDATA", str(tmp_path))
    from usageai import storage
    folder = storage.data_dir()
    old_rec = sl.record_from_input(claude_input(five=5), NOW - timedelta(hours=3))
    sl.append_record(folder, old_rec)

    def fresh_app():
        app = FakeApp()                 # intervallo di controllo 5 minuti: età massima 15 minuti
        app.auth_warned = set()
        app.windows["claude"] = session_windows(five=40.0)
        sl.merge_into_app(app, session_windows(five=40.0), NOW)      # controllo riuscito
        return app

    def by_key(app):
        return {w.key: w.utilization for w in app.windows["claude"]}

    app = fresh_app()
    # rete giù: dati del sessionKey (di adesso) più recenti del record di 3 ore fa
    app.errors["claude"] = "Rete non raggiungibile"
    out = sl.merge_into_app(app, [], NOW + timedelta(minutes=5))
    assert not app.claude_session_ok
    assert by_key(app)["claude:five_hour"] == 40.0 and "claude:seven_day_fable" in by_key(app)
    assert "claude:statusline" not in by_key(app)
    assert [w.utilization for w in out if w.key == "claude:five_hour"] == [40.0]
    # arriva un record della barra più recente: vince per 5 ore e settimana, le altre righe restano
    sl.append_record(folder, sl.record_from_input(claude_input(five=55), NOW + timedelta(minutes=8)))
    sl.merge_into_app(app, [], NOW + timedelta(minutes=10))
    assert by_key(app)["claude:five_hour"] == 55
    assert "claude:seven_day_fable" in by_key(app) and "claude:resets" in by_key(app)
    # dati del sessionKey troppo vecchi (oltre 3 intervalli): solo la barra, con la nota
    sl.merge_into_app(app, [], NOW + timedelta(minutes=20))
    assert by_key(app)["claude:five_hour"] == 55 and "claude:statusline" in by_key(app)
    assert "claude:seven_day_fable" not in by_key(app)

    # finestre del sessionKey già resettate: si scartano
    monkeypatch.setenv("APPDATA", str(tmp_path / "c"))
    app3 = FakeApp()
    app3.auth_warned = set()
    soon = [replace(w, resets_at=NOW + timedelta(minutes=8)) if w.key == "claude:five_hour" else w
            for w in session_windows(five=40.0)]
    app3.windows["claude"] = soon
    sl.merge_into_app(app3, soon, NOW)
    app3.errors["claude"] = "Rete non raggiungibile"
    sl.merge_into_app(app3, [], NOW + timedelta(minutes=10))
    assert "claude:five_hour" not in by_key(app3) and by_key(app3)["claude:seven_day"] == 20.0

    # sessionKey scaduto: la barra anche se più vecchia, e i dati del sessionKey si dimenticano
    monkeypatch.setenv("APPDATA", str(tmp_path / "b"))
    sl.append_record(storage.data_dir(), old_rec)
    app2 = fresh_app()
    app2.errors["claude"] = "scaduta"
    app2.auth_warned = {"claude"}
    sl.merge_into_app(app2, [], NOW + timedelta(minutes=5))
    assert by_key(app2)["claude:five_hour"] == 5 and "claude:statusline" in by_key(app2)
    assert app2.claude_session_windows is None and app2.claude_session_time is None


def test_watch_reacts_to_new_records(tmp_path, monkeypatch):
    import threading
    import time
    monkeypatch.setenv("APPDATA", str(tmp_path))
    from usageai import storage
    folder = storage.data_dir()
    app = FakeApp()
    calls = []
    monkeypatch.setattr(sl, "apply_live", lambda a, now=None: calls.append(a))
    stop = threading.Event()
    t = threading.Thread(target=sl.watch, args=(app, folder, stop, 0.01), daemon=True)
    t.start()
    stop.wait(0.1)
    sl.append_record(folder, sl.record_from_input(claude_input(), datetime.now(timezone.utc)))
    fine = time.monotonic() + 10   # sondaggio ogni 10 ms fino a 10 s (prima 2 s: pochi per una CI lenta)
    while not calls and time.monotonic() < fine:
        stop.wait(0.01)
    stop.set()
    t.join(10)
    assert calls and not t.is_alive()
