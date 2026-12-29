package com.v2ray.ang.amelia

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import libv2ray.CoreCallbackHandler
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * User-initiated test for one location or a confirmed list, with one download budget and
 * [TIMEOUT_MS] per location, including the fallback host.
 *
 * A separate core instance runs in this process with a local HTTP inbound and the location as
 * its only outbound; the download goes through it. The app is excluded from its own VPN, so
 * this works with the VPN on or off and does not touch the running connection.
 */
object AmeliaSpeed {

    val URLS = listOf(
        "https://speed.cloudflare.com/__down?bytes=10000000",
        "https://proof.ovh.net/files/10Mb.dat",
    )
    const val TIMEOUT_MS = 20_000L
    const val MB_PER_LOCATION = 10
    /** Less than this downloaded: no result. */
    private const val MIN_BYTES = 1_000_000L
    const val KEEP_MS = 24L * 60 * 60 * 1000
    private const val PREF = "amelia_speeds"

    data class Entry(val mbps: Double = 0.0, val at: Long = 0L)

    enum class Mode(val megabytes: Int) {
        QUICK(2), NORMAL(MB_PER_LOCATION);

        val bytes get() = megabytes * 1_000_000L
    }

    internal sealed class Changed : CancellationException()
    internal class LinkChanged : Changed()
    internal class ListChanged : Changed()

    // Kept only in memory. Two Wi-Fi networks can be different even when the transport is identical.
    data class Link(val handle: Long, val metered: Boolean = false)
    data class Ping(val ms: Long, val at: Long) {
        fun fresh(now: Long) = ms.takeIf { it >= 0 && now - at in 0..AmeliaChecks.FRESH_MS }
    }

    /** One explicit run. Only fresh values compete, even if a faster cached value exists. */
    data class Round(
        val targets: List<String>,
        val results: Map<String, Double?> = emptyMap(),
        val stopped: Boolean = false,
        val mode: Mode = Mode.NORMAL,
        val times: Map<String, Long> = emptyMap(),
        val stale: Boolean = false,
    ) {
        val remaining = targets.filterNot(results::containsKey)
        val finished get() = remaining.isEmpty()
        val current get() = if (stopped || stale) null else remaining.firstOrNull()
        val measured = targets.mapNotNull { guid ->
            results[guid]?.takeIf { it.isFinite() && it > 0 }?.let { guid to it }
        }.toMap()
        val leaders = if (stale) emptyList() else measured.keys.sortedByDescending(measured::getValue).take(3)
        val best get() = leaders.firstOrNull()
        // A 10% margin is a display hint, never a rule for choosing a server.
        val close get() = leaders.size > 1 && measured.getValue(leaders[1]) >= measured.getValue(leaders[0]) * 0.9
        val successful get() = measured.size
        val retry get() = if (finished && !stale) targets.filterNot(measured::containsKey) else emptyList()
        val resume get() = if (stopped && !stale) remaining else emptyList()
        fun stop() = if (finished) this else copy(stopped = true)
        fun invalidate() = stop().copy(stale = true)
    }

    /** Immutable confirmation snapshot. A retry is a new comparison, a resume keeps the prefix. */
    data class Plan(
        val locations: List<AmeliaManager.Location>,
        val link: Link?,
        val selected: List<String>,
        val mode: Mode = Mode.NORMAL,
        val previous: Round? = null,
        val revision: Long = 0L,
    ) {
        val megabytes get() = selected.size * mode.megabytes
        val continuing get() = previous?.stopped == true
        fun validFor(state: AmeliaUiState): Boolean =
            revision == state.speedRevision && validFor(state.locations, state.speedLink, state.speedRound)

        internal fun validFor(current: List<AmeliaManager.Location>, network: Link?, last: Round?): Boolean {
            if (link == null || link != network || locations != current || selected.isEmpty()) return false
            if (previous != null && (previous !== last || previous.stale)) return false
            if (continuing) return previous != null && mode == previous.mode && selected == previous.resume
            val allowed = previous?.retry ?: targets(current)
            if (selected == allowed) return canStart(selected, allowed, batch = true)
            if (selected.size == 1) return canStart(selected, allowed, batch = false)
            val chosen = selected.toSet()
            return allowed.filter(chosen::contains) == selected
        }
    }

    fun targets(locations: List<AmeliaManager.Location>): List<String> =
        locations.filterNot { AmeliaReserve.isReserve(it.name) }.map { it.guid }.filter { it.isNotBlank() }.distinct()

    // A cancelling job still owns its HTTP call and isolated core until its finally block returns.
    internal fun idle(state: AmeliaUiState, owner: Job?): Boolean =
        owner?.isCompleted != false && state.speedTesting == null && !state.busy && !state.pinging &&
            state.report?.phase != ReportPhase.TESTING

    internal fun canStart(confirmed: List<String>, available: List<String>, batch: Boolean): Boolean =
        confirmed.isNotEmpty() && if (batch) confirmed == available else confirmed.singleOrNull() in available

