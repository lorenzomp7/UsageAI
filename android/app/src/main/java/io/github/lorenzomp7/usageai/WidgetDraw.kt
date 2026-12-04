package io.github.lorenzomp7.usageai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.time.Instant
import kotlin.math.min

/**
 * Disegno del widget «UsageAI · più servizi» (mod. 62 e 63) su una sola Bitmap.
 * Ogni posto ha il disegno dell'aspetto scelto e accanto o sotto due righe: il servizio e il reset compatto
 * (mod. 63.3); «⚠» davanti ai servizi in [errors]. Il testo non scende sotto [minTextPx] (circa 10 sp, calcolato
 * da MultiWidget): se non ci sta si toglie la riga del reset, poi si accorcia il nome con «…», e se le celle
 * restano troppo piccole si mostrano meno posti (gli ultimi, cioè i meno critici o gli ultimi scelti).
 * La scala dei caratteri si compensa anche con contentDescription in MultiWidget.
 */
fun drawMulti(
    widthPx: Int, heightPx: Int, look: WidgetLook, slots: List<MultiSlot>, now: Instant,
    errors: Set<String> = emptySet(), minTextPx: Float = 0f,
): Bitmap {
    val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    if (slots.isEmpty()) return bmp
    val canvas = Canvas(bmp)
    // Meno posti se le celle diventano più strette di circa 4,5 volte il testo minimo (o troppo basse).
    var shown = slots
    while (shown.size > 1) {
        val (c, r) = multiGrid(shown.size, widthPx, heightPx)
        if (widthPx.toFloat() / c >= minTextPx * 4.5f && heightPx.toFloat() / r >= minTextPx * 3.2f) break
        shown = shown.dropLast(1)
    }
    val (cols, rows) = multiGrid(shown.size, widthPx, heightPx)
    val cellW = widthPx.toFloat() / cols
    val cellH = heightPx.toFloat() / rows
    shown.take(cols * rows).forEachIndexed { i, slot ->
        val left = (i % cols) * cellW
        val top = (i / cols) * cellH
        drawSlot(canvas, RectF(left, top, left + cellW, top + cellH), look, slot, now, slotHasError(slot, errors), minTextPx)
    }
    return bmp
}

private const val DRAW_TRACK = 0x33FFFFFF
private const val DRAW_WHITE = 0xFFFFFFFF.toInt()
private const val DRAW_DIM = 0xB3FFFFFF.toInt()

/** Da questo rapporto larghezza/altezza in su la cella è «bassa e larga» (es. un solo servizio nel 4×1). */
private const val DRAW_WIDE_CELL = 1.6f

/**
 * Un posto. Cella bassa e larga: disegno quadrato a sinistra e le righe a destra, così il testo resta
 * leggibile anche nel 4×1. Altrimenti disegno in alto e le righe sotto (circa il 30% dell'altezza).
 * Se la riga del reset verrebbe sotto [minText] resta solo il servizio, un po' più grande.
 */
