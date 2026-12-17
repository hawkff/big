package xyz.serenitty.big.backup

import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_MAX_BYTES
import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.Lettering
import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.state.checkEncodedSize
import xyz.serenitty.big.state.validate
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class BackupCodecTest {
    private val empty = BackupContent("", emptyList(), emptyList(), emptyList())
    private val settingsOnly = SignBackup(BACKUP_FORMAT, BACKUP_VERSION, SignPreferences())
    private val unvalidatedJson = Json { encodeDefaults = true; explicitNulls = false }

    @Test fun versionOneFixturePreservesEverySettingAndExactOrderedContentWithNewSettingsAtDefaults() {
        val backup = fixture("v1.json").use(BackupCodec::decode)
        assertEquals(SignBackup(
            BACKUP_FORMAT, 1,
            SignPreferences(Palette.NORD, true, false, "sans-serif-medium", -65536, -1, false,
                Lettering.ROUND_LED, Glass.REFRACTIVE, 40, 23, 100, 0),
            BackupContent(
                "  雪 🌨️\nخلية é  ",
                listOf("second", "FIRST", " first "),
                listOf("Saved\nline two", "second"),
                listOf(SignDeck("Set", listOf("One", "Two", "One")), SignDeck("Set", listOf("Encore"))),
            ),
        ), backup)
        val current = backup.copy(version = BACKUP_VERSION)
        assertEquals(current, roundTrip(current))
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.encode(backup) }
    }

    @Test fun versionTwoFixtureRoundTripsPresentationSettings() {
        val backup = fixture("v2.json").use(BackupCodec::decode)
        assertEquals(SignBackup(
            BACKUP_FORMAT, 2,
            SignPreferences(Palette.AYU, false, true, "serif", -16777216, -256, true,
                Lettering.SQUARE_LED, Glass.FROSTED, 4, 20, 50, 30,
                maxBrightness = false, attentionFlash = false, shakeToFlash = true),
            BackupContent(
                "Gate 12 ✈️", listOf("Boarding now", "Gate 12 ✈️"), listOf("Thank you"),
                listOf(SignDeck("Trip", listOf("Hello", "Gate 12 ✈️"))),
            ),
        ), backup)
        assertEquals(backup, roundTrip(backup))
    }

    @Test fun flashNoticeAcknowledgmentIsNeitherExportedNorImported() {
        val acknowledged = settingsOnly.copy(settings = SignPreferences(flashNoticeSeen = true, shakeToFlash = true))
        val encoded = BackupCodec.encode(acknowledged).input().bufferedReader().use { it.readText() }
        assertFalse(encoded.contains("flashNoticeSeen"))
        assertEquals(acknowledged.copy(settings = acknowledged.settings.copy(flashNoticeSeen = false)), decode(encoded))
        listOf("true", "false").forEach {
            assertThrows(IllegalArgumentException::class.java) { decode(document(settings = "{\"flashNoticeSeen\":$it}")) }
        }
    }

    @Test fun versionOneRejectsSettingsAddedInVersionTwo() {
        val added = mapOf<String, (SignPreferences) -> Boolean>(
            "maxBrightness" to { it.maxBrightness }, "attentionFlash" to { it.attentionFlash },
            "shakeToFlash" to { it.shakeToFlash },
        )
        added.forEach { (key, read) ->
            assertThrows(IllegalArgumentException::class.java) { decode(document(version = "1", settings = "{\"$key\":true}")) }
            assertFalse(read(decode(document(settings = "{\"$key\":false}")).settings))
            assertTrue(read(decode(document(settings = "{\"$key\":true}")).settings))
        }
    }

    @Test fun absentContentAndExplicitEmptyContentAreDistinct() {
        val backup = settingsOnly.copy(settings = SignPreferences(pureBlack = true, wallpaperAccent = false))
        val encoded = BackupCodec.encode(backup).input().bufferedReader().use { it.readText() }
        assertFalse(encoded.contains("\"content\""))
        assertNull(decode(encoded).content)
        assertEquals(empty, roundTrip(backup.copy(content = empty)).content)
        assertEquals(backup.settings, roundTrip(backup.copy(content = empty)).settings)
        assertEquals(settingsOnly, decode(document()))
    }

    @Test fun validUnavailableFontIdIsStillAUserPreference() {
        val font = "unavailable-device-font"
        assertEquals(font, roundTrip(settingsOnly.copy(settings = SignPreferences(font = font))).settings.font)
    }

    @Test fun rejectsMalformedJsonAndTokensThatCouldBeCoerced() {
        val malformed = listOf(
            document(version = "\"1\""), document(version = "01"), document(version = "+1"),
            document(version = "1.0"), document(version = "1e0"), document(format = "big-sign"),
            document(settings = "{\"pureBlack\":\"true\"}"), document(settings = "{\"pureBlack\":TRUE}"),
            document(settings = "{\"ink\":\"-1\"}"), document(settings = "{\"font\":default}"),
            document(settings = "{\"palette\":MATERIAL}"), document(settings = "{\"palette\":\"CUSTOM\"}"),
            document(settings = "{\"font\":\"bad\ntext\"}"), document(settings = "{\"font\":\"\\x20\"}"),
            document(settings = "{\"palette\":\"MATERIAL\",}"), document(settings = "// comment\n{}"),
            document(settings = "[]"), document(settings = "null"), document() + "{}",
            document(content = "null"), document(content = "{}"), document(content = "nullxyz"),
            document(content = "[".repeat(10_000)),
        )
        malformed.forEach { assertThrows(IllegalArgumentException::class.java) { decode(it) } }
    }

    @Test fun rejectsDuplicateKeysReferencesAndFieldsOutsideTheBackupSchema() {
        listOf("invalid_duplicate_key.json", "invalid_slide_reference.json").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { fixture(name).use(BackupCodec::decode) }
        }
        listOf(
            document(settings = "{\"launcherComponent\":\"ignored\"}"),
            document(settings = "{\"current\":\"not settings\"}"),
            document(content = """{"current":"","recents":[],"favorites":[],"decks":[],"glass":"OFF"}"""),
            """{"version":1,"version":1,"format":"big-sign","settings":{}}""",
            """{"version":1,"format":"big-sign"}""",
        ).forEach { assertThrows(IllegalArgumentException::class.java) { decode(it) } }
    }

    @Test fun chatsNeverEnterOrLeaveTheSignBackup() {
        val chats = """[{"title":"Gate 4","messages":[{"side":"A","text":"Window seat?"}]}]"""
        listOf(
            """{"format":"big-sign","version":$BACKUP_VERSION,"settings":{},"chats":$chats}""",
            document(content = """{"current":"","recents":[],"favorites":[],"decks":[],"chats":$chats}"""),
        ).forEach { assertThrows(IllegalArgumentException::class.java) { decode(it) } }
        val exported = ByteArrayOutputStream().also { BackupCodec.encode(settingsOnly.copy(content = empty)).writeTo(it) }
        assertFalse("chat" in exported.toString(Charsets.UTF_8.name()))
    }

    @Test fun rejectsUnsupportedFormatVersionAndInvalidSettingsOnBothPaths() {
        val prefs = SignPreferences()
        val invalid = listOf(
            settingsOnly.copy(format = "foreign-backup"), settingsOnly.copy(version = 0), settingsOnly.copy(version = 3),
            settingsOnly.copy(settings = prefs.copy(font = " ")),
            settingsOnly.copy(settings = prefs.copy(font = "f".repeat(129))),
            settingsOnly.copy(settings = prefs.copy(ink = 0xFFFFFF)),
            settingsOnly.copy(settings = prefs.copy(paper = 0)),
            settingsOnly.copy(settings = prefs.copy(blurDp = 41)),
            settingsOnly.copy(settings = prefs.copy(tintPercent = -1)),
            settingsOnly.copy(settings = prefs.copy(rimPercent = 101)),
            settingsOnly.copy(settings = prefs.copy(refractionPercent = 101)),
        )
        invalid.forEach { rejectBoth(it, IllegalArgumentException::class.java) }
        assertThrows(IllegalArgumentException::class.java) { decode(document(settings = "{\"ink\":4294967295}")) }
    }

    @Test fun rejectsDuplicateRowsBlankEntriesEmptyDecksAndOverlongNamesOnBothPaths() {
        val invalid = listOf(
            empty.copy(recents = listOf("A", "A")), empty.copy(favorites = listOf("A", "A")),
            empty.copy(recents = listOf("\n ")), empty.copy(favorites = listOf("")),
            empty.copy(decks = listOf(SignDeck("", listOf("A")))),
            empty.copy(decks = listOf(SignDeck("A", emptyList()))),
            empty.copy(decks = listOf(SignDeck("A", listOf("  ")))),
            empty.copy(decks = listOf(SignDeck("A".repeat(MAX_DECK_NAME_LENGTH) + "🚦", listOf("A")))),
        )
        invalid.forEach { rejectBoth(settingsOnly.copy(content = it), IllegalArgumentException::class.java) }
        val nameAtLimit = "🚦".repeat(MAX_DECK_NAME_LENGTH / 2)
        val valid = settingsOnly.copy(content = empty.copy(current = "  ", decks = listOf(SignDeck(nameAtLimit, listOf("A")))))
        assertEquals(valid, roundTrip(valid))
    }

    @Test fun exactAggregateItemLimitIncludesDecksAndEveryRepeatedSlide() {
        val deck = SignDeck("Deck", List(BACKUP_MAX_ITEMS - 3) { "slide" })
        val atLimit = empty.copy(recents = listOf("A"), favorites = listOf("A"), decks = listOf(deck))
        assertEquals(atLimit, roundTrip(settingsOnly.copy(content = atLimit)).content)
        val overLimit = atLimit.copy(decks = listOf(deck.copy(slides = deck.slides + "one too many")))
        val failures = rejectBoth(settingsOnly.copy(content = overLimit), BackupLimitExceeded::class.java)
        failures.forEach { assertFalse(it.isByteLimit) }
    }

    @Test fun exactByteLimitRoundTripsLargeUtf8AndNeverTruncates() {
        val base = settingsOnly.copy(content = empty)
        val remaining = BACKUP_MAX_BYTES - BackupCodec.encode(base).size
        val sign = "界".repeat(remaining / 3) + "x".repeat(remaining % 3)
        val atLimit = base.copy(content = empty.copy(current = sign))
        val encoded = BackupCodec.encode(atLimit)
        assertEquals(BACKUP_MAX_BYTES, encoded.size)
        assertTrue(BackupCodec.decode(encoded.input()).content?.current == sign)

        val overLimit = atLimit.copy(content = empty.copy(current = sign + "x"))
        assertTrue(assertThrows(BackupLimitExceeded::class.java) { BackupCodec.encode(overLimit) }.isByteLimit)
        val tooLong = object : InputStream() {
            var bytesRead = 0
            override fun read(): Int = ' '.code.also { bytesRead++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(' '.code.toByte(), off, off + len)
                bytesRead += len
                return len
            }
        }
        assertTrue(assertThrows(BackupLimitExceeded::class.java) { BackupCodec.decode(tooLong) }.isByteLimit)
        assertEquals(BACKUP_MAX_BYTES + 1, tooLong.bytesRead)
    }

    @Test fun anOriginalVersionOneFileAtTheByteLimitPassesRestoreValidation() {
        val prefix = """{"format":"big-sign","version":1,"settings":{},"content":{"current":""""
        val suffix = """","recents":[],"favorites":[],"decks":[]}}"""
        val file = (prefix + "x".repeat(BACKUP_MAX_BYTES - prefix.length - suffix.length) + suffix).encodeToByteArray()
        assertEquals(BACKUP_MAX_BYTES, file.size)
        // Re-encoding would add every default setting; restore must judge the file that was read.
        BackupCodec.decode(file.inputStream()).validate()
    }

    @Test fun exportSizeCountsTheWrittenFileWithoutTheFlashNoticeAcknowledgment() {
        val base = settingsOnly.copy(settings = SignPreferences(flashNoticeSeen = true), content = empty)
        val atLimit = base.copy(content = empty.copy(current = "x".repeat(BACKUP_MAX_BYTES - BackupCodec.encode(base).size)))
        assertEquals(BACKUP_MAX_BYTES, BackupCodec.encode(atLimit).size)
        atLimit.checkEncodedSize()
        val overLimit = atLimit.copy(content = empty.copy(current = atLimit.content!!.current + "x"))
        assertThrows(IllegalArgumentException::class.java) { overLimit.checkEncodedSize() }
    }

    @Test fun rejectsInvalidUtf8UnpairedSurrogatesAndCompressedInput() {
        val prefix = "{\"format\":\"big-sign\",\"version\":1,\"settings\":{\"font\":\"".encodeToByteArray()
        val bytes = prefix + byteArrayOf(0xC0.toByte(), 0xAF.toByte()) + "\"}}".encodeToByteArray()
        assertThrows(CharacterCodingException::class.java) { BackupCodec.decode(bytes.inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { decode(document(settings = "{\"font\":\"\\uD800x\"}")) }
        assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.encode(settingsOnly.copy(content = empty.copy(current = "\uD800x")))
        }
        assertThrows(CharacterCodingException::class.java) {
            BackupCodec.decode(byteArrayOf(0x1F, 0x8B.toByte(), 0x08).inputStream())
        }
        assertEquals("🚦", decode(document(settings = "{\"font\":\"\\uD83D\\uDEA6\"}")).settings.font)
    }

    @Test fun interruptedReadFailsWithoutReturningEvenACompletePrefix() {
        val full = document().encodeToByteArray().inputStream()
        val interrupted = object : InputStream() {
            override fun read(): Int = full.read().also { if (it == -1) throw IOException("interrupted") }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                full.read(b, off, len).also { if (it == -1) throw IOException("interrupted") }
        }
        assertThrows(IOException::class.java) { BackupCodec.decode(interrupted) }
    }

    private fun <T : Throwable> rejectBoth(backup: SignBackup, error: Class<T>): List<T> = listOf(
        assertThrows(error) { BackupCodec.encode(backup) },
        assertThrows(error) { decode(unvalidated(backup)) },
    )

    // Matches the exported shape, which omits the device-local flash notice acknowledgment.
    private fun unvalidated(backup: SignBackup): String {
        val document = unvalidatedJson.encodeToJsonElement(backup).jsonObject
        val settings = JsonObject(document.getValue("settings").jsonObject - "flashNoticeSeen")
        return JsonObject(document + ("settings" to settings)).toString()
    }

    private fun fixture(name: String): InputStream = checkNotNull(javaClass.getResourceAsStream(name))

    private fun roundTrip(backup: SignBackup): SignBackup {
        val exported = ByteArrayOutputStream()
        BackupCodec.encode(backup).writeTo(exported)
        return BackupCodec.decode(exported.toByteArray().inputStream())
    }

    private fun decode(text: String): SignBackup = BackupCodec.decode(text.byteInputStream())

    private fun document(
        format: String = "\"big-sign\"", version: String = "$BACKUP_VERSION", settings: String = "{}", content: String? = null,
    ): String {
        val messages = content?.let { ",\"content\":$it" }.orEmpty()
        return """{"format":$format,"version":$version,"settings":$settings$messages}"""
    }
}
