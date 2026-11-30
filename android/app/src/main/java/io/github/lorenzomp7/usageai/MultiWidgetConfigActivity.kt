package io.github.lorenzomp7.usageai

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/**
 * Configurazione di un widget «più servizi» (mod. 63): quanti dei servizi più critici mostrare.
 * Si apre quando il widget viene aggiunto (APPWIDGET_CONFIGURE) e con pressione lunga → Modifica.
 */
class MultiWidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var store: Store
    private var look = WidgetLook.RING
    private var count = 1
    private lateinit var countGroup: RadioGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se l'utente esce senza confermare, il widget non viene aggiunto.
        setResult(RESULT_CANCELED)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // L'attività è esportata: accetto solo id che appartengono a un widget «più servizi» di questa app.
        val info = if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) null
        else AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)
        if (info == null || info.provider != ComponentName(this, MultiWidget::class.java)) {
            finish()
            return
        }
        store = Store(this)
        setContentView(buildUi(savedInstanceState))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LOOK, look.id)
        outState.putInt(STATE_COUNT, count)
    }

    // ---------- mattoncini dell'interfaccia (come RingWidgetConfigActivity) ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sizeSp: Float = 15f, bold: Boolean = false, dim: Float = 1f) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        alpha = dim
    }

    private fun section(title: String) = text(title, 18f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun radio(label: String) = RadioButton(this).apply {
        id = View.generateViewId()
        text = label
        // Lo stato della scelta lo conservo io in onSaveInstanceState (gli id cambiano a ogni creazione).
        isSaveEnabled = false
    }

    private fun buildUi(saved: Bundle?): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("Widget con più servizi", 24f, bold = true))

        val savedSpec = MultiConfig.spec(this, widgetId)
        val services = SERVICES.filter { store.isEnabled(it.id) && store.hasCredential(it.id) }
        if (services.isEmpty()) {
            val explanation = if (savedSpec == null) {
                "Nessun servizio è configurato e attivo in UsageAI, quindi il widget non viene aggiunto. " +
                    "Configura o accendi un servizio in UsageAI, poi aggiungi di nuovo il widget."
            } else {
                "Nessun servizio è configurato e attivo in UsageAI: il widget resta com'è. " +
                    "Configura o accendi un servizio in UsageAI, poi torna qui con pressione lunga sul widget → Modifica."
            }
            col.addView(text(explanation, 15f).apply { setPadding(0, dp(16), 0, dp(8)) })
            col.addView(button("Apri UsageAI") {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            })
            col.addView(button("Annulla") { finish() })
            return ScrollView(this).apply { addView(col) }
        }

        // Scelta iniziale: quella in corso prima di una rotazione, poi quella salvata, poi i default.
        val start = savedSpec ?: MultiSpec()
        if (saved != null) {
            look = WidgetLook.of(saved.getString(STATE_LOOK))
            count = saved.getInt(STATE_COUNT, 1)
        } else {
            look = start.look
            count = start.count
        }

        // ---- Cosa mostrare ----
        col.addView(section("I più critici, scelti da UsageAI"))
        // Quanti dei più critici (mod. 63): 1 come il 2×2, 3 o 4 per le varianti 4×1 e 4×2.
        countGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val countIds = mutableMapOf<Int, Int>()
        for ((n, label) in listOf(1 to "1 servizio", 3 to "3 servizi", 4 to "4 servizi")) {
            val rb = radio(label)
            countIds[rb.id] = n
            countGroup.addView(rb)
            if (n == count) rb.isChecked = true
        }
        countGroup.setOnCheckedChangeListener { _, checkedId -> countIds[checkedId]?.let { count = it } }
        col.addView(countGroup)

        col.addView(text("Con 1 servizio il widget è come il 2×2 «il più critico»; con 3 o 4 gli anelli stanno in fila " +
            "(4×1) o in due righe se lo allarghi in altezza (4×2).", 12f, dim = 0.6f).apply { setPadding(0, dp(4), 0, 0) })

        val confirmLabel = if (savedSpec != null) "Salva" else "Aggiungi"
        col.addView(button(confirmLabel) { confirm() }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(16)
            layoutParams = lp
        })
        col.addView(text("Un tocco sul widget aggiorna i valori. Per cambiarlo: pressione lunga → Modifica.", 12f, dim = 0.6f)
            .apply { setPadding(0, dp(12), 0, 0) })
        return ScrollView(this).apply { addView(col) }
    }

    private fun confirm() {
        val spec = MultiSpec(look = look, auto = true, count = count)
        MultiConfig.save(this, widgetId, spec)
        MultiWidget.render(this, AppWidgetManager.getInstance(this), widgetId)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    private companion object {
        const val STATE_LOOK = "multi_look"
        const val STATE_COUNT = "multi_count"
    }
}
