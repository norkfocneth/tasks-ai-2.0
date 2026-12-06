package dev.taskai

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.*

val Context.prefs by preferencesDataStore("preferences")

@Entity
data class RowData(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val body: String,
    val due: Long? = null,
    val done: Boolean = false,
    val notified: Boolean = false,
    val nextAlert: Long? = null,
    val outcome: String? = null,
    val recurrenceRule: String? = null,
    val lastTriggeredAt: Long? = null,
)

data class Entry(
    val id: Long,
    val kind: String,
    val text: String,
    val due: Long?,
    val done: Boolean,
    val outcome: String? = null,
    val recurrenceRule: String? = null,
    val lastTriggeredAt: Long? = null,
)

@Dao
interface Rows {
    @Query("SELECT * FROM RowData ORDER BY id") fun watch(): Flow<List<RowData>>

    @Query("SELECT * FROM RowData WHERE id=:id") suspend fun get(id: Long): RowData?

    @Query("SELECT * FROM RowData WHERE done=0 AND ((kind IN ('Reminder','Voice alarm','Spoken reminder') AND notified=0) OR nextAlert IS NOT NULL)")
    suspend fun pending(): List<RowData>

    @Query("UPDATE RowData SET nextAlert=:next WHERE id=:id AND done=0 AND nextAlert=:old")
    suspend fun advance(id: Long, old: Long, next: Long?): Int

    @Query("SELECT * FROM RowData WHERE kind='Voice alarm' AND done=0 AND notified=0 AND due>:now ORDER BY due LIMIT 2")
    suspend fun upcomingDeviceAlarms(now: Long): List<RowData>

    @Query("UPDATE RowData SET due=:due WHERE kind='Voice alarm' AND id=:id AND due=:expected AND done=0 AND notified=0")
    suspend fun moveDeviceAlarm(id: Long, expected: Long, due: Long): Int

    @Query("SELECT id FROM RowData WHERE kind='Voice alarm' AND done=0 AND notified=0 AND due=:due LIMIT 1")
    suspend fun pendingVoiceAlarm(due: Long): Long?

    @Query("UPDATE RowData SET nextAlert=:next WHERE kind='Spoken reminder' AND id=:id AND done=0 AND COALESCE(nextAlert,due)=:expected")
    suspend fun advanceSpoken(id: Long, expected: Long, next: Long): Int

    @Query("UPDATE RowData SET nextAlert=:next, lastTriggeredAt=:triggeredAt WHERE kind='Spoken reminder' AND id=:id AND done=0 AND COALESCE(nextAlert,due)=:expected")
    suspend fun markSpokenTriggered(id: Long, expected: Long, next: Long, triggeredAt: Long): Int

    @Query("UPDATE RowData SET nextAlert=:nextAlert, lastTriggeredAt=NULL WHERE kind='Spoken reminder' AND id=:id AND done=0")
    suspend fun snoozeSpoken(id: Long, nextAlert: Long): Int

    @Query("UPDATE RowData SET due=:time, nextAlert=NULL, lastTriggeredAt=NULL WHERE kind='Spoken reminder' AND id=:id AND done=0")
    suspend fun rescheduleSpoken(id: Long, time: Long): Int

    @Query("UPDATE RowData SET due=:nextDue, nextAlert=NULL, lastTriggeredAt=NULL, notified=0, done=0 WHERE kind='Spoken reminder' AND id=:id AND done=0")
    suspend fun advanceRecurringSpoken(id: Long, nextDue: Long): Int

    @Query("SELECT * FROM RowData WHERE kind='Spoken reminder' AND done=0")
    suspend fun activeSpokenRows(): List<RowData>

    @Query("SELECT * FROM RowData WHERE kind IN ('Memory','Profile')")
    suspend fun memoryRows(): List<RowData>

    @Insert suspend fun insert(row: RowData): Long

    @Query("UPDATE RowData SET done=1,outcome=:outcome WHERE id=:id AND done=0") suspend fun finish(id: Long,outcome: String? = null)

    @Query("UPDATE RowData SET notified=1 WHERE id=:id AND due=:due")
    suspend fun notified(id: Long, due: Long)

    @Query("UPDATE RowData SET due=:time, notified=0 WHERE id=:id AND done=0 AND due=:old")
    suspend fun snooze(id: Long, old: Long, time: Long): Int

    @Query("DELETE FROM RowData WHERE id=:id AND kind IN ('Memory','Profile')") suspend fun forget(id: Long)

    @Query("DELETE FROM RowData WHERE id=:id AND kind='Captured'") suspend fun dismissCaptured(id: Long)

    @Query("SELECT * FROM RowData WHERE kind='Captured' AND done=0 ORDER BY id DESC") suspend fun activeCaptures(): List<RowData>

    @Query("SELECT * FROM RowData") suspend fun allRows(): List<RowData>

    @Query("DELETE FROM RowData WHERE id IN (:ids)") suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM RowData WHERE kind IN ('You','Assistant')") suspend fun clearChat()
}

@Database(entities = [RowData::class], version = 3, exportSchema = true)
abstract class TaskDb : RoomDatabase() {
    abstract fun rows(): Rows
}

