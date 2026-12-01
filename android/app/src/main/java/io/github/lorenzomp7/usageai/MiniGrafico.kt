package io.github.lorenzomp7.usageai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/**
 * Mod. 61: mini-grafico (linea sola, nessun asse) di [series] fra [start] e [end] (secondi), in una Bitmap trasparente
 * di [widthPx]×[heightPx]. [strokePx] = spessore della linea (1,5 dp). Le coordinate arrivano da chartXY.
 */
fun sparkBitmap(
    widthPx: Int, heightPx: Int, series: List<Pair<Long, Double>>, start: Long, end: Long, color: Int,
    strokePx: Float = 2f,
): Bitmap {
    val w: Int = widthPx.coerceAtLeast(1)
    val h: Int = heightPx.coerceAtLeast(1)
    val bmp: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    if (series.size < 2) return bmp
    val pad: Float = strokePx
    val path = Path()
    series.forEachIndexed { i, (t, u) ->
        val (x, y) = chartXY(t, u, start, end, w.toFloat(), h.toFloat(), pad)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    Canvas(bmp).drawPath(path, paint)
    return bmp
}