    /** Serial downloads use the full link and only one isolated test core at a time. */
    internal suspend fun runRound(
        targets: List<String>,
        mode: Mode = Mode.NORMAL,
        resume: Round? = null,
        now: () -> Long = System::currentTimeMillis,
        measure: suspend (String) -> Double?,
        onFailure: suspend (String, Exception) -> Unit,
        publish: (Round) -> Unit,
    ) {
        require(resume == null || (targets == resume.resume && mode == resume.mode && targets.isNotEmpty()))
        var round = resume?.copy(stopped = false) ?: Round(targets.distinct(), mode = mode)
        publish(round)
        for (guid in round.remaining) {
            currentCoroutineContext().ensureActive()
            val result = try {
                measure(guid)?.takeIf { it.isFinite() && it > 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(guid, e)
                null
            }
            currentCoroutineContext().ensureActive()
            round = round.copy(
                results = round.results + (guid to result),
                times = if (result != null) round.times + (guid to now()) else round.times,
            )
            publish(round)
        }
    }

    /** Mbit/s from bytes and milliseconds. */
    fun mbps(bytes: Long, ms: Long): Double = if (ms <= 0) 0.0 else bytes * 8.0 / ms / 1000.0

    /** "≈ 48 Мбит/с": whole numbers from 10, one decimal below. */
    fun format(mbps: Double): String =
        if (mbps >= 10) "%.0f".format(java.util.Locale.US, mbps) else "%.1f".format(java.util.Locale.US, mbps).replace('.', ',')

    /**
     * Adds a local HTTP inbound on [port] to a speed-test config (no inbounds, no routing).
     * 1.7.0: with a login ([user], [pass]): other apps cannot use the location through it.
     */
    fun withInbound(configJson: String, port: Int, user: String, pass: String): String {
        val root = JsonParser.parseString(configJson).asJsonObject
        val inbound = JsonObject().apply {
            addProperty("tag", "amelia-speed-in")
            addProperty("listen", AppConfig.LOOPBACK)
            addProperty("port", port)
            addProperty("protocol", "http")
            add(
                "settings",
                JsonObject().apply {
                    add(
                        "accounts",
                        JsonArray().apply {
                            add(JsonObject().apply { addProperty("user", user); addProperty("pass", pass) })
                        },
                    )
                },
            )
        }
        root.add("inbounds", JsonArray().apply { add(inbound) })
        return root.toString()
    }

    // ---- storage --------------------------------------------------------------------------

    private fun load(): Map<String, Entry> =
        MmkvManager.decodeSettingsString(PREF)?.takeIf { it.isNotBlank() }?.let { s ->
            runCatching {
                JsonParser.parseString(s).asJsonObject.entrySet().associate { (k, v) ->
                    k to JsonUtil.fromJson(v.toString(), Entry::class.java)!!
                }
            }.getOrNull()
        }.orEmpty()

    private fun save(guid: String, name: String, e: Entry) {
        val now = System.currentTimeMillis()
        val active = load().filterValues { now - it.at in 0 until KEEP_MS }
        val entries = updatedCache(active, AmeliaManager.getLocations(), guid, name, e)
        MmkvManager.encodeSettings(PREF, JsonUtil.toJson(entries))
    }

    // A name supplied by a subscription must never impersonate a GUID key in the legacy cache.
    internal fun updatedCache(
        cache: Map<String, Entry>,
        locations: List<AmeliaManager.Location>,
        guid: String,
        name: String,
        entry: Entry,
    ): Map<String, Entry> {
        val keyed = cache + ("guid:$guid" to entry)
        if (name.startsWith("guid:")) return keyed
        val unique = locations.singleOrNull { it.name == name }
        return if (unique?.guid == guid) keyed + (name to entry) else keyed - name
    }

    fun byGuid() = byGuid(load(), AmeliaManager.getLocations(), System.currentTimeMillis())

    internal fun byGuid(cache: Map<String, Entry>, locations: List<AmeliaManager.Location>, now: Long): Map<String, Double> {
        val names = locations.groupingBy { it.name }.eachCount()
        return locations.mapNotNull { location ->
            val value = cache["guid:${location.guid}"] ?: cache[location.name]?.takeIf {
                !location.name.startsWith("guid:") && names[location.name] == 1
            }
            value?.takeIf { now - it.at in 0 until KEEP_MS && it.mbps.isFinite() && it.mbps > 0 }
                ?.let { location.guid to it.mbps }
        }.toMap()
    }

    // Observe the route Android actually gives this app. No probe, SSID, IP or network history.
    internal fun link(context: Context): Link? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = AmeliaNetwork.physicalNetwork(context) ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        return Link(
            network.networkHandle,
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }

    internal fun links(context: Context) = callbackFlow {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var active: Network? = null

            override fun onAvailable(network: Network) {
                // Preserve interruptions even when A → B → A completes before the IO lookup runs.
                if (active != null && active != network) trySend(false)
                active = network
                trySend(true)
            }

            override fun onLost(network: Network) {
                if (active == network) {
                    active = null
                    trySend(false)
                }
                trySend(true)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(true) }
        }
        cm?.registerDefaultNetworkCallback(callback)
        trySend(true)
        awaitClose { cm?.unregisterNetworkCallback(callback) }
    }.map { refresh -> if (refresh) link(context) else null }.distinctUntilChanged().catch { e ->
        LogUtil.w(AppConfig.TAG, "Amelia speed network observation failed", e)
        emit(null)
    }.flowOn(Dispatchers.IO)

