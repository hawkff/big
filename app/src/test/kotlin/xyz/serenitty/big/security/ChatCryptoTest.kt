package xyz.serenitty.big.security

import xyz.serenitty.big.contract.CHAT_MAX_MESSAGES
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class ChatCryptoTest {
    private val transcript = ChatTranscript(
        "Seat 14C", mapOf(ChatSide.A to "Ann", ChatSide.B to null), mapOf(ChatSide.A to 0x336699, ChatSide.B to null),
        listOf(ChatMessage(1, ChatSide.A, "Can we swap seats?", 5), ChatMessage(2, ChatSide.B, "Sure", 6)), 1.5f,
    )
    private val chat = StoredChat(transcript, ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.ONE_MINUTE))
    private val key = randomBytes(CHAT_KEY_BYTES)

    @Test fun aRecordOpensOnlyUnderItsKeyAndId() {
        val sealed = sealChat(key, 7, chat)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("swap seats"))
        val opened = openChat(key, 7, sealed)
        assertEquals(transcript, opened.transcript)
        assertEquals(chat.options, opened.options)

        expect(Reason.CORRUPT) { openChat(key, 8, sealed) }
        expect(Reason.CORRUPT) { openChat(randomBytes(CHAT_KEY_BYTES), 7, sealed) }
        for (index in sealed.indices step 7) expect(Reason.CORRUPT) { openChat(key, 7, sealed.flipped(index)) }
        expect(Reason.CORRUPT) { openChat(key, 7, sealed.copyOf(sealed.size - 1)) }
        expect(Reason.CORRUPT) { openChat(key, 7, ByteArray(0)) }
    }

    @Test fun everyWriteUsesAFreshNonce() {
        val first = sealChat(key, 7, chat)
        val second = sealChat(key, 7, chat)
        assertFalse(first.copyOfRange(1, 1 + NONCE_BYTES).contentEquals(second.copyOfRange(1, 1 + NONCE_BYTES)))
    }

    @Test fun aPassphraseWrapOpensOnlyWithItsPassphrase() {
        val wrap = passphraseWrap(key, "correct horse".toCharArray())
        assertArrayEquals(key, openPassphraseWrap(wrap, "correct horse".toCharArray()))
        expect(Reason.WRONG_PASSPHRASE) { openPassphraseWrap(wrap, "correct hors".toCharArray()) }
        expect(Reason.WRONG_PASSPHRASE) { openPassphraseWrap(wrap.flipped(wrap.size - 1), "correct horse".toCharArray()) }
        expect(Reason.CORRUPT) { openPassphraseWrap(wrap.copyOf(wrap.size - 1), "correct horse".toCharArray()) }
        expect(Reason.CORRUPT) { openPassphraseWrap(wrap.flipped(0), "correct horse".toCharArray()) }
    }

    @Test fun passphrasesAreComparedInUnicodeNfc() {
        val wrap = passphraseWrap(key, "caf\u00e9".toCharArray())
        assertArrayEquals(key, openPassphraseWrap(wrap, "cafe\u0301".toCharArray()))
        val decomposed = passphraseWrap(key, "cafe\u0301".toCharArray())
        assertArrayEquals(key, openPassphraseWrap(decomposed, "caf\u00e9".toCharArray()))
    }

    @Test fun aPassphraseThatIsNotValidUtf16IsAWrongPassphrase() {
        val wrap = passphraseWrap(randomBytes(CHAT_KEY_BYTES), "café".toCharArray())
        for (broken in listOf("caf\uD83D", "\uDE00caf")) {
            expect(Reason.WRONG_PASSPHRASE) { passphraseWrap(randomBytes(CHAT_KEY_BYTES), broken.toCharArray()) }
            expect(Reason.WRONG_PASSPHRASE) { openPassphraseWrap(wrap, broken.toCharArray()) }
        }
    }

    @Test fun costsOutsideTheAcceptedRangeAreRejectedBeforeDerivingAKey() {
        assertEquals(true, ARGON2_COST.isAccepted)
        assertFalse(Argon2Cost(ARGON2_COST.memoryKiB - 1, ARGON2_COST.iterations, 1).isAccepted)
        assertFalse(Argon2Cost(ARGON2_COST.memoryKiB, 1, 1).isAccepted)
        assertFalse(Argon2Cost(64 * 1024 + 1, ARGON2_COST.iterations, 1).isAccepted)
        assertFalse(Argon2Cost(ARGON2_COST.memoryKiB, 9, 1).isAccepted)
        assertEquals(true, Argon2Cost(64 * 1024, 3, 1).isAccepted)
        assertFalse(Argon2Cost(64 * 1024, 4, 1).isAccepted)
        assertFalse(Argon2Cost(ARGON2_COST.memoryKiB, ARGON2_COST.iterations, 0).isAccepted)
        // A memory cost in the terabytes is refused before any allocation.
        expect(Reason.CORRUPT) { openPassphraseWrap(passphraseWrap(key, "pw".toCharArray()).flipped(1, 0x40), "pw".toCharArray()) }
    }

    @Test fun decodingRejectsInvalidTranscriptsWithoutQuotingThem() {
        val tooMany = StoredChat(transcript.copy(messages = List(CHAT_MAX_MESSAGES + 1) { ChatMessage(it.toLong(), ChatSide.A, "", 0) }), chat.options)
        expect(Reason.TOO_LARGE) { decodeChat(encodeChat(tooMany)) }
        expect(Reason.CORRUPT) { decodeChat(encodeChat(StoredChat(transcript.copy(title = " "), chat.options))) }
        val error = expect(Reason.CORRUPT) { decodeChat(encodeChat(chat).decodeToString().replace("\"zoom\"", "\"zoomed\"").toByteArray()) }
        assertNull(error.cause)
        assertFalse(error.toString().contains("swap seats"))
    }
}

internal fun ByteArray.flipped(index: Int, mask: Int = 1) = copyOf().also { it[index] = (it[index].toInt() xor mask).toByte() }

internal inline fun expect(reason: Reason, block: () -> Unit): ChatVaultException {
    try {
        block()
    } catch (e: ChatVaultException) {
        assertEquals(reason, e.reason)
        return e
    }
    fail("Expected $reason")
    throw AssertionError()
}
