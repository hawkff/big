package xyz.serenitty.big.state

import xyz.serenitty.big.backup.BackupCodec
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_MAX_BYTES
import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import java.io.OutputStream

internal fun SignDeck.validate() {
    require(name.isNotBlank() && name.length <= MAX_DECK_NAME_LENGTH) {
        "Enter a deck name of 1–$MAX_DECK_NAME_LENGTH characters."
    }
    require(slides.isNotEmpty() && slides.none(String::isBlank)) { "Add at least one nonblank slide." }
}

internal fun checkBackupItemCount(count: Long) {
    require(count <= BACKUP_MAX_ITEMS) { "A backup can include at most $BACKUP_MAX_ITEMS saved items." }
}

internal fun checkBackupByteCount(count: Long) {
    require(count <= BACKUP_MAX_BYTES) { "The backup exceeds the $BACKUP_MAX_BYTES-byte limit." }
}

internal fun SignBackup.checkEncodedSize() {
    BackupCodec.write(this, object : OutputStream() {
        private var size = 0L

        override fun write(value: Int) = count(1)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = count(length)

        private fun count(length: Int) {
            size += length
            checkBackupByteCount(size)
        }
    })
}

internal fun SignBackup.validate() {
    require(format == BACKUP_FORMAT && version in 1..BACKUP_VERSION) { "Unsupported backup format or version." }
    settings.validate()
    content?.let {
        checkBackupItemCount(it.recents.size.toLong() + it.favorites.size + it.decks.size +
            it.decks.sumOf { deck -> deck.slides.size.toLong() })
        require(it.recents.none(String::isBlank) && it.recents.toSet().size == it.recents.size) {
            "Backup recents must be nonblank and unique."
        }
        require(it.favorites.none(String::isBlank) && it.favorites.toSet().size == it.favorites.size) {
            "Backup favorites must be nonblank and unique."
        }
        it.decks.forEach(SignDeck::validate)
    }
    // The byte limit applies to the file itself: the decoder bounds imported bytes and export counts its output.
}
