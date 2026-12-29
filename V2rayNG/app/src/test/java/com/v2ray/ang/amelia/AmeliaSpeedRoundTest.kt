package com.v2ray.ang.amelia

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AmeliaSpeedRoundTest {
    @Test
    fun onlyDistinctOrdinaryLocationsAndTheConfirmedPlanCanRun() {
        val locations = listOf(
            AmeliaManager.Location("first", "Stockholm"), AmeliaManager.Location("first", "Duplicate"),
            AmeliaManager.Location("tg", "Резервный 2 · только Telegram"), AmeliaManager.Location("second", "Stockholm"),
            AmeliaManager.Location("third", "Москва"), AmeliaManager.Location("", "Empty"),
        )
        val plan = AmeliaSpeed.targets(locations)
        assertEquals(listOf("first", "second", "third"), plan)
        assertTrue(AmeliaSpeed.canStart(plan, plan, batch = true))
        assertTrue(AmeliaSpeed.canStart(listOf("first"), plan, batch = false))
        assertFalse(AmeliaSpeed.canStart(listOf("tg"), plan, batch = false))
        assertFalse(AmeliaSpeed.canStart(plan, plan.reversed(), batch = true))
        assertFalse(AmeliaSpeed.canStart(emptyList(), emptyList(), batch = true))
    }

    @Test
    fun queueIsSerialAndFailedLocationsDoNotWinOrBlockOthers() = runBlocking {
        val events = mutableListOf<AmeliaSpeed.Round>()
        val errors = mutableListOf<String>()
        val calls = mutableListOf<String>()
        AmeliaSpeed.runRound(
            listOf("a", "a", "b", "c", "d", "e"),
            measure = { id ->
                calls.add(id)
                assertEquals(id, events.last().current)
                when (id) {
                    "b" -> throw IOException()
                    "c" -> Double.NaN
                    "d" -> null
                    "a" -> 0.1
                    else -> 45.0
                }
            },
            onFailure = { id, _ -> errors.add(id) },
        ) { events.add(it) }
        assertEquals(listOf("a", "b", "c", "d", "e"), calls)
        assertEquals(listOf("b"), errors)
        assertEquals((0..5).toList(), events.map { it.results.size })
        assertEquals(2, events.last().successful)
        assertEquals("e", events.last().best)
        assertNull(events.last().current)
        assertFalse(events.last().stop().stopped)
        assertTrue(events[2].stop().stopped)
        assertNull(events[2].stop().current)
        assertEquals("a", events[2].stop().best)
        assertNull(AmeliaSpeed.Round(listOf("a"), mapOf("a" to null)).best)
    }

    @Test
    fun stopAbortsTheInFlightHttpCallAndNeverStartsAnother() = runBlocking {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val call = mock<Call>()
        whenever(call.execute()).thenAnswer {
            started.countDown()
            check(stopped.await(4, TimeUnit.SECONDS))
            throw IOException("cancelled")
        }
        whenever(call.cancel()).thenAnswer { stopped.countDown(); Unit }
        val calls = mutableListOf<String>()
        val events = mutableListOf<AmeliaSpeed.Round>()
        val job = launch(Dispatchers.IO) {
            AmeliaSpeed.runRound(
                listOf("a", "b", "c"),
                measure = {
                    calls.add(it)
                    if (it == "a") 20.0 else AmeliaSpeed.download(call, 1_000_000).toDouble()
                },
                onFailure = { _, e -> throw e },
            ) { events.add(it) }
        }
        assertTrue(started.await(4, TimeUnit.SECONDS))
        job.cancelAndJoin()
        verify(call).cancel()
        assertEquals(listOf("a", "b"), calls)
        assertEquals(mapOf("a" to 20.0), events.last().results)
    }

    @Test
    fun bothHostsShareOneBudgetAndTimeout() = runBlocking {
        var clock = 0L
        var attempts = 0
        val speed = AmeliaSpeed.sample({ clock }) { _, left, timeout ->
            if (++attempts == 1) {
                clock += 7000
                800_000L
            } else {
                assertEquals(9_200_000L, left)
                assertEquals(13_000L, timeout)
                clock += 1000
                5_000_000L
            }
        }
        assertEquals(40.0, speed)
        assertEquals(2, attempts)
        attempts = 0
        assertNull(AmeliaSpeed.sample({ clock }) { _, _, ms ->
            attempts++
            clock += ms
            999_999L
        })
        assertEquals(1, attempts)
    }

    @Test
    fun downloadReadsNoMoreThanTheRequestedPayload() = runBlocking {
        val call = mock<Call>()
        whenever(call.execute()).thenReturn(
            Response.Builder().request(Request.Builder().url("https://example.test/").build())
                .code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(ByteArray(100_000).toResponseBody()).build(),
        )
        assertEquals(72_200L, AmeliaSpeed.download(call, 72_200))
    }

    @Test
    fun legacyNameCacheStillWorksAndDuplicateNamesStaySeparate() {
        val now = AmeliaSpeed.KEEP_MS
        val items = listOf(
            AmeliaManager.Location("a", "Same"), AmeliaManager.Location("b", "Same"),
            AmeliaManager.Location("c", "Old"), AmeliaManager.Location("d", "Expired"),
        )
        val cache = mapOf(
            "guid:a" to AmeliaSpeed.Entry(12.0, now), "Same" to AmeliaSpeed.Entry(98.0, now),
            "Old" to AmeliaSpeed.Entry(38.0, now), "Expired" to AmeliaSpeed.Entry(70.0, 0),
        )
        assertEquals(mapOf("a" to 12.0, "c" to 38.0), AmeliaSpeed.byGuid(cache, items, now))
    }
    private val wifi = AmeliaSpeed.Link(1, false)
    private val mobile = AmeliaSpeed.Link(2, true)
    private val places = listOf(
        AmeliaManager.Location("a", "Same"),
        AmeliaManager.Location("tg", "Резервный 2 · только Telegram"),
        AmeliaManager.Location("b", "Same"),
        AmeliaManager.Location("c", "Third"),
    )

    @Test
    fun selectedSubsetCostAndIdentityAreCheckedAgainAtConfirmation() {
        val plan = AmeliaSpeed.Plan(places, wifi, listOf("a", "c"), AmeliaSpeed.Mode.QUICK)
        assertEquals(4, plan.megabytes)
        assertEquals(20, plan.copy(mode = AmeliaSpeed.Mode.NORMAL).megabytes)
        assertTrue(plan.validFor(places, wifi, null))
        assertFalse(plan.validFor(places.reversed(), wifi, null))
        assertFalse(plan.validFor(places.dropLast(1), wifi, null))
        assertFalse(plan.validFor(places.map { it.copy(name = "Changed") }, wifi, null))
        assertFalse(plan.validFor(places, mobile, null))
        assertFalse(plan.validFor(places, wifi.copy(handle = 3), null))
        assertFalse(plan.validFor(places, null, null))
        assertFalse(plan.copy(link = null).validFor(places, null, null))
        for (invalid in listOf(emptyList(), listOf("tg"), listOf("c", "a"), listOf("b", "b"), listOf("missing"))) {
            assertFalse(plan.copy(selected = invalid).validFor(places, wifi, null))
        }
        assertEquals(listOf("Same · 1", "Same · 2"), listOf("a", "b").map { speedLabels(places)[it] })
    }

    @Test
    fun resumeOnlyTheUntestedSuffixAndRetryOnlyFailuresAsANewRound() = runBlocking {
        val calls = mutableListOf<String>()
        val first = AmeliaSpeed.Round(
            listOf("a", "b", "c"), linkedMapOf("a" to 37.0, "b" to null),
            mode = AmeliaSpeed.Mode.QUICK, times = mapOf("a" to 20L),
        ).stop()
        assertTrue(first.retry.isEmpty())
        assertEquals(listOf("c"), first.resume)
        val plan = AmeliaSpeed.Plan(places, wifi, first.resume, first.mode, first)
        assertTrue(plan.validFor(places, wifi, first))
        assertEquals(2, plan.megabytes)
        assertFalse(plan.copy(selected = listOf("b", "c")).validFor(places, wifi, first))
        assertFalse(plan.copy(mode = AmeliaSpeed.Mode.NORMAL).validFor(places, wifi, first))
        assertFalse(plan.validFor(places, mobile, first))
        assertFalse(plan.validFor(places, wifi, first.copy()))
        val events = mutableListOf<AmeliaSpeed.Round>()
        AmeliaSpeed.runRound(
            plan.selected, plan.mode, first, now = { 30L },
            measure = { calls.add(it); 17.0 }, onFailure = { _, e -> throw e },
        ) { events.add(it) }
        assertEquals(listOf("c"), calls)
        val last = events.last()
        assertEquals(mapOf("a" to 20L, "c" to 30L), last.times)
        assertTrue(last.finished)
        assertTrue(last.resume.isEmpty())
        assertEquals(listOf("b"), last.retry)
        val retry = AmeliaSpeed.Plan(places, wifi, last.retry, last.mode, last)
        assertEquals(2, retry.megabytes)
        assertTrue(retry.validFor(places, wifi, last))
        assertFalse(retry.copy(selected = listOf("a")).validFor(places, wifi, last))
        AmeliaSpeed.runRound(
            retry.selected, retry.mode, now = { 40L },
            measure = { calls.add(it); 9.0 }, onFailure = { _, e -> throw e },
        ) { events.add(it) }
        assertEquals(listOf("c", "b"), calls)
        assertEquals(listOf("b"), events.last().leaders)
        assertEquals(mapOf("b" to 40L), events.last().times)
        assertTrue(events.last().retry.isEmpty())
    }

    @Test
    fun networkChangesCancelTheQueueWithoutConvertingAnInterruptedRequestIntoFailure() = runBlocking {
        val events = mutableListOf<AmeliaSpeed.Round>()
        val calls = mutableListOf<String>()
        try {
            AmeliaSpeed.runRound(
                listOf("a", "b", "c"),
                measure = { calls.add(it); if (it == "b") throw AmeliaSpeed.LinkChanged() else 42.0 },
                onFailure = { _, e -> throw AssertionError(e) },
            ) { events.add(it) }
            throw AssertionError("The network changed")
        } catch (_: AmeliaSpeed.LinkChanged) {
            val stale = events.last().invalidate()
            assertEquals(listOf("a", "b"), calls)
            assertEquals(mapOf("a" to 42.0), stale.results)
            assertTrue(stale.stale && stale.resume.isEmpty() && stale.retry.isEmpty() && stale.leaders.isEmpty())
            assertNull(stale.current)
        }
    }

    @Test
    fun onlyThreeValidResultsRankAndPingExpires() {
        val results = linkedMapOf("b" to 95.0, "a" to 100.0, "c" to 95.0, "d" to 30.0, "e" to null, "old" to 450.0)
        val round = AmeliaSpeed.Round(listOf("a", "c", "b", "d", "e"), results)
        assertEquals(listOf("a", "c", "b"), round.leaders)
        assertTrue(round.close)
        assertFalse(round.copy(results = results + ("a" to 140.0)).close)
        assertTrue(round.invalidate().retry.isEmpty())
        val ping = AmeliaSpeed.Ping(42, 100L)
        assertEquals(42L, ping.fresh(100L + AmeliaChecks.FRESH_MS))
        assertNull(ping.fresh(101L + AmeliaChecks.FRESH_MS))
        assertNull(ping.fresh(99L))
        assertNull(AmeliaSpeed.Ping(-1, 100L).fresh(101L))
    }

    @Test
    fun quickModeSharesTwoMegabytesAcrossSourcesAndHonoursTheDeadline() = runBlocking {
        var clock = 0L
        val limits = mutableListOf<Long>()
        val speed = AmeliaSpeed.sample({ clock }, AmeliaSpeed.Mode.QUICK) { url, left, ms ->
            limits.add(left)
            if (limits.size == 1) {
                assertTrue(url.endsWith("bytes=2000000"))
                clock += 4500
                800_000L
            } else {
                assertEquals(15_500L, ms)
                clock += 1000
                left
            }
        }
        assertEquals(listOf(2_000_000L, 1_200_000L), limits)
        assertEquals(9.6, speed)
        var calls = 0
        assertNull(AmeliaSpeed.sample({ clock }, AmeliaSpeed.Mode.QUICK) { _, _, ms ->
            calls++
            clock += ms
            12L
        })
        assertEquals(1, calls)
    }
    @Test
    fun repeatStartsFromScratchAndRejectsOtherActivitiesUntilCleanupFinishes() = runBlocking {
        val normal = AmeliaUiState()
        val owner = Job()
        val child = Job(owner)
        assertFalse(AmeliaSpeed.idle(normal, owner))
        owner.complete()
        assertFalse(AmeliaSpeed.idle(normal, owner))
        child.complete()
        assertTrue(AmeliaSpeed.idle(normal, owner))
        assertFalse(AmeliaSpeed.idle(normal.copy(pinging = true), null))
        assertFalse(AmeliaSpeed.idle(normal.copy(speedTesting = "a"), null))
        assertFalse(AmeliaSpeed.idle(normal.copy(busy = true), null))
        assertFalse(AmeliaSpeed.idle(normal.copy(report = ReportUi()), null))
        val events = mutableListOf<AmeliaSpeed.Round>()
        for (speed in listOf(55.0, null)) {
            AmeliaSpeed.runRound(
                listOf("a", "b"), measure = { speed }, onFailure = { _, e -> throw e },
            ) { events.add(it) }
        }
        assertEquals(2, events[2].successful)
        assertTrue(events[3].results.isEmpty())
        assertNull(events.last().best)
        assertEquals(0, events.last().successful)
    }

    @Test
    fun lateDataIsNotCountedAndSameNamesRemainDistinct() = runBlocking {
        var clock = 0L
        assertNull(AmeliaSpeed.sample({ clock }) { _, _, timeout ->
            clock += timeout + 1
            2_000_000L
        })
        val places = listOf(AmeliaManager.Location("a", "Same"), AmeliaManager.Location("b", "Same"))
        assertEquals(mapOf("a" to "Same · 1", "b" to "Same · 2"), speedLabels(places))
        val partial = AmeliaSpeed.Round(listOf("a", "b"), mapOf("a" to 5.0)).stop()
        assertEquals("a", partial.best)
        assertEquals(mapOf("a" to 5.0), partial.results)
        assertNull(partial.invalidate().best)
    }

    @Test
    fun confirmationCannotBeReplayedAfterNetworkRoundTripOrCompletedTest() {
        val ui = AmeliaUiState(locations = places, speedLink = wifi, speedRevision = 10L)
        val plan = AmeliaSpeed.Plan(places, wifi, listOf("a", "c"), revision = ui.speedRevision)
        assertTrue(plan.validFor(ui))
        assertFalse(plan.validFor(ui.copy(speedLink = mobile, speedRevision = 11L)))
        assertFalse(plan.validFor(ui.copy(speedRevision = 12L)))
        assertFalse(plan.validFor(ui.copy(speedRevision = 11L, speedRound = AmeliaSpeed.Round(plan.selected))))
    }

    @Test
    fun namesCannotReadOrOverwriteGuidCacheAndAmbiguousAliasesAreDiscarded() {
        val a = AmeliaManager.Location("a", "First")
        val b = AmeliaManager.Location("b", "guid:a")
        val first = AmeliaSpeed.Entry(12.0, 100L)
        val second = AmeliaSpeed.Entry(42.0, 110L)
        val old = mapOf("guid:a" to first, "First" to first)
        assertEquals(mapOf("a" to 12.0), AmeliaSpeed.byGuid(old, listOf(a, b), 200L))
        val next = AmeliaSpeed.updatedCache(old, listOf(a, b), b.guid, b.name, second)
        assertEquals(mapOf("a" to 12.0, "b" to 42.0), AmeliaSpeed.byGuid(next, listOf(a, b), 200L))
        val namesakes = listOf(a, b.copy(name = a.name))
        val uniqueOnly = AmeliaSpeed.updatedCache(next, namesakes, b.guid, a.name, second)
        assertFalse(uniqueOnly.containsKey("First"))
        assertTrue(AmeliaSpeed.byGuid(uniqueOnly, listOf(AmeliaManager.Location("c", "First")), 200L).isEmpty())
    }
}
