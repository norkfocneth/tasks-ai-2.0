package dev.taskai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

internal class RemoteTtsException(
    val statusCode: Int,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal data class EdgeVoiceInfo(
    val name: String,
    val displayName: String,
    val locale: String,
)

internal data class CustomTtsConfig(
    val endpoint: String,
    val model: String,
    val voice: String,
    val format: String,
    val hasApiKey: Boolean,
    val keyHint: String,
)

internal data class DecodedPcm(
    val samples: FloatArray,
    val sampleRate: Int,
)

/**
 * Microsoft Edge ReadAloud Sec-MS-GEC v2 DRM token generator (ported from rany2/edge-tts drm.py).
 */
internal object EdgeTtsDrm {
    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val SEC_MS_GEC_VERSION = "2-143.0.3650.75"
    private const val WIN_EPOCH_SECONDS = 11_644_473_600.0
    private const val TICKS_PER_SECOND = 10_000_000L

    @Volatile
    var clockSkewSeconds: Double = 0.0

    private val random = SecureRandom()

    private val SHA256_INITIAL = uintArrayOf(
        0x6A09E667u, 0xBB67AE85u, 0x3C6EF372u, 0xA54FF53Au,
        0x510E527Fu, 0x9B05688Cu, 0x1F83D9ABu, 0x5BE0CD19u,
    )

    private val SHA256_STATE = uintArrayOf(
        0xFD9FBEA2u, 0x91243CE7u, 0xBE499094u, 0xCD2E1E0Au,
        0x6C006F49u, 0x04BD35ABu, 0xFEB0A7E4u, 0x03EFFBD2u,
    )

    private val SHA256_SCHEDULE = uintArrayOf(
        0xEB24BF9Eu, 0x1558691Fu, 0xA0C09EE2u, 0x0CFA32BAu,
        0xA622EE8Cu, 0xD1DD9491u, 0xC0DD25A0u, 0xF9E70AB6u,
        0xF0C31573u, 0x7058CE4Eu, 0x7188E606u, 0x00E5AB33u,
        0xD258B060u, 0x72766564u,
    )

    private val SHA256_ROUND_CONSTANTS = uintArrayOf(
        0x428A2F98u, 0x71374491u, 0xB5C0FBCFu, 0xE9B5DBA5u,
        0x3956C25Bu, 0x59F111F1u, 0x923F82A4u, 0xAB1C5ED5u,
        0xD807AA98u, 0x12835B01u, 0x243185BEu, 0x550C7DC3u,
        0x72BE5D74u, 0x80DEB1FEu, 0x9BDC06A7u, 0xC19BF174u,
        0xE49B69C1u, 0xEFBE4786u, 0x0FC19DC6u, 0x240CA1CCu,
        0x2DE92C6Fu, 0x4A7484AAu, 0x5CB0A9DCu, 0x76F988DAu,
        0x983E5152u, 0xA831C66Du, 0xB00327C8u, 0xBF597FC7u,
        0xC6E00BF3u, 0xD5A79147u, 0x06CA6351u, 0x14292967u,
        0x27B70A85u, 0x2E1B2138u, 0x4D2C6DFCu, 0x53380D13u,
        0x650A7354u, 0x766A0ABBu, 0x81C2C92Eu, 0x92722C85u,
        0xA2BFE8A1u, 0xA81A664Bu, 0xC24B8B70u, 0xC76C51A3u,
        0xD192E819u, 0xD6990624u, 0xF40E3585u, 0x106AA070u,
        0x19A4C116u, 0x1E376C08u, 0x2748774Cu, 0x34B0BCB5u,
        0x391C0CB3u, 0x4ED8AA4Au, 0x5B9CCA4Fu, 0x682E6FF3u,
        0x748F82EEu, 0x78A5636Fu, 0x84C87814u, 0x8CC70208u,
        0x90BEFFFAu, 0xA4506CEBu, 0xBEF9A3F7u, 0xC67178F2u,
    )

    private const val SHA256_ADJUSTMENT = 0xC9DC06A7u
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80u
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0u

    private val SHA256_BLOCK_CONSTANTS = UIntArray(64) { i ->
        if (i == 14) SHA256_ADJUSTMENT else SHA256_ROUND_CONSTANTS[i]
    }

    private val CS64_COEFFICIENTS = arrayOf(
        0xE82E91B1u to 0xB32700D0u,
        0x44DE24C6u to 0x88DFF51Du,
        0x3BEB65BCu to 0x29514038u,
        0xC89C5933u to 0xB328CBDFu,
        0x8D1EC211u to 0xD405B4D5u,
        0x314EF5D5u to 0x26E55F3Cu,
        0xE92491B1u to 0x607801C6u,
        0xF0A5B9D5u to 0x82B2C1FBu,
        0x06064CF3u to 0xFA51A3DAu,
        0xDA79FA60u to 0x207CC464u,
        0xBED20560u to 0x3C3C74F3u,
        0x89F9C9F8u to 0xD2D14B61u,
        0x35FA38C6u to 0xBB04A2C1u,
        0xCB49E3C6u to 0xC5626167u,
    )

    private const val CS64_FACTOR = 0x82893933u
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1Au
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000u

    fun currentUnixSeconds(): Double = System.currentTimeMillis() / 1000.0

    fun resetClockSkew() {
        clockSkewSeconds = 0.0
    }

    fun parseRfc2616Date(dateStr: String): Double? {
        val trimmed = dateStr.trim()
        if (trimmed.isEmpty()) return null
        val patterns = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (pattern in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = true
                }
                val parsed = sdf.parse(trimmed)
                if (parsed != null) return parsed.time / 1000.0
            }
        }
        return null
    }

    fun adjustClockSkewFromDateHeader(
        dateHeader: String?,
        nowUnixSeconds: Double = currentUnixSeconds(),
    ): Boolean {
        val serverEpoch = dateHeader?.let(::parseRfc2616Date) ?: return false
        clockSkewSeconds = serverEpoch - nowUnixSeconds
        return true
    }

    fun generateMuid(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.toHexUpper()
    }

    fun generateSecMsGecV2(unixSeconds: Double = currentUnixSeconds()): String {
        val effectiveSeconds = if (unixSeconds == currentUnixSeconds()) {
            unixSeconds + clockSkewSeconds
        } else {
            // When explicit timestamp is passed in tests, still honor clockSkewSeconds when non-zero
            // only if needed? Wait: SPEC §3.2.3 says floor(unixSeconds + clockSkewSeconds + 11644473600.0)
            unixSeconds + clockSkewSeconds
        }
        val baseTicks = floor(effectiveSeconds + WIN_EPOCH_SECONDS).toLong()
        val quantizedTicks = baseTicks - Math.floorMod(baseTicks, 300L)
        val fileTime = quantizedTicks * TICKS_PER_SECOND
        val data = "${fileTime}$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)

        val shaDigest = sha256Digest(data)
        val (cs0, cs1) = cs64Digest(data, shaDigest)
        val cs64Bytes = ByteArray(8)
        ByteBuffer.wrap(cs64Bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(cs0.toInt())
            putInt(cs1.toInt())
        }
        return "${cs64Bytes.toHexUpper()}-${shaDigest.toHexUpper()}"
    }

    private fun rotr(value: UInt, bits: Int): UInt =
        (value shr bits) or (value shl (32 - bits))

    private fun rol16(value: UInt): UInt =
        (value shl 16) or (value shr 16)

    private fun sigma0(value: UInt): UInt =
        rotr(value, 7) xor rotr(value, 18) xor (value shr 3)

    private fun sigma1(value: UInt): UInt =
        rotr(value, 17) xor rotr(value, 19) xor (value shr 10)

    private fun bigSigma0(value: UInt): UInt =
        rotr(value, 2) xor rotr(value, 13) xor rotr(value, 22)

    private fun bigSigma1(value: UInt): UInt =
        rotr(value, 6) xor rotr(value, 11) xor rotr(value, 25)

    private fun u32be(bytes: ByteArray, offset: Int): UInt =
        ((bytes[offset].toUInt() and 0xFFu) shl 24) or
            ((bytes[offset + 1].toUInt() and 0xFFu) shl 16) or
            ((bytes[offset + 2].toUInt() and 0xFFu) shl 8) or
            (bytes[offset + 3].toUInt() and 0xFFu)

    private fun u32be3(bytes: ByteArray, offset: Int): UInt =
        ((bytes[offset].toUInt() and 0xFFu) shl 16) or
            ((bytes[offset + 1].toUInt() and 0xFFu) shl 8) or
            (bytes[offset + 2].toUInt() and 0xFFu)

    private fun u32le(bytes: ByteArray, offset: Int): UInt =
        (bytes[offset].toUInt() and 0xFFu) or
            ((bytes[offset + 1].toUInt() and 0xFFu) shl 8) or
            ((bytes[offset + 2].toUInt() and 0xFFu) shl 16) or
            ((bytes[offset + 3].toUInt() and 0xFFu) shl 24)

    private fun sha256Rounds(state: UIntArray, words: UIntArray, firstRound: Int = 0): UIntArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
        for (idx in firstRound until 64) {
            val ch = g xor (e and (f xor g))
            val maj = (a and b) or (c and (a or b))
            val t1 = h + bigSigma1(e) + ch + constants[idx] + words[idx]
            val t2 = bigSigma0(a) + maj
            h = g
            g = f
            f = e
            e = d + t1
            d = c
            c = b
            b = a
            a = t1 + t2
        }
        return uintArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun expandSchedule(words: UIntArray, firstWord: Int) {
        for (idx in firstWord until 64) {
            words[idx] = sigma1(words[idx - 2]) + words[idx - 7] + sigma0(words[idx - 15]) + words[idx - 16]
        }
    }

    private fun sha256Init(head7: ByteArray): UIntArray {
        val words = UIntArray(64)
        words[14] = u32be3(head7, 0)
        words[15] = u32be(head7, 3)
        for (idx in 16 until 30) {
            var value = SHA256_SCHEDULE[idx - 16]
            if (idx - 2 >= 14) {
                value += if (idx == 16) {
                    sigma1(words[idx - 2]) xor SHA256_SIGMA1_ADJUSTMENT
                } else {
                    sigma1(words[idx - 2])
                }
            }
            if (idx - 7 >= 14) {
                value += words[idx - 7]
            }
            if (idx - 15 >= 14) {
                value += if (idx == 29) {
                    sigma0(words[idx - 15]) xor SHA256_SIGMA0_ADJUSTMENT
                } else {
                    sigma0(words[idx - 15])
                }
            }
            words[idx] = value
        }
        words[30] = sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
            SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14]
        expandSchedule(words, 31)
        val working = sha256Rounds(SHA256_STATE, words, 14)
        return UIntArray(8) { i -> SHA256_INITIAL[i] + working[i] }
    }

    internal fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token payload must contain at least 7 bytes." }
        val totalLen = 57 + data.size
        val zeroPadLen = Math.floorMod(55 - totalLen, 64)
        val tailLen = (data.size - 7) + 1 + zeroPadLen + 8
        val padded = ByteArray(tailLen)
        System.arraycopy(data, 7, padded, 0, data.size - 7)
        padded[data.size - 7] = 0x80.toByte()
        ByteBuffer.wrap(padded, tailLen - 8, 8).order(ByteOrder.BIG_ENDIAN).putLong(totalLen.toLong() * 8L)

        var state = sha256Init(data.copyOfRange(0, 7))
        val words = UIntArray(64)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                words[i] = u32be(padded, offset + i * 4)
            }
            expandSchedule(words, 16)
            val working = sha256Rounds(state, words, 0)
            state = UIntArray(8) { i -> state[i] + working[i] }
            offset += 64
        }

        val out = ByteArray(32)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        for (word in state) {
            outBuf.putInt(word.toInt())
        }
        return out
    }

    private fun wordsLe4Even(data: ByteArray): UIntArray {
        val padBytes = Math.floorMod(-data.size, 4)
        val padded = ByteArray(data.size + padBytes)
        System.arraycopy(data, 0, padded, 0, data.size)
        var wordCount = padded.size / 4
        if (wordCount % 2 != 0) wordCount += 1
        return UIntArray(wordCount) { idx ->
            val off = idx * 4
            if (off + 4 <= padded.size) u32le(padded, off) else 0u
        }
    }

    internal fun cs64Digest(data: ByteArray, shaDigest: ByteArray): Pair<UInt, UInt> {
        val keyA = u32le(shaDigest, 0) or 1u
        val keyB = u32le(shaDigest, 4) or 1u
        val factorA = keyA * CS64_FACTOR
        val factorB = keyB * CS64_FACTOR

        val prefixed = ByteArray(data.size + 1)
        prefixed[0] = 0
        System.arraycopy(data, 0, prefixed, 1, data.size)
        val dataWords = wordsLe4Even(prefixed)

        val totalTerms = CS64_COEFFICIENTS.size + dataWords.size
        val terms = UIntArray(totalTerms)
        val offsets = UIntArray(totalTerms)

        for (i in CS64_COEFFICIENTS.indices) {
            val (coeff, off) = CS64_COEFFICIENTS[i]
            val factor = if (i % 2 == 0) factorA else factorB
            terms[i] = coeff * factor
            offsets[i] = off
        }
        for (i in dataWords.indices) {
            val word = dataWords[i]
            val idx = CS64_COEFFICIENTS.size + i
            var term = word * (if (i % 2 == 0) keyA else keyB)
            var off = rol16(word) * (if (i % 2 == 0) 0xEF0569FBu else 0xC31713DBu)
            if (i == 0) {
                term += CS64_ADJUSTMENT0 * factorA
                off += CS64_ADJUSTMENT1
            }
            terms[idx] = term
            offsets[idx] = off
        }

        var swapAcc = 0u
        var swapLast = 0u
        var state = 0u
        var acc = 0u

        var idx = 0
        while (idx < totalTerms) {
            val x = terms[idx]
            val y = terms[idx + 1]
            var t = rol16(offsets[idx] + x)
            var q = t * 0x76F50F34u
            swapAcc += rol16(q) * 0xC3EFEA97u + q

            t = rol16(offsets[idx + 1] + y)
            q = t * 0x1881CE3Cu
            swapLast = rol16(q) * 0x35BD1EC9u + q
            swapAcc += swapLast

            state = state * keyA + x
            state = rol16(state) * 0xCF98B111u
            state = rol16(state) * 0x87085B9Fu
            state = rol16(state) * 0x12CEB96Du
            state = rol16(state) * 0x257E1D83u
            acc += state

            t = state * keyB + y
            t = rol16(t) * 0xA27416F5u
            t = rol16(t) * 0xD38396FFu
            state = rol16(rol16(t) * 0x7C932B89u) * 0xBFA49F69u
            acc += state
            idx += 2
        }
        return (swapLast xor state) to (swapAcc xor acc)
    }

    private fun ByteArray.toHexUpper(): String {
        val hex = "0123456789ABCDEF"
        val out = CharArray(size * 2)
        for (i in indices) {
            val b = this[i].toInt() and 0xFF
            out[i * 2] = hex[b ushr 4]
            out[i * 2 + 1] = hex[b and 0x0F]
        }
        return String(out)
    }
}

