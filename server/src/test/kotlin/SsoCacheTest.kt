package ch.nokillswit

import ch.nokillswit.auth.sso.StaleServingCache
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Discovery and JWKS cache invariants, driven by a hand-moved clock without external services. */
class SsoCacheTest {

    private class Rig(var now: Long = 0L) {
        val loads = AtomicInteger()
        val failing = AtomicBoolean()
        val cache = StaleServingCache(ttlMillis = 1_000, clock = { now }) {
            val next = loads.incrementAndGet()
            check(!failing.get()) { "upstream unavailable" }
            next
        }
    }

    @Test
    fun `fresh values are reused and an expired value is replaced`() = runBlocking<Unit> {
        val rig = Rig()
        assertEquals(1, rig.cache.get())
        assertEquals(1, rig.cache.get())
        rig.now = 60_001
        assertEquals(2, rig.cache.get())
        assertEquals(2, rig.loads.get())
    }

    @Test
    fun `without a previous value failures are not cached as successful loads`() = runBlocking<Unit> {
        val rig = Rig()
        rig.failing.set(true)
        assertFailsWith<IllegalStateException> { rig.cache.get() }
        assertFailsWith<IllegalStateException> { rig.cache.get() }
        assertEquals(2, rig.loads.get())
        rig.failing.set(false)
        assertEquals(3, rig.cache.get())
    }

    @Test
    fun `a failed refresh serves bounded stale data and retry attempts are spaced`() = runBlocking<Unit> {
        val rig = Rig()
        assertEquals(1, rig.cache.get())
        rig.failing.set(true)
        rig.now = 60_001
        assertEquals(1, rig.cache.get(), "the last verified value is the fallback")
        assertEquals(2, rig.loads.get())
        assertEquals(1, rig.cache.get())
        assertEquals(2, rig.loads.get(), "no retry inside the one-minute spacing")

        rig.now = 120_002
        assertEquals(1, rig.cache.get())
        assertEquals(3, rig.loads.get())
        rig.failing.set(false)
        rig.now = 180_003
        assertEquals(4, rig.cache.get(), "recovery atomically replaces the fallback")

        rig.failing.set(true)
        rig.now = 180_003 + 1_000 + 24 * 60 * 60 * 1_000L
        assertNull(rig.cache.peekUsable())
        assertFailsWith<IllegalStateException> { rig.cache.get() }
    }

    @Test
    fun `a caller can request a fresher key while a failed refresh retains the verified value`() = runBlocking<Unit> {
        val rig = Rig()
        assertEquals(1, rig.cache.get())
        assertEquals(1, rig.cache.get { true }, "initial load also starts the retry-spacing window")
        assertEquals(1, rig.loads.get())

        rig.now = 60_001
        assertEquals(2, rig.cache.get { it < 2 })
        assertEquals(2, rig.cache.get { it < 2 })
        rig.failing.set(true)
        rig.now = 120_002
        assertEquals(2, rig.cache.get { true })
        assertEquals(3, rig.loads.get())
    }

    @Test
    fun `overlapping callers share a single load`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val cache = StaleServingCache(ttlMillis = 1_000, clock = { 0L }) {
            loads.incrementAndGet().also { started.complete(Unit) }
            release.await()
            "keys"
        }
        val leader = async(start = CoroutineStart.UNDISPATCHED) { cache.get() }
        started.await()
        val waiters = List(5) { async(start = CoroutineStart.UNDISPATCHED) { cache.get() } }
        yield()
        assertEquals(1, loads.get(), "one provider request serves all six callers")
        release.complete(Unit)
        assertEquals(List(6) { "keys" }, listOf(leader.await()) + waiters.map { it.await() })
        assertEquals(1, loads.get())
    }

    @Test
    fun `overlapping initial callers share a failed load without caching the failure`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val cache = StaleServingCache(ttlMillis = 1_000, clock = { 0L }) {
            loads.incrementAndGet()
            started.complete(Unit)
            release.await()
            error("provider unavailable")
        }
        val leader = async(start = CoroutineStart.UNDISPATCHED) { runCatching { cache.get() } }
        started.await()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { runCatching { cache.get() } }
        yield()
        release.complete(Unit)
        assertEquals("provider unavailable", leader.await().exceptionOrNull()?.message)
        assertEquals("provider unavailable", waiter.await().exceptionOrNull()?.message)
        assertEquals(1, loads.get())
        assertFailsWith<IllegalStateException> { cache.get() }
        assertEquals(2, loads.get(), "the failed result was never installed as a cache entry")
    }

    @Test
    fun `a cancelled initial leader lets a waiter take over the single flight`() = runBlocking<Unit> {
        val firstRelease = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val cache = StaleServingCache(ttlMillis = 1_000, clock = { 0L }) {
            val attempt = loads.incrementAndGet()
            if (attempt == 1) {
                started.complete(Unit)
                firstRelease.await()
            }
            attempt
        }
        val leader = launch(start = CoroutineStart.UNDISPATCHED) { cache.get() }
        started.await()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { cache.get() }
        yield()
        leader.cancelAndJoin()
        assertEquals(2, waiter.await())
        assertEquals(2, loads.get())
    }

    @Test
    fun `deadline cancellation abandons refresh cleanly and keeps a valid fallback usable`() = runBlocking<Unit> {
        var now = 0L
        val loads = AtomicInteger()
        val never = CompletableDeferred<Unit>()
        val cache = StaleServingCache(ttlMillis = 1_000, clock = { now }) {
            val attempt = loads.incrementAndGet()
            if (attempt > 1) never.await()
            attempt
        }
        assertNull(cache.peekUsable())
        assertEquals(1, cache.get())
        now = 60_001
        assertEquals(1, cache.peekUsable())
        assertNull(withTimeoutOrNull(50) { cache.get { true } })
        assertEquals(2, loads.get())
        assertEquals(1, cache.get { true }, "the cancelled attempt neither corrupts nor discards the fallback")
        assertEquals(2, loads.get(), "retry spacing prevents a cancellation storm")
    }
}
