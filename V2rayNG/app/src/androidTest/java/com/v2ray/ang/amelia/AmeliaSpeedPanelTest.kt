package com.v2ray.ang.amelia

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.Utils
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import libv2ray.CoreCallbackHandler
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/** Real Compose controls, fake locations. No speed requests, subscription or VPN operations. */
@RunWith(AndroidJUnit4::class)
class AmeliaSpeedPanelTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val places = listOf(
        AmeliaManager.Location("a", "Helsinki"),
        AmeliaManager.Location("b", "Stockholm"),
        AmeliaManager.Location("c", "Tallinn"),
        AmeliaManager.Location("tg", "Резервный 2 · только Telegram"),
    )
    private val link = AmeliaSpeed.Link(1L)
    private var state by mutableStateOf(AmeliaUiState(locations = places, speedLink = link, selectedGuid = "b"))
    private val started = mutableListOf<AmeliaSpeed.Plan>()
    private val singles = mutableListOf<String>()
    private var stops = 0
    private var sheet by mutableStateOf(true)

    private fun text(id: Int, vararg args: Any) = compose.onNodeWithText(context.getString(id, *args))

    @Composable
    private fun Content() {
        MaterialTheme(colorScheme = BrandColors) {
            if (sheet) {
                LocationsSheet(
                    state, { error("Unexpected selection") }, {}, {},
                    { singles.add(it) }, { started.add(it) }, { stops++ }, { sheet = false },
                )
            } else {
                LocationSelector(state, { sheet = true }, { stops++ })
            }
        }
    }

    @Test
    fun confirmationShowsFullCostAndExcludesReserve() {
        compose.setContent { Content() }
        text(R.string.amelia_speed_all).assertIsEnabled().assertHasClickAction().performClick()
        text(R.string.amelia_speed_total, 3, 30).assertIsDisplayed()
        text(R.string.amelia_speed_notice).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, started.size) }
        text(R.string.amelia_speed_start).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("a", "b", "c"), started.single().selected)
            assertEquals("b", state.selectedGuid)
        }
    }

    @Test
    fun offlineReserveAndNetworkChangeBlockStarting() {
        compose.setContent { Content() }
        text(R.string.amelia_speed_all).performClick()
        compose.runOnIdle { state = state.copy(speedLink = null) }
        text(R.string.amelia_speed_start).assertIsNotEnabled()
        text(R.string.amelia_speed_cancel).performClick()
        text(R.string.amelia_speed_offline).performScrollTo().assertIsDisplayed()
        text(R.string.amelia_speed_all).assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(locations = listOf(places.last()), speedLink = link) }
        text(R.string.amelia_speed_all).assertIsNotEnabled()
        text(R.string.amelia_speed_reserve).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, started.size) }
    }

    @Test
    fun closingAndRestoringTheSheetDoesNotStartAnotherRunAndStopRemainsAccessible() {
        val restore = StateRestorationTester(compose)
        val round = AmeliaSpeed.Round(listOf("a", "b", "c"), mapOf("a" to 16.0))
        state = state.copy(speedRound = round, speedTesting = "b")
        restore.setContent { Content() }
        text(R.string.amelia_speed_stop).assertHasClickAction().assertIsDisplayed().performClick()
        compose.runOnIdle { sheet = false }
        restore.emulateSavedInstanceStateRestore()
        text(R.string.amelia_speed_stop).assertHasClickAction().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(0, started.size)
            assertEquals(2, stops)
            assertEquals("b", state.selectedGuid)
        }
    }

    @Test
    fun fastestAndEmptyRoundsIgnoreOldValuesAndDoNotMoveTheSelection() {
        val now = System.currentTimeMillis()
        val round = AmeliaSpeed.Round(
            listOf("a", "b", "c"), mapOf("a" to 96.0, "b" to 92.0, "c" to null),
            times = mapOf("a" to now, "b" to now),
        )
        state = state.copy(
            speedRound = round, speeds = mapOf("c" to 999.0),
            speedPings = mapOf("b" to AmeliaSpeed.Ping(26L, now), "a" to AmeliaSpeed.Ping(75L, 1L)),
        )
        compose.setContent { Content() }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.amelia_speed_done, 3, 3)))
        text(R.string.amelia_speed_done, 3, 3).performScrollTo().assertIsDisplayed()
        text(R.string.amelia_speed_success, 2).performScrollTo().assertIsDisplayed()
        text(R.string.amelia_speed_close).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(context.getString(R.string.amelia_speed_current, "Stockholm"), substring = true))
            .performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(context.getString(R.string.amelia_speed_ping, 26), substring = true)).assertExists()
        compose.onNode(hasText(context.getString(R.string.amelia_speed_ping, 75), substring = true)).assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.amelia_speed_winner)))
        text(R.string.amelia_speed_winner).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Stockholm"))
        compose.onNode(hasText("Stockholm")).assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        compose.runOnIdle { state = state.copy(speedRound = round.copy(results = round.targets.associateWith { null })) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.amelia_speed_none)))
        text(R.string.amelia_speed_none).performScrollTo().assertIsDisplayed()
        text(R.string.amelia_speed_success, 0).assertExists()
        compose.runOnIdle { assertEquals("b", state.selectedGuid) }
    }

    @Test
    fun separateSingleResultsNeverReplaceTheWinnerAndStaleRowsHideOldSpeeds() {
        val round = AmeliaSpeed.Round(listOf("a", "b"), mapOf("a" to 48.0, "b" to 35.0))
        state = state.copy(speedRound = round, singleSpeed = "a" to 14.0, speeds = mapOf("a" to 14.0))
        compose.setContent { Content() }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Helsinki"))
        text(R.string.amelia_speed_winner).assertExists()
        val previous = context.getString(R.string.amelia_speed_value, AmeliaSpeed.format(48.0))
        compose.onNode(hasText("Helsinki") and hasText(previous)).assertExists()
        text(R.string.amelia_speed_solo, AmeliaSpeed.format(14.0)).assertExists()
        compose.runOnIdle { state = state.copy(singleSpeed = "a" to null) }
        text(R.string.amelia_speed_failed).assertExists()
        compose.onNode(hasText("Helsinki") and hasText(previous)).assertExists()
        compose.runOnIdle { state = state.copy(speedRound = round.invalidate(), singleSpeed = null) }
        list.performScrollToNode(hasText("Helsinki"))
        compose.onNode(hasText("Helsinki") and hasText(previous)).assertDoesNotExist()
        text(R.string.amelia_speed_winner).assertDoesNotExist()
        list.performScrollToNode(hasText(context.getString(R.string.amelia_speed_new)))
        text(R.string.amelia_speed_new).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertTrue(started.isEmpty()) }
    }

    @Test
    fun longPressPreservesSingleLocationAction() {
        compose.setContent { Content() }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Helsinki"))
        compose.onNodeWithText("Helsinki").performScrollTo().performTouchInput { longClick() }
        text(R.string.amelia_speed_measure).performClick()
        compose.runOnIdle { assertEquals(listOf("a"), singles) }
    }

    @Test
    fun networkObserverCanBeClosedAndReopenedWithoutAnyProbe() = runBlocking {
        repeat(2) {
            val current = AmeliaSpeed.link(context)
            val observed = withTimeout(5000) { AmeliaSpeed.links(context).first() }
            assertEquals(current, observed)
        }
    }

    @Test
    fun isolatedCoreUsesEachGuidAndReleasesItsPortWithoutSwitchingSelection() {
        val group = java.util.UUID.randomUUID().toString()
        val before = MmkvManager.getSelectServer()
        val guids = mutableListOf<String>()
        CoreNativeManager.initCoreEnv(context)
        try {
            for (endpoint in listOf(18081, 18082)) {
                val profile = requireNotNull(SocksFmt.parse("socks://user:pass@127.0.0.1:$endpoint"))
                profile.subscriptionId = group
                profile.remarks = "Same"
                guids.add(MmkvManager.encodeServerConfig("", profile))
            }
            val chosen = MmkvManager.getSelectServer()
            guids.forEachIndexed { index, guid ->
                val result = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
                assertTrue(result.errorMessage, result.status)
                val port = Utils.findRandomFreePort()
                val config = AmeliaSpeed.withInbound(result.content, port, "test", "only")
                val root = JsonParser.parseString(config).asJsonObject
                val outbound = root.getAsJsonArray("outbounds")[0].asJsonObject
                assertEquals(18081 + index, outbound.getAsJsonObject("settings")["port"].asInt)
                assertEquals(1, root.getAsJsonArray("inbounds").size())
                assertEquals("127.0.0.1", root.getAsJsonArray("inbounds")[0].asJsonObject["listen"].asString)
                val core = CoreNativeManager.newCoreController(object : CoreCallbackHandler {
                    override fun startup() = 0L
                    override fun shutdown() = 0L
                    override fun onEmitStatus(l: Long, s: String?) = 0L
                })
                try {
                    core.startLoop(config, 0)
                    assertEquals(chosen, MmkvManager.getSelectServer())
                } finally {
                    core.stopLoop()
                }
                java.net.ServerSocket(port, 1, java.net.InetAddress.getByName("127.0.0.1")).use { socket ->
                    assertTrue(socket.isBound)
                }
                assertEquals(chosen, MmkvManager.getSelectServer())
            }
        } finally {
            MmkvManager.removeServers(guids, group)
        }
        assertEquals(before, MmkvManager.getSelectServer())
    }

    @Test
    fun subsetAndMobileCostRequireExplicitConfirmationAndCannotRestartOnRecreation() {
        state = state.copy(speedLink = link.copy(metered = true))
        val restore = StateRestorationTester(compose)
        val initial = AmeliaSpeed.Plan(places, state.speedLink, AmeliaSpeed.targets(places))
        restore.setContent {
            MaterialTheme(colorScheme = BrandColors) {
                SpeedPlanDialog(initial, state, true, { started.add(it) }, {})
            }
        }
        text(R.string.amelia_speed_mobile, 3, 30).assertIsDisplayed()
        text(R.string.amelia_speed_quick, 2).performScrollTo().performClick().assertIsSelected()
        text(R.string.amelia_speed_mobile, 3, 6).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Stockholm"))
        compose.onNodeWithText("Stockholm").performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn().performClick().assertIsOff()
        text(R.string.amelia_speed_mobile, 2, 4).assertIsDisplayed()
        text(R.string.amelia_speed_start).assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(listOf("a", "c"), started.single().selected)
            assertEquals(AmeliaSpeed.Mode.QUICK, started.single().mode)
        }
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(1, started.size) }
    }

    @Test
    fun offlineOrChangedConfirmationIsNeverRunnable() {
        val initial = AmeliaSpeed.Plan(places, link, listOf("a"))
        compose.setContent { MaterialTheme(colorScheme = BrandColors) { SpeedPlanDialog(initial, state, true, { started.add(it) }, {}) } }
        text(R.string.amelia_speed_start).assertIsEnabled()
        compose.runOnIdle { state = state.copy(speedLink = null) }
        text(R.string.amelia_speed_offline).assertIsDisplayed()
        text(R.string.amelia_speed_start).assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(speedLink = link.copy(handle = 2L)) }
        text(R.string.amelia_speed_changed).assertIsDisplayed()
        text(R.string.amelia_speed_start).assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(speedLink = link, speedRevision = 2L) }
        text(R.string.amelia_speed_start).assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(speedLink = link, locations = places.reversed()) }
        text(R.string.amelia_speed_start).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, started.size) }
    }

    @Test
    fun retryAndResumeConfirmDifferentCostsWithoutAutoStarting() {
        val round = AmeliaSpeed.Round(
            listOf("a", "b", "c"), mapOf("a" to 15.0, "b" to null), stopped = true, mode = AmeliaSpeed.Mode.QUICK,
        )
        state = state.copy(speedRound = round)
        compose.setContent { Content() }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.amelia_speed_resume)))
        text(R.string.amelia_speed_resume).performScrollTo().performClick()
        text(R.string.amelia_speed_total, 1, 2).assertIsDisplayed()
        text(R.string.amelia_speed_start).performClick()
        compose.runOnIdle {
            assertEquals(listOf("c"), started.single().selected)
            assertTrue(started.single().continuing)
            state = state.copy(speedRound = round.copy(results = round.results + ("c" to null), stopped = false))
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.amelia_speed_retry)))
        text(R.string.amelia_speed_retry).performScrollTo().performClick()
        text(R.string.amelia_speed_total, 2, 4).assertIsDisplayed()
        text(R.string.amelia_speed_start).performClick()
        compose.runOnIdle {
            assertEquals(2, started.size)
            assertEquals(listOf("b", "c"), started.last().selected)
            assertEquals("b", state.selectedGuid)
        }
    }

    @Test
    fun cancellingRealLocalRequestStopsItsCoreWithoutChangingTheSelectedProfile() = runBlocking {
        // Only loopback. The stub accepts the SOCKS greeting and deliberately never responds.
        val selected = MmkvManager.getSelectServer()
        val address = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, address).use { server ->
            server.soTimeout = 5000
            val config = """{"outbounds":[{"protocol":"socks","settings":{"address":"127.0.0.1","port":${server.localPort}}}]}"""
            val port = CompletableDeferred<Int>()
            val job = launch(Dispatchers.IO) {
                AmeliaSpeed.withTestCore(context, config) { client ->
                    val proxy = requireNotNull(client.proxy)
                    port.complete((proxy.address() as InetSocketAddress).port)
                    val request = Request.Builder().url("https://127.0.0.1:18443/").build()
                    AmeliaSpeed.download(client.newCall(request), 32)
                }
            }
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 4000
                    assertEquals(5, socket.getInputStream().read())
                    assertEquals(selected, MmkvManager.getSelectServer())
                    withTimeout(5000) { job.cancelAndJoin() }
                    assertTrue(job.isCancelled)
                }
                val inbound = withTimeout(1000) { port.await() }
                ServerSocket(inbound, 1, address).use { assertTrue(it.isBound) }
                assertEquals(selected, MmkvManager.getSelectServer())
            } finally {
                job.cancelAndJoin()
            }
        }
        Unit
    }
}
