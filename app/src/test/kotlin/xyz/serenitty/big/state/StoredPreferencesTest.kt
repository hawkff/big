package xyz.serenitty.big.state

import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.contract.backupJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredPreferencesTest {

    @Test
    fun aStoredRecordNamesEveryFieldAndReadsBackUnchanged() {
        val stored = Json.parseToJsonElement(encodeStoredPreferences(SignPreferences())).jsonObject
        // Written even at their defaults, so changing a default later leaves stored choices alone.
        assertEquals("MIST", stored.getValue("palette").jsonPrimitive.content)
        assertEquals(false, stored.getValue("wallpaperAccent").jsonPrimitive.boolean)
        for (settings in listOf(SignPreferences(), SignPreferences(palette = Palette.AYU, pureBlack = true, wallpaperAccent = true))) {
            assertEquals(settings, backupJson.decodeFromString<SignPreferences>(encodeStoredPreferences(settings)))
        }
    }
}
