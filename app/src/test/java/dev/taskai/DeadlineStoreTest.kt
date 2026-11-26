package dev.taskai

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=android.app.Application::class)
class DeadlineStoreTest {
    @Test fun upgradeRetainsOldRowsAndClosingDeadlineStopsRestoration() = runBlocking {
        val ctx:Context = RuntimeEnvironment.getApplication()
        val name = "upgrade-test.db"
        ctx.openOrCreateDatabase(name,0,null).use { old ->
            old.execSQL("CREATE TABLE RowData (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, kind TEXT NOT NULL, body TEXT NOT NULL, due INTEGER, done INTEGER NOT NULL, notified INTEGER NOT NULL)")
            old.execSQL("INSERT INTO RowData(kind,body,due,done,notified) VALUES('Reminder','prior ciphertext',1234,0,0)")
            old.version=1
        }
        val db = Room.databaseBuilder(ctx,TaskDb::class.java,name).addMigrations(deadlineMigration).build()
        try {
            val rows=db.rows()
            assertEquals("prior ciphertext",rows.pending().single().body)
            val id=rows.insert(RowData(kind="Hackathon",body="event ciphertext",due=9000,nextAlert=1000))
            assertEquals(1,rows.advance(id,1000,3000))
            assertEquals(0,rows.advance(id,1000,4000))
            assertEquals(9000L,rows.get(id)!!.due)
            rows.finish(id,"Registered")
            assertEquals("Registered",rows.get(id)!!.outcome)
            assertFalse(rows.pending().any { it.id==id })
            assertEquals(0,rows.advance(id,3000,5000))
        } finally { db.close(); ctx.deleteDatabase(name) }
    }
}