internal object EdgeTtsClient {
    const val PREF_EDGE_VOICE = "tts_edge_voice"
    const val DEFAULT_EDGE_VOICE = "en-IN-NeerjaNeural"

    private const val EDGE_WS_BASE =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    private const val EDGE_VOICES_URL =
        "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/voices/list?trustedclienttoken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}"
    private const val ORIGIN_HEADER = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"

    val DEFAULT_EDGE_VOICES: List<EdgeVoiceInfo> = listOf(
        EdgeVoiceInfo("en-IN-NeerjaNeural", "Neerja · Indian English (Female)", "en-IN"),
        EdgeVoiceInfo("en-IN-PrabhatNeural", "Prabhat · Indian English (Male)", "en-IN"),
        EdgeVoiceInfo("hi-IN-SwaraNeural", "Swara · Hindi (Female)", "hi-IN"),
        EdgeVoiceInfo("hi-IN-MadhurNeural", "Madhur · Hindi (Male)", "hi-IN"),
        EdgeVoiceInfo("en-US-EmmaMultilingualNeural", "Emma · Multilingual (Female)", "en-US"),
        EdgeVoiceInfo("en-US-AriaNeural", "Aria · US English (Female)", "en-US"),
        EdgeVoiceInfo("en-US-GuyNeural", "Guy · US English (Male)", "en-US"),
        EdgeVoiceInfo("en-GB-SoniaNeural", "Sonia · UK English (Female)", "en-GB"),
    )

