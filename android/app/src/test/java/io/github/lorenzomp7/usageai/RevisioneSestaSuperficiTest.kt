package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Sesta tornata, superfici (rev. 6 A5, mod. 60, Q-CI11): «⚠» e finestra scelti per proprietario (windowOwner) in
 * tutti i widget e superfici, account nel widget 2×2, nomi e anteprime dei widget.
 */
class RevisioneSestaSuperficiTest {
    private val now: Instant = Instant.parse("2026-12-04T12:00:00Z")
    private val lavoro = ExtraAccount("claude", 2, "Lavoro")

    private fun win(key: String, util: Double, label: String = "Settimana") = UsageWindow(
        provider = "claude", key = key, label = label, utilization = util,
        resetsAt = now.plus(Duration.ofDays(3)), length = Duration.ofDays(7),
    )

    /** Principale al 40%, account «Lavoro» (claude:@2) al 95%: l'account è il più critico di tutti. */
    private val principale = win("claude:seven_day", 40.0)
    private val account = win("claude:@2:seven_day", 95.0, "Lavoro · Settimana")
    private val windows = listOf(principale, account)

    // ---------- 1. ⚠ e scelta per proprietario (A5) ----------

    @Test fun ringPickOfServiceShowsOnlyTheMainAccount() {
        // Prima: «Claude» nel 2×2 mostrava l'account al 95% (stesso provider).
        assertSame(principale, ringPick("claude", "", windows, now))
        // Una chiave scelta dell'account non vale per il servizio: si ripiega sul principale.
        assertSame(principale, ringPick("claude", "claude:@2:seven_day", windows, now))
    }

    @Test fun ringPickOfAccountShowsOnlyThatAccount() {
        assertSame(account, ringPick("claude:@2", "", windows, now))
        assertSame(account, ringPick("claude:@2", "claude:@2:seven_day", windows, now))
        // La chiave del principale non vale per l'account.
        assertSame(account, ringPick("claude:@2", "claude:seven_day", windows, now))
        assertNull(ringPick("claude:@3", "", windows, now))
    }

    @Test fun pinPicksUseTheMainAccount() {
        assertEquals(listOf("claude" to principale), pinPicks(listOf("claude"), windows, now))
    }

    @Test fun mostCriticalOfOwnerSeparatesMainAndAccounts() {
        assertSame(principale, mostCriticalOfOwner("claude", windows, now))
        assertSame(account, mostCriticalOfOwner("claude:@2", windows, now))
        assertNull(mostCriticalOfOwner("codex", windows, now))
        assertNull(mostCriticalOfOwner("claude", listOf(account), now))
    }

    @Test fun errorMarkFollowsTheOwnerOfTheWindow() {
        val errors = setOf("claude:@2")
        assertEquals("⚠ ", errorMark(account, errors))
        assertEquals("", errorMark(principale, errors))
        assertEquals("⚠ ", errorMark(principale, setOf("claude")))
        assertEquals("", errorMark(account, setOf("claude")))
    }

    @Test fun slotHasErrorUsesTheOwnerOfTheWindowOrTheChosenService() {
        val slotAccount = MultiSlot("claude:@2", account, null, "Claude · Lavoro")
        assertTrue(slotHasError(slotAccount, setOf("claude:@2")))
        assertFalse(slotHasError(slotAccount, setOf("claude")))
        // Un posto con la finestra di un account è dell'account, qualunque sia il servizio scritto nel posto.
        assertTrue(slotHasError(MultiSlot("claude", account, null), setOf("claude:@2")))
        assertFalse(slotHasError(MultiSlot("claude", account, null), setOf("claude")))
        // Senza finestra («nessun dato», «servizio spento»): conta il servizio o l'account scelto.
        assertTrue(slotHasError(MultiSlot("claude:@2", null, "nessun dato"), setOf("claude:@2")))
        assertFalse(slotHasError(MultiSlot("claude:@2", null, "nessun dato"), setOf("claude")))
        assertFalse(slotHasError(MultiSlot("codex", null, "servizio spento"), emptySet()))
    }

