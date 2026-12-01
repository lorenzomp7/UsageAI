package io.github.lorenzomp7.usageai

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant

/**
 * «Barra di stato e automazioni»: notifica fissa con barra (mod. 25), percentuali accanto all'orologio (mod. 39)
 * e Tasker e Automate (mod. 28), orologio Wear OS (mod. 30). Tutto spento di default.
 */
class BarraStatoActivity : Activity() {
    private lateinit var store: Store
    private lateinit var liveBox: CheckBox
    private lateinit var liveField: EditText
    private var promoteButton: Button? = null
    private lateinit var wearBox: CheckBox
    private lateinit var pinsBox: CheckBox
    private val pinBoxes = linkedMapOf<String, CheckBox>()
    private lateinit var taskerBox: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        updatePromoteButton()
    }

    // ---------- mattoncini dell'interfaccia (come MultiWidgetConfigActivity) ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sizeSp: Float = 15f, bold: Boolean = false, dim: Float = 1f) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        alpha = dim
    }

    private fun note(s: String) = text(s, 12f, dim = 0.6f).apply { setPadding(0, dp(2), 0, dp(6)) }

    private fun section(title: String) = text(title, 18f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun check(label: String, on: Boolean) = CheckBox(this).apply {
        text = label
        isChecked = on
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("Barra di stato e automazioni", 24f, bold = true))
        if (!Notifier.canNotify(this)) {
            col.addView(text("Notifiche disattivate: abilitale nelle impostazioni di Android.", 14f).apply { setPadding(0, dp(8), 0, 0) })
        } else if (!store.notificationsEnabled) {
            col.addView(text("Le notifiche di UsageAI sono spente nella schermata principale: notifica fissa e percentuali " +
                "compaiono solo quando le riaccendi.", 14f).apply { setPadding(0, dp(8), 0, 0) })
        }

        // Mod. 25: notifica fissa
        col.addView(section("Notifica fissa"))
        liveBox = check("Notifica fissa quando una sessione supera la soglia", BarraPrefs.liveOn(this))
        col.addView(liveBox)
        col.addView(text("Soglia (%)", 14f))
        liveField = EditText(this).apply {
            setText(BarraPrefs.livePct(this@BarraStatoActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        col.addView(liveField)
        col.addView(note("Si aggiorna a ogni controllo senza suonare e sparisce da sola sotto la soglia o al reset. " +
            "Su Android 16 compare in cima e sulla schermata di blocco (aggiornamento in tempo reale)."))
        if (Build.VERSION.SDK_INT >= 36) {
            promoteButton = button("Consenti gli aggiornamenti in tempo reale") { openPromotionSettings() }.also { col.addView(it) }
            updatePromoteButton()
        }

        // Mod. 39: percentuali accanto all'orologio
        col.addView(section("Barra di stato"))
        pinsBox = check("Mostra la % accanto all'orologio", BarraPrefs.pinsOn(this))
        col.addView(pinsBox)
        val pinned: List<String> = BarraPrefs.pins(this)
        val services = SERVICES.filter { store.isEnabled(it.id) && store.hasCredential(it.id) }
        if (services.isEmpty()) {
            col.addView(note("Nessun servizio è configurato e attivo: configurane uno nella schermata principale."))
        }
        for (s in services) {
            val box = check(s.name, s.id in pinned)
            pinBoxes[s.id] = box
            col.addView(box)
        }
        col.addView(note("Una piccola icona per servizio con la % della sua finestra più critica. " +
            "Android decide l'ordine e, se manca spazio, ne mostra meno."))

        // Mod. 28: Tasker e Automate
        col.addView(section("Tasker e Automate"))
        taskerBox = check("Invia i valori a Tasker e Automate a ogni controllo", BarraPrefs.taskerOn(this))
        col.addView(taskerBox)
        col.addView(note("A ogni controllo, per ogni finestra, un broadcast con azione io.github.lorenzomp7.usageai.UPDATE " +
            "mandato solo a Tasker e ad Automate, con gli extra service, service_name, window, window_label, percent, " +
            "resets_at e resets_in_min (nessuna credenziale). In Tasker trovi anche la condizione " +
            "«${getString(R.string.tasker_condition_name)}» fra i plugin di stato."))

        // Mod. 30: orologio Wear OS
        col.addView(section("Orologio Wear OS"))
        wearBox = check("Invia i 3 servizi più critici all'orologio a ogni controllo", OrologioPrefs.on(this))
        col.addView(wearBox)
        col.addView(note("Serve l'app UsageAI anche sull'orologio (file UsageAI-Wear.apk di «Ultima build»), poi aggiungi " +
            "il riquadro «UsageAI» fra i riquadri dell'orologio. Si mandano solo nome del servizio, percentuale e ora " +
            "del reset; nessuna credenziale."))

        col.addView(button("Salva") { save() })
        return ScrollView(this).apply { addView(col) }
    }

    /** Il pulsante del permesso compare solo su Android 16 e solo se gli aggiornamenti in tempo reale sono negati. */
    private fun updatePromoteButton() {
        val b: Button = promoteButton ?: return
        val allowed: Boolean = if (Build.VERSION.SDK_INT >= 36) {
            getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
        } else true
        b.visibility = if (allowed) View.GONE else View.VISIBLE
    }

    private fun openPromotionSettings() {
        var opened = false
        if (Build.VERSION.SDK_INT >= 36) {
            opened = runCatching {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }.isSuccess
        }
        // Ripiego: le impostazioni delle notifiche dell'app.
        if (!opened) runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun save() {
        val pct: Int? = liveField.text.toString().trim().toIntOrNull()
        if (pct == null || pct !in 1..100) {
            Toast.makeText(this, "Soglia: da 1 a 100", Toast.LENGTH_SHORT).show()
            return
        }
        val pins: List<String> = pinBoxes.filterValues { it.isChecked }.keys.toList()
        val pinsOn: Boolean = pinsBox.isChecked
        if (pins.size > 3 || (pinsOn && pins.isEmpty())) {
            Toast.makeText(this, "Scegli da 1 a 3 servizi", Toast.LENGTH_SHORT).show()
            return
        }
        val liveOn: Boolean = liveBox.isChecked
        val taskerOn: Boolean = taskerBox.isChecked
        BarraPrefs.save(this, liveOn, pct, pinsOn, pins, taskerOn)
        Toast.makeText(this, "Impostazioni salvate", Toast.LENGTH_SHORT).show()
        if (!liveOn && !pinsOn && !taskerOn) LiveSurfaces.clearAll(this)
        else LiveSurfaces.afterCheck(this, store.lastWindows, Instant.now())
        OrologioPrefs.setOn(this, wearBox.isChecked)   // mod. 30: acceso → invia subito; spento → cancella all'orologio
        Orologio.afterSave(this, store.lastWindows, Instant.now())
    }
}
