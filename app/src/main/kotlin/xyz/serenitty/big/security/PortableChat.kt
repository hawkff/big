package xyz.serenitty.big.security

import xyz.serenitty.big.contract.CHAT_MAX_ENCODED_BYTES
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import java.io.InputStream

/**
 * The portable chat file, version 1:
 *
 *     magic "BIG-CHAT" | version 1 | Argon2id memory KiB (u32 BE) | iterations (u8) | parallelism (u8) | salt (16)
 *     | key nonce (12) | transcript nonce (12) | wrapped chat key (32 + 16 tag) | transcript (JSON + 16 tag)
 *
 * Everything before the wrapped key is the header, the associated data of both AES-256-GCM seals. The wrapped key is
 * sealed under Argon2id(UTF-8 of the passphrase in Unicode NFC, salt); the transcript, a [StoredChat], under the chat
 * key.
 */
private val PORTABLE_PREFIX = "BIG-CHAT".toByteArray() + 1.toByte()

private val PORTABLE_HEADER_SIZE = KdfHeader.size(PORTABLE_PREFIX, 2)

internal class PortableChat(val key: ByteArray, val chat: StoredChat)

internal fun encodePortable(chat: StoredChat, chatKey: ByteArray, passphrase: CharArray): ByteArray {
    val header = KdfHeader.create(PORTABLE_PREFIX, 2)
    val kek = header.deriveKey(passphrase)
    val wrappedKey = try { gcmEncrypt(kek, header.nonces[0], header.bytes, chatKey) } finally { kek.fill(0) }
    val plain = encodeChat(chat)
    try {
        return header.bytes + wrappedKey + gcmEncrypt(chatKey, header.nonces[1], header.bytes, plain)
    } finally {
        plain.fill(0)
    }
}

private const val READ_BYTES = 64 * 1024

/**
 * Reads a document that should be a portable chat. Its buffer starts at 64 KiB and grows only as needed, to at most
 * [CHAT_MAX_ENCODED_BYTES]; a longer document is TOO_LARGE. A document whose header is not a portable chat's is rejected
 * as soon as the header has arrived (CORRUPT).
 */
internal fun readPortable(input: InputStream): ByteArray {
    var data = ByteArray(READ_BYTES)
    var size = 0
    val buffer = ByteArray(READ_BYTES)
    var headerChecked = false
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count > CHAT_MAX_ENCODED_BYTES - size) throw ChatVaultException(Reason.TOO_LARGE)
        if (size + count > data.size) data = data.copyOf(grownCapacity(data.size, size + count))
        buffer.copyInto(data, size, 0, count)
        size += count
        if (!headerChecked && size >= PORTABLE_HEADER_SIZE) {
            KdfHeader.parse(data, PORTABLE_PREFIX, 2)
            headerChecked = true
        }
    }
    return if (size == data.size) data else data.copyOf(size)
}

/** Doubles [capacity] until it holds [needed] bytes, never past [CHAT_MAX_ENCODED_BYTES]. */
internal fun grownCapacity(capacity: Int, needed: Int): Int =
    minOf(maxOf(capacity.toLong() * 2, needed.toLong()), CHAT_MAX_ENCODED_BYTES.toLong()).toInt()

/** Checks size, magic, version and cost without the passphrase, so a bad file fails before the user is asked. */
internal fun checkPortable(file: ByteArray): KdfHeader {
    if (file.size > CHAT_MAX_ENCODED_BYTES) throw ChatVaultException(Reason.TOO_LARGE)
    val header = KdfHeader.parse(file, PORTABLE_PREFIX, 2)
    if (file.size < PORTABLE_HEADER_SIZE + CHAT_KEY_BYTES + TAG_BYTES * 2) throw corrupt()
    return header
}

/** Verifies both tags and the transcript before returning anything. */
internal fun decodePortable(file: ByteArray, passphrase: CharArray): PortableChat {
    val header = checkPortable(file)
    val kek = header.deriveKey(passphrase)
    val keyEnd = PORTABLE_HEADER_SIZE + CHAT_KEY_BYTES + TAG_BYTES
    val key = try {
        gcmDecrypt(kek, header.nonces[0], header.bytes, file, PORTABLE_HEADER_SIZE, CHAT_KEY_BYTES + TAG_BYTES)
            ?: throw ChatVaultException(Reason.WRONG_PASSPHRASE)
    } finally {
        kek.fill(0)
    }
    try {
        val plain = gcmDecrypt(key, header.nonces[1], header.bytes, file, keyEnd) ?: throw corrupt()
        try {
            return PortableChat(key, decodeChat(plain))
        } finally {
            plain.fill(0)
        }
    } catch (e: Throwable) {
        key.fill(0)
        throw e
    }
}
