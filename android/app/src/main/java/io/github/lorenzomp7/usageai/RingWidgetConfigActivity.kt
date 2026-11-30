package io.github.lorenzomp7.usageai

import android.app.Activity
import android.appwidget.AppWidgetManager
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
import kotlin.math.roundToInt

/**
 * Scelta del servizio e della finestra per un widget ad anello (mod. 23).
 * Si apre quando il widget viene aggiunto (APPWIDGET_CONFIGURE) e con pressione lunga → Modifica.
 */
class RingWidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var store: Store
    private lateinit var windowGroup: RadioGroup
    /** id del RadioButton → id del servizio / chiave della finestra ("" = la più critica). */
    private val serviceIds = mutableMapOf<Int, String>()
    private val windowKeys = mutableMapOf<Int, String>()
    private var chosenService: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se l'utente esce senza confermare, il widget non viene aggiunto.
        setResult(RESULT_CANCELED)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        store = Store(this)
        setContentView(buildUi())
    }

    // ---------- mattoncini dell'interfaccia (come MainActivity) ----------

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

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("Widget ad anello", 24f, bold = true))

        val services = SERVICES.filter { store.credential(it.id) != null }
        if (services.isEmpty()) {
            col.addView(text("Configura prima un servizio in UsageAI.", 15f).apply { setPadding(0, dp(16), 0, dp(8)) })
            col.addView(button("Apri UsageAI") {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            })
            col.addView(button("Annulla") { finish() })
            return ScrollView(this).apply { addView(col) }
        }

        val savedService = RingConfig.provider(this, widgetId)
        val savedWindow = RingConfig.window(this, widgetId)
        val initial = services.firstOrNull { it.id == savedService } ?: services.first()

        col.addView(section("Scegli il servizio"))
        val serviceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for (s in services) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = s.name
            }
            serviceIds[rb.id] = s.id
            serviceGroup.addView(rb)
            if (s.id == initial.id) rb.isChecked = true
        }
        col.addView(serviceGroup)

        col.addView(section("Quale finestra"))
        windowGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        col.addView(windowGroup)
        chosenService = initial.id
        fillWindows(initial.id, if (initial.id == savedService) savedWindow else "")

        serviceGroup.setOnCheckedChangeListener { _, checkedId ->
            val sid = serviceIds[checkedId] ?: return@setOnCheckedChangeListener
            chosenService = sid
            fillWindows(sid, "")
        }

        val confirmLabel = if (savedService != null) "Salva" else "Aggiungi"
        col.addView(button(confirmLabel) { confirm() }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(16)
            layoutParams = lp
        })
        col.addView(text("Un tocco sul widget aggiorna i valori. Per cambiarlo: pressione lunga → Modifica.", 12f, dim = 0.6f)
            .apply { setPadding(0, dp(12), 0, 0) })
        return ScrollView(this).apply { addView(col) }
    }

    /** Prima «la più critica», poi le finestre con percentuale di quel servizio viste all'ultimo controllo. */
    private fun fillWindows(provider: String, selectedKey: String) {
        windowGroup.removeAllViews()
        windowKeys.clear()
        val options = mutableListOf("" to "La più critica (consigliato)")
        store.lastWindows.filter { it.provider == provider && !it.isInfo }.forEach { w ->
            options += w.key to "${w.label} (${w.utilization.roundToInt()}%)"
        }
        val selected = if (options.any { it.first == selectedKey }) selectedKey else ""
        for ((key, label) in options) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
            }
            windowKeys[rb.id] = key
            windowGroup.addView(rb)
            if (key == selected) rb.isChecked = true
        }
        if (options.size == 1) {
            windowGroup.addView(text("Le altre finestre compaiono dopo il primo controllo di questo servizio.", 12f, dim = 0.6f))
        }
    }

    private fun confirm() {
        val provider = chosenService ?: return
        val windowKey = windowKeys[windowGroup.checkedRadioButtonId] ?: ""
        RingConfig.save(this, widgetId, provider, windowKey)
        RingWidget.render(this, AppWidgetManager.getInstance(this), widgetId)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }
}