    @Volatile
    private var cachedVoices: List<EdgeVoiceInfo> = DEFAULT_EDGE_VOICES

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun availableVoices(): List<EdgeVoiceInfo> = cachedVoices

    fun selectedEdgeVoice(context: Context): String {
        val raw = IslandAppearance.prefs(context).getString(PREF_EDGE_VOICE, DEFAULT_EDGE_VOICE)
        return raw?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_EDGE_VOICE
    }

    fun selectEdgeVoice(context: Context, voiceName: String): Boolean {
        val clean = voiceName.trim()
        if (clean.isEmpty()) return false
        IslandAppearance.prefs(context).edit().putString(PREF_EDGE_VOICE, clean).apply()
        return true
    }

    fun buildEdgeWebSocketUrl(
        connectionId: String = UUID.randomUUID().toString().replace("-", ""),
        unixSeconds: Double = EdgeTtsDrm.currentUnixSeconds(),
    ): String {
        val token = EdgeTtsDrm.generateSecMsGecV2(unixSeconds)
        return "$EDGE_WS_BASE?TrustedClientToken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$token" +
            "&Sec-MS-GEC-Version=${EdgeTtsDrm.SEC_MS_GEC_VERSION}"
    }

    fun xmlEscape(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> if (!ch.isISOControl() || ch == '\n' || ch == '\t') sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildSsml(text: String, voiceName: String, speed: Float): String {
        val pct = ((speed - 1.0f) * 100f).roundToInt().coerceIn(-50, 100)
        val rate = if (pct >= 0) "+${pct}%" else "${pct}%"
        val safeVoice = xmlEscape(voiceName.trim().ifEmpty { DEFAULT_EDGE_VOICE })
        val safeText = xmlEscape(text.trim())
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$safeVoice'>" +
            "<prosody pitch='+0Hz' rate='$rate' volume='+0%'>$safeText</prosody>" +
            "</voice></speak>"
    }

    private fun edgeHeadersBuilder(): Request.Builder = Request.Builder()
        .header("Origin", ORIGIN_HEADER)
        .header("User-Agent", USER_AGENT)
        .header("Cookie", "muid=${EdgeTtsDrm.generateMuid()};")
        .header("Pragma", "no-cache")
        .header("Cache-Control", "no-cache")

    private suspend inline fun <T> executeCancellable(
        call: okhttp3.Call,
        crossinline onResponse: (Response) -> T,
    ): T {
        val job = currentCoroutineContext()[Job]
        val cancelHook = job?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { call.cancel() }
        }
        return try {
            call.execute().use { resp -> onResponse(resp) }
        } catch (e: IOException) {
            if (call.isCanceled() || !currentCoroutineContext().isActive) {
                throw CancellationException("Edge TTS HTTP call cancelled", e)
            }
            throw e
        } finally {
            cancelHook?.dispose()
        }
    }

