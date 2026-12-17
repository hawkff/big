package xyz.serenitty.big.security

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.state.syncDirectory
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The device half of a chat key wrap. Tests of the vault replace the Keystore with a software key store. */
internal interface DeviceKeys {
    val isDeviceSecure: Boolean

    /** Seals [plain] under a new key that needs the user, and authenticates [ad] with it. Needs [isDeviceSecure]. */
    suspend fun wrap(plain: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray

    /** Opens [wrap] once the user confirms; KEY_INVALIDATED if its key was removed or invalidated. */
    suspend fun unwrap(wrap: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray

    /** Deletes the key behind [wrap], if it still exists. */
    fun delete(wrap: ByteArray)

    /** The names of the chat keys that exist now. */
    fun inventory(): Set<String>

    /**
     * Deletes the keys of [inventory] that none of [wraps] uses, such as one left by an interrupted save or passphrase
     * change. Keys created after [inventory] was taken are never touched.
     */
    fun deleteUnused(inventory: Set<String>, wraps: List<ByteArray>)
}

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val GCM = "AES/GCM/NoPadding"
private const val DEVICE_WRAP_VERSION: Byte = 1
private const val ALIAS_ID_BYTES = 16
private const val CHAT_ALIAS_PREFIX = "chat-"
private const val DEVICE_WRAP_HEADER = 1 + ALIAS_ID_BYTES

// API 26-29 only: how long one credential confirmation authorizes the chat keys.
private const val CONFIRMATION_SECONDS = 15

private fun androidKeyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

private fun aesGcmKeySpec(alias: String) =
    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)

private fun newKeystoreKey(spec: KeyGenParameterSpec): SecretKey =
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(spec)
        generateKey()
    }

/**
 * Chat key wraps under non-exportable Keystore keys bound to the screen lock, one key per wrap: version, key alias ID,
 * GCM nonce, then the sealed bytes. On API 30+ every use needs a strong biometric or the device credential through a
 * CryptoObject; on API 26-29 a credential confirmation authorizes the key for [CONFIRMATION_SECONDS]. Removing the secure
 * screen lock invalidates the keys on both paths. A new biometric enrollment does not: Android invalidates on enrollment
 * only keys that a biometric alone authorizes, and these also accept the device credential or are time-bound.
 */
internal class KeystoreDeviceKeys(private val context: Context) : DeviceKeys {
    override val isDeviceSecure get() = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    override suspend fun wrap(plain: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
        val header = byteArrayOf(DEVICE_WRAP_VERSION) + randomBytes(ALIAS_ID_BYTES)
        val spec = aesGcmKeySpec(alias(header)).setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            spec.setUserAuthenticationValidityDurationSeconds(CONFIRMATION_SECONDS)
        }
        val key = newKeystoreKey(spec.build())
        try {
            val cipher = authorized(auth) { Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) } }
            return header + cipher.iv + finish(cipher, header + ad, plain)
        } catch (e: Throwable) {
            // Best effort: the original failure, such as CANCELLED, is what the caller needs; a key left here is deleted
            // by the vault's next start.
            try {
                delete(header)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    override suspend fun unwrap(wrap: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
        if (wrap.size < DEVICE_WRAP_HEADER + NONCE_BYTES + TAG_BYTES || wrap[0] != DEVICE_WRAP_VERSION) throw corrupt()
        val header = wrap.copyOf(DEVICE_WRAP_HEADER)
        val key = try {
            androidKeyStore().getKey(alias(header), null) as SecretKey?
        } catch (_: UnrecoverableKeyException) {
            null
        } ?: throw ChatVaultException(Reason.KEY_INVALIDATED)
        val nonce = GCMParameterSpec(TAG_BYTES * 8, wrap, DEVICE_WRAP_HEADER, NONCE_BYTES)
        val cipher = authorized(auth) { Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, nonce) } }
        return finish(cipher, header + ad, wrap.copyOfRange(DEVICE_WRAP_HEADER + NONCE_BYTES, wrap.size))
    }

    override fun delete(wrap: ByteArray) {
        if (wrap.size >= DEVICE_WRAP_HEADER && wrap[0] == DEVICE_WRAP_VERSION) androidKeyStore().deleteEntry(alias(wrap))
    }

    override fun inventory(): Set<String> = androidKeyStore().aliases().toList().filterTo(HashSet()) { it.startsWith(CHAT_ALIAS_PREFIX) }

    override fun deleteUnused(inventory: Set<String>, wraps: List<ByteArray>) {
        val keep = wraps.filter { it.size >= DEVICE_WRAP_HEADER && it[0] == DEVICE_WRAP_VERSION }.mapTo(HashSet(), ::alias)
        val store = androidKeyStore()
        for (alias in inventory - keep) store.deleteEntry(alias)
    }

    private fun alias(header: ByteArray) = CHAT_ALIAS_PREFIX + header.copyOfRange(1, DEVICE_WRAP_HEADER).joinToString("") { "%02x".format(it) }

    /** The key is validated by using it afterwards, never by the prompt's result alone. */
    private suspend fun authorized(auth: ChatAuthenticator, init: () -> Cipher): Cipher =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            auth.confirmDevice(useKey(init)) ?: throw ChatVaultException(Reason.CANCELLED)
        } else {
            auth.confirmDevice(null)
            useKey(init)
        }

    private fun <T> useKey(use: () -> T): T = try {
        use()
    } catch (_: KeyPermanentlyInvalidatedException) {
        throw ChatVaultException(Reason.KEY_INVALIDATED)
    } catch (_: UserNotAuthenticatedException) {
        throw ChatVaultException(Reason.CANCELLED)
    }

    // Keystore reports a use without valid authorization as a generic failure; the user can simply try again.
    private fun finish(cipher: Cipher, ad: ByteArray, input: ByteArray): ByteArray = try {
        cipher.updateAAD(ad)
        cipher.doFinal(input)
    } catch (_: AEADBadTagException) {
        throw corrupt()
    } catch (_: KeyPermanentlyInvalidatedException) {
        throw ChatVaultException(Reason.KEY_INVALIDATED)
    } catch (_: GeneralSecurityException) {
        throw ChatVaultException(Reason.CANCELLED)
    } catch (_: ProviderException) {
        throw ChatVaultException(Reason.CANCELLED)
    }
}

