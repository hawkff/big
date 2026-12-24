package xyz.serenitty.big.contract

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class Palette { MIST, MATERIAL, AMOLED, DRACULA, NORD, AYU }
@Serializable
enum class Lettering { SOLID, ROUND_LED, SQUARE_LED }
@Serializable
enum class Glass { OFF, FROSTED, REFRACTIVE }

enum class SettingsGroup { SIGN, APP, PRESENTATION, DATA }

@Serializable
data class SignPreferences(
    val palette: Palette = Palette.MIST,
    val pureBlack: Boolean = false,
    val wallpaperAccent: Boolean = false,
    val font: String = "sans-serif-medium",
    val ink: Int = -1,
    val paper: Int = -16777216,
    val haptics: Boolean = true,
    val lettering: Lettering = Lettering.SOLID,
    val glass: Glass = Glass.OFF,
    val blurDp: Int = 4,
    val tintPercent: Int = 20,
    val rimPercent: Int = 50,
    val refractionPercent: Int = 30,
    val maxBrightness: Boolean = true,
    val attentionFlash: Boolean = true,
    val flashNoticeSeen: Boolean = false,
    val shakeToFlash: Boolean = false,
) {
    fun validate() {
        require(font.isNotBlank() && font.length <= 128)
        require(ink ushr 24 == 255 && paper ushr 24 == 255)
        require(blurDp in 0..40 && tintPercent in 0..100 && rimPercent in 0..100 && refractionPercent in 0..100)
    }
}

@Serializable
data class SignDeck(val name: String, val slides: List<String>) {
    fun validate() {
        require(name.isNotBlank() && name.length <= MAX_DECK_NAME_LENGTH) { "Enter a deck name of 1–$MAX_DECK_NAME_LENGTH characters." }
        require(slides.isNotEmpty() && slides.none(String::isBlank)) { "Add at least one nonblank slide." }
    }
}
@Serializable
data class BackupContent(val current: String, val recents: List<String>, val favorites: List<String>, val decks: List<SignDeck>)
@Serializable
data class SignBackup(val format: String, val version: Int, val settings: SignPreferences, val content: BackupContent? = null)

internal val backupJson = Json { encodeDefaults = true; explicitNulls = false }

const val BACKUP_FORMAT = "big-sign"
const val BACKUP_VERSION = 2
const val BACKUP_MAX_BYTES = 16 * 1024 * 1024
const val BACKUP_MAX_ITEMS = 10_000
const val MAX_DECK_NAME_LENGTH = 128

data class DeckInfo(val id: Long, val name: String, val count: Int)
data class WidgetSign(val text: String, val settings: SignPreferences)

/** All mutations and snapshots are ordered with accepted edits and history submissions. */
interface FeatureActions {
    suspend fun setPreferences(settings: SignPreferences)
    suspend fun recentText(id: Long): String
    suspend fun favoriteText(id: Long): String
    suspend fun searchRecents(query: String): List<Long>
    suspend fun writeHistory(out: java.io.Writer)
    suspend fun deleteRecents(ids: Set<Long>)
    suspend fun clearSignAndRecents()
    suspend fun pin(text: String)
    suspend fun unpin(id: Long)
    suspend fun deck(id: Long): SignDeck
    suspend fun saveDeck(id: Long?, deck: SignDeck)
    suspend fun deleteDeck(id: Long)
    suspend fun displayText(text: String)
    suspend fun exportBackup(includeContent: Boolean): SignBackup
    suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long)
}
