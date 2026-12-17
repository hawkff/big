package xyz.serenitty.big.security

import android.os.SystemClock
import xyz.serenitty.big.contract.ChatVault
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope

/**
 * The real vault, with its session, relock, continuation and passphrase rules, over records kept in memory and device
 * keys in software, for tests of the screens around it. Nothing survives the process, nothing prompts, and it has no
 * documents to export to or import from. Work runs on the caller's dispatcher.
 */
class FakeChatVault(
    scope: CoroutineScope,
    elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    now: () -> Long = System::currentTimeMillis,
) : ChatVault by EncryptedChatVault(
    scope, MemoryChatRecords(), SoftwareDeviceKeys(), resolver = { error("This vault has no documents") },
    work = EmptyCoroutineContext, elapsedRealtime = elapsedRealtime, now = now,
)