class Vault {
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("taskai.content.v1", null) as? SecretKey)
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            "taskai.content.v1",
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    fun seal(value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        return Base64.encodeToString(
            c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP,
        )
    }

    fun open(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(c.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }
}

internal val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE RowData ADD COLUMN recurrenceRule TEXT")
        db.execSQL("ALTER TABLE RowData ADD COLUMN lastTriggeredAt INTEGER")
    }
}

internal val deadlineMigration = object : androidx.room.migration.Migration(1, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE RowData ADD COLUMN nextAlert INTEGER")
        db.execSQL("ALTER TABLE RowData ADD COLUMN outcome TEXT")
        db.execSQL("ALTER TABLE RowData ADD COLUMN recurrenceRule TEXT")
        db.execSQL("ALTER TABLE RowData ADD COLUMN lastTriggeredAt INTEGER")
    }
}

class TaskApp : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration by lazy { androidx.work.Configuration.Builder().build() }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decryptCache = ConcurrentHashMap<Pair<Long, String>, String>()
    private val isRobolectric: Boolean
        get() = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
    private var testDbExecutor: java.util.concurrent.ExecutorService? = null

    private val dbDelegate = lazy {
        val builder = Room.databaseBuilder(this, TaskDb::class.java, "taskai.db")
            .addMigrations(deadlineMigration, MIGRATION_2_3)
        if (isRobolectric) {
            val exec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "taskai-robolectric-db")
            }.also { testDbExecutor = it }
            builder.setQueryExecutor(exec)
            builder.setTransactionExecutor(exec)
        }
        builder.build()
    }
    val db by dbDelegate
    val vault by lazy { Vault() }
    val gemini by lazy { Gemini(this) }
    internal val brain by lazy { LocalBrainCoordinator(this) }
    val rows
        get() = db.rows()

    internal fun openBodySafe(id: Long, cipher: String): String {
        val key = id to cipher
        decryptCache[key]?.let { return it }
        val plain = runCatching { vault.open(cipher) }.getOrElse { return "" }
        if (decryptCache.size > 1024) {
            val iter = decryptCache.keys.iterator()
            var removed = 0
            while (iter.hasNext() && removed < 256) {
                iter.next()
                iter.remove()
                removed++
            }
        }
        decryptCache[key] = plain
        return plain
    }

    val entries: StateFlow<List<Entry>> by lazy {
        rows
            .watch()
            .map { all ->
                all.map {
                    Entry(
                        id = it.id,
                        kind = it.kind,
                        text = openBodySafe(it.id, it.body),
                        due = it.due,
                        done = it.done,
                        outcome = it.outcome,
                        recurrenceRule = it.recurrenceRule,
                        lastTriggeredAt = it.lastTriggeredAt,
                    )
                }
            }
            .flowOn(Dispatchers.IO)
            .stateIn(appScope, SharingStarted.Eagerly, emptyList())
    }

    suspend fun add(
        kind: String,
        text: String,
        due: Long? = null,
        recurrenceRule: String? = null,
    ): Long =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            rows.insert(
                RowData(
                    kind = kind,
                    body = vault.seal(text),
                    due = due,
                    recurrenceRule = recurrenceRule,
                )
            )
        }

    internal suspend fun purgeStaleFocusRows(): Int = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val staleIds = rows.allRows().mapNotNull { row ->
            val plain = openBodySafe(row.id, row.body)
            if (plain.contains("Focus complete", ignoreCase = true)) row.id else null
        }
        if (staleIds.isNotEmpty()) {
            staleIds.chunked(200).forEach { chunk -> rows.deleteByIds(chunk) }
        }
        staleIds.size
    }

    override fun onCreate() {
        super.onCreate()
        GuardianManager.hydrate(this)
        appScope.launch {
            listOf("gemma.task", "qwen3.litertlm", "taskai_minilm_q8.onnx").forEach {
                java.io.File(noBackupFilesDir, it).delete()
            }
            java.io.File(filesDir, "gemma.task").delete()
            java.io.File(filesDir, "qwen3.litertlm").delete()
            runCatching { purgeStaleFocusRows() }
            runCatching { brain.ensureReady() }
            if (!isRobolectric) {
                runCatching { VoicePackManager.clearLegacyVoicePacks(this@TaskApp) }
                runCatching { VoicePackManager.warmUpIfInstalled(this@TaskApp) }
            }
        }
        Alerts.channels(this)
        if (!isRobolectric) {
            RestoreWorker.enqueue(this)
        }
    }

    internal fun closeForTests() {
        runCatching { appScope.cancel() }
        decryptCache.clear()
        GuardianManager.resetForTests()
        val exec = testDbExecutor
        if (dbDelegate.isInitialized()) {
            if (exec != null) {
                runCatching {
                    exec.submit { runCatching { dbDelegate.value.close() } }.get(2, java.util.concurrent.TimeUnit.SECONDS)
                }
            } else {
                runCatching { dbDelegate.value.close() }
            }
        }
        exec?.let { runCatching { it.shutdownNow() } }
    }
}
