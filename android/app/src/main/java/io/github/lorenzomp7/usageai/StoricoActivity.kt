package io.github.lorenzomp7.usageai

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId

/**
 * Schermata «Storico» di un servizio (mod. 21): una finestra alla volta, con la linea della % misurata nel
 * periodo attuale, la diagonale tratteggiata del ritmo costante e la linea di «adesso».
 * Si apre dal pulsante «Storico» di ogni servizio nella schermata principale.
 */
class StoricoActivity : Activity() {
    companion object {
        const val EXTRA_PROVIDER = "provider"
        private const val STATE_INDEX = "indice"
    }

    private var windows: List<UsageWindow> = emptyList()
    private var punti: List<Punto>? = null   // null finché il file non è stato letto
    private var index = 0
    private var provider = ""
    private lateinit var header: TextView
    private lateinit var empty: TextView
    private lateinit var chart: StoricoChartView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        provider = intent?.getStringExtra(EXTRA_PROVIDER) ?: run { finish(); return }
        val store = Store(this)
        val now = Instant.now()
        // Come la schermata principale: finestre con i giorni di uso (la diagonale li rispetta).
        windows = enrichWindows(store.lastWindows.filter { it.provider == provider && !it.isInfo },
            store.state, store.settings.workDays, now)
        index = (savedInstanceState?.getInt(STATE_INDEX) ?: 0).coerceIn(0, maxOf(0, windows.size - 1))
        setContentView(buildUi())
        // Il file può arrivare a circa 1 MB: si legge fuori dal thread dell'interfaccia.
        val app = applicationContext
        Thread {
            val all = Storico.punti(app)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    punti = all
                    show()
                }
            }
        }.start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_INDEX, index)
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val name = PROVIDER_NAMES[provider] ?: provider
        col.addView(text("Storico di $name", 20f, bold = true))
        header = text("", 14f, dim = 0.8f).apply { setPadding(0, dp(8), 0, dp(4)) }
        empty = text("", 14f, dim = 0.8f).apply { setPadding(0, dp(8), 0, 0) }
        chart = StoricoChartView(this).apply { ink = header.currentTextColor }
        if (windows.isEmpty()) {
            col.addView(text("Ancora nessuna finestra per questo servizio: fai prima un controllo.", 14f, dim = 0.8f)
                .apply { setPadding(0, dp(12), 0, 0) })
            return ScrollView(this).apply { addView(col) }
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@StoricoActivity, android.R.layout.simple_spinner_item, windows.map { it.label })
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(index)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    index = position
                    show()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        col.addView(spinner)
        col.addView(header)
        col.addView(chart)
        col.addView(text("Linea: consumo misurato · Tratteggio: ritmo costante", 13f, dim = 0.7f)
            .apply { setPadding(0, dp(6), 0, 0) })
        col.addView(empty)
        header.text = "Lettura dello storico…"
        return ScrollView(this).apply { addView(col) }
    }

    private fun show() {
        val all = punti ?: return
        val w = windows.getOrNull(index) ?: return
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val mine = periodoPunti(all, w, now)
        val reset = w.resetsAt
        val len = w.length
        val periodo = reset != null && len != null && !len.isZero && !len.isNegative
        val start: Long = if (periodo) reset!!.minus(len!!).epochSecond else now.epochSecond - STORICO_DAYS * 86_400L
        val end: Long = if (periodo) reset!!.epochSecond else now.epochSecond
        val misure = if (mine.size == 1) "1 misura" else "${mine.size} misure"
        header.text = if (periodo) "Dal ${quando(start, zone)} al ${quando(end, zone)} · $misure"
        else "Ultimi $STORICO_DAYS giorni · $misure"
        empty.text = if (mine.isEmpty()) "Nessuna misura in questo periodo: i punti si aggiungono a ogni controllo." else ""
        empty.visibility = if (mine.isEmpty()) View.VISIBLE else View.GONE
        chart.set(mine, idealCurve(w, now, zone = zone), start, end, now.epochSecond, giorno(start, zone), giorno(end, zone))
        val parts = mutableListOf(misure)
        mine.lastOrNull()?.let { parts += "ultima ${roundPct(it.u)}%" }
        expectedUtilization(w, now, zone)?.let { parts += "ritmo costante ${roundPct(it)}%" }
        chart.contentDescription = "Storico di ${PROVIDER_NAMES[provider] ?: provider} · ${w.label}: ${parts.joinToString(", ")}"
    }

    /** «lun 16/11 09:00». */
    private fun quando(epochS: Long, zone: ZoneId): String {
        val t = Instant.ofEpochSecond(epochS).atZone(zone)
        return "%s %02d/%02d %02d:%02d".format(DAYS_IT[t.dayOfWeek.value - 1], t.dayOfMonth, t.monthValue, t.hour, t.minute)
    }

    /** «lun 16/11», per le date sotto il grafico. */
    private fun giorno(epochS: Long, zone: ZoneId): String {
        val t = Instant.ofEpochSecond(epochS).atZone(zone)
        return "%s %02d/%02d".format(DAYS_IT[t.dayOfWeek.value - 1], t.dayOfMonth, t.monthValue)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sizeSp: Float = 15f, bold: Boolean = false, dim: Float = 1f) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        alpha = dim
    }
}