    @Test fun ownerNameForServicesAccountsAndRemovedAccounts() {
        assertEquals("Claude", ownerName("claude", listOf(lavoro)))
        assertEquals("Claude · Lavoro", ownerName("claude:@2", listOf(lavoro)))
        assertEquals("Claude (account tolto)", ownerName("claude:@3", listOf(lavoro)))
        assertEquals("Claude (account tolto)", ownerName("claude:@2", emptyList()))
        assertEquals("ChatGPT/Codex", ownerName("codex", emptyList()))
        assertEquals("sconosciuto", ownerName("sconosciuto", emptyList()))
    }

    @Test fun ringServiceUsesTheGivenNameAndTheOwnerError() {
        assertEquals("⚠ Claude · Lavoro", ringService("claude:@2", mapOf("claude:@2" to "401"), "Claude · Lavoro"))
        assertEquals("Claude · Lavoro", ringService("claude:@2", mapOf("claude" to "401"), "Claude · Lavoro"))
        assertEquals("⚠ Claude", ringService("claude", mapOf("claude" to "401")))
        assertEquals("Claude", ringService("claude", mapOf("claude:@2" to "401")))
    }

    // ---------- 2. Account nel 2×2 (mod. 60) ----------

    @Test fun ringChoicesListServicesThenTheirAccounts() {
        val services = listOf("claude" to "Claude", "codex" to "ChatGPT/Codex", "gemini" to "Gemini")
        val accounts = listOf(ExtraAccount("codex", 2, "Casa"), lavoro, ExtraAccount("claude", 3, "Cliente"))
        val has = setOf("claude", "claude:@2", "codex", "codex:@2")
        assertEquals(
            listOf("claude" to "Claude", "claude:@2" to "Claude · Lavoro", "codex" to "ChatGPT/Codex", "codex:@2" to "ChatGPT/Codex · Casa"),
            ringChoices(services, accounts, has::contains),
        )
        // Nessuna voce «il più critico»: la aggiunge la schermata, come oggi.
        assertFalse(ringChoices(services, accounts, has::contains).any { it.first == RING_ANY })
    }

    @Test fun ringChoicesKeepAccountsOfAServiceWithoutMainCredential() {
        // Solo l'account ha la credenziale: compare, al posto del suo servizio.
        val got = ringChoices(listOf("claude" to "Claude", "codex" to "ChatGPT/Codex"), listOf(lavoro), setOf("claude:@2", "codex")::contains)
        assertEquals(listOf("claude:@2" to "Claude · Lavoro", "codex" to "ChatGPT/Codex"), got)
        // Account di un servizio spento (fuori da services): non compare.
        assertEquals(emptyList<Pair<String, String>>(), ringChoices(emptyList(), listOf(lavoro)) { true })
    }

    // ---------- revisione B3, punto 5: account tolto e riaggiunto con lo stesso numero ----------

    @Test fun ringAccountChangedWhenTheSavedNameNoLongerMatches() {
        val cliente = ExtraAccount("claude", 2, "Cliente")
        assertFalse(ringAccountChanged("claude:@2", "Lavoro", listOf(lavoro)))
        // «Lavoro» tolto e «Cliente» aggiunto con lo stesso numero (o «Lavoro» rinominato): si sceglie di nuovo.
        assertTrue(ringAccountChanged("claude:@2", "Lavoro", listOf(cliente)))
        // Configurazione di prima, senza nome salvato: resta com'è.
        assertFalse(ringAccountChanged("claude:@2", null, listOf(cliente)))
        // Account non più nella lista: ci pensa la credenziale mancante («Non configurato»).
        assertFalse(ringAccountChanged("claude:@2", "Lavoro", emptyList()))
        // Servizi e «il più critico»: mai.
        assertFalse(ringAccountChanged("claude", "Lavoro", listOf(cliente)))
        assertFalse(ringAccountChanged(RING_ANY, "Lavoro", listOf(cliente)))
        assertTrue(RingTexts.ACCOUNT_CHANGED, RingTexts.ACCOUNT_CHANGED.length <= 16)
    }

    @Test fun ringWidgetSavesAndChecksTheAccountName() {
        val ring = src("RingWidget.kt")
        assertTrue("ringAccountChanged(provider, RingConfig.accountName(context, id), accounts)" in ring)
        assertTrue("RingTexts.ACCOUNT_CHANGED" in ring)
        assertTrue("remove(\"ring_\${id}_account\")" in ring)
        val config = src("RingWidgetConfigActivity.kt")
        assertTrue("RingConfig.save(this, widgetId, provider, chosenWindow, accountName)" in config)
    }

