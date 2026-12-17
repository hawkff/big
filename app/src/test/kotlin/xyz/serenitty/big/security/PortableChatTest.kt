package xyz.serenitty.big.security

import xyz.serenitty.big.contract.CHAT_MAX_ENCODED_BYTES
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PortableChatTest {
    private val transcript = ChatTranscript(
        "Library", mapOf(ChatSide.A to null, ChatSide.B to "Sam"), emptyMap(),
        listOf(ChatMessage(1, ChatSide.A, "Is this seat taken?", 1), ChatMessage(2, ChatSide.B, "No, go ahead", 2)), 1f,
    )
    private val chat = StoredChat(transcript, ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE))
    private val key = randomBytes(CHAT_KEY_BYTES)
    private val passphrase = "tea at noon"
    private val file = encodePortable(chat, key, passphrase.toCharArray())

    // Offsets of each field in version 1, from the format comment in PortableChat.kt.
    private val fields = mapOf(
        "magic" to 0, "version" to 8, "memory" to 9, "iterations" to 13, "parallelism" to 14, "salt" to 15,
        "key nonce" to 31, "transcript nonce" to 43, "wrapped key" to 55, "wrapped key tag" to 87, "transcript" to 103,
        "transcript tag" to file.size - 1,
    )

    private fun decode(bytes: ByteArray, typed: String = passphrase) = decodePortable(bytes, typed.toCharArray())

    @Test fun aFileRoundTripsWithItsPassphrase() {
        assertTrue(file.copyOf(8).contentEquals("BIG-CHAT".toByteArray()))
        assertFalse(String(file, Charsets.ISO_8859_1).contains("seat taken"))
        val opened = decode(file)
        assertArrayEquals(key, opened.key)
        assertEquals(transcript, opened.chat.transcript)
        assertEquals(chat.options, opened.chat.options)
    }

    @Test fun eachExportUsesAFreshSaltAndNonces() {
        val again = encodePortable(chat, key, passphrase.toCharArray())
        // Salt, key nonce and transcript nonce, each on its own.
        for ((from, to) in listOf(15 to 31, 31 to 43, 43 to 55)) {
            assertFalse(file.copyOfRange(from, to).contentEquals(again.copyOfRange(from, to)))
        }
    }

    @Test fun aWrongPassphraseIsReported() {
        expect(Reason.WRONG_PASSPHRASE) { decode(file, "tea at nine") }
        expect(Reason.WRONG_PASSPHRASE) { decode(file, "") }
    }

    @Test fun tamperingWithAnyFieldIsRejected() {
        for ((field, offset) in fields) {
            val reason = try {
                decode(file.flipped(offset))
                fail("Tampered $field was accepted")
                null
            } catch (e: ChatVaultException) {
                e.reason
            }
            // A changed cost, salt or nonce derives another key, which looks exactly like a wrong passphrase.
            val expected = when (field) {
                "magic", "version", "parallelism", "transcript", "transcript tag" -> setOf(Reason.CORRUPT)
                else -> setOf(Reason.CORRUPT, Reason.WRONG_PASSPHRASE)
            }
            assertTrue("$field gave $reason", reason in expected)
        }
    }

    @Test fun truncatedFilesAreCorrupt() {
        for (size in listOf(0, 8, 9, 54, 55, 102, 103, 118, 119, file.size - 1)) {
            expect(Reason.CORRUPT) { decode(file.copyOf(size)) }
        }
        expect(Reason.CORRUPT) { checkPortable(file.copyOf(54)) }
    }

    @Test fun oversizeFilesAreRejectedBeforeParsing() {
        expect(Reason.TOO_LARGE) { checkPortable(file.copyOf(CHAT_MAX_ENCODED_BYTES + 1)) }
    }

    @Test fun unknownVersionsAreCorrupt() {
        for (version in listOf(0, 2, 255)) {
            expect(Reason.CORRUPT) { checkPortable(file.copyOf().also { it[8] = version.toByte() }) }
        }
    }

    @Test fun anInvalidTranscriptInsideAnAuthenticFileIsRejected() {
        val untitled = encodePortable(StoredChat(transcript.copy(title = ""), chat.options), key, passphrase.toCharArray())
        expect(Reason.CORRUPT) { decode(untitled) }
    }

    /** Serves [prefix] and then zeros up to [size] bytes, at most [chunk] per read, counting what it served. */
    private class Document(private val prefix: ByteArray, private val size: Long, private val chunk: Int = Int.MAX_VALUE) : InputStream() {
        var served = 0L
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (served >= size) return -1
            val count = minOf(length.toLong(), size - served, chunk.toLong()).toInt()
            for (i in 0 until count) buffer[offset + i] = prefix.getOrElse((served + i).toInt()) { 0 }
            served += count
            return count
        }
    }

    @Test fun readingADocumentStopsAtTheLimitAndAtABadHeader() {
        assertArrayEquals(file, readPortable(Document(file, file.size.toLong())))
        val huge = Document(file, CHAT_MAX_ENCODED_BYTES + 1L)
        expect(Reason.TOO_LARGE) { readPortable(huge) }
        assertTrue(huge.served <= CHAT_MAX_ENCODED_BYTES + 64 * 1024)
        val notAChat = Document("SQLite format 3".toByteArray(), CHAT_MAX_ENCODED_BYTES.toLong())
        expect(Reason.CORRUPT) { readPortable(notAChat) }
        assertEquals(64L * 1024, notAChat.served)
    }

    @Test fun shortReadsReadWholeDocumentsAndStopAtTheLimit() {
        val chunk = 60 * 1024
        assertArrayEquals(file, readPortable(Document(file, file.size.toLong(), chunk = 7)))
        val big = file + ByteArray(5 * chunk)
        assertArrayEquals(big, readPortable(Document(big, big.size.toLong(), chunk)))
        expect(Reason.TOO_LARGE) { readPortable(Document(file, CHAT_MAX_ENCODED_BYTES + 1L, chunk)) }
    }

    @Test fun theReadBufferNeverGrowsPastTheLimit() {
        // 60 KiB reads would take a buffer that doubles from its first read to 30 MiB, then 60 MiB.
        val chunk = 60 * 1024
        var capacity = 64 * 1024
        var size = 0
        while (size + chunk <= CHAT_MAX_ENCODED_BYTES) {
            size += chunk
            if (size > capacity) capacity = grownCapacity(capacity, size)
            assertTrue(capacity in size..CHAT_MAX_ENCODED_BYTES)
        }
        assertEquals(CHAT_MAX_ENCODED_BYTES, grownCapacity(CHAT_MAX_ENCODED_BYTES / 2 + 1, CHAT_MAX_ENCODED_BYTES / 2 + 2))
    }
}
