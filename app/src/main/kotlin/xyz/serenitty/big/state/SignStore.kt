package xyz.serenitty.big.state

import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import java.io.Writer

internal const val DEFAULT_SIGN_TEXT = "big"

internal data class SignLibrary(
    val recents: List<RecentItem> = emptyList(),
    val settings: SignPreferences = SignPreferences(),
    val favorites: List<RecentItem> = emptyList(),
    val decks: List<DeckInfo> = emptyList(),
    val revision: Long = 0,
)

internal data class SignSnapshot(val text: String, val library: SignLibrary)
internal data class SignCommit<T>(val value: T, val revision: Long)
internal data class RecentDeletion(val recents: List<RecentItem>, val removedCurrent: Boolean)

internal interface SignStore {
    suspend fun load(): SignSnapshot
    suspend fun saveDraft(text: String): Long
    suspend fun recordRecent(text: String): SignCommit<List<RecentItem>>
    suspend fun selectRecent(id: Long): SignSnapshot

    suspend fun setPreferences(settings: SignPreferences): Long
    suspend fun recentText(id: Long): String
    suspend fun favoriteText(id: Long): String
    suspend fun searchRecents(query: String): List<Long>
    suspend fun writeHistory(out: Writer)
    suspend fun deleteRecents(ids: Set<Long>): SignCommit<RecentDeletion>
    suspend fun clearSignAndRecents(): SignCommit<List<RecentItem>>
    suspend fun pin(text: String): SignCommit<List<RecentItem>>
    suspend fun unpin(id: Long): SignCommit<List<RecentItem>>
    suspend fun deck(id: Long): SignDeck
    suspend fun saveDeck(id: Long?, deck: SignDeck): SignCommit<List<DeckInfo>>
    suspend fun deleteDeck(id: Long): SignCommit<List<DeckInfo>>
    suspend fun exportBackup(includeContent: Boolean): SignBackup
    suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long): SignLibrary
}
