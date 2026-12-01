package io.github.lorenzomp7.usageai

/**
 * Mod. 53, parte A: decodifica minima delle risposte gRPC-web (formato binario) che l'app di Grok riceve da
 * grok.com (GetRateLimits, GetRemainingResets). Il formato di quei messaggi non è documentato: qui c'è solo
 * il livello generico (frame gRPC-web e campi protobuf senza schema), per leggere le registrazioni vere.
 * I numeri dei campi di Grok si sapranno solo da una registrazione (parte B). Logica pura, senza Android;
 * è la stessa dell'app Windows: windows/usageai/grpcweb.py.
 */
sealed class PbValue {
    data class Varint(val v: Long) : PbValue()
    data class Fixed64(val v: Long) : PbValue()
    data class Fixed32(val v: Int) : PbValue()
    class Bytes(val b: ByteArray) : PbValue()
}

data class PbField(val number: Int, val value: PbValue)

/**
 * Frame di un corpo gRPC-web: (byte di flag, contenuto). Ogni frame è 1 byte di flag, 4 byte di lunghezza
 * big-endian e il contenuto; il flag 0x80 indica il trailer (grpc-status, grpc-message). Un frame troncato è un errore.
 */
fun grpcWebFrames(body: ByteArray): List<Pair<Int, ByteArray>> {
    val out = mutableListOf<Pair<Int, ByteArray>>()
    var i = 0
    while (i < body.size) {
        if (body.size - i < 5) throw ApiException("Risposta di Grok non leggibile.")
        val flag: Int = body[i].toInt() and 0xFF
        var len = 0L
        for (k in 1..4) len = (len shl 8) or (body[i + k].toLong() and 0xFF)
        if (len > body.size - i - 5) throw ApiException("Risposta di Grok non leggibile.")
        out += flag to body.copyOfRange(i + 5, i + 5 + len.toInt())
        i += 5 + len.toInt()
    }
    return out
}

/** Trailer gRPC-web («grpc-status:0\r\ngrpc-message:…»): nomi in minuscolo, valori senza spazi ai lati. */
fun grpcTrailers(payload: ByteArray): Map<String, String> =
    payload.toString(Charsets.UTF_8).split("\r\n", "\n").mapNotNull { line ->
        val c = line.indexOf(':')
        if (c <= 0) null else line.substring(0, c).trim().lowercase() to line.substring(c + 1).trim()
    }.toMap()

/**
 * Campi protobuf di un messaggio, senza schema: tipi di filo 0 (varint), 1 (64 bit), 2 (lunghezza) e 5 (32 bit).
 * Un varint ha al massimo 10 byte; una lunghezza oltre i byte rimasti, un numero di campo 0 o un tipo di filo
 * diverso danno ApiException («Risposta di Grok non leggibile.»).
 */
fun pbDecode(bytes: ByteArray): List<PbField> {
    var i = 0
    fun bad(): Nothing = throw ApiException("Risposta di Grok non leggibile.")
    fun varint(): Long {
        var result = 0L
        for (n in 0 until 10) {
            if (i >= bytes.size) bad()
            val b: Int = bytes[i++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl (7 * n))
            if (b and 0x80 == 0) return result
        }
        bad()
    }
    fun little(n: Int): Long {
        if (bytes.size - i < n) bad()
        var v = 0L
        for (k in n - 1 downTo 0) v = (v shl 8) or (bytes[i + k].toLong() and 0xFF)
        i += n
        return v
    }
    val out = mutableListOf<PbField>()
    while (i < bytes.size) {
        val tag: Long = varint()
        val number: Long = tag ushr 3
        if (number < 1 || number > 536_870_911L) bad()
        val value: PbValue = when ((tag and 7).toInt()) {
            0 -> PbValue.Varint(varint())
            1 -> PbValue.Fixed64(little(8))
            2 -> {
                val len: Long = varint()
                if (len < 0 || len > bytes.size - i) bad()
                PbValue.Bytes(bytes.copyOfRange(i, i + len.toInt())).also { i += len.toInt() }
            }
            5 -> PbValue.Fixed32(little(4).toInt())
            else -> bad()
        }
        out += PbField(number.toInt(), value)
    }
    return out
}

