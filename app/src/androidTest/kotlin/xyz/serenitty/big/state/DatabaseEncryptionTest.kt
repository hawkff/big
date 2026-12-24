package xyz.serenitty.big.state

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "sign-encryption-${UUID.randomUUID()}.db"

    @After
    fun removeDatabase() {
        context.deleteDatabase(name)
    }

    @Test
    fun theFileIsEncryptedAndAWrongKeyFailsWithoutTouchingIt() = runBlocking<Unit> {
        val database = buildSignDatabase(context, name)
        try { database.signDao().recordRecent("Gate 4") } finally { database.close() }
        val file = context.getDatabasePath(name)
        val encrypted = file.readBytes()
        assertFalse(encrypted.copyOf(16).contentEquals("SQLite format 3\u0000".encodeToByteArray()))

        val wrongKey = "x'${"00".repeat(32)}'".encodeToByteArray()
        val failure = runCatching { SQLiteDatabase.openDatabase(file.path, wrongKey, null, 0, null, null).use { it.version } }.exceptionOrNull()
        assertTrue(failure is SQLiteException)
        assertArrayEquals(encrypted, file.readBytes())
    }
}
