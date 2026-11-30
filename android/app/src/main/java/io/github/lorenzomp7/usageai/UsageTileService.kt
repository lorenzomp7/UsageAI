package io.github.lorenzomp7.usageai

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.time.Instant

/**
 * Riquadro nelle Impostazioni rapide (mod. 22): mostra la % della finestra più critica,
 * un tocco aggiorna, la pressione lunga apre l'app (filtro QS_TILE_PREFERENCES su MainActivity).
 * È acceso quando una finestra supera la sua soglia. Si aggiorna solo con il pannello aperto.
 */
class UsageTileService : TileService() {
    // Le SharedPreferences tengono il listener con un riferimento debole: va tenuto in un campo.
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(): SharedPreferences =
        applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        stopPrefsListener()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // null = preferenze svuotate; le altre sono le chiavi dei dati e delle soglie scritte da Store.
            if (key == null || key in WATCHED_KEYS) refreshTile()
        }
        prefsListener = listener
        prefs().registerOnSharedPreferenceChangeListener(listener)
        refreshTile()
    }

    override fun onStopListening() {
        stopPrefsListener()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        UsageWorker.runNow(applicationContext)
        val tile = qsTile ?: return
        tile.subtitle = if (hasNetwork(applicationContext)) RingTexts.UPDATING else RingTexts.WAITING_NETWORK
        tile.updateTile()
    }

    private fun stopPrefsListener() {
        val old = prefsListener ?: return
        prefs().unregisterOnSharedPreferenceChangeListener(old)
        prefsListener = null
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val store = Store(applicationContext)
        val windows = store.lastWindows
        val over = overThreshold(windows, store.settings)
        tile.label = getString(R.string.tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_usage)
        tile.subtitle = tileSubtitle(windows, store.errors, Instant.now())
        tile.state = if (over) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 30) {
            tile.stateDescription = if (over) "Sopra la soglia" else "Sotto la soglia"
        }
        tile.updateTile()
    }

    private companion object {
        val WATCHED_KEYS = setOf("last_check", "last_windows", "errors", "t_short", "t_long", "short_on", "long_on")
    }
}

/**
 * Vero se c'è una rete con Internet verificato (INTERNET e VALIDATED), come il vincolo CONNECTED
 * di WorkManager che fa partire il controllo. Se non si può sapere, si suppone di sì.
 */
fun hasNetwork(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
    val network = cm.activeNetwork ?: return@runCatching false
    val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(true)