    suspend fun fetchEdgeVoices(client: OkHttpClient = httpClient): List<EdgeVoiceInfo> =
        withContext(Dispatchers.IO) {
            val req = edgeHeadersBuilder()
                .url(EDGE_VOICES_URL)
                .get()
                .build()
            val call = client.newCall(req)
            executeCancellable(call) { resp ->
                if (!resp.isSuccessful) {
                    throw RemoteTtsException(resp.code, "Edge voices fetch failed (HTTP ${resp.code}).")
                }
                val body = resp.body?.string().orEmpty()
                val arr = JSONArray(body)
                val parsed = ArrayList<EdgeVoiceInfo>(arr.length())
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val shortName = obj.optString("ShortName").trim()
                    val locale = obj.optString("Locale").trim()
                    if (shortName.isEmpty() || !seen.add(shortName)) continue
                    if (locale.startsWith("en-", ignoreCase = true) ||
                        locale.startsWith("hi-", ignoreCase = true)
                    ) {
                        val friendly = obj.optString("FriendlyName")
                            .ifBlank { obj.optString("LocalName") }
                            .ifBlank { shortName }
                        parsed += EdgeVoiceInfo(shortName, friendly, locale)
                    }
                }
                val merged = (DEFAULT_EDGE_VOICES + parsed)
                    .distinctBy { it.name }
                cachedVoices = merged
                merged
            }
        }

    suspend fun synthesizeMp3(
        text: String,
        voiceName: String,
        speed: Float,
        client: OkHttpClient = httpClient,
    ): ByteArray {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty()) { "Cannot synthesize empty text." }
        return try {
            synthesizeOnce(cleanText, voiceName, speed, client)
        } catch (e: RemoteTtsException) {
            if (e.statusCode == 403) {
                synthesizeOnce(cleanText, voiceName, speed, client)
            } else {
                throw e
            }
        }
    }

    private suspend fun synthesizeOnce(
        text: String,
        voiceName: String,
        speed: Float,
        client: OkHttpClient,
    ): ByteArray = suspendCancellableCoroutine { cont ->
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val wssUrl = buildEdgeWebSocketUrl(connectionId = connectionId)
        val okHttpUrl = wssUrl.replaceFirst("wss://", "https://").replaceFirst("ws://", "http://")
        val request = edgeHeadersBuilder().url(okHttpUrl).build()

        val audioBuffer = ByteArrayOutputStream()
        val finished = AtomicBoolean(false)
        val timestamp = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(java.util.Date())

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val speechConfig = "X-Timestamp:$timestamp\r\n" +
                        "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                    val ssmlMsg = "X-RequestId:$connectionId\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:$timestamp\r\n" +
                        "Path:ssml\r\n\r\n" +
                        buildSsml(text, voiceName, speed)
                    webSocket.send(speechConfig)
                    webSocket.send(ssmlMsg)
                }

                override fun onMessage(webSocket: WebSocket, textMsg: String) {
                    if (textMsg.contains("Path:turn.end")) {
                        if (finished.compareAndSet(false, true)) {
                            runCatching { webSocket.close(1000, "done") }
                            val bytes = audioBuffer.toByteArray()
                            if (bytes.isEmpty()) {
                                cont.resumeWithException(RemoteTtsException(502, "Edge Neural TTS returned empty audio."))
                            } else {
                                cont.resume(bytes)
                            }
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val raw = bytes.toByteArray()
                    if (raw.size < 2) return
                    val headerLen = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
                    if (headerLen <= 0 || 2 + headerLen > raw.size) return
                    val header = String(raw, 2, headerLen, Charsets.UTF_8)
                    if (header.contains("Path:audio", ignoreCase = true)) {
                        val payloadOffset = 2 + headerLen
                        if (payloadOffset < raw.size) {
                            synchronized(audioBuffer) {
                                audioBuffer.write(raw, payloadOffset, raw.size - payloadOffset)
                            }
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (finished.compareAndSet(false, true)) {
                        val bytes = audioBuffer.toByteArray()
                        if (bytes.isNotEmpty()) {
                            cont.resume(bytes)
                        } else {
                            cont.resumeWithException(
                                RemoteTtsException(code, "Edge Neural TTS closed ($code ${reason.ifBlank { "no audio" }}).")
                            )
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (finished.compareAndSet(false, true)) {
                        val code = response?.code ?: 0
                        if (code == 403) {
                            EdgeTtsDrm.adjustClockSkewFromDateHeader(response?.header("Date"))
                        }
                        val detail = response?.message?.takeIf { it.isNotBlank() }
                            ?: t.message
                            ?: "Edge Neural TTS connection failed."
                        val msg = if (code > 0) "Edge Neural TTS HTTP $code: $detail" else detail
                        cont.resumeWithException(RemoteTtsException(code, msg, t))
                    }
                }
            }
        )

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                runCatching { ws.cancel() }
            }
        }
    }
}