    // ---- measuring ------------------------------------------------------------------------

    private val noCallbacks = object : CoreCallbackHandler {
        override fun startup(): Long = 0
        override fun shutdown(): Long = 0
        override fun onEmitStatus(l: Long, s: String?): Long = 0
    }

    /** Runs on IO. Cancellation aborts the current HTTP call before releasing its test core. */
    suspend fun measure(context: Context, guid: String, mode: Mode, expected: Link): Double? {
        currentCoroutineContext().ensureActive()
        val name = MmkvManager.decodeServerConfig(guid)?.remarks ?: return null
        if (AmeliaReserve.isReserve(name)) return null
        val config = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
        if (!config.status) return null
        val result = withTestCore(context, config.content) { client ->
            sample(mode = mode) { url, bytesLeft, msLeft ->
                if (link(context) != expected) throw LinkChanged()
                val request = Request.Builder().url(url)
                    .header("User-Agent", AmeliaVersions.userAgent())
                    .header("Accept-Encoding", "identity")
                    .header("Range", "bytes=0-${bytesLeft - 1}")
                    .build()
                val call = client.newCall(request)
                call.timeout().timeout(msLeft, TimeUnit.MILLISECONDS)
                download(call, bytesLeft)
            }
        }
        currentCoroutineContext().ensureActive()
        if (link(context) != expected) throw LinkChanged()
        if (result == null || MmkvManager.decodeServerConfig(guid)?.remarks != name) return null
        // Quick estimates must never reappear as normal results in the 24-hour cache.
        if (mode == Mode.NORMAL) save(guid, name, Entry(result, System.currentTimeMillis()))
        return result
    }

    /** Test cores live only as long as a single download, independent of the selected VPN. */
    internal suspend fun <T> withTestCore(context: Context, config: String, block: suspend (OkHttpClient) -> T): T {
        currentCoroutineContext().ensureActive()
        val port = Utils.findRandomFreePort()
        // 1.7.0: a one-off login for this test's inbound
        val (user, pass) = AmeliaLocalProxy.oneOffLogin()
        CoreNativeManager.initCoreEnv(context)
        val controller = CoreNativeManager.newCoreController(noCallbacks)
        try {
            currentCoroutineContext().ensureActive()
            controller.startLoop(withInbound(config, port, user, pass), 0)
            currentCoroutineContext().ensureActive()
            val client = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(AppConfig.LOOPBACK, port)))
                .proxyAuthenticator { _, response ->
                    response.request.newBuilder().header("Proxy-Authorization", Credentials.basic(user, pass)).build()
                }
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            return try {
                block(client)
            } finally {
                client.connectionPool.evictAll()
            }
        } finally {
            try {
                controller.stopLoop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "Amelia speed core stop failed (${e.javaClass.simpleName})")
            }
        }
    }

    internal suspend fun sample(
        nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
        mode: Mode = Mode.NORMAL,
        fetch: suspend (String, Long, Long) -> Long,
    ): Double? {
        val start = nowMs()
        var remaining = mode.bytes
        for (url in URLS) {
            currentCoroutineContext().ensureActive()
            val before = nowMs()
            val timeout = TIMEOUT_MS - (before - start)
            if (timeout <= 0 || remaining < MIN_BYTES) break
            val source = if (url == URLS.first()) url.substringBefore("bytes=") + "bytes=$remaining" else url
            val bytes = fetch(source, remaining, timeout)
            require(bytes in 0..remaining)
            remaining -= bytes
            val elapsed = nowMs() - before
            if (elapsed > timeout) return null
            if (bytes >= MIN_BYTES && elapsed > 0) return mbps(bytes, elapsed)
        }
        return null
    }

    internal suspend fun download(call: Call, limit: Long): Long {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching {
                var bytes = 0L
                try {
                    if (continuation.isActive) call.execute().use { response ->
                        if (response.isSuccessful) response.body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (bytes < limit && continuation.isActive) {
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), limit - bytes).toInt())
                                if (n < 0) break
                                bytes += n
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (continuation.isActive) LogUtil.w(AppConfig.TAG, "Amelia speed download stopped (${e.javaClass.simpleName})")
                }
                bytes
            })
        }
    }
}
