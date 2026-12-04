"""Impostazioni, stato delle notifiche e credenziali dei servizi.

- impostazioni e stato: JSON in %APPDATA%\\UsageAI
- credenziali: Gestione credenziali di Windows (tramite keyring), mai in chiaro su disco
"""
from __future__ import annotations

import json
import math
import os
import sys
import threading
import time
from dataclasses import asdict
from pathlib import Path

from .core import Settings, WindowState

APP_NAME = "UsageAI"
KEYRING_SERVICE = "UsageAI"
_LEGACY_CLAUDE_USER = "claude.ai sessionKey"   # versione 1, solo Claude
_scrittura = threading.Lock()   # rev. 6: tre thread scrivono config.json


def data_dir() -> Path:
    base = os.environ.get("APPDATA") or str(Path.home() / ".config")
    d = Path(base) / APP_NAME
    d.mkdir(parents=True, exist_ok=True)
    return d


def _read_json(path: Path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return default


def _write_json(path: Path, data) -> None:
    """Scrittura atomica (rev. 6, W2 W5): temporaneo con nome unico, flush e fsync, poi replace ritentato fino a 5
    volte se il file è aperto da un altro programma (antivirus, OneDrive). Un lock per tutte le scritture."""
    text = json.dumps(data, indent=2, ensure_ascii=False)
    with _scrittura:
        tmp = path.with_name(f"{path.name}.{os.getpid()}.{threading.get_ident()}.tmp")
        try:
            with open(tmp, "w", encoding="utf-8") as f:
                f.write(text)
                f.flush()
                os.fsync(f.fileno())
            for tentativo in range(5):
                try:
                    os.replace(tmp, path)
                    return
                except PermissionError:
                    if tentativo == 4:
                        raise
                    time.sleep(0.05)
        except BaseException:
            tmp.unlink(missing_ok=True)
            raise


def _int_list(v):
    return sorted(set(v)) if isinstance(v, list) and all(isinstance(x, int) for x in v) else None


def load_settings() -> Settings:
    raw = _read_json(data_dir() / "config.json", {})
    s = Settings()
    # thresholds_5h / thresholds_week: nomi della versione 1
    short = _int_list(raw.get("thresholds_short", raw.get("thresholds_5h")))
    long = _int_list(raw.get("thresholds_long", raw.get("thresholds_week")))
    if short is not None:
        s.thresholds_short = short
    if long is not None:
        s.thresholds_long = long
    for name in ("notifications_enabled", "short_enabled", "long_enabled", "pace_enabled",
                 "daily_enabled", "auth_alerts_enabled", "record_responses",
                 "forecast_enabled", "reset_alerts_enabled"):
        if isinstance(raw.get(name), bool):
            setattr(s, name, raw[name])
    if raw.get("icon_style") in ("numero", "barrette"):   # mod. 31
        s.icon_style = raw["icon_style"]
    if isinstance(raw.get("cost_enabled"), bool):   # mod. 12
        s.cost_enabled = raw["cost_enabled"]
    eur = raw.get("eur_per_usd")
    if isinstance(eur, (int, float)) and not isinstance(eur, bool) and math.isfinite(eur) and 0.5 <= eur <= 2:
        s.eur_per_usd = float(eur)
    if isinstance(raw.get("interval_adaptive"), bool):   # mod. 32
        s.interval_adaptive = raw["interval_adaptive"]
    if isinstance(raw.get("server_enabled"), bool):   # mod. 33
        s.server_enabled = raw["server_enabled"]
    sp = raw.get("server_port")
    if isinstance(sp, int) and not isinstance(sp, bool) and 1024 <= sp <= 65535:
        s.server_port = sp
    if isinstance(raw.get("hud_enabled"), bool):   # mod. 48
        s.hud_enabled = raw["hud_enabled"]
    for name in ("hud_x", "hud_y"):
        v = raw.get(name)
        if isinstance(v, int) and not isinstance(v, bool) and -100_000 <= v <= 100_000:
            setattr(s, name, v)
    dp = raw.get("disabled_providers")
    if isinstance(dp, list):
        s.disabled_providers = sorted({x for x in dp if isinstance(x, str)})
    from . import conti   # mod. 20 e 60 (D14): account in più, le voci non valide si scartano
    s.accounts = conti.parse_accounts(raw.get("accounts"))
    wd = raw.get("work_days")   # mod. 3
    if isinstance(wd, int) and not isinstance(wd, bool) and 4 <= wd <= 7:
        s.work_days = wd
    bl = raw.get("balance_low")   # mod. 14: numero finito da 0 a 10000 (anche intero), niente booleani
    if isinstance(bl, (int, float)) and not isinstance(bl, bool) and math.isfinite(bl) and 0 <= bl <= 10000:
        s.balance_low = float(bl)
    if isinstance(raw.get("expiry_alerts_enabled"), bool):   # mod. 52
        s.expiry_alerts_enabled = raw["expiry_alerts_enabled"]
    if raw.get("reserve_pct") in (0, 10, 20, 30) and not isinstance(raw.get("reserve_pct"), bool):   # mod. 43
        s.reserve_pct = int(raw["reserve_pct"])
    if isinstance(raw.get("roomy_alerts_enabled"), bool):   # mod. 58
        s.roomy_alerts_enabled = raw["roomy_alerts_enabled"]
    if isinstance(raw.get("weekly_summary_enabled"), bool):   # mod. 44
        s.weekly_summary_enabled = raw["weekly_summary_enabled"]
    for name, lo, hi in (("pace_margin", 1, 50), ("interval_min", 1, 60)):
        v = raw.get(name)
        if isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi:
            setattr(s, name, v)
    # Quota non usata (mod. 5) e ore di silenzio (mod. 38)
    for name, lo, hi in (("unused_long_hours", 1, 48), ("unused_long_pct", 1, 99),
                         ("unused_short_minutes", 5, 240), ("unused_short_pct", 1, 99),
                         ("quiet_start", 0, 23), ("quiet_end", 0, 23)):
        v = raw.get(name)
        if isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi:
            setattr(s, name, v)
    for name in ("unused_alerts_enabled", "quiet_enabled"):
        if isinstance(raw.get(name), bool):
            setattr(s, name, raw[name])
    for name in ("status_enabled", "status_alerts_enabled"):   # mod. 8
        if isinstance(raw.get(name), bool):
            setattr(s, name, raw[name])
    return s


def save_settings(s: Settings) -> None:
    _write_json(data_dir() / "config.json", asdict(s))


def _samples(v) -> list:
    """Campioni salvati (mod. 54): solo coppie [intero, numero finito], al massimo gli ultimi 400."""
    if not isinstance(v, list):
        return []
    out = []
    for x in v:
        if (isinstance(x, list) and len(x) == 2
                and isinstance(x[0], int) and not isinstance(x[0], bool)
                and isinstance(x[1], (int, float)) and not isinstance(x[1], bool) and math.isfinite(x[1])):
            out.append([x[0], float(x[1])])
    return out[-400:]


def load_state() -> tuple[dict[str, WindowState], dict[str, dict]]:
    """Stato delle soglie per finestra e cache per servizio (es. organizzazione di Claude)."""
    raw = _read_json(data_dir() / "state.json", {})
    windows = {}
    for key, v in (raw.get("windows") or {}).items():
        if not isinstance(v, dict):
            continue
        if ":" not in key:          # versione 1: chiavi di Claude senza prefisso
            key = f"claude:{key}"
        def opt_float(x):
            return float(x) if isinstance(x, (int, float)) and not isinstance(x, bool) else None
        pace_notified = bool(v.get("pace_notified", False))
        # Stato salvato prima della previsione: parte da pace_notified, così l'aggiornamento non manda un avviso in più.
        forecast_notified = v["forecast_notified"] if isinstance(v.get("forecast_notified"), bool) else pace_notified
        windows[key] = WindowState(
            resets_at=v.get("resets_at"),
            notified=[int(x) for x in v.get("notified", []) if isinstance(x, int)],
            pace_notified=pace_notified,
            day=v.get("day") if isinstance(v.get("day"), str) else None,
            day_start=opt_float(v.get("day_start")),
            day_notified=bool(v.get("day_notified", False)),
            last_util=opt_float(v.get("last_util")),
            forecast_notified=forecast_notified,
            pace_early=v.get("pace_early") is True,
            samples=_samples(v.get("samples")),   # mod. 54
            reset_alerted=v.get("reset_alerted") if isinstance(v.get("reset_alerted"), str) else None,
            unused_notified=v.get("unused_notified") is True,
            drop_since=v.get("drop_since") if isinstance(v.get("drop_since"), str) else None,
            drop_last=v.get("drop_last") if isinstance(v.get("drop_last"), str) else None,
        )
    caches = raw.get("caches") if isinstance(raw.get("caches"), dict) else {}
    if raw.get("org_id") and "claude" not in caches:
        caches["claude"] = {"org_id": raw["org_id"]}
    return windows, caches


def save_state(windows: dict[str, WindowState], caches: dict[str, dict]) -> None:
    _write_json(data_dir() / "state.json",
                {"windows": {k: asdict(v) for k, v in windows.items()}, "caches": caches})


# Rev. 6 (D7): la Gestione credenziali di Windows tiene al massimo 2560 byte per voce (1280 unità UTF-16). Una
# credenziale più lunga di _PARTE unità UTF-16 (cookie interi di chatgpt.com o gemini.google.com) si divide in parti:
# cred:<id> contiene «usageai-parti:N» e le parti stanno in cred:<id>#1…#N. Le credenziali corte restano come sono
# (anche quelle a voce singola salvate prima, fino a 1280 unità).
_PARTE = 1200   # unità UTF-16 per voce: 2400 byte, sotto il limite di 2560
_TESTA = "usageai-parti:"
_MAX_PARTI = 64


def _unita(c: str) -> int:
    return 2 if ord(c) > 0xFFFF else 1


def dividi_credenziale(v: str) -> list[str]:
    """Le parti di al massimo _PARTE unità UTF-16 (una coppia surrogata non si spezza); ValueError se servono più
    di _MAX_PARTI parti."""
    parti, cur, n = [], [], 0
    for c in v:
        u = _unita(c)
        if n + u > _PARTE:
            parti.append("".join(cur))
            cur, n = [], 0
        cur.append(c)
        n += u
    parti.append("".join(cur))
    if len(parti) > _MAX_PARTI:
        raise ValueError(f"Credenziale troppo lunga: al massimo {_PARTE * _MAX_PARTI} caratteri.")
    return parti


def controlla_credenziale(value: str) -> None:
    """ValueError con un messaggio per l'utente se la credenziale non si può salvare (rev. 6): da chiamare prima di
    cambiare impostazioni e account."""
    dividi_credenziale(value.strip())


def _utente(pid: str, i: int = 0) -> str:
    return f"cred:{pid}" if i == 0 else f"cred:{pid}#{i}"


def _parti_salvate(testa: str | None) -> int:
    """Numero di parti scritto nella testa (0 se la credenziale non è divisa o il numero non va)."""
    if not isinstance(testa, str) or not testa.startswith(_TESTA):
        return 0
    n = testa[len(_TESTA):]
    return int(n) if n.isdigit() and 1 <= int(n) <= _MAX_PARTI else 0


def get_credential(provider_id: str) -> str | None:
    try:
        import keyring
        value = keyring.get_password(KEYRING_SERVICE, _utente(provider_id))
        if value is None and provider_id == "claude":
            value = keyring.get_password(KEYRING_SERVICE, _LEGACY_CLAUDE_USER)
        if isinstance(value, str) and value.startswith(_TESTA):
            n = _parti_salvate(value)
            if not n:
                return None
            parti = [keyring.get_password(KEYRING_SERVICE, _utente(provider_id, i)) for i in range(1, n + 1)]
            if any(not isinstance(x, str) for x in parti):
                return None   # una parte mancante: meglio nessuna credenziale che una a metà
            return "".join(parti)
        return value
    except Exception:
        return None


def _togli(keyring, utente: str) -> bool:
    """Cancella una voce; False se non c'era (o non si è potuta cancellare)."""
    try:
        keyring.delete_password(KEYRING_SERVICE, utente)
        return True
    except Exception:
        return False


def _togli_parti(keyring, pid: str, da: int, almeno: int) -> None:
    """Cancella le parti da `da` in su: sempre fino ad `almeno`, poi finché ce ne sono (anche quelle orfane di un
    salvataggio fallito a metà, senza testa)."""
    for i in range(max(1, da), _MAX_PARTI + 1):
        if not _togli(keyring, _utente(pid, i)) and i > almeno:
            break


def set_credential(provider_id: str, value: str | None) -> None:
    import keyring
    try:
        vecchie = _parti_salvate(keyring.get_password(KEYRING_SERVICE, _utente(provider_id)))
    except Exception:
        vecchie = 0
    if value:
        value = value.strip()
        parti = dividi_credenziale(value)
        if len(parti) == 1:
            keyring.set_password(KEYRING_SERVICE, _utente(provider_id), value)
            n = 0
        else:
            n = len(parti)
            try:
                for i, parte in enumerate(parti, 1):   # prima le parti, poi la testa che le rende valide
                    keyring.set_password(KEYRING_SERVICE, _utente(provider_id, i), parte)
                keyring.set_password(KEYRING_SERVICE, _utente(provider_id), f"{_TESTA}{n}")
            except Exception:
                # Scrittura a metà: niente testa né parti rimaste (la finestra Impostazioni mostra l'errore).
                _togli(keyring, _utente(provider_id))
                _togli_parti(keyring, provider_id, 1, max(n, vecchie))
                raise
        _togli_parti(keyring, provider_id, n + 1, vecchie)   # parti vecchie in più
        return
    for user in (_utente(provider_id),) + ((_LEGACY_CLAUDE_USER,) if provider_id == "claude" else ()):
        _togli(keyring, user)
    _togli_parti(keyring, provider_id, 1, vecchie)


# --- Avvio automatico con Windows (registro HKCU\...\Run) ---

_RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"


def _launch_command() -> str:
    if getattr(sys, "frozen", False):            # .exe creato con PyInstaller
        return f'"{sys.executable}"'
    pythonw = Path(sys.executable).with_name("pythonw.exe")
    exe = pythonw if pythonw.exists() else Path(sys.executable)
    main = Path(__file__).resolve().parent.parent / "main.py"
    return f'"{exe}" "{main}"'


def autostart_enabled() -> bool:
    if sys.platform != "win32":
        return False
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, _RUN_KEY) as k:
            winreg.QueryValueEx(k, APP_NAME)
            return True
    except OSError:
        return False


def set_autostart(enabled: bool) -> None:
    if sys.platform != "win32":
        return
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, _RUN_KEY, 0, winreg.KEY_SET_VALUE) as k:
        if enabled:
            winreg.SetValueEx(k, APP_NAME, 0, winreg.REG_SZ, _launch_command())
        else:
            try:
                winreg.DeleteValue(k, APP_NAME)
            except OSError:
                pass
