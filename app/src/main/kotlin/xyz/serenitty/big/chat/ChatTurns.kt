package xyz.serenitty.big.chat

import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import java.text.Normalizer

internal val ChatSide.other get() = if (this == ChatSide.A) ChatSide.B else ChatSide.A

/**
 * Who holds the phone and who speaks next. [viewer] holds the phone and sees their side's messages on the right.
 * [faceSelected] is non-null in face-to-face mode, where each pane sends as its own side: it names the selected
 * composer, and auto-alternate is suspended.
 */
internal data class ChatTurns(
    val viewer: ChatSide = ChatSide.A,
    val speaker: ChatSide = ChatSide.A,
    val autoAlternate: Boolean = true,
    val faceSelected: ChatSide? = null,
) {
    /** After a message by [side] was stored; a failed send never calls this, so the turn stays. */
    fun sent(side: ChatSide) = if (autoAlternate && faceSelected == null) copy(speaker = side.other) else this

    /** Hands the phone to [holder], who becomes the viewer and the next speaker; set, never toggled. */
    fun passTo(holder: ChatSide) = copy(viewer = holder, speaker = holder, faceSelected = null)

    /** Face-to-face starts with the holder's composer selected and keeps the speaker for when it ends. */
    fun faceToFace(on: Boolean) = copy(faceSelected = viewer.takeIf { on })

    fun select(side: ChatSide) = if (faceSelected == null) this else copy(faceSelected = side)
}

/**
 * Face-to-face panes stay at their physical ends of the phone. [baseRotation] is the display rotation (Surface.ROTATION_0
 * or ROTATION_180) when the mode began, with the holder's pane at the bottom; half a turn later the other side's pane is.
 */
internal fun bottomSide(viewer: ChatSide, baseRotation: Int, rotation: Int) =
    if (rotation == (baseRotation + 2) % 4) viewer.other else viewer

/** The orientation that puts [side]'s pane, and with it the keyboard, at the bottom. */
internal fun orientationFacing(side: ChatSide, viewer: ChatSide, baseRotation: Int) =
    if ((side == viewer) == (baseRotation == 0)) ChatOrientation.PORTRAIT else ChatOrientation.REVERSE_PORTRAIT

internal fun ChatTranscript.withMessage(side: ChatSide, text: String, sentAtMillis: Long) =
    copy(messages = messages + ChatMessage(nextMessageId(), side, text, sentAtMillis))

/** One past the largest message ID, or, when that is Long.MAX_VALUE as an imported chat may have, the first unused one. */
internal fun ChatTranscript.nextMessageId(): Long {
    val largest = messages.maxOfOrNull { it.id } ?: 0
    if (largest < Long.MAX_VALUE) return largest + 1
    val used = messages.mapTo(HashSet()) { it.id }
    return generateSequence(1L) { it + 1 }.first { it !in used }
}

internal fun ChatTranscript.withSpeakerChanged(id: Long) =
    copy(messages = messages.map { if (it.id == id) it.copy(side = it.side.other) else it })

internal fun ChatTranscript.without(id: Long) = copy(messages = messages.filterNot { it.id == id })

/** Whether two typed passphrases match as the vault derives keys from them: compared in Unicode NFC. */
internal fun samePassphrase(a: String, b: String) =
    Normalizer.normalize(a, Normalizer.Form.NFC) == Normalizer.normalize(b, Normalizer.Form.NFC)
