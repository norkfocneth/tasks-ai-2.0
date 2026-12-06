package dev.taskai

import android.app.Application
import android.media.AudioManager
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.HinglishTtsNormalizer
import dev.taskai.domain.TtsClauseBuffer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoicePackAndTtsTest {

    companion object {
        private val testKeys = ConcurrentHashMap<String, SecretKey>()
        private const val PROVIDER_NAME = "AndroidKeyStore"

        class TestKeyStoreSpi : KeyStoreSpi() {
            override fun engineGetKey(alias: String?, password: CharArray?): Key? = alias?.let { testKeys[it] }
            override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String?): Certificate? = null
            override fun engineGetCreationDate(alias: String?): Date? = null
            override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) {
                if (alias != null && key is SecretKey) testKeys[alias] = key
            }
            override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
            override fun engineDeleteEntry(alias: String?) { alias?.let { testKeys.remove(it) } }
            override fun engineAliases(): Enumeration<String> = Collections.enumeration(testKeys.keys)
            override fun engineContainsAlias(alias: String?): Boolean = alias != null && testKeys.containsKey(alias)
            override fun engineSize(): Int = testKeys.size
            override fun engineIsKeyEntry(alias: String?): Boolean = alias != null && testKeys.containsKey(alias)
            override fun engineIsCertificateEntry(alias: String?): Boolean = false
            override fun engineGetCertificateAlias(cert: Certificate?): String? = null
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        }

        class TestAesKeyGeneratorSpi : KeyGeneratorSpi() {
            private var alias: String? = null
            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) {
                alias = params?.let {
                    runCatching { it.javaClass.getMethod("getKeystoreAlias").invoke(it) as? String }.getOrNull()
                }
            }
            override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
            override fun engineGenerateKey(): SecretKey {
                val gen = KeyGenerator.getInstance("AES")
                gen.init(256)
                val key = gen.generateKey()
                alias?.let { testKeys[it] = key }
                return key
            }
        }

        @BeforeClass
        @JvmStatic
        fun installTestAndroidKeyStore() {
            if (Security.getProvider(PROVIDER_NAME) == null) {
                val provider = object : Provider(PROVIDER_NAME, 1.0, "Robolectric AES KeyStore") {
                    init {
                        put("KeyStore.$PROVIDER_NAME", TestKeyStoreSpi::class.java.name)
                        put("KeyGenerator.AES", TestAesKeyGeneratorSpi::class.java.name)
                    }
                }
                Security.insertProviderAt(provider, 1)
            }
        }

        @AfterClass
        @JvmStatic
        fun removeTestAndroidKeyStore() {
            Security.removeProvider(PROVIDER_NAME)
            testKeys.clear()
        }
    }

    private fun ctx(): Application = ApplicationProvider.getApplicationContext()

    private fun packsRoot(): File = File(ctx().filesDir, "voice_packs")

    @After
    fun tearDown() {
        EdgeTtsDrm.resetClockSkew()
        CustomTtsClient.vaultOverrideForTests = null
        VoicePackManager.audioSinkFactoryForTests = null
        runBlocking {
            VoicePackManager.releaseCachedTts()
            VoicePackManager.catalog.forEach { VoicePackManager.removePack(ctx(), it.id) }
            VoicePackManager.loadImportedSpecs(ctx()).forEach { VoicePackManager.removePack(ctx(), it.id) }
            File(ctx().filesDir, "voice_packs").deleteRecursively()
            LocalLlmEngine.minBytesOverrideForTests = null
            LocalLlmEngine.removeAllModels(ctx())
        }
        IslandAppearance.prefs(ctx()).edit().clear().commit()
        runCatching { (ctx() as? TaskApp)?.closeForTests() }
    }

    private fun createTarBz2(entries: List<Pair<String, ByteArray?>>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bzOut ->
            TarArchiveOutputStream(bzOut).use { tarOut ->
                tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, data) in entries) {
                    val entry = TarArchiveEntry(name)
                    if (data == null) {
                        tarOut.putArchiveEntry(entry)
                        tarOut.closeArchiveEntry()
                    } else {
                        entry.size = data.size.toLong()
                        tarOut.putArchiveEntry(entry)
                        tarOut.write(data)
                        tarOut.closeArchiveEntry()
                    }
                }
            }
        }
        return baos.toByteArray()
    }

    private fun createZip(entries: List<Pair<String, ByteArray?>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zipOut ->
            for ((name, data) in entries) {
                val entry = ZipEntry(name)
                zipOut.putNextEntry(entry)
                if (data != null) {
                    zipOut.write(data)
                }
                zipOut.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun installFakeKokoroPack() {
        val dir = File(packsRoot(), VoicePackManager.PACK_KOKORO).apply { mkdirs() }
        File(dir, "model.int8.onnx").writeBytes(byteArrayOf(0x08, 0x04, 0x05, 0x06))
        File(dir, "voices.bin").writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        File(dir, "tokens.txt").writeText("b 2\n")
        File(dir, "espeak-ng-data").apply { mkdirs() }.let {
            File(it, "phontab").writeBytes(byteArrayOf(1, 2, 3))
        }
    }

    private fun buildTestWav(sampleRate: Int, channels: Int, pcmSamples: ShortArray): ByteArray {
        val dataSize = pcmSamples.size * 2
        val out = ByteArray(44 + dataSize)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataSize)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1) // PCM
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * channels * 2)
        bb.putShort((channels * 2).toShort())
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataSize)
        for (s in pcmSamples) bb.putShort(s)
        return out
    }

    @Test
    fun catalogSpecsAndPreferenceDefaultsMatchContract() {
        val context = ctx()
        assertEquals(3, VoicePackManager.catalog.size)
        assertNull(VoicePackManager.specFor("vits-piper-hi_IN-priyamvada-medium"))
        assertNull(VoicePackManager.specFor("vits-piper-hi_IN-rohan-medium"))

        val supertonic = VoicePackManager.specFor(VoicePackManager.PACK_SUPERTONIC)!!
        assertEquals(PackKind.SUPERTONIC, supertonic.kind)
        assertEquals("123 MB", supertonic.sizeLabel)
        assertTrue(supertonic.url.contains("sherpa-onnx-supertonic-3-tts-int8"))

        val kitten = VoicePackManager.specFor(VoicePackManager.PACK_KITTEN_NANO)!!
        assertEquals(PackKind.KITTEN, kitten.kind)
        assertEquals("30 MB", kitten.sizeLabel)
        assertTrue(kitten.url.endsWith("kitten-nano-en-v0_8-int8.tar.bz2"))

        val kokoro = VoicePackManager.specFor(VoicePackManager.PACK_KOKORO)!!
        assertEquals("Kokoro 82M · Natural English Neural", kokoro.displayName)
        assertEquals(PackKind.KOKORO, kokoro.kind)
        assertEquals("en", kokoro.language)
        assertEquals("92 MB", kokoro.sizeLabel)
        assertTrue(kokoro.url.endsWith("kokoro-int8-en-v0_19.tar.bz2"))
        assertEquals(0, kokoro.defaultSpeakerId)

        assertEquals("auto", VoicePackManager.selectedPackId(context))
        assertFalse(VoicePackManager.isAnyPackDownloaded(context))
        assertFalse(VoicePackManager.selectPack(context, "unknown-pack"))
        assertFalse(VoicePackManager.selectPack(context, "vits-piper-hi_IN-priyamvada-medium"))
        assertEquals("auto", VoicePackManager.selectedPackId(context))

        assertTrue(VoicePackManager.selectPack(context, VoicePackManager.MODE_SYSTEM))
        assertEquals("system", VoicePackManager.selectedPackId(context))

        assertTrue(VoicePackManager.selectPack(context, VoicePackManager.MODE_EDGE_NEURAL))
        assertEquals("edge-neural", VoicePackManager.selectedPackId(context))
        assertTrue(VoicePackManager.activeTtsSummary(context).contains("Edge Neural"))

        assertTrue(VoicePackManager.selectPack(context, VoicePackManager.MODE_CUSTOM_API))
        assertEquals("custom-api", VoicePackManager.selectedPackId(context))
        assertTrue(VoicePackManager.activeTtsSummary(context).contains("Custom TTS API"))

        assertTrue(VoicePackManager.selectPack(context, kokoro.id))
        assertEquals(kokoro.id, VoicePackManager.selectedPackId(context))
    }

    @Test
    fun supertonicAndKittenResolveArtifactsAndBuildSherpaConfigs() {
        val context = ctx()

        // 1. Supertonic 7-file layout without tokens.txt
        val supertonicSpec = VoicePackManager.specFor(VoicePackManager.PACK_SUPERTONIC)!!
        val supertonicArchive = createTarBz2(
            listOf(
                "supertonic/duration_predictor.int8.onnx" to byteArrayOf(1),
                "supertonic/text_encoder.int8.onnx" to byteArrayOf(2),
                "supertonic/vector_estimator.int8.onnx" to byteArrayOf(3),
                "supertonic/vocoder.int8.onnx" to byteArrayOf(4),
                "supertonic/tts.json" to "{}".toByteArray(),
                "supertonic/unicode_indexer.bin" to byteArrayOf(5),
                "supertonic/voice.bin" to byteArrayOf(6),
            )
        )
        val supertonicTarget = VoicePackManager.packDir(context, supertonicSpec.id)
        val supertonicArtifacts = VoicePackManager.extractTarBz2ToPackDir(
            ByteArrayInputStream(supertonicArchive),
            supertonicTarget,
            supertonicSpec,
        )
        assertNull(supertonicArtifacts.tokensFile)
        assertEquals("duration_predictor.int8.onnx", supertonicArtifacts.durationPredictorFile?.name)
        assertEquals("vocoder.int8.onnx", supertonicArtifacts.vocoderFile?.name)
        assertTrue(VoicePackManager.isPackDownloaded(context, supertonicSpec.id))

        val supertonicCfg = VoicePackManager.buildOfflineTtsConfig(supertonicSpec, supertonicArtifacts, numThreads = 2)
        assertTrue(supertonicCfg.model.supertonic.durationPredictor.endsWith("duration_predictor.int8.onnx"))
        assertTrue(supertonicCfg.model.supertonic.textEncoder.endsWith("text_encoder.int8.onnx"))
        assertTrue(supertonicCfg.model.supertonic.vectorEstimator.endsWith("vector_estimator.int8.onnx"))
        assertTrue(supertonicCfg.model.supertonic.vocoder.endsWith("vocoder.int8.onnx"))
        assertTrue(supertonicCfg.model.supertonic.ttsJson.endsWith("tts.json"))
        assertTrue(supertonicCfg.model.supertonic.unicodeIndexer.endsWith("unicode_indexer.bin"))
        assertTrue(supertonicCfg.model.supertonic.voiceStyle.endsWith("voice.bin"))
        assertEquals(2, supertonicCfg.model.numThreads)

        // 2. KittenTTS Nano 5-param OfflineTtsKittenModelConfig
        val kittenSpec = VoicePackManager.specFor(VoicePackManager.PACK_KITTEN_NANO)!!
        val kittenArchive = createTarBz2(
            listOf(
                "kitten-nano/model.int8.onnx" to byteArrayOf(1, 2),
                "kitten-nano/voices.bin" to byteArrayOf(3, 4),
                "kitten-nano/tokens.txt" to "a 1\n".toByteArray(),
                "kitten-nano/espeak-ng-data/" to null,
                "kitten-nano/espeak-ng-data/phontab" to byteArrayOf(9),
            )
        )
        val kittenTarget = VoicePackManager.packDir(context, kittenSpec.id)
        val kittenArtifacts = VoicePackManager.extractTarBz2ToPackDir(
            ByteArrayInputStream(kittenArchive),
            kittenTarget,
            kittenSpec,
        )
        assertTrue(VoicePackManager.isPackDownloaded(context, kittenSpec.id))
        val kittenCfg = VoicePackManager.buildOfflineTtsConfig(kittenSpec, kittenArtifacts, numThreads = 2)
        assertTrue(kittenCfg.model.kitten.model.endsWith("model.int8.onnx"))
        assertTrue(kittenCfg.model.kitten.voices.endsWith("voices.bin"))
        assertTrue(kittenCfg.model.kitten.tokens.endsWith("tokens.txt"))
        assertTrue(kittenCfg.model.kitten.dataDir.endsWith("espeak-ng-data"))
        assertEquals(1.0f, kittenCfg.model.kitten.lengthScale, 0.001f)
    }

    @Test
    fun recursiveTarExtractionResolvesNestedArtifactsAndRejectsTraversal() {
        val context = ctx()
        val kokoro = VoicePackManager.specFor(VoicePackManager.PACK_KOKORO)!!

        // 1. Nested Kokoro archive extraction (with voices.bin)
        val kokoroBytes = createTarBz2(
            listOf(
                "kokoro-int8-en-v0_19/" to null,
                "kokoro-int8-en-v0_19/nested/" to null,
                "kokoro-int8-en-v0_19/nested/model.int8.onnx" to byteArrayOf(5, 6, 7, 8),
                "kokoro-int8-en-v0_19/voices.bin" to byteArrayOf(4, 3, 2, 1),
                "kokoro-int8-en-v0_19/tokens.txt" to "b 2\n".toByteArray(),
                "kokoro-int8-en-v0_19/espeak-ng-data/" to null,
                "kokoro-int8-en-v0_19/espeak-ng-data/phontab" to byteArrayOf(1),
            )
        )
        val kokoroTarget = VoicePackManager.packDir(context, kokoro.id)
        val kokoroArtifacts = VoicePackManager.extractTarBz2ToPackDir(
            ByteArrayInputStream(kokoroBytes),
            kokoroTarget,
            kokoro,
        )
        assertEquals("model.int8.onnx", kokoroArtifacts.modelFile?.name)
        assertEquals("voices.bin", kokoroArtifacts.voicesFile?.name)
        assertEquals("tokens.txt", kokoroArtifacts.tokensFile?.name)
        assertEquals("espeak-ng-data", kokoroArtifacts.espeakDataDir?.name)
        assertTrue(VoicePackManager.isPackDownloaded(context, kokoro.id))

        // 2. Kokoro without voices.bin is rejected
        val missingVoicesBytes = createTarBz2(
            listOf(
                "kokoro-int8-en-v0_19/model.int8.onnx" to byteArrayOf(5, 6, 7, 8),
                "kokoro-int8-en-v0_19/tokens.txt" to "b 2\n".toByteArray(),
            )
        )
        val missingErr = runCatching {
            VoicePackManager.extractTarBz2ToPackDir(
                ByteArrayInputStream(missingVoicesBytes),
                VoicePackManager.packDir(context, "missing-voices-check"),
                kokoro,
            )
        }.exceptionOrNull()
        assertNotNull(missingErr)

        // 3. Path traversal rejected without writing outside target
        val traversalBytes = createTarBz2(
            listOf(
                "../../escaped.txt" to "evil".toByteArray(),
            )
        )
        val outsideFile = File(context.filesDir, "escaped.txt")
        outsideFile.delete()
        val traversalErr = runCatching {
            VoicePackManager.extractTarBz2ToPackDir(
                ByteArrayInputStream(traversalBytes),
                VoicePackManager.packDir(context, "traversal-check"),
                kokoro,
            )
        }.exceptionOrNull()
        assertNotNull(traversalErr)
        assertTrue(traversalErr!!.message.orEmpty().contains("traversal", ignoreCase = true))
        assertFalse(outsideFile.exists())
    }

    @Test
    fun localVoiceImportSupportsZipAndTarBz2PersistsAndSurvivesCleanup() = runBlocking {
        val context = ctx()

        // 1. Zip import (Piper VITS auto-detected)
        val piperZip = createZip(
            listOf(
                "my_custom_piper/model.onnx" to byteArrayOf(1, 2, 3, 4),
                "my_custom_piper/tokens.txt" to "a 1\n".toByteArray(),
            )
        )
        val imported1 = VoicePackManager.importLocalVoiceStream(
            context = context,
            stream = ByteArrayInputStream(piperZip),
            fileNameHint = "My Custom Voice!.zip",
        )
        assertTrue(imported1.imported)
        assertTrue(imported1.downloaded)
        assertTrue(imported1.active)
        assertTrue(imported1.id.startsWith(VoicePackManager.LOCAL_PACK_PREFIX))
        assertTrue(imported1.id.length <= 40)
        assertEquals(PackKind.PIPER_VITS, imported1.kind)
        assertEquals(imported1.id, VoicePackManager.selectedPackId(context))
        assertTrue(VoicePackManager.isAnyPackDownloaded(context))

        // 2. Collision deduplication + tar.bz2 Kitten import
        val kittenTar = createTarBz2(
            listOf(
                "kitten/model.int8.onnx" to byteArrayOf(5, 6),
                "kitten/voices.bin" to byteArrayOf(7, 8),
                "kitten/tokens.txt" to "b 2\n".toByteArray(),
            )
        )
        val imported2 = VoicePackManager.importLocalVoiceStream(
            context = context,
            stream = ByteArrayInputStream(kittenTar),
            fileNameHint = "My Custom Voice!.tar.bz2",
        )
        assertNotEquals(imported1.id, imported2.id)
        assertTrue(imported2.id.endsWith("-2"))
        assertEquals(PackKind.KITTEN, imported2.kind)

        // 3. Zip path traversal is blocked cleanly without harming existing packs
        val evilZip = createZip(listOf("../../evil.txt" to "bad".toByteArray()))
        val traversalErr = runCatching {
            VoicePackManager.importLocalVoiceStream(
                context = context,
                stream = ByteArrayInputStream(evilZip),
                fileNameHint = "evil.zip",
            )
        }.exceptionOrNull()
        assertNotNull(traversalErr)
        assertTrue(traversalErr!!.message.orEmpty().contains("traversal", ignoreCase = true))
        assertFalse(File(context.filesDir, "evil.txt").exists())

        // 4. clearLegacyVoicePacks preserves imported_voices.json and registered local-* dirs, deletes junk
        val junkDir = File(packsRoot(), "local-unregistered-junk").apply { mkdirs() }
        File(junkDir, "junk.txt").writeText("junk")
        VoicePackManager.clearLegacyVoicePacks(context)
        assertFalse(junkDir.exists())
        assertTrue(File(packsRoot(), VoicePackManager.IMPORTED_METADATA_FILE).isFile)
        assertTrue(VoicePackManager.isPackDownloaded(context, imported1.id))
        assertTrue(VoicePackManager.isPackDownloaded(context, imported2.id))

        // 5. Imported pack routes even when zero built-in catalog packs are downloaded
        val route = VoicePackManager.resolveRoute(context, "Hello Task AI.")
        assertNotNull(route)
        assertEquals(imported2.id, route!!.spec.id)

        // 6. removePack deletes local pack and updates imported_voices.json
        VoicePackManager.removePack(context, imported2.id)
        assertFalse(VoicePackManager.isPackDownloaded(context, imported2.id))
        assertFalse(VoicePackManager.loadImportedSpecs(context).any { it.id == imported2.id })
        assertTrue(VoicePackManager.loadImportedSpecs(context).any { it.id == imported1.id })
    }

    @Test
    fun downloadSpecValidatesHttp2xxCancellationCleanupAndAtomicInstall() = runBlocking {
        val context = ctx()
        val kokoro = VoicePackManager.specFor(VoicePackManager.PACK_KOKORO)!!
        val validTarBz2 = createTarBz2(
            listOf(
                "kokoro-int8-en-v0_19/model.int8.onnx" to byteArrayOf(5, 6, 7, 8),
                "kokoro-int8-en-v0_19/voices.bin" to byteArrayOf(4, 3, 2, 1),
                "kokoro-int8-en-v0_19/tokens.txt" to "b 2\n".toByteArray(),
                "kokoro-int8-en-v0_19/espeak-ng-data/" to null,
                "kokoro-int8-en-v0_19/espeak-ng-data/phontab" to byteArrayOf(1),
            )
        )
        val slowStarted = CountDownLatch(1)
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-voicepack-http") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        when (path) {
                            "/404" -> {
                                val msg = "Not Found".toByteArray()
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(msg)
                            }
                            "/slow" -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: 4096\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(byteArrayOf(0x42, 0x5A, 0x68, 0x39))
                                out.flush()
                                slowStarted.countDown()
                                try {
                                    repeat(40) {
                                        Thread.sleep(60)
                                        out.write(byteArrayOf(1, 2, 3, 4))
                                        out.flush()
                                    }
                                } catch (_: Exception) {
                                }
                            }
                            "/valid-kokoro" -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${validTarBz2.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(validTarBz2)
                            }
                        }
                        runCatching { out.flush() }
                    }
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"

            val err404 = runCatching {
                VoicePackManager.downloadSpec(context, kokoro, "$base/404") {}
            }.exceptionOrNull()
            assertNotNull(err404)
            assertTrue(err404!!.message.orEmpty().contains("HTTP 404"))

            val cancelJob = launch(Dispatchers.IO) {
                VoicePackManager.downloadSpec(context, kokoro, "$base/slow") {}
            }
            assertTrue(slowStarted.await(3, TimeUnit.SECONDS))
            VoicePackManager.cancelDownload()
            cancelJob.join()
            assertTrue(cancelJob.isCancelled)
            val tmpLeftovers = packsRoot().listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue("Expected no .tmp leftovers, found $tmpLeftovers", tmpLeftovers.isEmpty())
            assertFalse(VoicePackManager.isPackDownloaded(context, kokoro.id))

            val progressEvents = mutableListOf<Int>()
            VoicePackManager.downloadSpec(context, kokoro, "$base/valid-kokoro") { progressEvents += it }
            assertEquals(100, progressEvents.last())
            assertTrue(VoicePackManager.isPackDownloaded(context, kokoro.id))

            VoicePackManager.selectPack(context, kokoro.id)
            assertTrue(VoicePackManager.availablePacks(context).first { it.id == kokoro.id }.active)
            VoicePackManager.removePack(context, kokoro.id)
            assertFalse(VoicePackManager.isPackDownloaded(context, kokoro.id))
            assertEquals("auto", VoicePackManager.selectedPackId(context))
        } finally {
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun edgeTtsDrmGoldenVectorsClockSkewAndSsmlEscaping() {
        EdgeTtsDrm.resetClockSkew()
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeTtsDrm.generateSecMsGecV2(1_700_000_000.0),
        )
        val windowMid = EdgeTtsDrm.generateSecMsGecV2(1_700_000_100.0)
        val windowEnd = EdgeTtsDrm.generateSecMsGecV2(1_700_000_399.0)
        assertEquals(
            "0919602B5750900A-EC9DD394F23CB5635CF62A0E8E24136DCD32B26D10C543B10082E482D7516397",
            windowMid,
        )
        assertEquals(windowMid, windowEnd)
        assertEquals(
            "73C7C85FE76CF347-452672184D494A9F80E179C2FBFEE2E98480C4D4AAFC1F4A577E43B023BEEEC9",
            EdgeTtsDrm.generateSecMsGecV2(1_700_000_400.0),
        )

        // Clock skew adjustment from RFC 2616 Date header shifts effective timestamp cleanly
        assertTrue(
            EdgeTtsDrm.adjustClockSkewFromDateHeader(
                dateHeader = "Tue, 14 Nov 2023 22:20:00 GMT", // 1_700_000_400
                nowUnixSeconds = 1_700_000_000.0,
            )
        )
        assertEquals(400.0, EdgeTtsDrm.clockSkewSeconds, 1.0)
        assertEquals(
            "73C7C85FE76CF347-452672184D494A9F80E179C2FBFEE2E98480C4D4AAFC1F4A577E43B023BEEEC9",
            EdgeTtsDrm.generateSecMsGecV2(1_700_000_000.0),
        )
        EdgeTtsDrm.resetClockSkew()

        // SSML XML escaping and rate formatting
        val ssml = EdgeTtsClient.buildSsml("A & B <tag> 'hi' \"there\"", "en-IN-NeerjaNeural", 1.15f)
        assertTrue(ssml.contains("A &amp; B &lt;tag&gt; &apos;hi&apos; &quot;there&quot;"))
        assertTrue(ssml.contains("rate='+15%'"))
        assertTrue(ssml.contains("voice name='en-IN-NeerjaNeural'"))
    }

    @Test
    fun customTtsClientVaultSealingRequestConstructionAndDiagnosticErrors() = runBlocking {
        val context = ctx()
        val secretKey = "sk-test-secret-9876"

        // Endpoint normalization
        assertEquals(
            "http://192.168.1.50:8880/v1/audio/speech",
            CustomTtsClient.normalizeEndpointUrl("http://192.168.1.50:8880/v1"),
        )
        assertEquals(
            "https://api.example.com/v1/audio/speech",
            CustomTtsClient.normalizeEndpointUrl("https://api.example.com/v1/"),
        )
        assertEquals(
            "https://api.example.com/custom/tts",
            CustomTtsClient.normalizeEndpointUrl("https://api.example.com/custom/tts"),
        )
        assertNotNull(runCatching { CustomTtsClient.normalizeEndpointUrl("ftp://invalid") }.exceptionOrNull())

        // Redirects disabled for Authorization header security
        assertFalse(CustomTtsClient.httpClient.followRedirects)
        assertFalse(CustomTtsClient.httpClient.followSslRedirects)

        // Vault sealing never stores plaintext key
        val saved = CustomTtsClient.saveConfig(
            context = context,
            endpoint = "http://127.0.0.1:8880/v1",
            apiKey = secretKey,
            model = "kokoro",
            voice = "af_bella",
            format = "wav",
            clearKey = false,
        )
        assertTrue(saved.hasApiKey)
        assertEquals("••••9876", saved.keyHint)
        val rawStored = IslandAppearance.prefs(context).getString(CustomTtsClient.PREF_CUSTOM_API_KEY_ENC, "").orEmpty()
        assertTrue(rawStored.isNotEmpty())
        assertFalse("Stored encrypted key must not contain plaintext", rawStored.contains(secretKey))

        // Request body JSON + Authorization header
        val bodyJson = CustomTtsClient.buildRequestBodyJson("kokoro", "Hello!", "af_bella", "wav", 1.06f)
        val parsed = JSONObject(bodyJson)
        assertEquals("kokoro", parsed.getString("model"))
        assertEquals("Hello!", parsed.getString("input"))
        assertEquals("af_bella", parsed.getString("voice"))
        assertEquals("wav", parsed.getString("response_format"))
        assertEquals(1.06, parsed.getDouble("speed"), 0.01)

        val req = CustomTtsClient.buildRequest("http://127.0.0.1:8880/v1/audio/speech", secretKey, bodyJson)
        assertEquals("Bearer $secretKey", req.header("Authorization"))

        // WAV parsing + stereo-to-mono downmix
        val stereoWav = buildTestWav(
            sampleRate = 24_000,
            channels = 2,
            pcmSamples = shortArrayOf(16384, -16384, 32767, 0),
        )
        val decoded = RemoteAudioDecoder.parseWav(stereoWav)
        assertEquals(24_000, decoded.sampleRate)
        assertEquals(2, decoded.samples.size)
        assertEquals(0.0f, decoded.samples[0], 0.001f)
        assertEquals(0.5f, decoded.samples[1], 0.01f)

        // Loopback HTTP 401/500 error parsing + strict diagnostic testVoiceSource failure
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-custom-tts-http") {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            reader.read(buf, 0, contentLen)
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        when (path) {
                            "/fail-401/audio/speech", "/v1/audio/speech" -> {
                                val err = """{"error":{"message":"Invalid API key"}}""".toByteArray()
                                out.write("HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nContent-Length: ${err.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(err)
                            }
                            "/ok-wav" -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${stereoWav.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(stereoWav)
                            }
                        }
                        runCatching { out.flush() }
                    }
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            CustomTtsClient.saveConfig(context, "$base/v1", secretKey, "kokoro", "af_bella", "wav")
            val diagFail = VoicePackManager.testVoiceSource(context, VoicePackManager.MODE_CUSTOM_API)
            assertFalse("testVoiceSource must fail strictly on HTTP 401", diagFail.success)
            assertTrue(diagFail.message.contains("Invalid API key") || diagFail.message.contains("401"))

            // Valid WAV download returns expected bytes + wav format
            CustomTtsClient.saveConfig(context, "$base/ok-wav", secretKey, "kokoro", "af_bella", "wav")
            val (audioBytes, fmt) = CustomTtsClient.synthesizeAudio(context, "Hello", 1.0f)
            assertEquals("wav", fmt)
            assertArrayEquals(stereoWav, audioBytes)
        } finally {
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun normalizationRoutingThreadBudgetAndClauseCoalescingFollowRules() = runBlocking {
        val context = ctx()
        installFakeKokoroPack()

        val hinglishText = "Arre yaar, kal 10 baje mera OS exam hai."
        val englishText = "Your OS exam is tomorrow at 10 AM."
        val devanagariText = "कल सुबह 10 बजे आपका एग्जाम है।"

        // 1. Auto mode routes both Roman Hinglish & English to Kokoro with zero Devanagari
        VoicePackManager.selectPack(context, VoicePackManager.MODE_AUTO)
        val hinglishRoute = VoicePackManager.resolveRoute(context, hinglishText)!!
        assertEquals(PackKind.KOKORO, hinglishRoute.spec.kind)
        assertFalse(
            "Kokoro route must NEVER contain Devanagari: ${hinglishRoute.normalizedText}",
            HinglishTtsNormalizer.hasDevanagari(hinglishRoute.normalizedText),
        )

        val enRoute = VoicePackManager.resolveRoute(context, englishText)!!
        assertEquals(PackKind.KOKORO, enRoute.spec.kind)
        assertFalse(HinglishTtsNormalizer.hasDevanagari(enRoute.normalizedText))

        // Devanagari text gracefully falls back to System TTS (null route) for offline packs
        assertNull(VoicePackManager.resolveRoute(context, devanagariText))

        // Remote modes bypass offline resolveRoute (handled by RemoteTtsClient directly)
        VoicePackManager.selectPack(context, VoicePackManager.MODE_EDGE_NEURAL)
        assertNull(VoicePackManager.resolveRoute(context, englishText))
        VoicePackManager.selectPack(context, VoicePackManager.MODE_CUSTOM_API)
        assertNull(VoicePackManager.resolveRoute(context, englishText))

        // 2. Explicit Kokoro selected on Hinglish text -> still NO Devanagari
        VoicePackManager.selectPack(context, VoicePackManager.PACK_KOKORO)
        val forcedKokoro = VoicePackManager.resolveRoute(context, hinglishText)!!
        assertEquals(PackKind.KOKORO, forcedKokoro.spec.kind)
        assertFalse(HinglishTtsNormalizer.hasDevanagari(forcedKokoro.normalizedText))

        // 3. System mode -> null route (bypasses neural TTS)
        VoicePackManager.selectPack(context, VoicePackManager.MODE_SYSTEM)
        assertNull(VoicePackManager.resolveRoute(context, hinglishText))
        assertNull(VoicePackManager.resolveRoute(context, englishText))

        // 4. Thread budgeting avoids CPU contention during concurrent LLM generation
        assertEquals(2, VoicePackManager.effectiveTtsThreads(llmLikelyConcurrent = true, cores = 8))
        assertEquals(2, VoicePackManager.effectiveTtsThreads(llmLikelyConcurrent = true, cores = 4))
        assertEquals(1, VoicePackManager.effectiveTtsThreads(llmLikelyConcurrent = true, cores = 2))
        assertEquals(4, VoicePackManager.effectiveTtsThreads(llmLikelyConcurrent = false, cores = 8))
        assertEquals(2, VoicePackManager.effectiveTtsThreads(llmLikelyConcurrent = false, cores = 2))

        // 5. TtsClauseBuffer preserves decimals/times/abbreviations and tags sentence pauses only
        val clauseBuf = TtsClauseBuffer()
        clauseBuf.append("Dr. Rao checked v3.5 at 9:30 a.m., then confirmed the release is ready. Next step starts now.")
        val chunks = clauseBuf.drainReady(neural = true) + clauseBuf.flush(neural = true)
        assertTrue(chunks.isNotEmpty())
        val joined = chunks.joinToString(" ") { it.text }
        assertTrue(joined.contains("Dr. Rao"))
        assertTrue(joined.contains("3.5"))
        assertTrue(joined.contains("9:30"))
        assertTrue(chunks.any { it.pauseAfterMs == TtsClauseBuffer.NEURAL_PAUSE_MS })

        // 6. OfflineTtsConfig sets lengthScale = 1.0f cleanly
        val kokoroArtifacts = VoicePackManager.resolvePackArtifacts(
            VoicePackManager.packDir(context, VoicePackManager.PACK_KOKORO),
            VoicePackManager.specFor(VoicePackManager.PACK_KOKORO)!!,
        )!!
        val kokoroCfg = VoicePackManager.buildOfflineTtsConfig(
            VoicePackManager.specFor(VoicePackManager.PACK_KOKORO)!!,
            kokoroArtifacts,
        )
        assertEquals(1.0f, kokoroCfg.model.kokoro.lengthScale, 0.001f)
        assertTrue(kokoroCfg.model.kokoro.voices.endsWith("voices.bin"))

        // 7. Fallback safety: speakNeural catches native LinkageError/init failure in JVM & returns false
        VoicePackManager.selectPack(context, VoicePackManager.MODE_AUTO)
        assertFalse(VoicePackManager.speakNeural(context, hinglishText, speed = 1.0f))

        // 8. PCM conversion clamps [-1f..1f] and encodes little-endian 16-bit samples
        val pcm = VoicePackManager.floatPcmTo16BitPcm(floatArrayOf(0f, 1.5f, -1.5f))
        assertEquals(6, pcm.size)
        assertEquals(0, pcm[0].toInt())
        assertEquals(0, pcm[1].toInt())
        val maxSample = ((pcm[2].toInt() and 0xFF) or (pcm[3].toInt() shl 8)).toShort()
        val minSample = ((pcm[4].toInt() and 0xFF) or (pcm[5].toInt() shl 8)).toShort()
        assertEquals(32767.toShort(), maxSample)
        assertEquals((-32767).toShort(), minSample)
    }

    @Test
    fun selectBestOfflineVoiceRanksVeryHighLocalIndianVoicesAndChunksPauses() {
        val hiNetwork = Voice("hi-in-x-hie-network", Locale("hi", "IN"), Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, true, emptySet())
        val hiLow = Voice("hi-in-x-hia-local", Locale("hi", "IN"), Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet())
        val hiBest = Voice("hi-in-x-hid-local", Locale("hi", "IN"), Voice.QUALITY_VERY_HIGH, Voice.LATENCY_LOW, false, emptySet())
        val hiNotInstalled = Voice("hi-in-x-hif-local", Locale("hi", "IN"), Voice.QUALITY_VERY_HIGH, Voice.LATENCY_LOW, false, setOf("notInstalled"))

        val chosenHi = IslandSpeech.selectBestOfflineVoice(
            voices = listOf(hiNetwork, hiLow, hiNotInstalled, hiBest),
            targetLang = "hi",
            savedVoiceName = null,
        )
        assertEquals("hi-in-x-hid-local", chosenHi?.name)

        val enUsHigh = Voice("en-us-x-sfg-local", Locale("en", "US"), Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
        val enInBest = Voice("en-in-x-end-local", Locale("en", "IN"), Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
        val enInLow = Voice("en-in-x-ena-local", Locale("en", "IN"), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())

        val chosenEn = IslandSpeech.selectBestOfflineVoice(
            voices = listOf(enUsHigh, enInLow, enInBest),
            targetLang = "en",
            savedVoiceName = null,
        )
        assertEquals("en-in-x-end-local", chosenEn?.name)

        val chosenSaved = IslandSpeech.selectBestOfflineVoice(
            voices = listOf(enUsHigh, enInBest),
            targetLang = "en",
            savedVoiceName = "en-us-x-sfg-local",
        )
        assertEquals("en-us-x-sfg-local", chosenSaved?.name)

        val chunks = HinglishTtsNormalizer.splitSpeechChunks(
            "Kal 10 baje OS exam hai. Revise CPU scheduling & deadlocks!",
            maxChars = 135,
        )
        assertEquals(2, chunks.size)
        assertEquals(85L, IslandSpeech.CLAUSE_PAUSE_MS)
    }

    @Test
    fun reminderSpeechServiceAcquiresAndReleasesBoundedWakeLock() = runBlocking {
        val context = ctx()
        val audioManager = context.getSystemService(AudioManager::class.java)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)

        val controller = Robolectric.buildService(ReminderSpeechService::class.java).create()
        val service = controller.get()
        try {
            val msg = service.speak("Test reminder")
            assertTrue(
                "Unexpected speak() result: $msg",
                msg.contains("volume is zero", ignoreCase = true) ||
                    msg.contains("silent", ignoreCase = true) ||
                    msg.contains("focus", ignoreCase = true) ||
                    msg.contains("played", ignoreCase = true) ||
                    msg.contains("failed", ignoreCase = true),
            )

            val latestWakeLock = ShadowPowerManager.getLatestWakeLock()
            assertNotNull("Expected ReminderSpeechService to acquire a WakeLock", latestWakeLock)
            val shadowWl = Shadows.shadowOf(latestWakeLock)
            assertEquals(ReminderSpeechService.WAKELOCK_TAG, shadowWl.tag)
            assertFalse("WakeLock must not be reference-counted", shadowWl.isReferenceCounted)
            assertFalse("WakeLock must be released after speak() finishes", latestWakeLock!!.isHeld)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun openingLiveVoiceControllerPreservesInstalledPacksAndExposesActiveLlmLabel() {
        val context = ctx()
        installFakeKokoroPack()
        val legacyDir = File(packsRoot(), "vits-piper-hi_IN-priyamvada-medium").apply { mkdirs() }
        File(legacyDir, "junk.bin").writeBytes(byteArrayOf(1, 2, 3))

        VoicePackManager.clearLegacyVoicePacks(context)
        assertFalse(legacyDir.exists())
        assertTrue(VoicePackManager.isPackDownloaded(context, VoicePackManager.PACK_KOKORO))

        LocalLlmEngine.minBytesOverrideForTests = 16L
        val llmDir = File(context.filesDir, "llm").apply { mkdirs() }
        val gemmaSpec = LocalLlmEngine.specFor(LocalLlmEngine.GEMMA_MODEL_ID)!!
        File(llmDir, gemmaSpec.filename).writeBytes(byteArrayOf(0x47, 0x47, 0x55, 0x46) + ByteArray(32))
        LocalLlmEngine.selectModel(context, gemmaSpec.id)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val liveController = LiveVoiceController(
            context = context,
            vm = AssistantVM(ApplicationProvider.getApplicationContext()),
            scope = scope,
        )
        try {
            liveController.open(userName = "Aarav")
            Thread.sleep(100)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "Opening LiveVoiceController must NOT delete Kokoro voice pack",
                VoicePackManager.isPackDownloaded(context, VoicePackManager.PACK_KOKORO),
            )
            assertEquals("Gemma 3 1B", liveController.state.value.activeLlmLabel)
        } finally {
            liveController.release()
            scope.cancel()
        }
    }

    @Test
    fun customTtsClientHandlesAudioL16ContentTypeAsPcmAndDecodesCleanly() = runBlocking {
        val context = ctx()
        val rawPcm = ByteArray(8)
        ByteBuffer.wrap(rawPcm).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(16384)
            putShort((-16384).toShort())
            putShort(32767)
            putShort(0)
        }
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-custom-l16") {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) reader.read(CharArray(contentLen), 0, contentLen)
                        val out = s.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\n" +
                                "Content-Type: audio/L16;rate=24000\r\n" +
                                "Content-Length: ${rawPcm.size}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray()
                        )
                        out.write(rawPcm)
                        runCatching { out.flush() }
                    }
                }
            }
        }
        try {
            val endpoint = "http://127.0.0.1:${server.localPort}/v1/audio/speech"
            CustomTtsClient.saveConfig(context, endpoint, "", "tts-1", "alloy", "mp3")
            val (bytes, fmt) = CustomTtsClient.synthesizeAudio(context, "Hello L16", 1.0f)
            assertEquals("pcm", fmt)
            assertArrayEquals(rawPcm, bytes)
            val decoded = RemoteAudioDecoder.decodeToMonoPcm(bytes, fmt)
            assertEquals(24_000, decoded.sampleRate)
            assertEquals(4, decoded.samples.size)
            assertEquals(0.5f, decoded.samples[0], 0.01f)
            assertEquals(-0.5f, decoded.samples[1], 0.01f)
            assertEquals(1.0f, decoded.samples[2], 0.01f)
            assertEquals(0.0f, decoded.samples[3], 0.01f)
        } finally {
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun bargeInUnderFullChannelBackpressureCompletesPromptlyWithoutDeadlock() = runBlocking {
        val context = ctx()
        val wavPayload = buildTestWav(24_000, 1, ShortArray(4_800) { 1000 })
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-bargein-backpressure") {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) reader.read(CharArray(contentLen), 0, contentLen)
                        val out = s.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\n" +
                                "Content-Type: audio/wav\r\n" +
                                "Content-Length: ${wavPayload.size}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray()
                        )
                        out.write(wavPayload)
                        runCatching { out.flush() }
                    }
                }
            }
        }

        val firstWriteStarted = CountDownLatch(1)
        val sinkUnblock = CountDownLatch(1)
        val sinkStopped = AtomicBoolean(false)
        VoicePackManager.audioSinkFactoryForTests = { _, _ ->
            object : VoicePackManager.AudioSink {
                override fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int {
                    firstWriteStarted.countDown()
                    sinkUnblock.await(5, TimeUnit.SECONDS)
                    return if (sinkStopped.get()) -1 else size
                }

                override fun playbackHeadFrames(fallback: Long): Long = fallback
                override fun interruptAndStop() {
                    sinkStopped.set(true)
                    sinkUnblock.countDown()
                }
                override fun release() {
                    sinkStopped.set(true)
                    sinkUnblock.countDown()
                }
                override fun isPlaying(): Boolean = !sinkStopped.get()
            }
        }

        try {
            CustomTtsClient.saveConfig(
                context,
                "http://127.0.0.1:${server.localPort}/v1/audio/speech",
                "",
                "tts-1",
                "alloy",
                "wav",
            )
            VoicePackManager.selectPack(context, VoicePackManager.MODE_CUSTOM_API)

            val clauses = flow {
                repeat(80) { i ->
                    emit(VoicePackManager.StreamClause("Clause number $i with enough words to avoid excessive coalescing.", 55L))
                }
            }
            val streamJob = launch(Dispatchers.IO) {
                VoicePackManager.speakNeuralClauseStream(context, clauses, speed = 1.0f)
            }
            assertTrue("Expected AudioSink write to start", firstWriteStarted.await(5, TimeUnit.SECONDS))
            delay(150) // allow producer & decoder to saturate prefetch/frame channels
            VoicePackManager.stopPlayback()
            withTimeout(3_000) {
                streamJob.join()
            }
            assertFalse(streamJob.isActive)
        } finally {
            VoicePackManager.audioSinkFactoryForTests = null
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun islandSpeechSpeakStreamedRespectsStopAndMidStreamSystemOnlyFallback() = runBlocking {
        val context = ctx()
        val wavPayload = buildTestWav(24_000, 1, ShortArray(2_400) { 800 })
        val requestCounter = AtomicInteger(0)
        val failAfterFirst = AtomicBoolean(true)
        val firstReqServed = CountDownLatch(1)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-islandspeech-fallback") {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) reader.read(CharArray(contentLen), 0, contentLen)
                        val reqNum = requestCounter.incrementAndGet()
                        val out = s.getOutputStream()
                        if (failAfterFirst.get() && reqNum >= 2) {
                            val err = """{"error":{"message":"Upstream failure"}}""".toByteArray()
                            out.write(
                                ("HTTP/1.1 500 Internal Server Error\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${err.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray()
                            )
                            out.write(err)
                        } else {
                            out.write(
                                ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: audio/wav\r\n" +
                                    "Content-Length: ${wavPayload.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray()
                            )
                            out.write(wavPayload)
                        }
                        runCatching { out.flush() }
                        if (reqNum == 1) firstReqServed.countDown()
                    }
                }
            }
        }

        val speech = IslandSpeech(context)
        try {
            CustomTtsClient.saveConfig(
                context,
                "http://127.0.0.1:${server.localPort}/v1/audio/speech",
                "",
                "tts-1",
                "alloy",
                "wav",
            )
            VoicePackManager.selectPack(context, VoicePackManager.MODE_CUSTOM_API)

            // Part A: Mid-stream HTTP 500 after onFirstAudio falls back ONLY for unplayed text with allowNeural = false
            val fallbackCalls = mutableListOf<Pair<String, Boolean>>()
            speech.systemTtsFallbackForTests = { text, allowNeural ->
                fallbackCalls += text to allowNeural
                true
            }
            VoicePackManager.audioSinkFactoryForTests = { _, _ ->
                object : VoicePackManager.AudioSink {
                    override fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int = size
                    override fun playbackHeadFrames(fallback: Long): Long = fallback
                    override fun interruptAndStop() = Unit
                    override fun release() = Unit
                    override fun isPlaying(): Boolean = false
                }
            }

            var firstAudioCount = 0
            val partAResult = speech.speakStreamed(
                clauses = flow {
                    emit("First sentence is already spoken cleanly. ")
                    assertTrue(firstReqServed.await(5, TimeUnit.SECONDS))
                    delay(50) // allow AudioSink to play clause 0 before clause 1 fails
                    emit("Second sentence fails over HTTP and must fall back cleanly.")
                },
                onFirstAudio = { firstAudioCount++ },
            )
            assertTrue(partAResult)
            assertEquals(1, firstAudioCount)
            assertEquals(1, fallbackCalls.size)
            assertFalse("Fallback must disable neural retry (allowNeural = false)", fallbackCalls[0].second)
            assertTrue(fallbackCalls[0].first.contains("Second sentence"))
            assertFalse("Fallback must never replay already-spoken first sentence", fallbackCalls[0].first.contains("First sentence"))
            assertEquals("sayNeural must not be re-invoked on fallback", 2, requestCounter.get())

            // Part B: Post-stop() barge-in exits immediately with zero System TTS fallback
            failAfterFirst.set(false)
            fallbackCalls.clear()
            val writeLatch = CountDownLatch(1)
            val unblock = CountDownLatch(1)
            val stopped = AtomicBoolean(false)
            VoicePackManager.audioSinkFactoryForTests = { _, _ ->
                object : VoicePackManager.AudioSink {
                    override fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int {
                        writeLatch.countDown()
                        unblock.await(5, TimeUnit.SECONDS)
                        return if (stopped.get()) -1 else size
                    }
                    override fun playbackHeadFrames(fallback: Long): Long = fallback
                    override fun interruptAndStop() {
                        stopped.set(true)
                        unblock.countDown()
                    }
                    override fun release() {
                        stopped.set(true)
                        unblock.countDown()
                    }
                    override fun isPlaying(): Boolean = !stopped.get()
                }
            }

            var partBResult = true
            val streamJob = launch(Dispatchers.IO) {
                partBResult = speech.speakStreamed(
                    clauses = flow {
                        emit("First barge-in sentence starts playing now. ")
                        emit("Second barge-in sentence should never fall back.")
                    }
                )
            }
            assertTrue(writeLatch.await(5, TimeUnit.SECONDS))
            speech.stop()
            withTimeout(3_000) {
                streamJob.join()
            }
            assertFalse("Stopped speakStreamed must return false", partBResult)
            assertTrue("Stopped speakStreamed must never fall back to System TTS", fallbackCalls.isEmpty())
        } finally {
            speech.close()
            VoicePackManager.audioSinkFactoryForTests = null
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun nonFiniteAudioLevelsAndInsetsSerializeSafelyAndLiveVoicePermissionRetryWorks() {
        val voiceJson = WebUiStateMapper.buildVoiceStateJson(
            VoiceUiState(
                open = true,
                phase = LiveVoicePhase.LISTENING,
                audioLevel = Float.NaN,
            )
        )
        assertEquals(0.0, voiceJson.getDouble("audioLevel"), 0.0001)

        val infVoiceJson = WebUiStateMapper.buildVoiceStateJson(
            VoiceUiState(
                open = true,
                phase = LiveVoicePhase.SPEAKING,
                audioLevel = Float.POSITIVE_INFINITY,
            )
        )
        assertEquals(0.0, infVoiceJson.getDouble("audioLevel"), 0.0001)

        val insetsJson = WebUiStateMapper.buildInsetsJson(
            topDp = Float.NaN,
            bottomDp = Float.NEGATIVE_INFINITY,
            leftDp = 0f,
            rightDp = 0f,
            imeBottomDp = Float.NaN,
            animatorsEnabled = true,
        )
        assertEquals(0.0, insetsJson.getDouble("top"), 0.0001)
        assertEquals(0.0, insetsJson.getDouble("bottom"), 0.0001)
        assertEquals(0.0, insetsJson.getDouble("imeBottom"), 0.0001)

        val context = ctx()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var micPrompts = 0
        val controller = LiveVoiceController(
            context = context,
            vm = AssistantVM(context),
            scope = scope,
            onRequestMicPermission = { micPrompts++ },
        )
        try {
            controller.open("Tester")
            assertEquals(1, micPrompts)
            controller.primaryAction()
            assertEquals(2, micPrompts)
        } finally {
            controller.release()
            scope.cancel()
        }
    }
}