/**
 * Albero leggibile dei campi, per studiare una registrazione (tools/decodifica_grpc.py fa lo stesso su Windows).
 * Un campo di byte si mostra come testo se è UTF-8 senza caratteri di controllo, altrimenti come messaggio
 * annidato se si decodifica (fino a profondità 8), altrimenti in esadecimale. Varint con segno (int64),
 * fixed64 e fixed32 senza segno.
 */
fun pbDump(fields: List<PbField>, depth: Int = 0): String {
    val pad = "  ".repeat(depth)
    return fields.joinToString("\n") { f ->
        when (val v = f.value) {
            is PbValue.Varint -> "$pad${f.number}: ${v.v}"
            is PbValue.Fixed64 -> "$pad${f.number}: fixed64 ${java.lang.Long.toUnsignedString(v.v)}"
            is PbValue.Fixed32 -> "$pad${f.number}: fixed32 ${Integer.toUnsignedString(v.v)}"
            is PbValue.Bytes -> {
                val text: String? = runCatching {
                    Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(v.b)).toString()
                }.getOrNull()?.takeIf { s -> s.none { Character.isISOControl(it) } }
                val nested: List<PbField>? = if (text == null && depth + 1 < 8) {
                    runCatching { pbDecode(v.b) }.getOrNull()?.takeIf { it.isNotEmpty() }
                } else null
                when {
                    text != null -> "$pad${f.number}: \"${text.replace("\\", "\\\\").replace("\"", "\\\"")}\""
                    nested != null -> "$pad${f.number} {\n${pbDump(nested, depth + 1)}\n$pad}"
                    else -> "$pad${f.number}: bytes ${v.b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }}"
                }
            }
        }
    }
}

/**
 * Mod. 18: un campo protobuf in byte (tag varint + valore). Varint come intero a 64 bit senza segno (un numero
 * negativo occupa 10 byte, come in protobuf); fixed64 e fixed32 little-endian; byte con la lunghezza davanti.
 * Serve per le richieste binarie (Windsurf, e in futuro Grok). Come pb_encode_field in grpcweb.py.
 */
fun pbEncodeField(number: Int, value: PbValue): ByteArray {
    require(number in 1..536_870_911) { "numero di campo protobuf non valido: $number" }
    val out = java.io.ByteArrayOutputStream()
    fun varint(v: Long) {
        var x = v
        while (x and 0x7FL.inv() != 0L) {
            out.write(((x and 0x7F) or 0x80).toInt())
            x = x ushr 7
        }
        out.write(x.toInt())
    }
    fun little(v: Long, n: Int) {
        for (k in 0 until n) out.write(((v ushr (8 * k)) and 0xFF).toInt())
    }
    val wire: Int = when (value) {
        is PbValue.Varint -> 0
        is PbValue.Fixed64 -> 1
        is PbValue.Bytes -> 2
        is PbValue.Fixed32 -> 5
    }
    varint((number.toLong() shl 3) or wire.toLong())
    when (value) {
        is PbValue.Varint -> varint(value.v)
        is PbValue.Fixed64 -> little(value.v, 8)
        is PbValue.Bytes -> {
            varint(value.b.size.toLong())
            out.write(value.b)
        }
        is PbValue.Fixed32 -> little(value.v.toLong(), 4)
    }
    return out.toByteArray()
}

/** Messaggio protobuf: i campi nell'ordine dato, uno dopo l'altro. Come pb_encode in grpcweb.py. */
fun pbEncode(fields: List<PbField>): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    fields.forEach { out.write(pbEncodeField(it.number, it.value)) }
    return out.toByteArray()
}
