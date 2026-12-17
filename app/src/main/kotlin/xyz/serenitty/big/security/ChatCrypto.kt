package xyz.serenitty.big.security

import xyz.serenitty.big.contract.CHAT_MAX_ENCODED_BYTES
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.isValid
import xyz.serenitty.big.contract.withinLimits
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.util.Strings

internal const val CHAT_KEY_BYTES = 32
internal const val NONCE_BYTES = 12
internal const val TAG_BYTES = 16
internal const val SALT_BYTES = 16

private val random = SecureRandom()

internal fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

internal fun randomChatId(): Long = (random.nextLong() and Long.MAX_VALUE).takeIf { it > 0 } ?: 1

internal fun corrupt() = ChatVaultException(Reason.CORRUPT)

/** What a record and a portable file encrypt. Not a data class, so its toString never shows the transcript. */
@Serializable
internal class StoredChat(val transcript: ChatTranscript, val options: ChatOptions)

internal fun encodeChat(chat: StoredChat): ByteArray = Json.encodeToString(StoredChat.serializer(), chat).toByteArray()

/** Decoding errors carry no cause: kotlinx messages quote the input, which is plaintext. */
internal fun decodeChat(json: ByteArray): StoredChat {
    val chat = try {
        Json.decodeFromString(StoredChat.serializer(), json.decodeToString())
    } catch (_: IllegalArgumentException) {
        throw corrupt()
    }
    if (!chat.transcript.withinLimits()) throw ChatVaultException(Reason.TOO_LARGE)
    if (!chat.transcript.isValid(saved = true)) throw corrupt()
    return chat
}

/** AES-256-GCM with a 128-bit tag; [nonce] must never repeat under [key]. */
internal fun gcmEncrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, plain: ByteArray): ByteArray =
    gcm(Cipher.ENCRYPT_MODE, key, nonce, ad).doFinal(plain)

/** Null when the tag does not verify. */
internal fun gcmDecrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, sealed: ByteArray, offset: Int = 0, length: Int = sealed.size - offset): ByteArray? =
    try {
        gcm(Cipher.DECRYPT_MODE, key, nonce, ad).doFinal(sealed, offset, length)
    } catch (_: AEADBadTagException) {
        null
    }

private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, ad: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
    updateAAD(ad)
}

internal fun Long.toBytes(): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(this).array()

private const val RECORD_VERSION: Byte = 1
private val RECORD_DOMAIN = "big-sign chat record".toByteArray()

/**
 * A record's ciphertext: version, nonce, then the sealed [chat]. The associated data binds the version and record [id],
 * so a ciphertext moved to another record does not open.
 */
internal fun sealChat(key: ByteArray, id: Long, chat: StoredChat): ByteArray {
    val header = byteArrayOf(RECORD_VERSION) + randomBytes(NONCE_BYTES)
    val plain = encodeChat(chat)
    try {
        return header + gcmEncrypt(key, header.copyOfRange(1, header.size), RECORD_DOMAIN + header + id.toBytes(), plain)
    } finally {
        plain.fill(0)
    }
}

internal fun openChat(key: ByteArray, id: Long, sealed: ByteArray): StoredChat {
    val headerSize = 1 + NONCE_BYTES
    if (sealed.size < headerSize + TAG_BYTES || sealed.size > CHAT_MAX_ENCODED_BYTES || sealed[0] != RECORD_VERSION) throw corrupt()
    val header = sealed.copyOf(headerSize)
    val plain = gcmDecrypt(key, header.copyOfRange(1, headerSize), RECORD_DOMAIN + header + id.toBytes(), sealed, headerSize)
        ?: throw corrupt()
    try {
        return decodeChat(plain)
    } finally {
        plain.fill(0)
    }
}

/**
 * Argon2id cost. Writers use [ARGON2_COST]; readers accept only [isAccepted] costs: never weaker than it, and at most
 * 64 MiB and 3 passes' worth of 64 MiB, which bounds the memory and time a file can demand.
 */
internal class Argon2Cost(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    val isAccepted get() = memoryKiB in ARGON2_COST.memoryKiB..64 * 1024 && iterations in ARGON2_COST.iterations..8 &&
        memoryKiB.toLong() * iterations <= 3L * 64 * 1024 && parallelism in 1..4
}

// 19 MiB, t=2, p=1 is the OWASP minimum for Argon2id. Bouncy Castle runs it in pure Java with p lanes in sequence:
// about 0.26 s on the API 35 x86_64 emulator, so roughly 0.5-1 s on a low-end phone, within small devices' heaps.
internal val ARGON2_COST = Argon2Cost(19 * 1024, 2, 1)

