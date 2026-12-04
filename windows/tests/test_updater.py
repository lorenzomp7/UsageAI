"""Mod. 35: avviso di nuova versione dell'exe (update-windows.json nella release «ultima-build»)."""
import io
import json

from usageai import updater

SHA = "a" * 64
EXE = "https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/UsageAI.exe"


def info_json(build=456, exe=EXE, sha=SHA, **extra):
    return {"build": build, "sha256": sha, "exe": exe, "commit": "abc1234", "notes": "Novità",
            "published": "2026-11-30T10:00:00Z", **extra}


def test_parse_update():
    assert updater.parse_update(info_json()) == {"build": 456, "exe": EXE, "sha256": SHA, "notes": "Novità"}
    assert updater.parse_update(info_json(sha="A" * 64))["sha256"] == SHA
    assert updater.parse_update(info_json(exe=EXE.replace("UsageAI/", "usageai/"))) is not None
    assert updater.parse_update(info_json(build="456")) is None
    assert updater.parse_update(info_json(build=True)) is None
    assert updater.parse_update(info_json(build=0)) is None
    assert updater.parse_update(info_json(sha="xyz")) is None
    assert updater.parse_update(info_json(exe="https://evil.example/UsageAI.exe")) is None
    assert updater.parse_update(info_json(exe=EXE.replace("ultima-build", "../../x"))) is None
    assert updater.parse_update([1]) is None
    assert updater.parse_update(info_json(notes="x" * 500))["notes"] == "x" * 300


def test_is_newer():
    info = updater.parse_update(info_json(build=10))
    assert updater.is_newer(info, 9)
    assert not updater.is_newer(info, 10)
    assert not updater.is_newer(info, 11)
    assert not updater.is_newer(info, 0)      # sviluppo: mai


def test_current_build_in_development():
    assert isinstance(updater.current_build(), int)


def test_fetch_with_fake_urlopen():
    class Resp(io.BytesIO):
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False
    seen = {}

    def urlopen(url, timeout):
        seen["url"], seen["timeout"] = url, timeout
        return Resp(json.dumps(info_json()).encode())
    assert updater.fetch(urlopen)["build"] == 456
    assert seen == {"url": updater.UPDATE_URL, "timeout": 20}


class FakeApp:
    def __init__(self):
        import threading
        self._stop = threading.Event()
        self.update_info = None
        self.notes = []
        self.refreshed = 0

    def notify(self, title, text):
        self.notes.append((title, text))

    def deliver(self, alerts, now):   # rev. 6, D12: l'avviso passa dalle ore di silenzio
        for a in alerts:
            self.notify(a.title, a.text)

    def refresh_tray(self):
        self.refreshed += 1


def test_notifies_once_per_build(tmp_path):
    app = FakeApp()
    fetch = lambda: updater.parse_update(info_json(build=456))   # noqa: E731
    assert updater.check(app, tmp_path, fetch, current=400)["build"] == 456
    assert updater.check(app, tmp_path, fetch, current=400)
    assert app.update_info["build"] == 456 and app.refreshed == 2
    assert app.notes == [("UsageAI: nuova versione",
                          "Build 456 pronta: dal menu dell'icona scegli «Nuova versione disponibile» per scaricarla.")]
    # build ancora più nuova: un'altra notifica
    updater.check(app, tmp_path, lambda: updater.parse_update(info_json(build=457)), current=400)
    assert len(app.notes) == 2
    # già aggiornato o in sviluppo: niente
    other = FakeApp()
    assert updater.check(other, tmp_path / "x", fetch, current=456) is None
    assert updater.check(other, tmp_path / "x", fetch, current=0) is None
    assert other.update_info is None and other.notes == []


def test_loop_survives_errors_and_stops(tmp_path):
    app = FakeApp()
    calls = []

    def fetch():
        calls.append(1)
        if len(calls) == 1:
            raise OSError("rete giù")
        return None
    waits = []
    updater.loop(app, wait=lambda s: waits.append(s) or len(waits) >= 2, folder=tmp_path, fetch_fn=fetch)
    assert len(calls) == 2 and waits == [updater.RETRY_AFTER, updater.CHECK_EVERY]


def test_menu_item_when_update_available(tmp_path, monkeypatch):
    from usageai import app as app_mod
    from usageai import storage
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(storage, "get_credential", lambda pid: None)
    a = app_mod.UsageApp(providers=[], http=object(), tray=None)
    assert a.update_menu_text() is None
    a.update_info = updater.parse_update(info_json(build=456))
    assert a.update_menu_text() == "Nuova versione disponibile (build 456): scarica"
    opened = []
    monkeypatch.setattr(app_mod.webbrowser, "open", opened.append)
    a.open_update()
    assert opened == [EXE]
