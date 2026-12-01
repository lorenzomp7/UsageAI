package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant

/**
 * Correzioni della revisione indipendente sul branch riquadro-widget (solo logica pura): più account (mod. 20 e 60),
 * impronta (mod. 29). Stessi casi in windows/tests/test_conti_revisione.py.
 */
class ContiRevisioneTest {
    private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")
    private val lavoro = ExtraAccount("claude", 2, "Lavoro")

    private fun win(provider: String, key: String, util: Double) =
        UsageWindow(provider, "$provider:$key", "Settimana", util, now.plus(Duration.ofDays(2)), Duration.ofDays(7))

    // ---------- 1. Claude: l'account in più non scrive nei cookie della WebView ----------

    @Test fun claudeAccountCookieSwapsOnlyTheSession() {
        val jar = "cf_clearance=CF; sessionKey=MAIN; lastActiveOrg=ORG-MAIN; __cf_bm=BM"
        val c = claudeAccountCookie(jar, "ACC")
        assertEquals("cf_clearance=CF; __cf_bm=BM; sessionKey=ACC", c)
        assertFalse(c.contains("MAIN"))
        // Incollato con il nome davanti, o con spazi: stesso risultato.
        assertEquals(c, claudeAccountCookie(jar, " sessionKey=ACC "))
        // WebView senza cookie (mai fatto «Accedi»): solo la sessione dell'account.
        assertEquals("sessionKey=ACC", claudeAccountCookie("", "ACC"))
        // Un cookie che inizia solo con «sessionKey» (es. sessionKeyLC) resta.
        assertEquals("sessionKeyLC=1; sessionKey=ACC", claudeAccountCookie("sessionKeyLC=1; sessionKey=MAIN", "ACC"))
    }

    // ---------- 2. Numero riusato: togliere un account dimentica le sue chiavi ----------

    @Test fun accountKeysBelongOnlyToThatAccount() {
        assertTrue(isAccountKey("claude:@2:five_hour", "claude:@2"))
        assertTrue(isAccountKey("claude:@2:five_hour:pace", "claude:@2"))   // chiave di un avviso
        assertTrue(isAccountKey("claude:@2", "claude:@2"))
        assertFalse(isAccountKey("claude:five_hour", "claude:@2"))
        assertFalse(isAccountKey("claude:@3:five_hour", "claude:@2"))
        assertFalse(isAccountKey("claude:@23:x", "claude:@2"))
        assertFalse(isAccountKey("codex:@2:primary", "claude:@2"))
        // Un id di servizio non è un account: mai niente da togliere.
        assertFalse(isAccountKey("claude:five_hour", "claude"))
    }

    @Test fun withoutAccountDropsStateErrorsAndQueue() {
        val state = mapOf(
            "claude:five_hour" to WindowState(lastUtil = 40.0),
            "claude:@2:five_hour" to WindowState(lastUtil = 70.0, notified = listOf(80)),
            "claude:@3:five_hour" to WindowState(lastUtil = 20.0),
        )
        assertEquals(setOf("claude:five_hour", "claude:@3:five_hour"), withoutAccount(state, "claude:@2").keys)
        assertEquals(state, withoutAccount(state, "claude"))
        val errors = mapOf("claude" to "x", "claude:@2" to "y")
        assertEquals(mapOf("claude" to "x"), withoutAccount(errors, "claude:@2"))
        val queue = listOf(
            QueuedAlert("claude:@2:five_hour", "a", "", 1L),
            QueuedAlert("claude:five_hour:pace", "b", "", 2L),
        )
        assertEquals(listOf("b"), queue.filter { !isAccountKey(it.key, "claude:@2") }.map { it.title })
    }