/**
 * Argon2id over the UTF-8 of [passphrase] in Unicode NFC, so keyboards that compose accents differently agree. Text that
 * is not valid UTF-16, such as an unpaired surrogate, can be no stored passphrase and is WRONG_PASSPHRASE.
 */
private fun argon2id(passphrase: CharArray, salt: ByteArray, cost: Argon2Cost): ByteArray {
    val text = CharBuffer.wrap(passphrase)
    // shortcut: a passphrase not already in NFC passes through an immutable String that cannot be zeroed; typed text is
    // almost always NFC already. Normalize into a char buffer if this ever matters.
    val normalized = if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) {
        passphrase.copyOf()
    } else {
        Normalizer.normalize(text, Normalizer.Form.NFC).toCharArray()
    }
    val password = try {
        Strings.toUTF8ByteArray(normalized)
    } catch (_: IllegalStateException) {
        throw ChatVaultException(Reason.WRONG_PASSPHRASE)
    } finally {
        normalized.fill('\u0000')
    }
    try {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(cost.memoryKiB)
            .withIterations(cost.iterations)
            .withParallelism(cost.parallelism)
            .build()
        return ByteArray(CHAT_KEY_BYTES).also { Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password, it) }
    } finally {
        password.fill(0)
    }
}

/** Version, Argon2id cost, salt and nonces: the authenticated header shared by passphrase wraps and portable files. */
internal class KdfHeader(val bytes: ByteArray, val cost: Argon2Cost, val salt: ByteArray, val nonces: List<ByteArray>) {
    fun deriveKey(passphrase: CharArray) = argon2id(passphrase, salt, cost)

    companion object {
        /** [prefix] (magic and version), cost, a fresh salt and [nonceCount] fresh nonces. */
        fun create(prefix: ByteArray, nonceCount: Int): KdfHeader {
            val salt = randomBytes(SALT_BYTES)
            val nonces = List(nonceCount) { randomBytes(NONCE_BYTES) }
            val bytes = ByteBuffer.allocate(size(prefix, nonceCount)).put(prefix).putInt(ARGON2_COST.memoryKiB)
                .put(ARGON2_COST.iterations.toByte()).put(ARGON2_COST.parallelism.toByte()).put(salt)
            nonces.forEach(bytes::put)
            return KdfHeader(bytes.array(), ARGON2_COST, salt, nonces)
        }

        /** Parses the header at the start of [data], which must begin with [prefix]; anything else is CORRUPT. */
        fun parse(data: ByteArray, prefix: ByteArray, nonceCount: Int): KdfHeader {
            val size = size(prefix, nonceCount)
            if (data.size < size || !data.copyOf(prefix.size).contentEquals(prefix)) throw corrupt()
            val buffer = ByteBuffer.wrap(data, prefix.size, size - prefix.size)
            val cost = Argon2Cost(buffer.int, buffer.get().toInt(), buffer.get().toInt())
            if (!cost.isAccepted) throw corrupt()
            val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
            val nonces = List(nonceCount) { ByteArray(NONCE_BYTES).also { buffer.get(it) } }
            return KdfHeader(data.copyOf(size), cost, salt, nonces)
        }

        fun size(prefix: ByteArray, nonceCount: Int) = prefix.size + 4 + 1 + 1 + SALT_BYTES + nonceCount * NONCE_BYTES
    }
}

private val PASSPHRASE_WRAP_PREFIX = byteArrayOf(1)

/**
 * Passphrase wrap version 1: the chat key sealed under Argon2id of the NFC-normalized UTF-8 [passphrase] with a fresh
 * salt; the header, then the sealed key.
 */
internal fun passphraseWrap(chatKey: ByteArray, passphrase: CharArray): ByteArray {
    val header = KdfHeader.create(PASSPHRASE_WRAP_PREFIX, 1)
    val kek = header.deriveKey(passphrase)
    try {
        return header.bytes + gcmEncrypt(kek, header.nonces[0], header.bytes, chatKey)
    } finally {
        kek.fill(0)
    }
}

internal fun openPassphraseWrap(wrap: ByteArray, passphrase: CharArray): ByteArray {
    val header = KdfHeader.parse(wrap, PASSPHRASE_WRAP_PREFIX, 1)
    if (wrap.size != header.bytes.size + CHAT_KEY_BYTES + TAG_BYTES) throw corrupt()
    val kek = header.deriveKey(passphrase)
    try {
        return gcmDecrypt(kek, header.nonces[0], header.bytes, wrap, header.bytes.size) ?: throw ChatVaultException(Reason.WRONG_PASSPHRASE)
    } finally {
        kek.fill(0)
    }
}