private fun drawSlot(
    canvas: Canvas, cell: RectF, look: WidgetLook, slot: MultiSlot, now: Instant, error: Boolean, minText: Float,
) {
    val pad = min(cell.width(), cell.height()) * 0.06f
    val inner = RectF(cell.left + pad, cell.top + pad, cell.right - pad, cell.bottom - pad)
    if (inner.width() <= 2f || inner.height() <= 2f) return
    val (name, sub) = slotCaption(slot, now)
    val service = if (error) "⚠ $name" else name

    if (inner.width() >= inner.height() * DRAW_WIDE_CELL) {
        val art = RectF(inner.left, inner.top, inner.left + inner.height(), inner.bottom)
        drawArt(canvas, art, look, slot, minText)
        val textLeft = art.right + pad
        val textWidth = inner.right - textLeft
        if (textWidth <= 4f) return
        val lineH = min(inner.height() * 0.34f, textWidth * 0.2f)
        val cy = inner.centerY()
        if (lineH * 0.75f >= minText) {
            drawFitted(canvas, service, textLeft, cy - lineH * 0.12f, textWidth,
                textPaint(lineH * 0.85f, DRAW_WHITE, bold = true, align = Paint.Align.LEFT), minText)
            drawFitted(canvas, sub, textLeft, cy + lineH * 0.88f, textWidth,
                textPaint(lineH * 0.75f, DRAW_DIM, bold = false, align = Paint.Align.LEFT), minText)
        } else {
            val one = textPaint(min(inner.height() * 0.4f, lineH * 1.2f), DRAW_WHITE, bold = true, align = Paint.Align.LEFT, min = minText)
            drawFitted(canvas, service, textLeft, cy - (one.descent() + one.ascent()) / 2f, textWidth, one, minText)
        }
        return
    }

    val lineH = min(inner.height() * 0.15f, inner.width() * 0.16f)
    if (lineH * 0.75f >= minText) {
        val art = RectF(inner.left, inner.top, inner.right, inner.bottom - 2f * lineH - pad * 0.5f)
        drawArt(canvas, art, look, slot, minText)
        drawFitted(canvas, service, inner.centerX(), art.bottom + pad * 0.5f + lineH * 0.85f, inner.width(),
            textPaint(lineH * 0.85f, DRAW_WHITE, bold = true), minText)
        drawFitted(canvas, sub, inner.centerX(), art.bottom + pad * 0.5f + lineH * 1.85f, inner.width(),
            textPaint(lineH * 0.75f, DRAW_DIM, bold = false), minText)
    } else {
        // Niente riga del reset: il servizio da solo, almeno [minText].
        val oneH = maxOf(lineH * 1.4f, minText / 0.85f)
        val art = RectF(inner.left, inner.top, inner.right, inner.bottom - oneH - pad * 0.5f)
        drawArt(canvas, art, look, slot, minText)
        drawFitted(canvas, service, inner.centerX(), inner.bottom - oneH * 0.2f, inner.width(),
            textPaint(oneH * 0.85f, DRAW_WHITE, bold = true, min = minText), minText)
    }
}

/** Il disegno dell'aspetto scelto, con la % e il colore del livello (ringColor); senza dati «–» grigio. */
private fun drawArt(canvas: Canvas, art: RectF, look: WidgetLook, slot: MultiSlot, minText: Float) {
    if (art.width() <= 2f || art.height() <= 2f) return
    val w = slot.window
    val util = w?.utilization ?: 0.0
    val pct = if (w != null) pctLabel(util) else "–"
    val color = if (w != null) ringColor(util) else DRAW_TRACK
    when (look) {
        WidgetLook.RING -> drawRing(canvas, art, if (w != null) ringSweep(util) else 0f, color, pct, minText)
        WidgetLook.BAR -> drawBar(canvas, art, util, w != null, color, pct, minText)
        WidgetLook.NUMBER -> drawNumber(canvas, art, if (w != null) color else DRAW_DIM, pct, minText)
        WidgetLook.LIGHT -> drawLight(canvas, art, color, pct, minText)
    }
}

/** Anello come nel 2×2 (RingWidget), con la % al centro. */
private fun drawRing(canvas: Canvas, area: RectF, sweep: Float, color: Int, pct: String, minText: Float) {
    val side = min(area.width(), area.height())
    if (side <= 2f) return
    val stroke = side * 0.11f
    val half = side / 2f - stroke / 2f
    val rect = RectF(area.centerX() - half, area.centerY() - half, area.centerX() + half, area.centerY() + half)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = stroke
    paint.strokeCap = Paint.Cap.ROUND
    paint.color = DRAW_TRACK
    canvas.drawArc(rect, 0f, 360f, false, paint)
    if (sweep > 0f) {
        paint.color = color
        canvas.drawArc(rect, -90f, sweep, false, paint)
    }
    val text = textPaint(side * 0.26f, DRAW_WHITE, bold = true, min = minText)
    drawCentered(canvas, pct, area.centerX(), area.centerY(), (side - 2f * stroke) * 0.78f, text, minText)
}

