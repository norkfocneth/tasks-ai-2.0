package dev.taskai

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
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
)

data class Entry(
    val id: Long,
    val kind: String,
    val text: String,
    val due: Long?,
    val done: Boolean,
    val outcome: String? = null,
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

    @Query("UPDATE RowData SET due=:time, nextAlert=NULL WHERE kind='Spoken reminder' AND id=:id AND done=0")
    suspend fun rescheduleSpoken(id: Long, time: Long): Int

    @Insert suspend fun insert(row: RowData): Long

    @Query("UPDATE RowData SET done=1,outcome=:outcome WHERE id=:id AND done=0") suspend fun finish(id: Long,outcome: String? = null)

    @Query("UPDATE RowData SET notified=1 WHERE id=:id AND due=:due")
    suspend fun notified(id: Long, due: Long)

    @Query("UPDATE RowData SET due=:time, notified=0 WHERE id=:id AND done=0 AND due=:old")
    suspend fun snooze(id: Long, old: Long, time: Long): Int

    @Query("DELETE FROM RowData WHERE id=:id AND kind IN ('Memory','Profile')") suspend fun forget(id: Long)

    @Query("DELETE FROM RowData WHERE kind IN ('You','Assistant')") suspend fun clearChat()
}

@Database(entities = [RowData::class], version = 2, exportSchema = true)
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

internal val deadlineMigration = object : androidx.room.migration.Migration(1,2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE RowData ADD COLUMN nextAlert INTEGER")
                db.execSQL("ALTER TABLE RowData ADD COLUMN outcome TEXT")
            }
        }

class TaskApp : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration by lazy { androidx.work.Configuration.Builder().build() }
    val db by lazy { Room.databaseBuilder(this, TaskDb::class.java, "taskai.db").addMigrations(
        deadlineMigration
    ).build() }
    val vault by lazy { Vault() }
    val gemini by lazy { Gemini(this) }
    internal val brain by lazy { LocalBrainCoordinator(this) }
    val rows
        get() = db.rows()

    val entries
        get() =
            rows
                .watch()
                .map { all ->
                    all.map { Entry(it.id, it.kind, vault.open(it.body), it.due, it.done, it.outcome) }
                }
                .flowOn(Dispatchers.IO)

    suspend fun add(kind: String, text: String, due: Long? = null): Long =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            rows.insert(RowData(kind = kind, body = vault.seal(text), due = due))
        }

    override fun onCreate() {
        super.onCreate()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+Dispatchers.IO).launch {
            listOf("gemma.task","qwen3.litertlm").forEach { java.io.File(noBackupFilesDir,it).delete() }
            java.io.File(filesDir,"gemma.task").delete()
            java.io.File(filesDir,"qwen3.litertlm").delete()
            runCatching { brain.warmUpEmbedder() }
        }
        Alerts.channels(this)
        RestoreWorker.enqueue(this)
    }
}
