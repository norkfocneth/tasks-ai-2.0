package dev.taskai

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreTest {
    @Test
    fun vaultRoundTripAndFreshNonce() {
        val v = Vault()
        val first = v.seal("पढ़ाई")
        assertNotEquals(first, v.seal("पढ़ाई"))
        assertEquals("पढ़ाई", Vault().open(first))
    }

    @Test
    fun staleSnoozeCannotOverwriteNewDeadline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TaskDb::class.java).build()
        try {
            val dao = db.rows()
            val id = dao.insert(RowData(kind = "Reminder", body = Vault().seal("Break"), due = 100))
            assertEquals(1, dao.snooze(id, 100, 200))
            assertEquals(0, dao.snooze(id, 100, 300))
            dao.notified(id, 100)
            assertFalse(dao.get(id)!!.notified)
            dao.finish(id)
            assertTrue(dao.pending().isEmpty())
        } finally {
            db.close()
        }
    }
}
