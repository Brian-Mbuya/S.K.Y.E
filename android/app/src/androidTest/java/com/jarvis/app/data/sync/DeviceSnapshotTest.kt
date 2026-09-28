package com.jarvis.app.data.sync

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.app.data.local.JarvisDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The recovery snapshot is sealed with a key in the Android Keystore, which only a real phone
 * has: the JVM tests cannot say it works. Written, read back, and a damaged file is refused
 * rather than crashing the thing it backs up.
 */
@RunWith(AndroidJUnit4::class)
class DeviceSnapshotTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aSnapshotSealedByTheKeystoreReadsBack() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java).build()
        try {
            val snapshots = RecoverySnapshot(context)
            assertTrue(snapshots.write(db, now = 1_790_000_000_000L))
            val back = snapshots.read()
            assertNotNull(back)
            assertEquals(1_790_000_000_000L, back!!.writtenAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun aDamagedSnapshotIsRefusedNotThrown() {
        val snapshots = RecoverySnapshot(context)
        snapshots.file().writeBytes(ByteArray(64) { it.toByte() })
        assertNull(snapshots.read())
        snapshots.file().delete()
    }
}