/** Barra orizzontale con la % grande sopra. */
private fun drawBar(canvas: Canvas, area: RectF, util: Double, hasData: Boolean, color: Int, pct: String, minText: Float) {
    val barH = min(area.height() * 0.2f, area.width() * 0.12f)
    val barW = area.width() * 0.9f
    val barLeft = area.centerX() - barW / 2f
    val barTop = area.bottom - barH - area.height() * 0.1f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.style = Paint.Style.FILL
    paint.color = DRAW_TRACK
    canvas.drawRoundRect(RectF(barLeft, barTop, barLeft + barW, barTop + barH), barH / 2f, barH / 2f, paint)
    val frac = (util / 100.0).coerceIn(0.0, 1.0).toFloat()
    if (hasData && frac > 0f) {
        paint.color = color
        // Almeno larga quanto è alta: così una % piccola resta un puntino tondo e non sparisce.
        val fillW = (barW * frac).coerceAtLeast(barH)
        canvas.drawRoundRect(RectF(barLeft, barTop, barLeft + fillW, barTop + barH), barH / 2f, barH / 2f, paint)
    }
    val textArea = barTop - area.top
    val text = textPaint(textArea * 0.7f, DRAW_WHITE, bold = true, min = minText)
    drawCentered(canvas, pct, area.centerX(), area.top + textArea / 2f, area.width() * 0.9f, text, minText)
}

/** Solo la %, grande e del colore del livello. */
private fun drawNumber(canvas: Canvas, area: RectF, color: Int, pct: String, minText: Float) {
    val text = textPaint(area.height() * 0.7f, color, bold = true, min = minText)
    drawCentered(canvas, pct, area.centerX(), area.centerY(), area.width() * 0.92f, text, minText)
}

/** Semaforo: un cerchio pieno del colore del livello, con la % sotto. */
private fun drawLight(canvas: Canvas, area: RectF, color: Int, pct: String, minText: Float) {
    val textH = area.height() * 0.3f
    val radius = min(area.width(), area.height() - textH) * 0.42f
    if (radius > 1f) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(area.centerX(), area.top + (area.height() - textH) / 2f, radius, paint)
    }
    val text = textPaint(textH * 0.8f, DRAW_WHITE, bold = true, min = minText)
    drawCentered(canvas, pct, area.centerX(), area.bottom - textH / 2f, area.width() * 0.9f, text, minText)
}

private fun textPaint(
    size: Float, color: Int, bold: Boolean, align: Paint.Align = Paint.Align.CENTER, min: Float = 0f,
): Paint {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = color
    p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    p.textAlign = align
    p.textSize = size.coerceAtLeast(min).coerceAtLeast(1f)
    return p
}

/** Percentuale centrata in verticale su [cy]: se è più larga di [maxWidth] si rimpicciolisce, ma non sotto [minText]. */
private fun drawCentered(canvas: Canvas, s: String, cx: Float, cy: Float, maxWidth: Float, paint: Paint, minText: Float) {
    val width = paint.measureText(s)
    if (width > maxWidth && width > 0f) paint.textSize = (paint.textSize * maxWidth / width).coerceAtLeast(minText).coerceAtLeast(1f)
    canvas.drawText(s, cx, cy - (paint.descent() + paint.ascent()) / 2f, paint)
}

/**
 * Testo con la linea di base in [baseline] (x secondo l'allineamento del Paint). Se è più largo di [maxWidth]
 * si rimpicciolisce fino a [minText]; oltre si accorcia con «…».
 */
private fun drawFitted(canvas: Canvas, s: String, x: Float, baseline: Float, maxWidth: Float, paint: Paint, minText: Float) {
    if (s.isEmpty() || maxWidth <= 0f) return
    var text = s
    val width = paint.measureText(s)
    if (width > maxWidth && width > 0f) {
        val fitted = paint.textSize * maxWidth / width
        if (fitted >= minText) {
            paint.textSize = fitted.coerceAtLeast(1f)
        } else {
            paint.textSize = minText.coerceAtLeast(1f)
            val n = paint.breakText(s, true, maxWidth - paint.measureText("…"), null)
            if (n <= 0) return
            text = s.take(n).trimEnd() + "…"
        }
    }
    canvas.drawText(text, x, baseline, paint)
}