    // ---------- agganci nei widget (non eseguibili sulla JVM: si legge il sorgente) ----------

    private fun src(name: String): String {
        val rel = "io/github/lorenzomp7/usageai/$name"
        return listOf("src/main/java/$rel", "app/src/main/java/$rel", "android/app/src/main/java/$rel")
            .map { File(it) }.first { it.exists() }.readText()
    }

    @Test fun widgetsUseTheOwnerForErrorsAndWindows() {
        val list = src("ListWidget.kt")
        assertFalse("w.provider in store.errors" in list)
        assertTrue("errorMark(w, store.errors.keys)" in list)

        val ring = src("RingWidget.kt")
        assertFalse("w.provider in store.errors" in ring)
        assertTrue("errorMark(w, store.errors.keys)" in ring)
        assertTrue("ownerName(provider, " in ring)
        assertTrue("store.isEnabled(accountBase(provider))" in ring)
        assertTrue("windowOwner(it) in active" in ring)

        for (name in listOf("WidgetDraw.kt", "MultiWidget.kt")) {
            val s = src(name)
            assertFalse(name, "slot.provider in errors" in s)
            assertTrue(name, "slotHasError(slot, errors)" in s)
        }

        val config = src("RingWidgetConfigActivity.kt")
        assertTrue("ringChoices(" in config)
        assertTrue("windowOwner(it) == provider" in config)
        assertFalse("it.provider == provider" in config)
    }

    // ---------- 3. Nome e anteprime dei widget (Q-CI11, D33) ----------

    /** File del modulo app (cartella di lavoro: android/app con Gradle e run_kt.sh, oppure la radice della repo). */
    private fun appFile(path: String): File =
        listOf(File(path), File("app/$path"), File("android/app/$path")).firstOrNull { it.exists() }
            ?: throw AssertionError("manca $path")

    /** Tutte le stringhe di res/values*.xml del modulo app. */
    private fun strings(): Map<String, String> {
        val dir = appFile("src/main/res")
        val re = Regex("""<string name="([^"]+)">([^<]*)</string>""")
        return dir.listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!.flatMap { d ->
            d.listFiles { f -> f.name.endsWith(".xml") }!!.flatMap { f -> re.findAll(f.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList() }
        }.toMap()
    }

    @Test fun everyWidgetHasAPreviewImageThatExists() {
        val infos = appFile("src/main/res/xml").listFiles { f -> f.name.endsWith("_widget_info.xml") }!!.sortedBy { it.name }
        assertEquals(listOf("list_widget_info.xml", "multi_widget_info.xml", "ring_widget_info.xml", "usage_widget_info.xml"), infos.map { it.name })
        for (f in infos) {
            val m = Regex("""android:previewImage="@drawable/([a-z0-9_]+)"""").find(f.readText())
            assertTrue("${f.name} senza previewImage", m != null)
            val drawable = appFile("src/main/res/drawable/${m!!.groupValues[1]}.xml").readText()
            assertTrue(f.name, "<vector" in drawable)
            // Niente testo nelle anteprime: solo forme.
            assertFalse(f.name, "<text" in drawable)
        }
    }

    @Test fun everyWidgetIsCalledUsageAI() {
        val manifest = appFile("src/main/AndroidManifest.xml").readText()
        val names = strings()
        val receivers = Regex("""<receiver[\s\S]*?</receiver>""").findAll(manifest).map { it.value }
            .filter { "android.appwidget.provider" in it }.toList()
        assertEquals(4, receivers.size)
        for (r in receivers) {
            val key = Regex("""android:label="@string/([a-z_]+)"""").find(r)!!.groupValues[1]
            val label = names.getValue(key)
            assertTrue("$key = $label", label.startsWith("UsageAI"))
        }
        assertEquals("UsageAI · previsione", names["widget_name"])
        val ring = names.getValue("ring_widget_description")
        assertTrue(ring, "account" in ring && "il più critico" in ring && "Un solo servizio" !in ring)
    }
}