private const val DATABASE_KEY_VERSION: Byte = 1
private const val DATABASE_KEY_BYTES = 32
private val DATABASE_KEY_AD = "big-sign database key".toByteArray()
private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray()
private val databaseKeyLock = Any()

/**
 * The database key in [keyFile] (version, nonce, sealed key), unwrapped by the non-auth Keystore key [alias]. Creates
 * both on first use. A missing Keystore key or a file that fails to open throws IllegalStateException, and so does a
 * missing [keyFile] while one of [databases] is already encrypted: never a fresh key over existing data. A new key is
 * returned only once its file contents are synced, it reads back and opens to the key, and its directory is synced.
 */
internal fun databaseKey(
    keyFile: File,
    alias: String,
    databases: List<File>,
    syncFile: (FileDescriptor) -> Unit = FileDescriptor::sync,
): ByteArray = synchronized(databaseKeyLock) {
    var created: ByteArray? = null
    // An empty file is a first write that stopped early, before this staged write existed; it holds no key.
    if (keyFile.readOrNull()?.takeIf { it.isNotEmpty() } == null) {
        check(databases.none(::isEncryptedDatabase)) { "An encrypted database exists without its key" }
        // Replaces a wrapper key left by a first run that stopped before writing the file.
        val wrapKey = newKeystoreKey(aesGcmKeySpec(alias).build())
        val key = randomBytes(DATABASE_KEY_BYTES).also { created = it }
        val cipher = Cipher.getInstance(GCM).apply {
            init(Cipher.ENCRYPT_MODE, wrapKey)
            updateAAD(DATABASE_KEY_AD)
        }
        val sealed = byteArrayOf(DATABASE_KEY_VERSION) + cipher.iv + cipher.doFinal(key)
        // Staged, synced and renamed into place, so a stop at any point leaves either no key file, which a later start
        // writes again, or a complete one; never an empty or partial one.
        val staged = File(keyFile.path + ".staged")
        staged.delete()
        try {
            FileOutputStream(staged).use { output ->
                output.write(sealed)
                syncFile(output.fd)
            }
            if (!staged.renameTo(keyFile)) throw IOException("The database key file could not be put in place")
        } catch (e: IOException) {
            staged.delete()
            throw e
        }
    }
    // Nothing may be encrypted under a key whose wrapper is not durably stored, so the key always comes from the file as
    // read back, and its directory entry is synced.
    val stored = keyFile.readOrNull() ?: throw IllegalStateException("The database key file was not stored")
    val wrapKey = androidKeyStore().getKey(alias, null) as SecretKey? ?: throw IllegalStateException("The database key wrapper is gone")
    val sealedSize = DATABASE_KEY_BYTES + TAG_BYTES
    check(stored.size == 1 + NONCE_BYTES + sealedSize && stored[0] == DATABASE_KEY_VERSION) { "The database key file is damaged" }
    val key = try {
        Cipher.getInstance(GCM).apply {
            init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(TAG_BYTES * 8, stored, 1, NONCE_BYTES))
            updateAAD(DATABASE_KEY_AD)
        }.doFinal(stored, 1 + NONCE_BYTES, sealedSize)
    } catch (e: GeneralSecurityException) {
        throw IllegalStateException("The database key could not be unwrapped", e)
    }
    created?.let {
        val same = it.contentEquals(key)
        it.fill(0)
        check(same) { "The stored database key differs from the new one" }
    }
    // Also when the file already existed: a run that stopped before its sync may have left it only in the page cache.
    try {
        FileInputStream(keyFile).use { syncFile(it.fd) }
    } catch (e: IOException) {
        key.fill(0)
        throw e
    }
    syncDirectory(checkNotNull(keyFile.parentFile))
    key
}

private fun File.readOrNull(): ByteArray? = try {
    readBytes()
} catch (_: FileNotFoundException) {
    null
}

/** A database file without the plaintext SQLite header, so SQLCipher encrypted it. Sidecar files are skipped. */
private fun isEncryptedDatabase(file: File): Boolean {
    if (!file.isFile || file.length() < SQLITE_HEADER.size || listOf("-journal", "-wal", "-shm").any(file.name::endsWith)) return false
    val head = ByteArray(SQLITE_HEADER.size)
    DataInputStream(file.inputStream()).use { it.readFully(head) }
    return !head.contentEquals(SQLITE_HEADER)
}
