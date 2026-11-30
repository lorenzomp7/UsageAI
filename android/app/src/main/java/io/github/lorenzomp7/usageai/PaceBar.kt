package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId

/**
 * Segno del ritmo costante sulle barre (mod. 40): dove saresti usando il limite in modo uniforme.
 * La parte della barra oltre il segno ha un colore più scuro. Logica pura; il disegno è in PaceBarDraw.kt.
 */

/** Posizione del segno (0-100) = expectedUtilization; null per le righe informative o senza durata o reset. */
fun paceMarker(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Double? {
    if (w.isInfo) return null
    return expectedUtilization(w, now, zone)
}

/** Parti della barra (0-100): [fill] fino al segno (o fino all'utilizzo, se è prima), [over] dopo il segno. */
data class BarParts(val fill: Double, val over: Double) {
    companion object {
        /**
         * Testo per l'accessibilità della barra, senza ripetere la % già letta accanto:
         * «ritmo costante 29%, in deficit di 21%», «…, in riserva di 5%», «…, in linea». Null senza segno.
         */
        fun describe(util: Double, marker: Double?): String? {
            val m: Double = marker?.takeIf { it.isFinite() } ?: return null
            val diff: Double = util - m
            val pace: String = when {
                diff > 2 -> "in deficit di ${roundPct(diff)}%"
                diff < -2 -> "in riserva di ${roundPct(-diff)}%"
                else -> "in linea"
            }
            return "ritmo costante ${roundPct(m)}%, $pace"
        }
    }
}

fun barParts(util: Double, marker: Double?): BarParts {
    val u: Double = if (util.isFinite()) util.coerceIn(0.0, 100.0) else 0.0
    val m: Double? = marker?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
    val fill: Double = minOf(u, m ?: u)
    val over: Double = if (m == null) 0.0 else maxOf(0.0, u - m)
    return BarParts(fill, over)
}

/** Colore della barra, come color_for in windows/usageai/icon.py: verde, arancione dal 60%, rosso dall'85%. */
fun barColor(util: Double): Int = when {
    util < 60.0 -> 0xFF2EA043.toInt()
    util < 85.0 -> 0xFFE68C14.toInt()
    else -> 0xFFD2322D.toInt()
}

/** Lo stesso colore più scuro (RGB × 0,65), alfa invariato. */
fun darker(color: Int): Int {
    val a: Int = (color ushr 24) and 0xFF
    val r: Int = (((color shr 16) and 0xFF) * 0.65).toInt()
    val g: Int = (((color shr 8) and 0xFF) * 0.65).toInt()
    val b: Int = ((color and 0xFF) * 0.65).toInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
