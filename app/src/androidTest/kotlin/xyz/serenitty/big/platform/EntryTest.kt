package xyz.serenitty.big.platform

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryTest {
    @Test fun plainSendTrimsOnlyTheEndsAndKeepsUrlsAsText() {
        val body = "https://example.test/a?q=1\n\nKeep  this spacing"
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, SpannableString("  $body\n"))
        assertEquals(Entry.Show(body), parseEntry(send))
        assertEquals(Entry.Ignore, parseEntry(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test"))))
        assertEquals(Entry.Ignore, parseEntry(Intent(Intent.ACTION_MAIN)))
    }

    @Test fun plainSendAllowsOnlyAnIdenticalSingleClipMirror() {
        val send = plainSend(" sign ")
        send.clipData = ClipData.newPlainText(null, " sign ")
        assertEquals(Entry.Show("sign"), parseEntry(send))

        val multiple = ClipData.newPlainText(null, " sign ").apply { addItem(ClipData.Item("another")) }
        val badClips = listOf(
            multiple,
            ClipData.newPlainText(null, "different"),
            ClipData.newRawUri(null, Uri.parse("content://external/photo")),
            ClipData(null, arrayOf("text/plain"), ClipData.Item(" sign ", null, Intent(Intent.ACTION_VIEW), null)),
        )
        for (clip in badClips) {
            send.clipData = clip
            assertEquals(Entry.Invalid, parseEntry(send))
        }
        val clipOnly = Intent(Intent.ACTION_SEND).setType("text/plain").apply {
            clipData = ClipData.newPlainText(null, "one")
        }
        assertEquals(Entry.Invalid, parseEntry(clipOnly))
    }

    @Test fun rejectsOtherTypesBlankAttachmentsAndMalformedText() {
        val badSends = listOf(
            plainSend("hello").setType("text/html"),
            plainSend("hello").setType(null),
            plainSend("hello").setDataAndType(Uri.parse("https://example.test"), "text/plain"),
            plainSend("hello").putExtra(Intent.EXTRA_STREAM, Uri.parse("content://external/file")),
            plainSend("hello").putExtra(Intent.EXTRA_HTML_TEXT, "<b>hello</b>"),
            plainSend(" \n\t "),
            plainSend(null),
            plainSend("original").putExtra(Intent.EXTRA_TEXT, arrayOf("wrong", "type")),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain"),
        )
        for (intent in badSends) assertEquals(Entry.Invalid, parseEntry(intent))
    }

    @Test fun widgetAndShortcutsUseEditorOrExplicitMessage() {
        assertEquals(Entry.OpenEditor, parseEntry(Intent(ACTION_OPEN_APP)))
        assertEquals(Entry.OpenEditor, parseEntry(Intent(ACTION_SHOW_MESSAGE)))
        assertEquals(Entry.Show("hello"), parseEntry(Intent(ACTION_SHOW_MESSAGE).putExtra(Intent.EXTRA_TEXT, " hello ")))
        assertEquals(Entry.OpenEditor, parseEntry(Intent(ACTION_SHOW_MESSAGE).putExtra(Intent.EXTRA_TEXT, " ")))
        assertEquals(Entry.Invalid, parseEntry(Intent(ACTION_OPEN_APP).putExtra(Intent.EXTRA_TEXT, "hello")))
    }

    @Test fun newChatShortcutCarriesNoText() {
        assertEquals(Entry.NewChat, parseEntry(Intent(ACTION_NEW_CHAT)))
        val badNewChats = listOf(
            Intent(ACTION_NEW_CHAT).putExtra(Intent.EXTRA_TEXT, "hello"),
            Intent(ACTION_NEW_CHAT).putExtra(Intent.EXTRA_TEXT, " "),
            Intent(ACTION_NEW_CHAT).apply { clipData = ClipData.newPlainText(null, "hello") },
            Intent(ACTION_NEW_CHAT).setType("text/plain"),
            Intent(ACTION_NEW_CHAT, Uri.parse("content://external/chat")),
        )
        for (intent in badNewChats) assertEquals(Entry.Invalid, parseEntry(intent))
    }

    @Test fun onlyThePrivateWidgetAliasCanOpenAPinnedPhrase() {
        val intent = Intent(ACTION_SHOW_PINNED, Uri.fromParts(PHRASE_SCHEME, "7", null))
        assertEquals(Entry.Ignore, parseEntry(intent))
        intent.setClassName("xyz.serenitty.big", "xyz.serenitty.big.MainActivity")
        assertEquals(Entry.Ignore, parseEntry(intent))
        intent.setClassName("xyz.serenitty.big", PHRASE_ALIAS)
        assertEquals(Entry.Ignore, parseEntry(intent))
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 3)
        assertEquals(Entry.ShowPinned(7, 3), parseEntry(intent))
        assertEquals(Entry.Ignore, parseEntry(intent.setData(null)))
        assertEquals(Entry.Ignore, parseEntry(intent.setData(Uri.parse("big-phrase:invalid"))))
    }

    private fun plainSend(text: String?) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
}
