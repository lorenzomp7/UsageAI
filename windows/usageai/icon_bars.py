"""Icona a due barrette (mod. 31): sessione sopra, periodo lungo (settimana o mese) sotto.

Come le «Progress bars stacked» di CodexBar: due barre orizzontali una sopra l'altra; una barra
senza dati resta al suo posto con la stessa altezza (si vede solo il binario grigio).
Nessun font, quindi nessuna dipendenza da segoeuib.ttf.
"""
from __future__ import annotations

from PIL import Image, ImageDraw

from .icon import GREEN, GREY, ORANGE, RED

# Binario: grigio semitrasparente, visibile sia con la barra delle applicazioni chiara sia scura.
TRACK = (120, 120, 120, 110)

# Geometria per il lato 64 (le altre dimensioni sono in proporzione).
_MARGIN = 4
_TOP = (6, 28)       # y iniziale (compresa) e finale (esclusa) della barra in alto
_BOTTOM = (36, 58)   # y della barra in basso
_RADIUS = 4


def bar_color(v: float | None) -> tuple:
    """Scala propria delle barrette (non quella del cerchio): verde < 50, arancione da 50, rosso da 80."""
    if v is None:
        return GREY
    if v >= 80:
        return RED
    if v >= 50:
        return ORANGE
    return GREEN


def bar_values(windows) -> tuple[float | None, float | None]:
    """(% più alta fra le sessioni, % più alta fra i periodi lunghi). Le righe informative non contano."""
    session = [w.utilization for w in windows if not w.is_info and not w.is_long]
    week = [w.utilization for w in windows if not w.is_info and w.is_long]
    return (max(session) if session else None), (max(week) if week else None)


def _bar(d: ImageDraw.ImageDraw, value: float | None, y: tuple[int, int], size: int) -> None:
    k = size / 64
    x0 = round(_MARGIN * k)
    inner = size - 2 * x0                  # 56 px con il lato 64
    y0, y1 = round(y[0] * k), round(y[1] * k) - 1
    radius = max(1, round(_RADIUS * k))
    d.rounded_rectangle((x0, y0, x0 + inner - 1, y1), radius=radius, fill=TRACK)
    if value is None:
        return
    width = round(inner * max(0.0, min(float(value), 100.0)) / 100)
    if width <= 0:
        return
    d.rounded_rectangle((x0, y0, x0 + width - 1, y1), radius=min(radius, max(0, (width - 1) // 2)),
                        fill=bar_color(value))


def render_bars(session: float | None, week: float | None, size: int = 64) -> Image.Image:
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    _bar(d, session, _TOP, size)
    _bar(d, week, _BOTTOM, size)
    return img
