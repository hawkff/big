package xyz.serenitty.big.backup

import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_MAX_BYTES
import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignPreferences
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.SequenceInputStream
import java.nio.charset.CodingErrorAction
import java.util.Collections
import kotlinx.serialization.ExperimentalSerializationApi
import xyz.serenitty.big.contract.backupJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject

// Acknowledging the flash notice is per device: never exported, rejected on import, kept locally on restore.
private val deviceLocalSetting = SignPreferences::flashNoticeSeen.name
private val versionTwoSettings = listOf(SignPreferences::maxBrightness, SignPreferences::attentionFlash, SignPreferences::shakeToFlash)
    .map { it.name }

internal class BackupLimitExceeded(val isByteLimit: Boolean) : IllegalArgumentException(
    if (isByteLimit) "Backup exceeds $BACKUP_MAX_BYTES bytes" else "Backup exceeds $BACKUP_MAX_ITEMS items",
)

@OptIn(ExperimentalSerializationApi::class)
internal object BackupCodec {
    /** Does not close [input]. */
    fun decode(input: InputStream): SignBackup {
        val bytes = BackupBytes()
        val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(chunk, 0, minOf(chunk.size, BACKUP_MAX_BYTES - bytes.size + 1))
            if (count < 0) break
            require(count > 0)
            bytes.write(chunk, 0, count)
        }
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val keys = InputStreamReader(bytes.input(), utf8).buffered().use {
            StrictBackupJson(it).apply { validate(SignBackup.serializer().descriptor) }.keys
        }
        require(deviceLocalSetting !in keys)
        val backup = backupJson.decodeFromStream<SignBackup>(bytes.input())
        require(backup.version != 1 || versionTwoSettings.none { it in keys })
        return backup.also(::validate)
    }

    fun encode(backup: SignBackup): BackupBytes {
        require(backup.version == BACKUP_VERSION)
        validate(backup)
        return BackupBytes().also { write(backup, it) }
    }

    /** The exact exported bytes, without validation; export size checks count this output. */
    fun write(backup: SignBackup, output: OutputStream) {
        val settings = JsonObject(backupJson.encodeToJsonElement(backup.settings).jsonObject - deviceLocalSetting)
        val head = "{\"format\":${backupJson.encodeToString(backup.format)},\"version\":${backup.version},\"settings\":$settings"
        output.write(head.encodeToByteArray())
        backup.content?.let {
            output.write(",\"content\":".encodeToByteArray())
            backupJson.encodeToStream(it, output)
        }
        output.write('}'.code)
    }

    private fun validate(backup: SignBackup) {
        require(backup.format == BACKUP_FORMAT && backup.version in 1..BACKUP_VERSION)
        backup.settings.validate()
        var minBytes = 0
        fun text(value: String, allowBlank: Boolean = false) {
            if (value.length > BACKUP_MAX_BYTES - minBytes) throw BackupLimitExceeded(isByteLimit = true)
            require(allowBlank || value.isNotBlank())
            var index = 0
            while (index < value.length) {
                val char = value[index++]
                minBytes += when {
                    char.isHighSurrogate() -> {
                        require(index < value.length && value[index++].isLowSurrogate())
                        4
                    }
                    char.isLowSurrogate() -> throw IllegalArgumentException("Unpaired UTF-16 surrogate")
                    else -> when (char) {
                        '"', '\\', '\b', '\u000c', '\n', '\r', '\t' -> 2
                        in '\u0000'..'\u001f' -> 6
                        in '\u0020'..'\u007f' -> 1
                        in '\u0080'..'\u07ff' -> 2
                        else -> 3
                    }
                }
                if (minBytes > BACKUP_MAX_BYTES) throw BackupLimitExceeded(isByteLimit = true)
            }
        }
        text(backup.settings.font)
        val content = backup.content ?: return
        var items = content.recents.size.toLong() + content.favorites.size + content.decks.size
        if (items > BACKUP_MAX_ITEMS) throw BackupLimitExceeded(isByteLimit = false)
        content.decks.forEach {
            items += it.slides.size
            if (items > BACKUP_MAX_ITEMS) throw BackupLimitExceeded(isByteLimit = false)
        }
        text(content.current, allowBlank = true)
        for (collection in listOf(content.recents, content.favorites)) {
            collection.forEach { text(it) }
            require(collection.toSet().size == collection.size)
        }
        content.decks.forEach { deck ->
            require(deck.name.length <= MAX_DECK_NAME_LENGTH)
            text(deck.name)
            require(deck.slides.isNotEmpty())
            deck.slides.forEach { text(it) }
        }
    }
}

// Keep the bounded payload in chunks to avoid copying it into larger contiguous arrays.
internal class BackupBytes : OutputStream() {
    private val chunks = mutableListOf<ByteArray>()
    var size: Int = 0
        private set

    override fun write(value: Int) {
        checkRoom(1)
        chunkForWrite()[size % DEFAULT_BUFFER_SIZE] = value.toByte()
        size++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
        checkRoom(length)
        var copied = 0
        while (copied < length) {
            val start = size % DEFAULT_BUFFER_SIZE
            val count = minOf(length - copied, DEFAULT_BUFFER_SIZE - start)
            bytes.copyInto(chunkForWrite(), start, offset + copied, offset + copied + count)
            size += count
            copied += count
        }
    }

    private fun checkRoom(length: Int) {
        if (length > BACKUP_MAX_BYTES - size) throw BackupLimitExceeded(isByteLimit = true)
    }

    private fun chunkForWrite(): ByteArray {
        if (size % DEFAULT_BUFFER_SIZE == 0) chunks += ByteArray(DEFAULT_BUFFER_SIZE)
        return chunks.last()
    }

    fun input(): InputStream = SequenceInputStream(Collections.enumeration(chunks.mapIndexed { index, chunk ->
        ByteArrayInputStream(chunk, 0, minOf(chunk.size, size - index * DEFAULT_BUFFER_SIZE))
    }))

    fun writeTo(output: OutputStream) {
        chunks.forEachIndexed { index, chunk ->
            output.write(chunk, 0, minOf(chunk.size, size - index * DEFAULT_BUFFER_SIZE))
        }
    }
}
