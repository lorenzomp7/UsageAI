package io.github.lorenzomp7.usageai

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * Passaggio invisibile per il tocco su una riga del widget «UsageAI · elenco» (mod. 24): apre la pagina
 * di consumo del servizio nel browser e si chiude. Esiste perché il template mutabile dell'elenco deve
 * puntare a un'attività esplicita; non è esportata.
 */
class UsagePageActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val provider = intent?.getStringExtra(EXTRA_PROVIDER)
        val service = SERVICES.firstOrNull { it.id == provider }
        if (service == null) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(service.usagePage)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "Nessuna app per aprire la pagina di ${service.name}", Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_PROVIDER = "io.github.lorenzomp7.usageai.EXTRA_PROVIDER"
    }
}
