package xyz.serenitty.big.backup

import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import java.io.Reader
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind

// Check exact token types and unique keys without building a JSON tree or trusting input nesting.
@OptIn(ExperimentalSerializationApi::class)
internal class StrictBackupJson(private val reader: Reader) {
    private var next = reader.read()
    private var items = 0
    /** Every record key seen; unknown keys are rejected, so this stays within the schema's names. */
    val keys = mutableSetOf<String>()

    fun validate(descriptor: SerialDescriptor) {
        value(descriptor)
        whitespace()
        require(next == -1)
    }

    private fun value(descriptor: SerialDescriptor) {
        whitespace()
        when (descriptor.kind) {
            StructureKind.CLASS -> record(descriptor)
            StructureKind.LIST -> collection(descriptor.getElementDescriptor(0))
            PrimitiveKind.STRING, SerialKind.ENUM -> quoted()
            PrimitiveKind.INT -> integer()
            PrimitiveKind.BOOLEAN -> {
                val literal = if (next == 't'.code) "true" else "false"
                literal.forEach { require(take(it)) }
            }
            else -> error("Unexpected backup schema: ${descriptor.kind}")
        }
    }

    private fun record(descriptor: SerialDescriptor) {
        require(take('{'))
        val fields = 0 until descriptor.elementsCount
        val seen = BooleanArray(fields.count())
        val maxKeyLength = fields.maxOf { descriptor.getElementName(it).length }
        whitespace()
        if (!take('}')) {
            do {
                whitespace()
                val key = quoted(maxKeyLength)
                val index = descriptor.getElementIndex(key)
                require(index in fields && !seen[index])
                seen[index] = true
                keys += key
                whitespace()
                require(take(':'))
                value(descriptor.getElementDescriptor(index))
                whitespace()
            } while (take(','))
            require(take('}'))
        }
        require(fields.all { seen[it] || descriptor.isElementOptional(it) })
    }

    private fun collection(element: SerialDescriptor) {
        require(take('['))
        whitespace()
        if (take(']')) return
        do {
            if (++items > BACKUP_MAX_ITEMS) throw BackupLimitExceeded(isByteLimit = false)
            value(element)
            whitespace()
        } while (take(','))
        require(take(']'))
    }

    private fun quoted(maxKeyLength: Int? = null): String {
        require(take('"'))
        val key = maxKeyLength?.let { StringBuilder(it) }
        var needsLowSurrogate = false
        while (!take('"')) {
            require(next >= 0x20)
            val char = if (take('\\')) escape() else read().toChar()
            require(char.isLowSurrogate() == needsLowSurrogate)
            needsLowSurrogate = char.isHighSurrogate()
            if (key != null) {
                require(key.length < checkNotNull(maxKeyLength))
                key.append(char)
            }
        }
        require(!needsLowSurrogate)
        return key?.toString().orEmpty()
    }

    private fun escape(): Char = when (val char = read().toChar()) {
        '"', '\\', '/' -> char
        'b' -> '\b'
        'f' -> '\u000c'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'u' -> {
            var code = 0
            repeat(4) {
                val digit = read().toChar()
                code = 16 * code + when (digit) {
                    in '0'..'9' -> digit - '0'
                    in 'a'..'f' -> digit - 'a' + 10
                    in 'A'..'F' -> digit - 'A' + 10
                    else -> throw IllegalArgumentException("Invalid JSON escape")
                }
            }
            code.toChar()
        }
        else -> throw IllegalArgumentException("Invalid JSON escape")
    }

    private fun integer() {
        take('-')
        if (take('0')) return
        require(next in '1'.code..'9'.code)
        do { read() } while (next in '0'.code..'9'.code)
    }

    private fun whitespace() {
        while (next == ' '.code || next == '\n'.code || next == '\r'.code || next == '\t'.code) read()
    }

    private fun take(char: Char): Boolean {
        if (next != char.code) return false
        read()
        return true
    }

    private fun read(): Int = next.also { next = reader.read() }
}