internal object CustomTtsClient {
    const val PREF_CUSTOM_ENDPOINT = "tts_custom_endpoint"
    const val PREF_CUSTOM_API_KEY_ENC = "tts_custom_api_key_enc"
    const val PREF_CUSTOM_MODEL = "tts_custom_model"
    const val PREF_CUSTOM_VOICE = "tts_custom_voice"
    const val PREF_CUSTOM_FORMAT = "tts_custom_format"

    const val DEFAULT_MODEL = "tts-1"
    const val DEFAULT_VOICE = "alloy"
    const val DEFAULT_FORMAT = "mp3"
    val SUPPORTED_FORMATS = setOf("mp3", "wav", "pcm")

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    @Volatile
    internal var vaultOverrideForTests: Vault? = null

    internal val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private fun resolveVault(context: Context): Vault =
        vaultOverrideForTests
            ?: (context.applicationContext as? TaskApp)?.vault
            ?: Vault()

    fun normalizeEndpointUrl(raw: String): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Custom TTS endpoint URL is required." }
        val lower = trimmed.lowercase(Locale.ROOT)
        require(lower.startsWith("http://") || lower.startsWith("https://")) {
            "Endpoint URL must start with http:// or https://."
        }
        val schemeEnd = trimmed.indexOf("://") + 3
        val authorityEnd = trimmed.indexOfAny(charArrayOf('/', '?', '#'), startIndex = schemeEnd)
            .let { if (it < 0) trimmed.length else it }
        val host = trimmed.substring(schemeEnd, authorityEnd).trim()
        require(host.isNotEmpty()) { "Endpoint URL is missing a valid host." }

