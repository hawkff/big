package xyz.serenitty.big.state

import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredPreferencesTest {
    @Test
    fun recordsFromBeforeMistKeepMaterialYouAndWallpaperAccents() {
        // Earlier versions wrote only what differed from their defaults.
        assertEquals(SignPreferences(palette = Palette.MATERIAL, wallpaperAccent = true), decodeStoredPreferences("{}"))
        assertEquals(SignPreferences(palette = Palette.NORD, wallpaperAccent = true), decodeStoredPreferences("""{"palette":"NORD"}"""))
        assertEquals(
            SignPreferences(palette = Palette.MATERIAL, wallpaperAccent = false, haptics = false),
            decodeStoredPreferences("""{"wallpaperAccent":false,"haptics":false}"""),
        )
    }

    @Test
    fun aStoredRecordNamesEveryFieldAndReadsBackUnchanged() {
        val stored = Json.parseToJsonElement(encodeStoredPreferences(SignPreferences())).jsonObject
        // The two fields whose defaults changed must be written even at their defaults, or they would read back as the old ones.
        assertEquals("MIST", stored.getValue("palette").jsonPrimitive.content)
        assertEquals(false, stored.getValue("wallpaperAccent").jsonPrimitive.boolean)
        for (settings in listOf(SignPreferences(), SignPreferences(palette = Palette.AYU, pureBlack = true, wallpaperAccent = true))) {
            assertEquals(settings, decodeStoredPreferences(encodeStoredPreferences(settings)))
        }
    }
}
