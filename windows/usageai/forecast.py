"""Previsione di esaurimento al ritmo attuale (mod. 1) e previsione del servizio (mod. 56).

Proiezione lineare dall'inizio della finestra: ritmo = % usata / tempo passato, quindi
% al reset = utilizzo × durata / tempo passato. «Finisci prima del reset» solo se supera il 100%.
Stessa logica di android/.../Forecast.kt (calcoli in millisecondi, nello stesso ordine).
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import datetime, timedelta

from .core import PROVIDER_NAMES, Alert, Settings, Window

OWN, SERVICE = "own", "service"
# Sotto questa percentuale l'avviso «finisci prima del reset» non scatta.
FORECAST_ALERT_MIN_UTILIZATION = 20.0
# Niente previsione all'inizio della finestra: primo 10% per le lunghe, 15 minuti per le sessioni.
_MIN_SHORT_MS = 15 * 60 * 1000.0
# Sopra questa % prevista al reset la frase non dice più «nessun problema» ma «al limite».
_TIGHT_PCT = 90
# Da quanti secondi di distanza si aggiunge la data (gg/mm), come format_reset.
_DATE_FROM_S = 6 * 24 * 3600
_DAYS = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"]
_MS = timedelta(milliseconds=1)


# ---------- numeri e articoli ----------

def round_pct(v: float) -> int:
    """Intero più vicino, .5 per eccesso (come roundPct in Forecast.kt; round() di Python arrotonda al pari)."""
    return math.floor(v + 0.5)


def _reads_with_vowel(n: int) -> bool:
    """Vero se il numero, letto in italiano, comincia per vocale: uno, otto, undici, ottanta…, ottocento…"""
    if n >= 1000:
        return n // 1000 != 1 and _reads_with_vowel(n // 1000)   # mille: consonante; ottomila: vocale
    if n >= 100:
        return n // 100 == 8                                       # cento, duecento…: consonante; ottocento: vocale
    return n in (1, 8, 11) or 80 <= n <= 89


def pct_articolo(n: int) -> str:
    """Percentuale con l'articolo: «lo 0%», «l'8%», «l'11%», «l'80%», «il 23%». Come pctArticolo in Forecast.kt."""
    if n == 0:
        return "lo 0%"
    return f"l'{n}%" if n > 0 and _reads_with_vowel(n) else f"il {n}%"


def pct_al(n: int) -> str:
    """Percentuale con la preposizione «a»: «allo 0%», «all'80%», «al 23%». Come pctAl in Forecast.kt."""
    if n == 0:
        return "allo 0%"
    return f"all'{n}%" if n > 0 and _reads_with_vowel(n) else f"al {n}%"


@dataclass(frozen=True)
class Forecast:
    at_reset: float | None          # % prevista al reset; None se il servizio dà solo l'ora di esaurimento
    runs_out_at: datetime | None    # non None = finisce prima del reset (esaurita: = now)
    exhausted: bool = False
    source: str = OWN               # "own" = calcolo dell'app, "service" = previsione del servizio


def forecast(w: Window, now: datetime) -> Forecast | None:
    if w.is_info or w.resets_at is None or not w.resets_at > now:
        return None
    util = w.utilization
    if util >= 100:
        return Forecast(util, now, exhausted=True)
    remaining_ms = (w.resets_at - now) / _MS
    # Un'ora di esaurimento del servizio già passata (e utilizzo sotto il 100%) è vecchia: vale il calcolo proprio.
    if w.vendor_runs_out_at is not None and not w.vendor_runs_out_at < now:
        if w.vendor_runs_out_at < w.resets_at:
            return Forecast(None, w.vendor_runs_out_at, source=SERVICE)
        return Forecast(None, None, source=SERVICE)
    if w.vendor_at_reset is not None:
        p = w.vendor_at_reset
        runs = None
        if p > 100 and p > util:
            runs = now + timedelta(milliseconds=round((100.0 - util) * remaining_ms / (p - util)))
        return Forecast(p, runs, source=SERVICE)
    if not w.length:
        return None
    length_ms = w.length / _MS
    if length_ms <= 0:
        return None
    elapsed_ms = length_ms - remaining_ms
    minimum = length_ms / 10.0 if w.is_long else _MIN_SHORT_MS
    if elapsed_ms < minimum:
        return None
    at_reset = util * length_ms / elapsed_ms
    runs = None
    if at_reset > 100 and util > 0:
        runs = now + timedelta(milliseconds=round((100.0 - util) * elapsed_ms / util))
    return Forecast(at_reset, runs)


