package jp.linkserver.shutter.maintain

import jp.linkserver.shutter.AudioPolicyException
import jp.linkserver.shutter.AudioPolicyFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** Bounds the caller's wait without abandoning a synchronous Binder call or its mutex. */
internal class PolicyQuery(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 12_000,
    private val read: suspend () -> Int
) {
    private val lock = Any()
    private var pending: Deferred<Result<Int>>? = null
    private var generation = 0L
    private var lastDisconnect = 0L

    /** Called after a serialized method change; an old result must not reach any waiter. */
    fun invalidate() = synchronized(lock) {
        generation++
        pending = null
    }

    /** A lost Binder ends existing requests. Only a new caller should reconnect. */
    fun disconnected() {
        val obsolete = synchronized(lock) {
            lastDisconnect = ++generation
            pending.also { pending = null }
        }
        // Cancel queued work, but a synchronous IPC still holds its operation mutex until it returns.
        obsolete?.cancel()
    }

    suspend fun await(): Result<Int> = try {
        withTimeout(timeoutMs) { awaitCurrent() }
    } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(AudioPolicyException(AudioPolicyFailure.QUERY_TIMEOUT, timeout))
    }

    private suspend fun awaitCurrent(): Result<Int> {
        while (true) {
            val (ticket, query) = synchronized(lock) {
                generation to (pending?.takeUnless { it.isCompleted } ?: scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    try { Result.success(read()) }
                    catch (timeout: TimeoutCancellationException) { Result.failure(timeout) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { Result.failure(error) }
                }.also { next ->
                    pending = next
                    next.invokeOnCompletion {
                        synchronized(lock) { if (pending === next) pending = null }
                    }
                })
            }
            query.start()
            val result = try { query.await() } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (synchronized(lock) { ticket >= lastDisconnect }) throw cancelled
                return Result.failure(AudioPolicyException(AudioPolicyFailure.SERVICE_DISCONNECTED, cancelled))
            }
            synchronized(lock) {
                if (ticket == generation) return result
                if (ticket < lastDisconnect)
                    return Result.failure(AudioPolicyException(AudioPolicyFailure.SERVICE_DISCONNECTED))
            }
        }
        // The application scope owns IPC; caller cancellation never abandons its mutex.
    }
}
