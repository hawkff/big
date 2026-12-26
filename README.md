<div align="center">

# big

Type a message. Turn the phone around.

A full-screen text sign for Android, for the moments you can't talk:
a plane seat, a library, a loud room, a window between you.
It works offline and has no account.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/hawkff/big"><img src="docs/badge-obtainium.png" alt="Get it on Obtainium" height="56"></a>

<img src="docs/screens/editor.png" width="24%" alt="The editor: a message field above a large preview of the sign">
<img src="docs/screens/sign.png" width="24%" alt="The same message filling the whole screen">
<img src="docs/screens/chat.png" width="24%" alt="A two-person chat typed on one phone">
<img src="docs/screens/library.png" width="24%" alt="The library of recent signs, pinned phrases, decks and chats">

</div>

## Contents

- [What it does](#what-it-does)
- [Screens](#screens)
- [Install](#install)
- [How to use it](#how-to-use-it)
  - [Write and show](#write-and-show)
  - [Reuse a sign](#reuse-a-sign)
  - [Present](#present)
  - [Chat on one phone](#chat-on-one-phone)
  - [Make it yours](#make-it-yours)
  - [From the rest of Android](#from-the-rest-of-android)
- [Privacy](#privacy)
- [Move settings or messages](#move-settings-or-messages)
- [Build from source](#build-from-source)
- [License](#license)

## What it does

You type, and the sign fills the screen above the keyboard as you go. Tap it
and it takes the whole screen, at the largest size that fits, at full
brightness. Tap again to edit.

- **Signs.** One message, as large as the screen allows. Long messages scroll.
- **Quick replies.** Pinned phrases sit one tap away above the keyboard.
- **Decks.** A set of signs in order, advanced by swipe or on a timer.
- **Chat.** Two people take turns typing on one phone, or face each other
  across a split screen.
- **Saved chats.** Encrypted, locked behind your screen lock, with an optional
  passphrase.
- **Your look.** Six app palettes, your own ink and paper colors, and solid or
  LED lettering.

## Screens

| | | |
| :---: | :---: | :---: |
| <img src="docs/screens/editor.png" width="230" alt="Editor with a message and its preview"> | <img src="docs/screens/sign.png" width="230" alt="Full-screen sign"> | <img src="docs/screens/library.png" width="230" alt="Library with recent signs"> |
| **Write.** The preview is the sign. | **Show.** One tap gives it the screen. | **Reuse.** Recents, pins, decks and chats. |
| <img src="docs/screens/chat.png" width="230" alt="Chat between two people"> | <img src="docs/screens/settings.png" width="230" alt="Sign settings with an LED sample"> | <img src="docs/screens/light.png" width="230" alt="Editor in light mode"> |
| **Chat.** Two people, one phone. | **Lettering.** Fonts, colors and LED dots. | **Light or dark.** Mist follows the system. |

## Install

big runs on Android 8.0 and later.

Download the APK from the [latest release][releases] and open it on your
phone. For automatic updates, tap the Obtainium badge above.

The v0.0.1 APK predates Speak aloud, the Quick Settings tile and the Pinned
phrase widget. To try them now, [build from source](#build-from-source).

[releases]: https://github.com/hawkff/big/releases/latest

## How to use it

### Write and show

Type in the field at the top. Enter adds a line. The preview under it is the
sign, fitted to the space above the keyboard.

Tap the preview, or press Ctrl+Enter on a keyboard, to show the sign full
screen. The screen stays awake while it shows. Tap the sign or use Back to
edit again. If a message is too long to fit at a readable size, the sign
scrolls.

### Reuse a sign

- **Quick replies.** Pinned phrases appear as chips above the keyboard. Tap one
  to put it in the message. Long-press it to show it right away.
- **History.** The clock button opens your pinned phrases and latest signs.
  Tap a row to show it.
- **Library.** Recents, Pinned, Decks and Chats, one tab each. Search recents.
  Swipe a row away and undo if you slipped. A row's menu shows, edits, pins,
  shares or deletes it. Long-press to select several.

Deleting history rows leaves the current sign alone.

### Present

Swipe between the slides of a deck. Drag to scroll a long sign.

**Controls** opens everything else:

- **Attention flash** swaps ink and paper across the screen to catch someone's
  eye, at most twice a second. Shake to flash is opt-in.
- **Speak aloud** reads the sign or the current slide. Tap **Stop speaking**
  to interrupt it. Speech also stops when you change slides or leave the
  sign. If you have no offline voice for the language, install one in
  Android's text-to-speech settings.
- **Mirror** flips the sign so it reads right in a reflection.
- **Lock** ignores taps and swipes until you unlock.
- **Ticker** scrolls one sign sideways at a speed you set.
- **Timed advance** moves through a deck on its own.

Flashing and motion turn off when system animations are off. Max brightness
applies only while a sign is full screen.

### Chat on one phone

Start a chat from History, the library's Chats tab or the New Chat launcher
shortcut. You type, send and pass the phone. The other person replies.

- Enter sends. The speaker alternates after each message.
- **Pass** hands the phone over, so the new holder sees their own bubbles on
  the right.
- **Face to face** splits the screen and turns the far half upside down for
  the person opposite.
- Tap a bubble to show it full screen. Long-press it to copy it, delete it,
  change its speaker or pin it as a quick reply.

A chat lives in memory and is gone when you leave the app, unless you save it.

**Saved chats** need a screen lock and a title. Each one is encrypted with its
own key and opens with your screen lock. It locks again when you leave the
app. Add a passphrase to require that as well, and to export an
encrypted copy you can import on another phone. Saved chats block screenshots
by default.

### Make it yours

- **App palette.** Mist, Material You, AMOLED, Dracula, Nord or Ayu. Pure
  black and wallpaper accents are separate switches.
- **Sign.** Pick the font, the ink and paper colors, and solid, round-dot LED
  or square-cell LED lettering. The app warns you when contrast is low and
  leaves your colors alone.
- **Launcher icon.** Four marks, each in normal or inverse colors.
- **Liquid Glass.** Optional frosted or refractive toolbars and sheets on
  Android 14 and later. The sign stays opaque.

### From the rest of Android

- Share text or a link to big from another app. The app shows links as text
  without opening them.
- Edit Quick Settings and add the **big** tile. Tap it to open the editor.
- Add the **Current sign** widget to see your sign on the home screen.
  Tap it to edit.
- Add a **Pinned phrase** widget and choose a phrase. Tap the widget to
  show it full screen. It becomes your current sign and appears in Recents.
  If you unpin the phrase, tap the widget to choose another. You can resize
  either widget.
- Long-press the launcher icon for Open App, Show Message and New Chat.

## Privacy

big works without an account and has no network permission. It collects no
analytics. You choose what to share or export.

When you tap **Speak aloud**, Android checks the language on supported
phones. Your text-to-speech app receives the sign and reads it with a
voice it lists as available offline. Chat bubbles have no speech button.

Signs, settings and saved chats live in one encrypted database on the phone.
Android cloud backup and device transfer skip it. If you pin a chat message
as a quick reply, you copy it into your signs. That copy can appear in
widgets, History and sign backups.

## Move settings or messages

Open **Settings**, then **Data & privacy**.

**Export backup** writes a readable JSON file with your settings. Turn on
**Include messages** first to add the current sign, recents, pinned phrases and
decks. The file is not encrypted, so keep it somewhere private.

**Import backup** shows what it will replace before it changes anything. A
settings-only backup leaves your messages alone. Chats are never in this file,
and a restore does not touch saved chats.

A backup file can hold up to 16 MiB and 10,000 entries, slides included. That
limits the file, not the length of a sign.

## Build from source

You need JDK 21 and the Android 37.1 SDK.

```sh
./gradlew assembleDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk` on Android 8.0 or later.
The debug app uses `xyz.serenitty.big.debug`, so you can install it alongside
the release app, `xyz.serenitty.big`.

To build an unsigned release APK, run `./gradlew assembleRelease`. Sign it
with your own key before installing it.

Wallpaper accents need Android 12. Live glass needs Android 14 and a GPU that
supports it.

## License

[MIT](LICENSE). The bundled Manrope font is under the
[SIL Open Font License](app/src/main/assets/licenses/manrope-OFL.txt).