    @Test fun storicoDropsOnlyTheAccountPoints() {
        val dir = Files.createTempDirectory("storico").toFile()
        try {
            val f = File(dir, "storico.txt")
            val t = now.epochSecond
            val main = storicoLine(Punto(t, "claude:five_hour", 40.0, null))
            val acc = storicoLine(Punto(t, "claude:@2:five_hour", 70.0, null))
            val acc3 = storicoLine(Punto(t, "claude:@3:five_hour", 10.0, null))
            f.writeText(listOf(main, acc, "rovinata", acc3, acc).joinToString("") { it + "\n" })
            assertEquals(2, togliDalloStorico(f) { isAccountKey(it, "claude:@2") })
            assertEquals(listOf(main, "rovinata", acc3), f.readLines())
            assertEquals(listOf("claude:five_hour", "claude:@3:five_hour"), leggiStorico(f).map { it.key })
            // Niente da togliere: il file non cambia; file mancante: niente errore.
            assertEquals(0, togliDalloStorico(f) { isAccountKey(it, "claude:@2") })
            assertEquals(0, togliDalloStorico(File(dir, "manca.txt")) { true })
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- 4. Credenziale del principale cambiata: gli account restano ----------

    @Test fun forgetLastUtilOfTheMainKeepsTheAccounts() {
        val state = mapOf(
            "claude:five_hour" to WindowState(lastUtil = 40.0),
            "claude:@2:five_hour" to WindowState(lastUtil = 70.0),
            "claude:@3:seven_day" to WindowState(lastUtil = 30.0),
            "codex:primary" to WindowState(lastUtil = 10.0),
        )
        val after = forgetLastUtil(state, "claude")
        assertNull(after["claude:five_hour"]?.lastUtil)
        assertEquals(70.0, after["claude:@2:five_hour"]?.lastUtil)
        assertEquals(30.0, after["claude:@3:seven_day"]?.lastUtil)
        assertEquals(10.0, after["codex:primary"]?.lastUtil)
        // L'account dimentica solo il suo.
        val acc = forgetLastUtil(state, "claude:@2")
        assertNull(acc["claude:@2:five_hour"]?.lastUtil)
        assertEquals(40.0, acc["claude:five_hour"]?.lastUtil)
        assertEquals(30.0, acc["claude:@3:seven_day"]?.lastUtil)
    }

    // ---------- 5. «⚠» nei widget: l'errore di chi possiede la riga ----------

    @Test fun errorMarkFollowsTheWindowOwner() {
        val main = win("claude", "seven_day", 50.0)
        val acc = accountWindows(listOf(main), lavoro).single()
        assertEquals("⚠ ", errorMark(main, setOf("claude")))
        assertEquals("", errorMark(acc, setOf("claude")))       // l'errore del principale non segna l'account
        assertEquals("⚠ ", errorMark(acc, setOf("claude:@2")))
        assertEquals("", errorMark(main, setOf("claude:@2")))   // né quello dell'account il principale
        assertEquals("", errorMark(main, emptySet()))
    }

    // ---------- 6. Widget «più servizi», più critici: nome e attivo dell'account ----------

    @Test fun autoSlotsUseTheAccountNameAndSurviveWithoutTheMain() {
        val main = win("claude", "seven_day", 40.0)
        val acc = accountWindows(listOf(win("claude", "seven_day", 90.0)), lavoro).single()
        val codex = win("codex", "primary", 50.0)
        val names = mapOf("claude" to "Claude", "claude:@2" to "Claude · Lavoro", "codex" to "ChatGPT/Codex")

        val auto = multiSlots(MultiSpec(auto = true, count = 3), listOf(main, acc, codex), setOf("claude", "claude:@2", "codex"), now, names)
        assertEquals(listOf(acc, codex), auto.map { it.window })   // uno per servizio, il più critico
        assertEquals("claude:@2", auto[0].provider)
        assertEquals("Claude · Lavoro", slotCaption(auto[0], now).first)

        // Principale senza credenziale (fuori da active): l'account resta.
        val noMain = multiSlots(MultiSpec(auto = true, count = 3), listOf(main, acc, codex), setOf("claude:@2", "codex"), now, names)
        assertEquals(listOf(acc, codex), noMain.map { it.window })
        // Account spento: resta solo il principale, con il suo nome.
        val noAcc = multiSlots(MultiSpec(auto = true, count = 3), listOf(main, acc, codex), setOf("claude", "codex"), now, names)
        assertEquals(listOf(codex, main), noAcc.map { it.window })
        assertEquals("Claude", slotCaption(noAcc[1], now).first)
    }

    // ---------- 7. Impronta: blocco schermo tolto ----------

    @Test fun protectionWithoutScreenLockIsTurnedOff() {
        assertTrue(protezioneDaSpegnere(on = true, deviceSecure = false))
        assertFalse(protezioneDaSpegnere(on = true, deviceSecure = true))
        assertFalse(protezioneDaSpegnere(on = false, deviceSecure = false))
        assertFalse(protezioneDaSpegnere(on = false, deviceSecure = true))
    }
}
