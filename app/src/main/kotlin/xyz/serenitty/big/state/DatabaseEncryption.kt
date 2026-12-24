package xyz.serenitty.big.state

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import xyz.serenitty.big.security.databaseKey
import java.io.File
import net.zetetic.database.sqlcipher.SQLiteCursor
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

// The platform's default window. SQLCipher's own 16 KiB default cannot hold one sign or chat chunk row.
internal const val SIGN_CURSOR_WINDOW_BYTES = 2 * 1024 * 1024

/** Opens Room's file with SQLCipher. Room first asks for it on a query thread, so the key unwrap runs there. */
internal class EncryptedOpenHelperFactory(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        object : SupportSQLiteOpenHelper {
            @Volatile private var writeAheadLogging = false

            // A failed attempt is not cached, so the editor's Retry repeats it.
            private val delegate = lazy {
                System.loadLibrary("sqlcipher")
                SQLiteCursor.setCursorWindowSize(SIGN_CURSOR_WINDOW_BYTES)
                SupportOpenHelperFactory(signDatabaseKey(context)).create(configuration)
                    .apply { setWriteAheadLoggingEnabled(writeAheadLogging) }
            }

            override val databaseName: String? get() = configuration.name

            override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
                writeAheadLogging = enabled
                if (delegate.isInitialized()) delegate.value.setWriteAheadLoggingEnabled(enabled)
            }

            override val writableDatabase: SupportSQLiteDatabase get() = delegate.value.writableDatabase
            override val readableDatabase: SupportSQLiteDatabase get() = delegate.value.readableDatabase

            override fun close() {
                if (delegate.isInitialized()) delegate.value.close()
            }
        }
}

/** Security's database key in SQLCipher's raw key syntax, x'<hex>', which skips deriving a key from a passphrase. */
internal fun signDatabaseKey(context: Context): ByteArray {
    val key = databaseKey(context)
    val hex = "0123456789abcdef"
    val raw = ByteArray(key.size * 2 + 3)
    raw[0] = 'x'.code.toByte()
    raw[1] = '\''.code.toByte()
    for ((i, byte) in key.withIndex()) {
        raw[2 + 2 * i] = hex[byte.toInt() shr 4 and 15].code.toByte()
        raw[3 + 2 * i] = hex[byte.toInt() and 15].code.toByte()
    }
    raw[raw.size - 1] = '\''.code.toByte()
    key.fill(0)
    return raw
}

internal fun syncDirectory(directory: File) {
    val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(fd)
    } finally {
        Os.close(fd)
    }
}
