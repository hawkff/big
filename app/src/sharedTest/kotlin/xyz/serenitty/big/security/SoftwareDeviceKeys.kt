package xyz.serenitty.big.security

import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/** Device wraps under software keys, for tests of the real vault without a screen lock: alias, nonce, sealed bytes. */
internal class SoftwareDeviceKeys : DeviceKeys {
    @Volatile override var isDeviceSecure = true
    /** Synchronized; hold it while iterating. */
    val keys: MutableMap<Long, ByteArray> = Collections.synchronizedMap(HashMap())
    private val nextAlias = AtomicLong(1)

    override suspend fun wrap(plain: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
        auth.confirmDevice(null)
        val alias = nextAlias.getAndIncrement()
        val key = randomBytes(CHAT_KEY_BYTES).also { keys[alias] = it }
        val nonce = randomBytes(NONCE_BYTES)
        return alias.toBytes() + nonce + gcmEncrypt(key, nonce, alias.toBytes() + ad, plain)
    }

    override suspend fun unwrap(wrap: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
        val alias = ByteBuffer.wrap(wrap).long
        val key = keys[alias] ?: throw ChatVaultException(Reason.KEY_INVALIDATED)
        auth.confirmDevice(null)
        return gcmDecrypt(key, wrap.copyOfRange(8, 8 + NONCE_BYTES), wrap.copyOf(8) + ad, wrap, 8 + NONCE_BYTES) ?: throw corrupt()
    }

    override fun delete(wrap: ByteArray) {
        keys.remove(ByteBuffer.wrap(wrap).long)
    }

    override fun inventory(): Set<String> = synchronized(keys) { keys.keys.mapTo(HashSet()) { it.toString() } }

    override fun deleteUnused(inventory: Set<String>, wraps: List<ByteArray>) {
        val used = wraps.mapTo(HashSet()) { ByteBuffer.wrap(it).long.toString() }
        synchronized(keys) { keys.keys.removeAll { it.toString() in inventory && it.toString() !in used } }
    }
}
