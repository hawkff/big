package xyz.serenitty.big.state

import android.content.Context
import android.database.Cursor
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import xyz.serenitty.big.security.databaseKey
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import net.zetetic.database.sqlcipher.SQLiteCursor
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

// The platform's default window. SQLCipher's own 16 KiB default cannot hold one sign or chat chunk row.
internal const val SIGN_CURSOR_WINDOW_BYTES = 2 * 1024 * 1024

private val SQLITE_HEADER = "SQLite format 3\u0000".encodeToByteArray()
// ATTACH opens with the main file's flags, and the staged copy does not exist yet.
private const val PLAIN_FLAGS =
    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS

/** The points after which [encryptPlaintextDatabase] may be interrupted; each leaves a state the next open resumes. */
internal enum class EncryptionStep { EXPORTED, VERIFIED, SIDECARS_REMOVED, SWAPPED }

/** Opens Room's file with SQLCipher. Room first asks for it on a query thread, so the key unwrap and migration run there. */
internal class EncryptedOpenHelperFactory(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        object : SupportSQLiteOpenHelper {
            @Volatile private var writeAheadLogging = false

            // A failed attempt is not cached, so the editor's Retry repeats the migration.
            private val delegate = lazy {
                System.loadLibrary("sqlcipher")
                SQLiteCursor.setCursorWindowSize(SIGN_CURSOR_WINDOW_BYTES)
                val key = signDatabaseKey(context)
                encryptPlaintextDatabase(context.getDatabasePath(checkNotNull(configuration.name)), key)
                SupportOpenHelperFactory(key).create(configuration).apply { setWriteAheadLoggingEnabled(writeAheadLogging) }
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

/**
 * Replaces a plaintext database [file] with an encrypted copy under [key], keeping its schema, user_version and rows.
 * The plaintext file stays complete until the final rename, so an interruption at any point is retried on the next
 * open; nothing is ever discarded to recover. Does nothing if [file] is missing or already encrypted.
 */
internal fun encryptPlaintextDatabase(file: File, key: ByteArray, afterStep: (EncryptionStep) -> Unit = {}) {
    val staged = File(file.path + "-encrypting")
    SQLiteDatabase.deleteDatabase(staged)
    if (!file.isPlaintextDatabase()) return

    val expected = SQLiteDatabase.openDatabase(file.path, ByteArray(0), null, PLAIN_FLAGS, null, null).use { plain ->
        plain.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
            check(it.moveToFirst() && it.getInt(0) == 0) { "The plaintext database is busy." }
        }
        plain.execSQL("ATTACH DATABASE ? AS encrypted KEY ?", arrayOf(staged.path, key))
        plain.query("SELECT sqlcipher_export('encrypted')").use { it.moveToFirst() }
        plain.execSQL("PRAGMA encrypted.user_version = ${plain.version}")
        plain.execSQL("DETACH DATABASE encrypted")
        plain.contentDigest()
    }
    afterStep(EncryptionStep.EXPORTED)

    val readOnly = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
    SQLiteDatabase.openDatabase(staged.path, key, null, readOnly, null, null).use { encrypted ->
        encrypted.query("PRAGMA cipher_integrity_check").use { check(it.count == 0) { "Encrypted copy fails cipher integrity." } }
        encrypted.query("PRAGMA integrity_check").use {
            check(it.count == 1 && it.moveToFirst() && it.getString(0) == "ok") { "Encrypted copy fails integrity." }
        }
        check(encrypted.contentDigest().contentEquals(expected)) { "Encrypted copy differs from the plaintext database." }
    }
    RandomAccessFile(staged, "rw").use { it.fd.sync() }
    afterStep(EncryptionStep.VERIFIED)

    // The plaintext file was closed cleanly, so its sidecars hold no committed data, and a stale WAL must never meet
    // the encrypted file.
    for (suffix in listOf("-wal", "-shm", "-journal")) File(file.path + suffix).delete()
    syncDirectory(file.parentFile!!)
    afterStep(EncryptionStep.SIDECARS_REMOVED)

    check(staged.renameTo(file)) { "Could not replace the plaintext database." }
    syncDirectory(file.parentFile!!)
    afterStep(EncryptionStep.SWAPPED)
    SQLiteDatabase.deleteDatabase(staged)
}

private fun File.isPlaintextDatabase(): Boolean {
    if (length() < SQLITE_HEADER.size) return false
    val header = ByteArray(SQLITE_HEADER.size)
    RandomAccessFile(this, "r").use { it.readFully(header) }
    return header.contentEquals(SQLITE_HEADER)
}

internal fun syncDirectory(directory: File) {
    val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(fd)
    } finally {
        Os.close(fd)
    }
}

/** Digest of user_version, the schema and every table's row count and rows, in an order independent of rowids. */
private fun SQLiteDatabase.contentDigest(): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val out = DataOutputStream(DigestOutputStream(object : OutputStream() {
        override fun write(b: Int) = Unit
    }, digest))
    out.writeInt(version)
    val tables = mutableListOf<String>()
    query("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY type, name").use { schema ->
        while (schema.moveToNext()) {
            for (column in 0 until schema.columnCount) out.writeValue(schema, column)
            if (schema.getString(0) == "table") tables += schema.getString(1)
        }
    }
    for (table in tables) {
        val columns = query("SELECT COUNT(*) FROM pragma_table_info(?)", arrayOf(table)).use { it.moveToFirst(); it.getInt(0) }
        val quoted = "`" + table.replace("`", "``") + "`"
        query("SELECT * FROM $quoted ORDER BY ${(1..columns).joinToString()}").use { rows ->
            out.writeInt(rows.count)
            while (rows.moveToNext()) for (column in 0 until rows.columnCount) out.writeValue(rows, column)
        }
    }
    out.flush()
    return digest.digest()
}

private fun DataOutputStream.writeValue(cursor: Cursor, column: Int) {
    val type = cursor.getType(column)
    writeInt(type)
    when (type) {
        Cursor.FIELD_TYPE_INTEGER -> writeLong(cursor.getLong(column))
        Cursor.FIELD_TYPE_FLOAT -> writeDouble(cursor.getDouble(column))
        Cursor.FIELD_TYPE_STRING, Cursor.FIELD_TYPE_BLOB -> {
            val bytes = if (type == Cursor.FIELD_TYPE_BLOB) cursor.getBlob(column) else cursor.getString(column).encodeToByteArray()
            writeInt(bytes.size)
            write(bytes)
        }
        Cursor.FIELD_TYPE_NULL -> Unit
    }
}
