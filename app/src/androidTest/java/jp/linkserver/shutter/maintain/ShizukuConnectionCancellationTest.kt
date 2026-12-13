package jp.linkserver.shutter.maintain

import androidx.test.platform.app.InstrumentationRegistry
import jp.linkserver.shutter.ShizukuAudioPolicy
import jp.linkserver.shutter.ShutterSound
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ShizukuConnectionCancellationTest {
    private fun field(name: String) = ShizukuAudioPolicy::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Test fun detachedConnectionCannotResolveOrDisconnectANewWaiter() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(ShutterSound.status() == ShutterSound.Status.NOT_RUNNING)
        val slot = field("connection")
        val constructor = slot.type.getDeclaredConstructor().apply { isAccessible = true }
        val old = constructor.newInstance() as android.content.ServiceConnection
        val active = constructor.newInstance() as android.content.ServiceConnection
        val call = async(Dispatchers.Main) { runCatching { ShizukuAudioPolicy.connector(context).connect() } }
        try {
            withTimeout(5_000) {
                while (!withContext(Dispatchers.Main) { field("waitingForBinder").getBoolean(ShizukuAudioPolicy) }) delay(10)
            }
            withContext(Dispatchers.Main) {
                assertNull(slot.get(ShizukuAudioPolicy))
                slot.set(ShizukuAudioPolicy, active)
                old.onServiceConnected(null, android.os.Binder())
                old.onServiceDisconnected(null)
                assertSame(active, slot.get(ShizukuAudioPolicy))
                assertFalse(call.isCompleted)
                active.onServiceDisconnected(null)
            }
            val failure = withTimeout(2_000) { call.await() }.exceptionOrNull() as jp.linkserver.shutter.AudioPolicyException
            assertEquals(jp.linkserver.shutter.AudioPolicyFailure.SERVICE_DISCONNECTED, failure.failure)
            withContext(Dispatchers.Main) {
                assertNull(slot.get(ShizukuAudioPolicy))
                assertFalse(field("waitingForBinder").getBoolean(ShizukuAudioPolicy))
            }
        } finally {
            withContext(Dispatchers.Main) {
                if (slot.get(ShizukuAudioPolicy) === active) slot.set(ShizukuAudioPolicy, null)
            }
            call.cancelAndJoin()
        }
    }

    @Test fun aCancelledConnectionRemovesItsCallbackAndTemporaryBinderListener() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(ShutterSound.status() == ShutterSound.Status.NOT_RUNNING)
        val callbacks = field("waiting")
        val listening = field("waitingForBinder")
        val pending = async(Dispatchers.IO) { ShizukuAudioPolicy.connector(context).connect() }
        withTimeout(5_000) {
            while (!withContext(Dispatchers.Main) { listening.getBoolean(ShizukuAudioPolicy) }) delay(10)
        }
        pending.cancelAndJoin()
        withContext(Dispatchers.Main) {
            assertTrue((callbacks.get(ShizukuAudioPolicy) as List<*>).isEmpty())
            assertFalse(listening.getBoolean(ShizukuAudioPolicy))
        }
    }
}
