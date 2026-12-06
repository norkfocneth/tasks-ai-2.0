package dev.taskai

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import dev.taskai.domain.SpokenReminder
import java.io.InputStream
import java.io.OutputStream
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
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35])
class AlertsAndReceiverTest {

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

    private lateinit var app: TaskApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Alerts.clearActiveProactiveAlert()
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(nm).setNotificationsEnabled(true)
        Alerts.channels(app)
        ShadowPowerManager.reset()
    }

    @After
    fun tearDown() {
        Alerts.clearActiveProactiveAlert()
        runCatching { app.closeForTests() }
        ShadowPowerManager.reset()
    }

    @Test
    fun manifestDeclaresWakeLockAndBatteryOptimizationPermissions() {
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue("WAKE_LOCK permission missing", "android.permission.WAKE_LOCK" in perms)
        assertTrue(
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission missing",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" in perms,
        )
    }

    @Test
    fun pendingIntentRequestCodesAreDisjointFromZeroAndCaptureStore() {
        val captureCodes = (1L..100L).flatMap { rowId ->
            listOf(rowId.toInt(), (rowId * 3 + 1).toInt(), (rowId * 3 + 2).toInt())
        }.toSet()

        val alertCodes = mutableSetOf<Int>()
        val actions = listOf("done", "spoken_snooze", "speak", "deliver", "voice_alarm", "snooze", "spoken_open", "open")
        for (id in 1L..30L) {
            val time = 1_700_000_000_000L + id * 60_000L
            for (action in actions) {
                val code = Alerts.requestCodeFor(id, time, action)
                assertNotEquals("Request code must never be 0", 0, code)
                assertTrue("High-bit namespace 0x40000000 required", (code and 0x40000000) != 0)
                assertFalse("Must not collide with CaptureStore request codes", code in captureCodes)
                alertCodes += code
            }
        }
        assertTrue("Expected distinct request codes across id/time/action tuples", alertCodes.size > 200)
    }

    @Test
    fun dueSpokenUsesSetOnlyAlertOnceFalseAndPreservesThreeActions() = runBlocking {
        val due = System.currentTimeMillis() + 120_000L
        val id = app.add(SpokenReminder.kind, "Take vitamin D", due)

        val spokenLine = Alerts.dueSpoken(app, id, due)
        assertNotNull(spokenLine)
        assertEquals(id, Alerts.activeProactiveAlert.value?.id)

        val nm = app.getSystemService(NotificationManager::class.java)
        val posted = Shadows.shadowOf(nm).getNotification("task-$id", 1)
        assertNotNull("Expected notification for spoken reminder", posted)

        // Repeat notifications must alert every 5 minutes (FLAG_ONLY_ALERT_ONCE must NOT be set)
        assertEquals(
            "Repeat spoken reminder notification must setOnlyAlertOnce(false)",
            0,
            posted.flags and Notification.FLAG_ONLY_ALERT_ONCE,
        )

        val actionTitles = posted.actions.map { it.title.toString() }
        assertEquals(listOf("Done · Thanks", "Snooze 5 min", "Pick time"), actionTitles)
    }

    @Test
    fun dueReceiverAcquiresAndReleasesBoundedWakeLockForActions() {
        runCatching { WorkManager.getInstance(app) }
        val receiver = DueReceiver()

        for (action in listOf("done", "spoken_snooze", "snooze")) {
            ShadowPowerManager.reset()
            val intent = Intent(app, DueReceiver::class.java)
                .setAction(action)
                .putExtra("id", 77L)
                .putExtra("due", System.currentTimeMillis() + 60_000L)

            receiver.onReceive(app, intent)

            val latestWakeLock = ShadowPowerManager.getLatestWakeLock()
            assertNotNull("Expected WakeLock acquisition for action $action", latestWakeLock)
            assertFalse("WakeLock must be released in finally for action $action", latestWakeLock!!.isHeld)
        }

        // Also test "speak" path (starts foreground service and releases receiver WakeLock cleanly)
        ShadowPowerManager.reset()
        val speakIntent = Intent(app, DueReceiver::class.java)
            .setAction("speak")
            .putExtra("id", 88L)
            .putExtra("due", System.currentTimeMillis() + 60_000L)
        receiver.onReceive(app, speakIntent)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val speakWl = ShadowPowerManager.getLatestWakeLock()
        assertNotNull("Expected WakeLock for speak action", speakWl)
        assertFalse("Receiver WakeLock must be released after startForegroundService", speakWl!!.isHeld)
    }
}
