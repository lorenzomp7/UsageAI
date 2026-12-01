package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Logica pura del widget «UsageAI · più servizi» (mod. 62 e 63): aspetto, servizi mostrati, griglia
 * e misure della Bitmap. Niente Android: si prova con JUnit. «Il più critico» arriva solo da Critical.kt.
 */

/** Aspetto del widget. [id] va nelle preferenze, [label] nella configurazione. */
enum class WidgetLook(val id: String, val label: String) {
    RING("ring", "Anello"),
    BAR("bar", "Barra"),
    NUMBER("number", "Numero grande"),
    LIGHT("light", "Semaforo");

    companion object {
        fun of(id: String?): WidgetLook = values().firstOrNull { it.id == id } ?: RING
    }
}

/**
 * Configurazione di un widget: aspetto e servizi. [auto] = i più critici scelti da UsageAI ([count] fra 1, 3 e 4);
 * altrimenti [services], da 1 a 4, nell'ordine scelto dall'utente.
 */
data class MultiSpec(
    val look: WidgetLook = WidgetLook.RING,
    val auto: Boolean = true,
    val count: Int = 1,
    val services: List<String> = emptyList(),
)

/** Testo da salvare nelle preferenze, es. «look=ring;auto=1;count=3;services=claude,codex». */
fun encodeMultiSpec(s: MultiSpec): String =
    "look=${s.look.id};auto=${if (s.auto) 1 else 0};count=${s.count};services=${s.services.joinToString(",")}"

/**
 * Inverso di [encodeMultiSpec]. I valori non validi tornano al default: count solo 1, 3 o 4 (altrimenti 1),
 * servizi solo fra quelli conosciuti, senza doppioni e al massimo 4. Senza servizi validi si torna ai più critici.
 */
fun decodeMultiSpec(text: String?): MultiSpec {
    if (text.isNullOrBlank()) return MultiSpec()
    val map = text.split(';').mapNotNull { part ->
        val i = part.indexOf('=')
        if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
    }.toMap()
    val count = map["count"]?.toIntOrNull()?.takeIf { it in MULTI_COUNTS } ?: 1
    val services = (map["services"] ?: "").split(',').map { it.trim() }
        .filter { it in PROVIDER_NAMES.keys || isAccountId(it) && accountBase(it) in PROVIDER_NAMES.keys }   // mod. 60
        .distinct().take(MULTI_MAX)
    val auto = map["auto"] != "0" || services.isEmpty()
    return MultiSpec(look = WidgetLook.of(map["look"]), auto = auto, count = count, services = if (auto) emptyList() else services)
}

private val MULTI_COUNTS = setOf(1, 3, 4)
private const val MULTI_MAX = 4

/**
 * Un posto nel widget: la finestra da disegnare, oppure null con il motivo («nessun dato», «servizio spento»).
 * [provider] è il servizio o l'id di un account in più («claude:@2», mod. 60); [name] il nome da mostrare, se noto.
 */
data class MultiSlot(val provider: String, val window: UsageWindow?, val message: String?, val name: String? = null)

/**
 * Posti da disegnare. Più critici: la finestra più critica di ogni servizio attivo (account in più compresi), poi
 * le più critiche fra queste ([criticalFirst]), al massimo [MultiSpec.count]. Servizi scelti: la più critica di
 * ognuno, nell'ordine scelto; un servizio spento o non configurato (fuori da [active]) dice «servizio spento», uno
 * senza finestre «nessun dato». Mod. 60: un servizio scelto mostra solo le finestre del principale, un account in più
 * («claude:@2») solo le sue (windowOwner); [names] dà il nome da mostrare («Claude · Lavoro»).
 */
fun multiSlots(
    spec: MultiSpec, windows: List<UsageWindow>, active: Set<String>, now: Instant, names: Map<String, String> = emptyMap(),
): List<MultiSlot> {
    if (spec.auto) {
        // Per servizio (principale e account insieme), ma attivo e nome sono di chi possiede la finestra: «Lavoro»
        // nella didascalia, e le righe di un account restano anche se il principale non ha credenziale.
        val perService = windows.filter { windowOwner(it) in active }.groupBy { it.provider }.values
            .mapNotNull { mostCritical(it, now) }
        return criticalFirst(perService, now).take(spec.count).map { MultiSlot(windowOwner(it), it, null, names[windowOwner(it)]) }
    }
    return spec.services.map { p ->
        val name = names[p]
        if (p !in active) MultiSlot(p, null, "servizio spento", name)
        else mostCritical(windows.filter { windowOwner(it) == p }, now)?.let { MultiSlot(p, it, null, name) }
            ?: MultiSlot(p, null, "nessun dato", name)
    }
}

/**
 * Colonne e righe per [n] posti in un widget largo [widthDp] e alto [heightDp] (conta solo il rapporto).
 * 1 → 1×1; 2 → una colonna se il widget è quasi quadrato o alto, altrimenti una riga; 3 → una riga;
 * 4 → 2×2 se il rapporto è sotto 2 (es. 4×2 celle), altrimenti 4 in fila (es. 4×1).
 */
fun multiGrid(n: Int, widthDp: Int, heightDp: Int): Pair<Int, Int> {
    val ratio = if (heightDp > 0) widthDp.toDouble() / heightDp else 2.5
    return when {
        n <= 1 -> 1 to 1
        n == 2 -> if (ratio < 1.2) 1 to 2 else 2 to 1
        n == 3 -> 3 to 1
        else -> if (ratio < 2.0) 2 to 2 else 4 to 1
    }
}

/**
 * Misure in px della Bitmap per un'area di [widthDp]×[heightDp]: alla densità reale dello schermo, così il
 * testo resta nitido, e ridotta con lo stesso rapporto solo oltre 1600 px di lato o 1,2 Mpx di area (circa
 * 4,8 MB), per restare nel limite di memoria dei RemoteViews. Minimo 1×1.
 */
fun multiBitmapSize(widthDp: Int, heightDp: Int, density: Float): Pair<Int, Int> {
    val w = max(1.0, widthDp * density.toDouble())
    val h = max(1.0, heightDp * density.toDouble())
    val bySide = min(1.0, MULTI_MAX_SIDE / max(w, h))
    val byArea = min(1.0, sqrt(MULTI_MAX_AREA / (w * h)))
    val s = min(bySide, byArea)
    return max(1, floor(w * s).toInt()) to max(1, floor(h * s).toInt())
}

private const val MULTI_MAX_SIDE = 1600.0
private const val MULTI_MAX_AREA = 1_200_000.0

/**
 * Le due righe sotto il disegno (mod. 63.3): il servizio e quando arriva il reset in forma compatta
 * («tra 3h20», «ven 09:00»); senza reset «nessun reset»; senza finestra il motivo («nessun dato»).
 */
fun slotCaption(
    slot: MultiSlot, now: Instant, zone: ZoneId = ZoneId.systemDefault(), names: Map<String, String> = PROVIDER_NAMES,
): Pair<String, String> {
    // mod. 60: «Claude · Lavoro» per un account in più (nome nel posto o in [names])
    val name = slot.name ?: names[slot.provider] ?: PROVIDER_NAMES[slot.provider] ?: slot.provider
    val w = slot.window ?: return name to (slot.message ?: "")
    return name to (compactWhen(w.resetsAt, now, zone) ?: "nessun reset")
}
