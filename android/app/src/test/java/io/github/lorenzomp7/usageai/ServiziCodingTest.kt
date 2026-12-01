package io.github.lorenzomp7.usageai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18) e
 * codifica protobuf. Stessi casi di windows/tests/test_servizi_coding.py. Le fixture «costruita» vanno confermate
 * con una registrazione vera.
 */
class ServiziCodingTest {

    private fun fixtureFile(path: String): File =
        listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }

    private fun fixture(path: String): String = fixtureFile(path).readText()

    /** Fixture .hex: righe con # = commenti, gli spazi non contano. */
    private fun hexFixture(path: String): ByteArray {
        val hex = fixture(path).lines().filterNot { it.trimStart().startsWith("#") }.joinToString("").filterNot { it.isWhitespace() }
        return ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("doveva lanciare ${T::class.simpleName}")
        throw IllegalStateException()
    }

    private fun hex(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

    // ---------------- Infrastruttura: codifica protobuf ----------------

    @Test fun pbEncodeRoundTripsThroughPbDecode() {
        val fields = listOf(
            PbField(1, PbValue.Bytes("tok".toByteArray())),
            PbField(2, PbValue.Varint(1)),
            PbField(3, PbValue.Varint(-1)),                 // 10 byte
            PbField(4, PbValue.Varint(Long.MIN_VALUE)),     // 10 byte
            PbField(5, PbValue.Varint(300)),
            PbField(6, PbValue.Fixed64(-2)),
            PbField(7, PbValue.Fixed32(123_456)),
            PbField(536_870_911, PbValue.Bytes(ByteArray(0))),
        )
        val bytes = pbEncode(fields)
        val back = pbDecode(bytes)
        assertEquals(fields.map { it.number }, back.map { it.number })
        for ((a, b) in fields.zip(back)) {
            when (val v = a.value) {
                is PbValue.Bytes -> assertArrayEquals(v.b, (b.value as PbValue.Bytes).b)
                else -> assertEquals(v, b.value)
            }
        }
        assertEquals(1 + 10, pbEncodeField(3, PbValue.Varint(-1)).size)
        assertEquals("08 ac 02", hex(pbEncodeField(1, PbValue.Varint(300))))
    }

    // ---------------- Windsurf (mod. 18) ----------------

    @Test fun windsurfRequestBytes() {
        assertEquals("0a 03 74 6f 6b 10 01", hex(windsurfRequest("tok")))
    }

    @Test fun windsurfFixtureGivesDayWeekAndPlan() {
        val ws = windsurfWindows(hexFixture("windsurf/plan-status.costruita.hex"), Instant.ofEpochSecond(1_764_500_000), ZoneOffset.UTC)
        assertEquals(listOf("windsurf:day", "windsurf:week", "windsurf:plan"), ws.map { it.key })
        val (day, week, plan) = ws
        assertEquals("Giorno", day.label)
        assertEquals(28.0, day.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_764_583_200), day.resetsAt)
        assertEquals(Duration.ofDays(1), day.length)
        assertEquals("Settimana", week.label)
        assertEquals(60.0, week.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_764_928_800), week.resetsAt)
        assertEquals(Duration.ofDays(7), week.length)
        assertTrue(plan.isInfo)
        assertEquals("Piano", plan.label)
        assertEquals("Pro", plan.note)
        assertTrue(ws.all { it.provider == "windsurf" })
    }

    @Test fun windsurfPlanEndAndMissingZero() {
        // Piano «Teams» fino al 31/12/2026; la % del giorno manca (zero in protobuf 3) ma il reset c'è → 100% usato.
        val info = pbEncode(listOf(PbField(2, PbValue.Bytes("Teams".toByteArray()))))
        val end = pbEncode(listOf(PbField(1, PbValue.Varint(1_798_675_200)), PbField(2, PbValue.Varint(5))))
        val status = pbEncode(listOf(
            PbField(1, PbValue.Bytes(info)),
            PbField(3, PbValue.Bytes(end)),
            PbField(17, PbValue.Varint(1_764_583_200)),
        ))
        val ws = windsurfWindows(pbEncode(listOf(PbField(1, PbValue.Bytes(status)))), Instant.ofEpochSecond(1_764_500_000), ZoneOffset.UTC)
        assertEquals(listOf("windsurf:day", "windsurf:plan"), ws.map { it.key })
        assertEquals(100.0, ws[0].utilization, 1e-9)
        assertEquals("Teams · fino al 31/12", ws[1].note)
    }

    @Test fun windsurfAuthAcceptsSnakeAndCamelCase() {
        val snake = """{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc","devin_primary_org_id":"org"}"""
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth(snake))
        val camel = "{\n  \"devinSessionToken\": \"s\",\n  \"auth1Token\": \"a\",\n  \"accountId\": \"acc\",\n  \"primaryOrgId\": \"org\"\n}"
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth(camel))
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth("'$snake'"))
        assertNull(windsurfAuth("""{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc"}"""))
        assertNull(windsurfAuth("""{"devin_session_token":" ","devin_auth1_token":"a","devin_account_id":"acc","devin_primary_org_id":"org"}"""))
        assertNull(windsurfAuth("non è json"))
    }

    @Test fun windsurfTruncatedBytesAreUnreadable() {
        val good = hexFixture("windsurf/plan-status.costruita.hex")
        val e = assertThrows<ApiException> { windsurfWindows(good.copyOf(good.size - 3), Instant.EPOCH) }
        assertEquals("Risposta di Windsurf non leggibile.", e.message)
        assertTrue(e.formatChanged)
        val noStatus = assertThrows<ApiException> { windsurfWindows(pbEncode(listOf(PbField(2, PbValue.Varint(1)))), Instant.EPOCH) }
        assertEquals("Risposta di Windsurf non leggibile.", noStatus.message)
        assertEquals("Risposta di Windsurf non leggibile.",
            assertThrows<ApiException> { windsurfWindows(ByteArray(0), Instant.EPOCH) }.message)
    }

    @Test fun windsurfNameAndService() {
        assertEquals("Windsurf", PROVIDER_NAMES["windsurf"])
    }
}
