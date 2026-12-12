package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.domain.tracking.*
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePollingTest {
    private val query = AircraftQuery(55.0, 37.0, 6000.0)
    private val policy = PollPolicy(true, 1000, 500, 5000.0, 1000.0, 4000, 60000)
    private val scheduler = TestCoroutineScheduler()
    private val clock = TrackingClock { TrackingTime(Instant.ofEpochMilli(scheduler.currentTime),
        Duration.ofMillis(scheduler.currentTime)) }

    private inner class Fake(val id: String, val act: suspend (Int) -> DataSourceError? = { null }) : AircraftDataSource {
        val starts = mutableListOf<Long>()
        var active = 0
        override val info = DataSourceInfo(id, id, DataSourceType.LIVE, false)
        override val status = MutableStateFlow(DataSourceStatus(id))
        override fun observeAircraft(query: AircraftQuery) = flow {
            starts.add(scheduler.currentTime)
            assertEquals(1, ++active)
            try {
                val error = act(starts.size)
                if (error == null) emit(DataSourceEvent.Snapshot(AircraftSnapshot(id, query, emptyList(), clock.now().utc)))
                else emit(DataSourceEvent.Failure(id, error))
            } finally {
                active--
            }
        }
        fun polling(config: PollPolicy = policy) = PollingSource(this, config, clock)
    }

    private fun tracker() = AircraftTracker("live", TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20),
        Duration.ofSeconds(30), 10), clock, StandardTestDispatcher(scheduler))

    @Test
    fun slowAndDisabledProvidersDoNotBlockOrQueue() = runTest(scheduler) {
        val fast = Fake("fast")
        val slow = Fake("slow") { delay(2500); null }
        val off = Fake("off")
        val session = LivePolling(listOf(fast.polling(), slow.polling(), off.polling(policy.copy(enabled = false))))
        val tracker = tracker()
        val job = launch { session.collect(tracker, MutableStateFlow(query), emptyFlow()) }
        advanceTimeBy(3200)
        assertEquals(listOf(0L, 1000L, 2000L, 3000L), fast.starts)
        assertEquals(listOf(0L, 2500L), slow.starts)
        assertTrue(off.starts.isEmpty())
        val diag = session.diagnostics(tracker)
        assertEquals(2, diag.working)
        assertEquals(2, diag.enabled)
        assertEquals(DataSourceState.ACTIVE, diag.state)
        assertEquals(2500L, diag.providers[1].durationMs)
        assertEquals(0, diag.providers.first().count)
        assertEquals(5000.0, tracker.snapshots.value.lastSuccessfulQuery?.radiusMeters)
        job.cancelAndJoin()
        advanceTimeBy(5000)
        assertEquals(0, slow.active)
        assertEquals(2, slow.starts.size)
        assertEquals(0L, session.diagnostics(tracker).providers[1].failures)
    }

    @Test
    fun changingAreaCancelsAndConflatesWhilePreservingMinimum() = runTest(scheduler) {
        val fake = Fake("a") { if (it == 1) awaitCancellation() else null }
        val provider = fake.polling()
        val queries = MutableStateFlow(query)
        val session = LivePolling(listOf(provider))
        val job = launch { session.collect(tracker(), queries, emptyFlow()) }
        advanceTimeBy(100)
        queries.value = query.copy(latitude = 42.0)
        advanceTimeBy(100)
        assertEquals(0, fake.active)
        queries.value = query.copy(latitude = 43.0)
        advanceTimeBy(301)
        assertEquals(listOf(0L, 500L), fake.starts)
        val stats = provider.stats.value
        assertEquals(1L, stats.successes)
        assertEquals(0L, stats.failures)
        assertTrue(stats.partial)
        assertEquals(queries.value.copy(radiusMeters = 5000.0), stats.requested)
        job.cancelAndJoin()
    }

    @Test
    fun exceptionAndNetworkErrorsBackOffThenResetOnEmptySuccess() = runTest(scheduler) {
        val fake = Fake("a") {
            if (it == 1) error("private detail")
            if (it <= 4) DataSourceError(DataSourceErrorType.NETWORK, occurredAt = clock.now().utc) else null
        }
        val source = fake.polling()
        val events = source.observeAircraft(query).take(6).toList()
        assertNull((events.first() as DataSourceEvent.Failure).error.message)
        assertEquals(listOf(0L, 1000L, 3000L, 7000L, 11000L, 12000L), fake.starts)
        assertEquals(4L, source.stats.value.failures)
        assertEquals(2L, source.stats.value.successes)
        assertEquals(0, source.stats.value.streak)
        assertEquals(0, source.stats.value.count)
    }

    @Test
    fun retryAfterSurvivesQueryChangeAndAuthorizationWaits() = runTest(scheduler) {
        val fake = Fake("a") {
            when (it) {
                1 -> DataSourceError(DataSourceErrorType.RATE_LIMIT, httpStatusCode = 429,
                    occurredAt = clock.now().utc, retryAfter = Instant.ofEpochSecond(15))
                2 -> DataSourceError(DataSourceErrorType.AUTHENTICATION, occurredAt = clock.now().utc)
                else -> null
            }
        }
        val provider = fake.polling()
        val session = LivePolling(listOf(provider))
        val queries = MutableStateFlow(query)
        val tracker = tracker()
        val job = launch { session.collect(tracker, queries, emptyFlow()) }
        advanceTimeBy(100)
        assertEquals(DataSourceState.UNAVAILABLE, session.diagnostics(tracker).state)
        assertEquals(Instant.ofEpochSecond(15), provider.stats.value.next)
        queries.value = query.copy(latitude = 42.0)
        advanceTimeBy(74901)
        assertEquals(listOf(0L, 15000L, 75000L), fake.starts)
        assertEquals(DataSourceState.ACTIVE, session.diagnostics(tracker).state)
        job.cancelAndJoin()
    }

    @Test
    fun partialFailureRetainsLastSuccessfulMetrics() = runTest(scheduler) {
        val broken = Fake("b") { if (it > 1) error("failure") else null }.polling()
        val session = LivePolling(listOf(Fake("ok").polling(), broken))
        val tracker = tracker()
        val job = launch { session.collect(tracker, MutableStateFlow(query), emptyFlow()) }
        advanceTimeBy(1100)
        assertEquals(DataSourceState.DEGRADED, session.diagnostics(tracker).state)
        assertEquals(Instant.EPOCH, broken.stats.value.succeeded)
        assertEquals(0, broken.stats.value.count)
        assertEquals(1, broken.stats.value.streak)
        job.cancelAndJoin()
    }

    @Test
    fun recreatedSessionHonorsRetryAfterAndSingleAttemptLimit() = runTest(scheduler) {
        val gate = PollGate(clock)
        val fake = Fake("trial") {
            if (it == 1) DataSourceError(DataSourceErrorType.RATE_LIMIT, occurredAt = clock.now().utc,
                retryAfter = Instant.ofEpochSecond(30)) else null
        }
        fun session() = PollingSource(fake, policy.copy(singleAttempt = true), gate = gate)
        session().observeAircraft(query).first()
        val second = session()
        val job = launch { second.observeAircraft(query).collect() }
        advanceTimeBy(60000)
        job.cancelAndJoin()
        assertEquals(listOf(0L, 30000L), fake.starts)
        assertEquals(1L, second.stats.value.successes)
        assertEquals(0L, second.stats.value.failures)
        assertNull(second.stats.value.next)
    }

    @Test
    fun obsoleteCompletionDuringRapidPanCannotPublish() = runTest(scheduler) {
        val fake = Fake("pan") {
            if (it == 1) withContext(NonCancellable) { delay(250) }
            null
        }
        val tracker = tracker()
        val queries = MutableStateFlow(query)
        val session = LivePolling(listOf(fake.polling()))
        val job = launch { session.collect(tracker, queries, emptyFlow()) }
        repeat(30) {
            advanceTimeBy(10)
            queries.value = query.copy(latitude = it.toDouble())
        }
        advanceTimeBy(100)
        assertNull(tracker.snapshots.value.lastSuccessfulQuery)
        advanceTimeBy(101)
        assertEquals(listOf(0L, 500L), fake.starts)
        assertEquals(29.0, tracker.snapshots.value.lastSuccessfulQuery?.latitude)
        job.cancelAndJoin()
    }
}