        val queryIdx = trimmed.indexOfAny(charArrayOf('?', '#'))
        val basePart = if (queryIdx >= 0) trimmed.substring(0, queryIdx) else trimmed
        val suffixPart = if (queryIdx >= 0) trimmed.substring(queryIdx) else ""
        val normalizedBase = when {
            basePart.endsWith("/v1", ignoreCase = true) -> "$basePart/audio/speech"
            basePart.endsWith("/v1/", ignoreCase = true) -> "${basePart}audio/speech"
            else -> basePart
        }
        return normalizedBase + suffixPart
    }

    fun normalizeFormat(raw: String): String {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return if (lower in SUPPORTED_FORMATS) lower else DEFAULT_FORMAT
    }

    fun saveConfig(
        context: Context,
        endpoint: String,
        apiKey: String,
        model: String,
        voice: String,
        format: String,
        clearKey: Boolean = false,
    ): CustomTtsConfig {
        val cleanEndpoint = endpoint.trim()
        if (cleanEndpoint.isNotEmpty()) {
            normalizeEndpointUrl(cleanEndpoint)
        }
        val cleanModel = model.trim().ifEmpty { DEFAULT_MODEL }
        val cleanVoice = voice.trim().ifEmpty { DEFAULT_VOICE }
        val cleanFormat = normalizeFormat(format)
        val prefs = IslandAppearance.prefs(context)
        val editor = prefs.edit()
            .putString(PREF_CUSTOM_ENDPOINT, cleanEndpoint)
            .putString(PREF_CUSTOM_MODEL, cleanModel)
            .putString(PREF_CUSTOM_VOICE, cleanVoice)
            .putString(PREF_CUSTOM_FORMAT, cleanFormat)

        val trimmedKey = apiKey.trim()
        if (clearKey) {
            editor.remove(PREF_CUSTOM_API_KEY_ENC)
        } else if (trimmedKey.isNotEmpty()) {
            val sealed = resolveVault(context).seal(trimmedKey)
            editor.putString(PREF_CUSTOM_API_KEY_ENC, sealed)
        }
        editor.apply()
        return loadConfig(context)
    }

    fun loadConfig(context: Context): CustomTtsConfig {
        val prefs = IslandAppearance.prefs(context)
        val endpoint = prefs.getString(PREF_CUSTOM_ENDPOINT, "").orEmpty().trim()
        val model = prefs.getString(PREF_CUSTOM_MODEL, DEFAULT_MODEL).orEmpty().trim().ifEmpty { DEFAULT_MODEL }
        val voice = prefs.getString(PREF_CUSTOM_VOICE, DEFAULT_VOICE).orEmpty().trim().ifEmpty { DEFAULT_VOICE }
        val format = normalizeFormat(prefs.getString(PREF_CUSTOM_FORMAT, DEFAULT_FORMAT).orEmpty())
        val rawKey = loadApiKey(context)
        val hasKey = rawKey.isNotEmpty()
        val hint = if (hasKey) {
            if (rawKey.length >= 4) "••••${rawKey.takeLast(4)}" else "••••"
        } else {
            ""
        }
        return CustomTtsConfig(
            endpoint = endpoint,
            model = model,
            voice = voice,
            format = format,
            hasApiKey = hasKey,
            keyHint = hint,
        )
    }

    internal fun loadApiKey(context: Context): String {
        val enc = IslandAppearance.prefs(context).getString(PREF_CUSTOM_API_KEY_ENC, "").orEmpty()
        if (enc.isBlank()) return ""
        return runCatching { resolveVault(context).open(enc).trim() }.getOrDefault("")
    }

    fun buildRequestBodyJson(
        model: String,
        input: String,
        voice: String,
        format: String,
        speed: Float,
    ): String {
        val obj = JSONObject()
            .put("model", model.trim().ifEmpty { DEFAULT_MODEL })
            .put("input", input)
            .put("voice", voice.trim().ifEmpty { DEFAULT_VOICE })
            .put("response_format", normalizeFormat(format))
            .put("speed", speed.coerceIn(0.5f, 2.0f).toDouble())
        return obj.toString()
    }

    internal fun buildRequest(
        endpointUrl: String,
        apiKey: String,
        bodyJson: String,
    ): Request {
        val builder = Request.Builder()
            .url(endpointUrl)
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
        val cleanKey = apiKey.trim()
        if (cleanKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $cleanKey")
        }
        return builder.build()
    }

    internal fun parseErrorMessage(statusCode: Int, responseBody: String?): String {
        val raw = responseBody.orEmpty().trim()
        if (raw.isNotEmpty()) {
            val jsonMsg = runCatching {
                val root = JSONObject(raw)
                val errObj = root.optJSONObject("error")
                errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: root.optString("message").takeIf { it.isNotBlank() }
                    ?: root.optString("detail").takeIf { it.isNotBlank() }
            }.getOrNull()
            if (!jsonMsg.isNullOrBlank()) {
                return "Custom TTS HTTP $statusCode: $jsonMsg"
            }
            return "Custom TTS HTTP $statusCode: ${raw.take(180)}"
        }
        return "Custom TTS request failed (HTTP $statusCode)."
    }

    suspend fun synthesizeAudio(
        context: Context,
        text: String,
        speed: Float,
        client: OkHttpClient = httpClient,
    ): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        val url = normalizeEndpointUrl(cfg.endpoint)
        val apiKey = loadApiKey(context)
        val bodyJson = buildRequestBodyJson(
            model = cfg.model,
            input = text.trim(),
            voice = cfg.voice,
            format = cfg.format,
            speed = speed,
        )
        val req = buildRequest(url, apiKey, bodyJson)
        val call = client.newCall(req)
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { call.cancel() }
        }
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = runCatching { resp.body?.string() }.getOrNull()
                    throw RemoteTtsException(resp.code, parseErrorMessage(resp.code, errText))
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) {
                    throw RemoteTtsException(502, "Custom TTS returned empty audio.")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                val effectiveFormat = when {
                    contentType.contains("wav") || contentType.contains("wave") -> "wav"
                    contentType.contains("pcm") || contentType.contains("l16") -> "pcm"
                    contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
                    else -> cfg.format
                }
                bytes to effectiveFormat
            }
        } catch (e: IOException) {
            if (call.isCanceled() || !currentCoroutineContext().isActive) {
                throw CancellationException("Custom TTS cancelled", e)
            }
            throw e
        } finally {
            cancelHook?.dispose()
        }
    }
}

