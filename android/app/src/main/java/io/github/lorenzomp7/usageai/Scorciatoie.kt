package io.github.lorenzomp7.usageai

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.time.Instant

/**
 * Scorciatoie della pressione lunga sull'icona (mod. 27): una fissa «Aggiorna ora» (res/xml/shortcuts.xml) e fino a
 * 3 dinamiche, una per i servizi più critici, che aprono la pagina del consumo. Etichette senza percentuali e
 * nessuna credenziale; si riscrivono solo quando cambia l'elenco e mai con il limite di frequenza attivo (D15).
 */
object Scorciatoie {
    const val ACTION_REFRESH = "io.github.lorenzomp7.usageai.SHORTCUT_REFRESH"
    const val ACTION_PAGE = "io.github.lorenzomp7.usageai.SHORTCUT_PAGE"
    const val EXTRA_PROVIDER = "io.github.lorenzomp7.usageai.EXTRA_SHORTCUT_PROVIDER"
    private const val KEY_LAST = "shortcuts_last"

    /** Ultimo elenco scritto (in memoria; dopo un riavvio dell'app vale la copia nelle preferenze). */
    @Volatile
    private var last: String? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Dopo ogni controllo (LiveSurfaces.afterCheck): scorciatoie dinamiche verso i 3 servizi più critici. */
    fun aggiorna(context: Context, windows: List<UsageWindow>, now: Instant) {
        val providers: List<String> = shortcutProviders(windows, now).filter { p -> SERVICES.any { it.id == p } }
        val joined: String = providers.joinToString(",")
        val previous: String = last ?: prefs(context).getString(KEY_LAST, null) ?: ""
        if (joined == previous) {
            last = joined
            return
        }
        val sm: ShortcutManager = context.getSystemService(ShortcutManager::class.java) ?: return
        // In background Android limita le scritture: se il limite è attivo riprovo al controllo dopo.
        if (sm.isRateLimitingActive) return
        val icon: Icon = Icon.createWithResource(context, R.mipmap.ic_launcher)
        val list: List<ShortcutInfo> = providers.mapIndexed { i, p ->
            val name: String = PROVIDER_NAMES[p] ?: p
            ShortcutInfo.Builder(context, "pagina_$p")
                .setShortLabel(name)
                .setLongLabel("Pagina consumo di $name")
                .setIcon(icon)
                .setRank(i)
                .setIntent(
                    Intent(ACTION_PAGE)
                        .setClass(context, ScorciatoiaActivity::class.java)
                        .putExtra(EXTRA_PROVIDER, p)
                )
                .build()
        }
        if (sm.setDynamicShortcuts(list)) {
            last = joined
            prefs(context).edit().putString(KEY_LAST, joined).apply()
        }
    }
}

/**
 * Passaggio invisibile per le scorciatoie (mod. 27): «Aggiorna ora» avvia un controllo, «Pagina consumo» apre la
 * pagina del servizio nel browser; poi si chiude. Non è esportata: le scorciatoie le avvia il launcher con l'identità
 * di UsageAI. Accetta solo le due azioni e solo servizi conosciuti; tutto il resto apre l'app.
 */
class ScorciatoiaActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            Scorciatoie.ACTION_REFRESH -> {
                UsageWorker.runNow(applicationContext)
                Toast.makeText(this, "Controllo avviato", Toast.LENGTH_SHORT).show()
            }
            Scorciatoie.ACTION_PAGE -> openPage(intent?.getStringExtra(Scorciatoie.EXTRA_PROVIDER))
            else -> openApp()
        }
        finish()
    }

    private fun openPage(provider: String?) {
        val service: Service = SERVICES.firstOrNull { it.id == provider } ?: return openApp()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(service.usagePage)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Nessuna app per aprire la pagina di ${service.name}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
