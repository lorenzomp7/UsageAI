package io.github.lorenzomp7.usageai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View

/**
 * Disegno della barra con il segno del ritmo costante (mod. 40), per il widget (Bitmap) e per l'app (View).
 * Le parti e i colori vengono da PaceBar.kt (logica pura, provata dai test).
 */

/** Disegna la barra su [canvas]: fondo, riempimento, parte oltre il segno più scura e segno tratteggiato. */
fun drawPaceBar(canvas: Canvas, width: Float, height: Float, util: Double, marker: Double?, onDark: Boolean) {
    if (width <= 0f || height <= 0f) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    paint.color = if (onDark) 0x33FFFFFF else 0x33808080
    canvas.drawRect(0f, 0f, width, height, paint)

    val parts: BarParts = barParts(util, marker)
    val color: Int = barColor(util)
    val fillEnd: Float = (width * parts.fill / 100.0).toFloat()
    val overEnd: Float = (width * (parts.fill + parts.over) / 100.0).toFloat().coerceAtMost(width)
    if (fillEnd > 0f) {
        paint.color = color
        canvas.drawRect(0f, 0f, fillEnd, height, paint)
    }
    if (overEnd > fillEnd) {
        paint.color = darker(color)
        canvas.drawRect(fillEnd, 0f, overEnd, height, paint)
    }

    val m: Double = marker?.takeIf { it.isFinite() } ?: return
    // Tratto proporzionato all'altezza (circa 1 dp su una barra di 6 dp), mai sotto 1,5 px: non sbiadisce.
    val stroke: Float = (height / 6f).coerceAtLeast(1.5f)
    // Il segno resta tutto dentro la barra anche a 0% e a 100%.
    val x: Float = (width * m.coerceIn(0.0, 100.0) / 100.0).toFloat().coerceIn(stroke / 2f, width - stroke / 2f)
    val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        this.color = if (onDark) 0xFFFFFFFF.toInt() else 0xDD000000.toInt()
        pathEffect = DashPathEffect(floatArrayOf(height / 4f, height / 6f), 0f)
    }
    canvas.drawLine(x, 0f, x, height, dash)
}

/** La barra come Bitmap, per i RemoteViews del widget (alla dimensione vera della barra sullo schermo). */
fun paceBarBitmap(widthPx: Int, heightPx: Int, util: Double, marker: Double?, onDark: Boolean = true): Bitmap {
    val bmp: Bitmap = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    drawPaceBar(Canvas(bmp), bmp.width.toFloat(), bmp.height.toFloat(), util, marker, onDark)
    return bmp
}

/** La barra nell'app: alta 8 dp, chiara o scura secondo il tema del telefono. */
class PaceBarView(context: Context) : View(context) {
    private var util: Double = 0.0
    private var marker: Double? = null

    fun set(util: Double, marker: Double?) {
        this.util = util
        this.marker = marker
        contentDescription = BarParts.describe(util, marker)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h: Int = (8 * resources.displayMetrics.density).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(View.getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), View.resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val night: Int = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        val onDark: Boolean = night == android.content.res.Configuration.UI_MODE_NIGHT_YES
        // La barra sta dentro il padding (sopra e sotto c'è spazio vuoto).
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        drawPaceBar(canvas, (width - paddingLeft - paddingRight).toFloat(), (height - paddingTop - paddingBottom).toFloat(),
            util, marker, onDark)
        canvas.restore()
    }
}