internal class ByteArrayMediaDataSource(
    private val data: ByteArray,
) : MediaDataSource() {
    override fun getSize(): Long = data.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0L || position >= data.size.toLong()) return -1
        if (size <= 0) return 0
        val available = (data.size.toLong() - position).coerceAtMost(size.toLong()).toInt()
        if (available <= 0) return -1
        System.arraycopy(data, position.toInt(), buffer, offset, available)
        return available
    }

    override fun close() = Unit
}

internal object RemoteAudioDecoder {
    private const val CODEC_TIMEOUT_US = 10_000L

    fun pcm16LeToMonoFloat(bytes: ByteArray, channels: Int = 1): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = bytes.size / (2 * ch)
        if (totalFrames <= 0) return FloatArray(0)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(totalFrames)
        if (ch == 1) {
            for (i in 0 until totalFrames) {
                out[i] = (buf.short.toFloat() / 32768.0f).coerceIn(-1.0f, 1.0f)
            }
        } else {
            for (i in 0 until totalFrames) {
                var sum = 0f
                for (c in 0 until ch) {
                    sum += buf.short.toFloat() / 32768.0f
                }
                out[i] = (sum / ch.toFloat()).coerceIn(-1.0f, 1.0f)
            }
        }
        return out
    }

    fun parseWav(bytes: ByteArray): DecodedPcm {
        require(bytes.size >= 44) { "Invalid WAV payload (too short)." }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        require(riff == "RIFF" && wave == "WAVE") { "Invalid WAV RIFF/WAVE header." }

        var audioFormat = 1
        var channels = 1
        var sampleRate = 24_000
        var bitsPerSample = 16
        var fmtFound = false
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            val chunkDataStart = pos + 8
            val available = (bytes.size - chunkDataStart).coerceAtLeast(0)
            val boundedSize = chunkSize.coerceAtMost(available.toLong()).toInt()
            when (chunkId) {
                "fmt " -> {
                    require(boundedSize >= 16) { "Invalid WAV fmt chunk." }
                    audioFormat = bb.getShort(chunkDataStart).toInt() and 0xFFFF
                    channels = (bb.getShort(chunkDataStart + 2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = bb.getInt(chunkDataStart + 4).coerceIn(8_000, 96_000)
                    bitsPerSample = bb.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                    fmtFound = true
                }
                "data" -> {
                    dataOffset = chunkDataStart
                    dataSize = boundedSize
                    break
                }
            }
            val paddedSize = chunkSize + (chunkSize and 1L)
            val nextPos = chunkDataStart.toLong() + paddedSize
            if (nextPos <= pos || nextPos > bytes.size) break
            pos = nextPos.toInt()
        }

        require(fmtFound && dataOffset >= 0 && dataSize > 0) { "WAV missing fmt or data chunk." }
        val payload = bytes.copyOfRange(dataOffset, dataOffset + dataSize)
        val samples = when {
            audioFormat == 1 && bitsPerSample == 16 -> pcm16LeToMonoFloat(payload, channels)
            audioFormat == 3 && bitsPerSample == 32 -> {
                val frames = payload.size / (4 * channels)
                val fbuf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += fbuf.float
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            else -> throw IllegalArgumentException("Unsupported WAV format=$audioFormat bits=$bitsPerSample.")
        }
        return DecodedPcm(samples = samples, sampleRate = sampleRate)
    }

    suspend fun decodeToMonoPcm(
        encoded: ByteArray,
        format: String,
        isCancelled: () -> Boolean = { false },
    ): DecodedPcm {
        val normalized = format.trim().lowercase(Locale.ROOT)
        return when (normalized) {
            "pcm" -> DecodedPcm(pcm16LeToMonoFloat(encoded, channels = 1), 24_000)
            "wav" -> parseWav(encoded)
            else -> decodeCompressedMediaCodec(encoded, isCancelled)
        }
    }

    private suspend fun decodeCompressedMediaCodec(
        encoded: ByteArray,
        isCancelled: () -> Boolean,
    ): DecodedPcm {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(ByteArrayMediaDataSource(encoded))
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            require(audioTrackIndex >= 0 && inputFormat != null) { "No audio track found in remote TTS response." }
            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                24_000
            }
            var channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }
            var pcmEncoding = if (inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val floatOut = ArrayList<Float>(encoded.size)
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (isCancelled()) throw CancellationException("Remote audio decode cancelled.")

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.get(chunk)
                            val mono = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                val frames = chunk.size / (4 * channelCount)
                                val fb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                                FloatArray(frames) {
                                    var sum = 0f
                                    for (c in 0 until channelCount) sum += fb.float
                                    (sum / channelCount.toFloat()).coerceIn(-1.0f, 1.0f)
                                }
                            } else {
                                pcm16LeToMonoFloat(chunk, channelCount)
                            }
                            for (s in mono) floatOut.add(s)
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            return DecodedPcm(
                samples = floatOut.toFloatArray(),
                sampleRate = sampleRate.coerceIn(8_000, 96_000),
            )
        } finally {
            codec?.let { c ->
                runCatching { c.stop() }
                runCatching { c.release() }
            }
            runCatching { extractor.release() }
        }
    }
}
