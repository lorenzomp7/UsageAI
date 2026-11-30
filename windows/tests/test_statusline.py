"""Mod. 9: limiti di Claude dalla barra di stato di Claude Code (deterministici con now e tmp_path)."""
import json
import os
import subprocess
import sys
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
    for i in range(205):
        sl.append_record(tmp_path, {"ts": NOW.isoformat(), "five_hour": {"used_percentage": i, "resets_at": FUT5}})
    lines = (tmp_path / sl.RECORD_FILE).read_text().splitlines()
    assert len(lines) == 200 and json.loads(lines[0])["five_hour"]["used_percentage"] == 5
    with open(tmp_path / sl.RECORD_FILE, "a") as f:
        f.write('{"ts": "2026-11-30T10:00:00+00:00", "five_hour": {"used_perc\n{rotto\n')
    assert sl.read_latest(tmp_path)["five_hour"]["used_percentage"] == 204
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


def test_merge_newer_record_overwrites_only_five_hour_and_week():
    rec = sl.record_from_input(claude_input(), NOW)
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
    assert not sl.is_linked(path)
    msg = sl.link(path, data, CMD, NOW)
    assert msg.startswith("Collegato.") and "Copia di sicurezza" in msg
    backups = list(path.parent.glob("settings.json.usageai-*.bak"))
    assert len(backups) == 1 and json.loads(backups[0].read_text()) == original
    linked = json.loads(path.read_text(encoding="utf-8"))
    assert linked["statusLine"] == {"type": "command", "command": CMD, "padding": 2}
    assert linked["model"] == "opus" and linked["env"] == {"A": "1"}
    assert sl.is_linked(path)
    # un secondo «Collega» non perde la barra originale
    assert sl.link(path, data, CMD, NOW + timedelta(seconds=1)).startswith("Già collegato")
    sl.link(path, data, "D:/Nuovo/UsageAI.exe --statusline", NOW + timedelta(seconds=2))
    assert json.loads(path.read_text())["statusLine"]["command"] == "D:/Nuovo/UsageAI.exe --statusline"
    assert sl.read_original(data)["status_line"] == original["statusLine"]
    assert sl.unlink(path, data, NOW) == sl.MSG_UNLINKED
    assert json.loads(path.read_text(encoding="utf-8")) == original
    assert not sl.is_linked(path)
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
    assert "nessuna" in msg and sl.is_linked(path)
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


def test_build_command_and_is_ours():
    assert sl.build_command("C:\\X\\UsageAI.exe") == "C:/X/UsageAI.exe --statusline"
    with pytest.raises(ValueError, match="contiene spazi"):
        sl.build_command("C:\\Program Files\\UsageAI\\UsageAI.exe")
    assert sl.is_ours("C:/X/UsageAI.exe --statusline")
    assert sl.is_ours("C:/PROGRA~1/USAGEAI/USAGEAI.EXE --statusline")
    assert sl.is_ours("C:/Python312/python.exe C:/repo/windows/main.py --statusline")
    assert not sl.is_ours("bash ~/.claude/statusline.sh")
    assert not sl.is_ours("C:/X/UsageAI.exe")
    assert not sl.is_ours(None)
    try:
        assert sl.is_ours(sl.command_for_this_app())
    except ValueError as e:      # percorsi con spazi e senza nomi corti 8.3
        assert "contiene spazi" in str(e)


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


def test_run_statusline_without_original(tmp_path):
    runner = FakeRunner()
    stdin = json.dumps({"rate_limits": {"five_hour": {"used_percentage": 23, "resets_at": FUT5}}}).encode()
    assert sl.run_statusline(stdin, tmp_path, NOW, runner=runner).decode() == "UsageAI · 5 ore 23%"
    assert runner.calls == []
    assert sl.run_statusline(b"non json", tmp_path, NOW, runner=runner) == b""
    assert sl.run_statusline(b"", tmp_path, NOW, runner=runner) == b""


def test_shell_choice():
    assert sl._shell_args("x", {})[-2:] in (["-c", "x"], ["-Command", "x"])
    if sys.platform == "win32":
        assert sl._shell_args("x", {})[0] == "powershell"


def test_full_command_line(tmp_path):
    """Come la lancia Claude Code: main.py --statusline con il JSON su stdin."""
    env = {**os.environ, "APPDATA": str(tmp_path)}
    stdin = b'{"rate_limits":{"five_hour":{"used_percentage":12,"resets_at":4102444800}}}'
    r = subprocess.run([sys.executable, str(MAIN), "--statusline"], input=stdin, capture_output=True,
                       env=env, cwd=str(MAIN.parent), timeout=60)
    assert r.returncode == 0
    assert "12%" in r.stdout.decode("utf-8")
    assert (tmp_path / "UsageAI" / sl.RECORD_FILE).exists()


def test_statusline_branch_does_not_import_gui(tmp_path):
    code = ("import runpy, sys; sys.argv = ['main.py', '--statusline']\n"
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
    out = sl.merge_into_app(app, [other], NOW + timedelta(minutes=2))
    assert not app.claude_session_ok
    assert any(w.key == "claude:statusline" for w in app.windows["claude"])
    assert [w.utilization for w in out if w.key == "claude:five_hour"] == [77]
    # Claude spento: niente dalla barra
    off = FakeApp(disabled=["claude"])
    assert sl.merge_into_app(off, [other], NOW) == [other] and "claude" not in off.windows
    sl.apply_live(off, NOW)
    assert off.refreshed == 0


def test_watch_reacts_to_new_records(tmp_path, monkeypatch):
    import threading
    monkeypatch.setenv("APPDATA", str(tmp_path))
    from usageai import storage
    folder = storage.data_dir()
    app = FakeApp()
    calls = []
    monkeypatch.setattr(sl, "apply_live", lambda a, now: calls.append(now))
    stop = threading.Event()
    t = threading.Thread(target=sl.watch, args=(app, folder, stop, 0.01), daemon=True)
    t.start()
    stop.wait(0.1)
    sl.append_record(folder, sl.record_from_input(claude_input(), datetime.now(timezone.utc)))
    for _ in range(200):
        if calls:
            break
        stop.wait(0.01)
    stop.set()
    t.join(2)
    assert calls and not t.is_alive()
