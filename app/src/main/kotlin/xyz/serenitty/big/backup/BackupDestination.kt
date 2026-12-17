package xyz.serenitty.big.backup

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

internal class UnsafeBackupDestination(cause: Exception? = null) : IOException(cause)

internal fun ContentResolver.openBackupDestination(uri: Uri): ParcelFileDescriptor = try {
    // A picker result is not proof the document is new. Never request truncate mode.
    openFileDescriptor(uri, "rw") ?: throw UnsafeBackupDestination()
} catch (error: SecurityException) {
    throw UnsafeBackupDestination(error)
} catch (error: FileNotFoundException) {
    throw UnsafeBackupDestination(error)
}

internal fun writeBackupToEmptyDocument(descriptor: ParcelFileDescriptor, write: (OutputStream) -> Unit) {
    val fd = descriptor.fileDescriptor
    try {
        val stat = Os.fstat(fd)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != 0L || Os.lseek(fd, 0L, OsConstants.SEEK_END) != 0L) {
            throw UnsafeBackupDestination()
        }
    } catch (error: ErrnoException) {
        throw UnsafeBackupDestination(error)
    }

    FileOutputStream(fd).use { output ->
        try {
            write(output)
            fd.sync()
        } catch (error: Exception) {
            // Roll back only the verified empty-start descriptor. Never delete or reopen the URI.
            try {
                Os.ftruncate(fd, 0L)
            } catch (_: ErrnoException) {
                // Some providers cannot roll back an interrupted write.
            }
            try {
                descriptor.closeWithError("Incomplete backup export")
            } catch (closeFailure: IOException) {
                error.addSuppressed(closeFailure)
            }
            throw error
        }
    }
}