/**
 * Grafico dello storico (Canvas, senza librerie): griglia a 0, 25, 50, 75 e 100%, linea della % con un punto
 * per misura, diagonale tratteggiata del ritmo costante, linea di «adesso», date di inizio e fine in basso.
 * Coordinate e Path si calcolano in set() e onSizeChanged(): onDraw disegna soltanto, senza allocare.
 */
class StoricoChartView(context: Context) : View(context) {
    /** Colore del testo del tema (chiaro o scuro): lo imposta l'attività. */
    var ink: Int = Color.GRAY

    private companion object {
        val GRIGLIA = doubleArrayOf(0.0, 25.0, 50.0, 75.0, 100.0)
        val GRIGLIA_TESTI = arrayOf("0%", "25%", "50%", "75%", "100%")
    }

    private var punti: List<Punto> = emptyList()
    private var ideale: List<Pair<Long, Double>> = emptyList()
    private var start = 0L
    private var end = 0L
    private var now = 0L
    private var startText = ""
    private var endText = ""

    private val density = resources.displayMetrics.density
    private val pad = 30 * density
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * density; strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }

    // Precalcolati da ricalcola().
    private val gridY = FloatArray(GRIGLIA.size)
    private val pathIdeale = Path()
    private val pathPunti = Path()
    private var conIdeale = false
    private var dots = FloatArray(0)   // x, y di ogni misura
    private var nowX = Float.NaN       // NaN: «adesso» fuori dal periodo
    private var coloreLinea = 0
    private var raggio = 0f
    private var baseTesti = 0f
    private var endTextX = 0f

    fun set(punti: List<Punto>, ideale: List<Pair<Long, Double>>, start: Long, end: Long, now: Long,
            startText: String, endText: String) {
        this.punti = punti
        this.ideale = ideale
        this.start = start
        this.end = end
        this.now = now
        this.startText = startText
        this.endText = endText
        ricalcola()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, maxOf((w * 0.6f).toInt(), (180 * density).toInt()))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ricalcola()
    }

    /** Coordinate, Path e testi per la misura attuale della vista; senza misura non si disegna nulla. */
    private fun ricalcola() {
        val w = width.toFloat()
        val h = height.toFloat()
        pathIdeale.reset()
        pathPunti.reset()
        conIdeale = false
        nowX = Float.NaN
        if (w <= 0f || h <= 0f) {
            dots = FloatArray(0)
            return
        }
        for (i in GRIGLIA.indices) gridY[i] = chartXY(start, GRIGLIA[i], start, end, w, h, pad).second
        // Linea di «adesso», solo se cade nel periodo mostrato.
        if (now in start..end && end > start) nowX = chartXY(now, 0.0, start, end, w, h, pad).first
        if (ideale.size >= 2) {
            ideale.forEachIndexed { i, (t, u) ->
                val (x, y) = chartXY(t, u, start, end, w, h, pad)
                if (i == 0) pathIdeale.moveTo(x, y) else pathIdeale.lineTo(x, y)
            }
            conIdeale = true
        }
        val d = FloatArray(punti.size * 2)
        punti.forEachIndexed { i, pt ->
            val (x, y) = chartXY(pt.t, pt.u, start, end, w, h, pad)
            d[2 * i] = x
            d[2 * i + 1] = y
            if (i == 0) pathPunti.moveTo(x, y) else pathPunti.lineTo(x, y)
        }
        dots = d
        coloreLinea = if (punti.isNotEmpty()) barColor(punti.last().u) else 0
        raggio = if (punti.size > 200) 1.5f * density else 2.5f * density
        baseTesti = h - pad + label.textSize + 4 * density
        endTextX = w - pad - label.measureText(endText)
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        grid.color = withAlpha(ink, 50)
        label.color = withAlpha(ink, 170)
        dash.color = withAlpha(ink, 170)
        nowPaint.color = withAlpha(ink, 110)
        for (i in GRIGLIA.indices) {
            canvas.drawLine(pad, gridY[i], w - pad, gridY[i], grid)
            canvas.drawText(GRIGLIA_TESTI[i], 2 * density, gridY[i] + label.textSize / 3, label)
        }
        if (!nowX.isNaN()) canvas.drawLine(nowX, pad, nowX, h - pad, nowPaint)
        if (conIdeale) canvas.drawPath(pathIdeale, dash)
        if (dots.isNotEmpty()) {
            line.color = coloreLinea
            dot.color = coloreLinea
            if (dots.size >= 4) canvas.drawPath(pathPunti, line)
            var i = 0
            while (i < dots.size) {
                canvas.drawCircle(dots[i], dots[i + 1], raggio, dot)
                i += 2
            }
        }
        canvas.drawText(startText, pad, baseTesti, label)
        canvas.drawText(endText, endTextX, baseTesti, label)
    }
}