def _projected_at_reset(w: Window, f: Forecast, now: datetime) -> float | None:
    """% prevista al reset. Se il servizio dà solo l'ora di esaurimento (anche dopo il reset), la % equivalente
    allo stesso ritmo (la formula inversa di quella che ricava l'ora dalla %). None se non si può dire."""
    if f.at_reset is not None:
        return f.at_reset
    out = f.runs_out_at if f.runs_out_at is not None else (w.vendor_runs_out_at if f.source == SERVICE else None)
    if out is None or w.resets_at is None:
        return None
    to_out_ms = (out - now) / _MS
    if to_out_ms <= 0:
        return math.inf
    remaining_ms = (w.resets_at - now) / _MS
    return w.utilization + (100.0 - w.utilization) * remaining_ms / to_out_ms


# ---------- testi ----------

def _day(t: datetime, now: datetime, tz) -> str:
    """«gio», oppure «gio 03/12» se manca una settimana o quasi (6 giorni o più), come format_reset."""
    local = t.astimezone(tz)
    day = _DAYS[local.weekday()]
    if int((t - now).total_seconds()) >= _DATE_FROM_S:
        return f"{day} {local.day:02d}/{local.month:02d}"
    return day


def _hhmm(t: datetime, tz) -> str:
    return f"{t.astimezone(tz):%H:%M}"


def _day_time(t: datetime, now: datetime, tz) -> str:
    return f"{_day(t, now, tz)} {_hhmm(t, tz)}"


def _sentence(w: Window, f: Forecast, now: datetime, tz) -> str:
    """Frase della previsione f (propria o del servizio), senza la frase libera del servizio."""
    reset = _day_time(w.resets_at, now, tz)
    if f.exhausted:
        s = f"Esaurita: torna disponibile al reset di {reset}"
    elif f.runs_out_at is not None:
        s = (f"Al ritmo attuale finisci {_day(f.runs_out_at, now, tz)} verso le {_hhmm(f.runs_out_at, tz)}, "
             f"prima del reset di {reset}")
    elif f.at_reset is not None:
        n = round_pct(f.at_reset)
        tail = "al limite" if n > _TIGHT_PCT else "nessun problema"
        s = f"Al ritmo attuale arrivi al reset di {reset} con circa {pct_articolo(n)}: {tail}"
    else:
        # Il servizio dà solo un'ora dopo il reset: niente %, ma se ci arrivi quasi al 100% è «al limite».
        eq = _projected_at_reset(w, f, now)
        tail = "al limite" if eq is not None and round_pct(eq) > _TIGHT_PCT else "nessun problema"
        s = f"Al ritmo attuale arrivi al reset di {reset}: {tail}"
    if f.source == SERVICE:
        s = f"Previsione di {PROVIDER_NAMES.get(w.provider, w.provider)}: {s[0].lower()}{s[1:]}"
    return s


def forecast_text(w: Window, now: datetime, tz=None) -> str | None:
    """Frase intera per l'app e il menu. tz None = fuso del PC."""
    f = forecast(w, now)
    if (f is None or f.source == OWN) and w.vendor_text:
        return f"Previsione di {PROVIDER_NAMES.get(w.provider, w.provider)}: {w.vendor_text}"
    if f is None:
        return None
    return _sentence(w, f, now, tz)


def forecast_short(w: Window, now: datetime, tz=None) -> str | None:
    """Versione breve (sottotitolo del widget)."""
    f = forecast(w, now)
    if f is None:
        return None
    if f.exhausted:
        return "Esaurita"
    if f.runs_out_at is not None:
        return f"Finisci {_day_time(f.runs_out_at, now, tz)}, prima del reset"
    if f.at_reset is not None:
        return f"Arrivi al reset con circa {pct_articolo(round_pct(f.at_reset))}"
    return "Arrivi al reset"


def forecast_alert(w: Window, now: datetime, tz=None, margin: int | None = None) -> Alert | None:
    """Avviso «finisci prima del reset», o None. Chi lo chiama decide se è già stato dato.

    Scatta solo se la % prevista al reset supera 100 + margin (il margine del ritmo; None = quello
    predefinito) e l'utilizzo è almeno il 20%. Il testo usa sempre la previsione calcolata (propria o
    del servizio), mai la frase libera del servizio.
    """
    if margin is None:
        margin = Settings().pace_margin
    f = forecast(w, now)
    if f is None or f.exhausted or f.runs_out_at is None or w.utilization < FORECAST_ALERT_MIN_UTILIZATION:
        return None
    projected = _projected_at_reset(w, f, now)
    if projected is None or projected <= 100.0 + margin:
        return None
    text = _sentence(w, f, now, tz)
    body = text if text.endswith(".") else text + "."
    return Alert(
        key=w.key + ":forecast",
        title=f"{w.full_label}: finisci prima del reset",
        text=f"{body} Ora sei {pct_al(round_pct(w.utilization))}.",
    )
