package dev.jetstream.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What [block] returns, or null once [ms] have passed. Unlike [withTimeoutOrNull] alone it keeps to the time when [block]
 * is stuck in something that cannot be interrupted, such as reading from a dead connection: [block] is then left behind.
 */
internal suspend fun <T : Any> within(ms: Long, block: suspend () -> T?): T? {
    val apart = CoroutineScope(currentCoroutineContext() + SupervisorJob()).async { block() }
    return try {
        withTimeoutOrNull(ms) { apart.await() }
    } finally {
        apart.cancel()
    }
}
