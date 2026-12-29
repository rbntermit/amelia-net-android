package com.v2ray.ang.amelia

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException

/** Opening the app checks every location in the background when the last check is older. */
private const val BACKGROUND_CHECK_AFTER_MS = 5L * 60 * 1000
/** 1.5.1: how often the screen asks whether the update install is still running. */
private const val INSTALL_POLL_MS = 3_000L

/** Upper bound for a "ping all" round; the core gives up on each location after ~12 s. */
private const val PING_ALL_TIMEOUT_MS = 120_000L

/** Russia-only geo bases as the core uses them; counts are 0 when not downloaded yet. */
data class GeoInfo(val sites: Int, val networks: Int, val updatedAt: Long)

/** What the big button shows. */
enum class ConnPhase {
    OFF,
    /** VPN is starting on the chosen location. */
    STARTING,
    /** VPN is up, internet through it is being checked. */
    CHECKING,
    /** The location did not pass the check; moving to the next one. */
    SWITCHING,
    CONNECTED,
    /** VPN is up but the phone has no internet at all. */
    NO_INTERNET,
    /** Every location failed the check. */
    ALL_FAILED,
    /** The location chosen by hand does not answer; the daemon leaves it alone (1.4.0). */
    MANUAL_FAILED,
    /** 1.5.9: the operator lets only allowed sites through; the daemon waits (AmeliaWhitelist). */
    WHITELIST,
}

data class AmeliaUiState(
    val loaded: Boolean = false,
    /** 1.7.0: an amelia://key/… link brought another key: "Заменить ключ на новый?" is shown. */
    val pendingKeyReplace: Boolean = false,
    val hasKey: Boolean = false,
    val busy: Boolean = false,
    val isRunning: Boolean = false,
    val phase: ConnPhase = ConnPhase.OFF,
    /** Delay through the tunnel from the last successful check. */
    val pingMs: Long? = null,
    /** "Ping all" results per location guid: ms, or -1 = no answer. */
    val pings: Map<String, Long> = emptyMap(),
    /** "Ping all" is running. */
    val pinging: Boolean = false,
    /** Traffic since the VPN was turned on, from the daemon; null while off. */
    val traffic: AmeliaDaemon.Traffic? = null,
    /** Epoch millis of the last successful subscription update, 0 = never. */
    val subUpdatedAt: Long = 0L,
    // ---- settings screen ----
    val updateChecking: Boolean = false,
    /** Epoch millis of the last successful update check, 0 = never. */
    val lastUpdateCheck: Long = 0L,
    val geoInfo: GeoInfo? = null,
    val routeChecking: Boolean = false,
    val routeCheck: AmeliaRouteCheck.Result? = null,
    val sitePageError: AmeliaSite.Page? = null,
    /** For a direct route: how fast the site answered without the VPN, -1 = did not answer. */
    val routeDirectMs: Long? = null,
    val locations: List<AmeliaManager.Location> = emptyList(),
    val selectedGuid: String? = null,
    val info: AmeliaSubInfo? = null,
    /** One-shot message for the snackbar; cleared by [AmeliaViewModel.messageShown]. */
    @StringRes val message: Int? = null,
    /** Free-form text for the snackbar (service start errors). */
    val messageText: String? = null,
    /** A newer app version offered by the server. */
    val update: AmeliaUpdater.AppVersion? = null,
    /** Download progress 0..100, -1 = unknown size, null = not downloading. */
    val updateProgress: Int? = null,
    /** Verified APK ready to install. */
    val updateApkPath: String? = null,
    /** What this phone will download for the update (arm64 APK when it can), bytes. */
    val updateSize: Long? = null,
    // ---- 1.1.0 ----
    /** "О программе" facts, loaded when the screen opens. */
    val about: AmeliaAbout.Info? = null,
    /** "Не работает — сообщить" flow; null when closed. */
    val report: ReportUi? = null,
    /** The last start failed (shown until the next connect). */
    val startFailed: Boolean = false,
    /** Installed apps for the picker; null until loaded. */
    val apps: List<AppRow>? = null,
    val probeEnabled: Boolean = true,
    /** Fingerprint of the announcement the person closed. */
    val announceDismissed: String? = null,
    /** How many apps go around the VPN ("Приложения мимо VPN"). */
    val bypassCount: Int = 0,
    /** Connected to a reserve location (only Telegram) because no regular one works. */
    val reserveFallback: Boolean = false,
    // ---- 1.4.0 ----
    val autoMode: AmeliaPolicy.Mode = AmeliaPolicy.DEFAULT_MODE,
    /** "Журнал"; null until the screen loads it. */
    val journal: List<AmeliaJournal.Entry>? = null,
    /** APK waiting for "allow installing apps" (the explanation is on screen). */
    val installPermissionFor: String? = null,
    /** The phone refused to install the update: how to let it through. */
    val installBlocked: Boolean = false,
    /** 1.5.1: an install session is running; the update button shows "Устанавливается…". */
    val installing: Boolean = false,
    /** 1.5.3: Android waits for the person to confirm; "Установить" opens the confirmation again. */
    val awaitingConfirm: Boolean = false,
    /** 1.5.5: when the person last tapped "Отмена" in the system install window (0: never). */
    val installCancelledAt: Long = 0L,
    /** 1.7.1: "Google Play Защита не дала установить обновление" is on screen. */
    val playProtect: Boolean = false,
    /** 1.7.1: when that window was last offered for the version on offer (0: never); the update window waits a day. */
    val playOfferedAt: Long = 0L,
    // ---- 1.5.4 ----
    /** "Включать VPN при запуске телефона". */
    val bootEnabled: Boolean = false,
    /** Android already lets the app make a VPN (VpnService.prepare == null). */
    val vpnPermission: Boolean = true,
    // ---- 1.3.0 ----
    val crashEnabled: Boolean = true,
    /** The app is not under battery optimisation (may run in the background). */
    val batteryOk: Boolean = true,
    /** Once after the first connection while battery optimisation is on. */
    val showBatteryCard: Boolean = false,
    /** Speed per location guid from the last 24 h, Mbit/s. */
    val speeds: Map<String, Double> = emptyMap(),
    /** Guid of the location whose speed is being measured. */
    val speedTesting: String? = null,
    val speedRound: AmeliaSpeed.Round? = null,
    val speedLink: AmeliaSpeed.Link? = null,
    // Invalidates old confirmations even after A → B → A or a very fast completed round.
    val speedRevision: Long = 0L,
    val speedPings: Map<String, AmeliaSpeed.Ping> = emptyMap(),
    val singleSpeed: Pair<String, Double?>? = null,
    // ---- 1.2.0 ----
    /** When the newest shown result was measured, epoch millis; 0 = never. */
    val checkedAt: Long = 0L,
    /** How long the last check of all locations took, ms; 0 = unknown. */
    val lastCheckMs: Long = 0L,
    /**
     * 1.6.1: mark per location guid from the hints of the current network ("✓ работает у вашего
     * оператора" / "⚠ у вашего оператора режут"); our own fresh check outweighs the hint.
     */
    val operatorMarks: Map<String, AmeliaHints.Mark> = emptyMap(),
    /** 1.6.1: the grey line above the list; null without usable hints. */
    val operatorNote: OperatorNote? = null,
    // ---- 1.7.3 ----
    /** SWITCHING: the location that did not answer just before the selected one is tried. */
    val switchFrom: String? = null,
    /** CHECKING: when the location does not answer, the app moves to the next one by itself. */
    val autoSwitch: Boolean = false,
    // ---- 1.8.0 ----
    /** "Поддержка" screen; null when closed. */
    val support: SupportUi? = null,
    /** The dot on "💬 Поддержка": support answered and the screen has not shown it yet. */
    val supportUnread: Boolean = false,
    // ---- 1.8.2 ----
    /** Name of the location the person chose by hand (AmeliaManual); null after an automatic choice. */
    val manualName: String? = null,
    // ---- 1.9.0 ----
    /** "Что видно снаружи" in the "🩺 Не работает?" window; null until asked. */
    val outside: OutsideUi? = null,
    /** "Российские приложения — мимо VPN" and what it put on the list. */
    val ruAppsOn: Boolean = false,
    val ruAdded: Set<String> = emptySet(),
    // ---- 1.9.2 ----
    /** The downloaded update vanished twice in a row: the window with the manual download page. */
    val apkGone: Boolean = false,
    // ---- 1.10.0 ----
    /** "Проверка сервисов" in the "🩺 Не работает?" window; null until asked. */
    val services: ServicesUi? = null,
    /** "Сайт не открывается": the address typed (1.10.1: "Отправить в поддержку" takes it too), sending, the answer. */
    val siteInput: String = "",
    val siteSending: Boolean = false,
    val siteOutcome: AmeliaSiteCheck.Outcome? = null,
    /** "Как у меня": the last check of every location and how many of them work. */
    val checkSummary: AmeliaChecks.Summary? = null,
    /** "Российские сайты — напрямую" (on by default) and whether the geo bases are there for it. */
    val ruDirect: Boolean = true,
    val ruDirectAvailable: Boolean = false,
    val siteRules: List<AmeliaRouting.SiteRule> = emptyList(),
    val siteRulesBusy: Boolean = false,
    val siteRulesReady: Boolean = false,
    @param:StringRes val siteRulesError: Int? = null,
) {
    val selectedName: String?
        get() = locations.firstOrNull { it.guid == selectedGuid }?.name

    /** 1.8.2: "Вы на резервной локации — работает только Telegram" and "Вернуться на обычную". */
    val onManualReserve: Boolean
        get() = AmeliaReserve.showBackBanner(selectedName, manualName, AmeliaPolicy.subscriptionActive(info, System.currentTimeMillis()))

    /**
     * 1.7.3: the line under the main button while the internet is checked after connecting and
     * while switching, as a string resource and its arguments; null: the plain phase text.
     * "Проверяем интернет через «Казахстан 2»… Если не ответит, приложение само переключится на
     * следующий", then "«Казахстан 2» не ответил — пробуем «Казахстан 1»". Not a pop-up: the main
     * button still cancels.
     */
    val progressText: Pair<Int, List<String>>?
        get() {
            val name = selectedName ?: return null
            return when (phase) {
                ConnPhase.CHECKING -> (if (autoSwitch) R.string.amelia_phase_checking_on_auto else R.string.amelia_phase_checking_on) to listOf(name)
                ConnPhase.SWITCHING -> switchFrom?.takeIf { it.isNotEmpty() && it != name }?.let { R.string.amelia_phase_switching_from to listOf(it, name) }
                else -> null
            }
        }

    /** Installed version is below the server's minVersionCode: no connecting until updated. */
    val updateRequired: Boolean
        get() = AmeliaUpdater.isRequired(update)

    /**
     * Working only on a reserve location (only Telegram): the daemon fell back to it, or the
     * subscription has ended and that is where the VPN is.
     */
    val onReserveFallback: Boolean
        get() = phase == ConnPhase.CONNECTED && AmeliaReserve.isReserve(selectedName) &&
            (reserveFallback || (info != null && AmeliaFormat.isExpired(info, System.currentTimeMillis())))

    /** Our announcement to show above the locations, unless the person closed this text. */
    val announce: String?
        get() = AmeliaAnnounce.visible(info?.announce, announceDismissed)

    /**
     * "Не работает — сообщить" on the main screen: the connection failed, or it is up but no
     * data has come through it for [NO_TRAFFIC_MS]. The menu always has it.
     */
    val showReportButton: Boolean
        get() = startFailed || phase == ConnPhase.NO_INTERNET || phase == ConnPhase.ALL_FAILED || phase == ConnPhase.MANUAL_FAILED ||
            (isRunning && traffic != null && traffic.down == 0L &&
                System.currentTimeMillis() - traffic.startedAt > NO_TRAFFIC_MS)
}

/** Connected this long without a single byte down counts as "no traffic". */
const val NO_TRAFFIC_MS = 20_000L

enum class ReportPhase {
    /** Every location is being checked. */
    TESTING,
    /** Results shown, waiting for "Отправить в поддержку". */
    RESULT,
    SENDING,
    SENT,
    /** No server took the report: copy it and open the bot. */
    FAILED,
}

data class ReportUi(
    val phase: ReportPhase = ReportPhase.TESTING,
    val total: Int = 0,
    val checks: Map<String, AmeliaReport.Check> = emptyMap(),
    val servers: List<AmeliaReport.Server> = emptyList(),
    val reportId: String? = null,
    /** Report as text for the bot, when sending failed. */
    val fallbackText: String? = null,
    /** How long the check of all locations took, ms (sent as check_ms). */
    val checkMs: Long? = null,
) {
    val working: List<String> get() = AmeliaReport.split(servers).first
    val failing: List<String> get() = AmeliaReport.split(servers).second
}

/** 1.8.0 "Поддержка": the thread, the text being written and how sending went. */
data class SupportUi(
    val items: List<AmeliaSupport.Item> = emptyList(),
    /** Not fetched since the screen opened (the kept thread is shown meanwhile). */
    val loading: Boolean = true,
    /** The last fetch got no answer: the kept thread may be old. */
    val stale: Boolean = false,
    val draft: String = "",
    val sending: Boolean = false,
    @StringRes val error: Int? = null,
)

/**
 * 1.9.0 "Что видно снаружи": [verdict] from /app/whoami (null while asking); [local]: what the VPN does
 * with IPv6 and DNS by its own settings, only while it is on.
 */
data class OutsideUi(
    val loading: Boolean = true,
    val verdict: AmeliaWhoami.Verdict? = null,
    val local: AmeliaWhoami.Local? = null,
)

/** 1.10.0 "Проверка сервисов": [vpnOff] — nothing checked, the VPN is off; [results] once all answered. */
data class ServicesUi(
    val running: Boolean = false,
    val vpnOff: Boolean = false,
    val results: List<AmeliaServices.Result> = emptyList(),
)

/** One installed app in the "мимо VPN" picker. */
data class AppRow(val pkg: String, val label: String, val bypass: Boolean)

/**
 * 1.6.1: "Пометки — по проверкам других абонентов <[operator]>, <[net]>" above the list of locations.
 * [operator]: AmeliaHints.operatorName, null = "вашего оператора"; [net]: AmeliaNetwork.NET_*.
 */
data class OperatorNote(val operator: String?, val net: String)

class AmeliaViewModel(app: Application) : AndroidViewModel(app) {

    private val serviceEvents = AmeliaServiceEvents(app)

    private val _state = MutableStateFlow(AmeliaUiState())
    val state: StateFlow<AmeliaUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    // Declared before init: init launches the first update check.
    private var updateJob: Job? = null

    init {
        viewModelScope.launch {
            AmeliaSpeed.links(getApplication()).collect(::speedLinkChanged)
        }
        viewModelScope.launch {
            serviceEvents.events.collect(::onServiceEvent)
        }
        // 1.7.1: a failed install (e.g. Play Protect) shows its window right away
        viewModelScope.launch {
            AmeliaInstaller.failures.collect { if (it > 0) refreshInstallBlocked() }
        }
        viewModelScope.launch {
            reload()
            if (_state.value.hasKey) refresh(silent = true)
            refreshInBackground()
        }
        // crash reports saved by an earlier run (any process), around the tunnel
        viewModelScope.launch(Dispatchers.IO) { AmeliaCrash.sendPending(getApplication()) }
        updateGeoIfDue()
        viewModelScope.launch {
            // A forced update found earlier must hold even when the server is unreachable now;
            // any other remembered version waits for the fresh answer (1.3.1)
            val cached = withContext(Dispatchers.IO) { AmeliaUpdater.cached()?.takeIf { AmeliaUpdater.isRequired(it) } }
            if (cached != null) _state.update { it.copy(update = cached) }
            // 1.3.1: every cold start asks the server right away, in the background
            checkUpdate(manual = false)
        }
    }

    fun checkUpdate(manual: Boolean) {
        if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch {
            _state.update { it.copy(updateChecking = true) }
            val before = AmeliaUpdater.lastCheck()
            val v = withContext(Dispatchers.IO) { AmeliaUpdater.check() }
            val answered = AmeliaUpdater.lastCheck() != before
            // check() refreshed the cache: null now means "up to date" or "no answer"
            // 1.3.1: only what this check says. No answer: only a required update stays (check() keeps it).
            val current = v ?: if (answered) null else withContext(Dispatchers.IO) { AmeliaUpdater.cached() }
            val app = getApplication<Application>()
            _state.update {
                val same = it.update?.versionCode == current?.versionCode
                it.copy(
                    update = current,
                    updateChecking = false,
                    lastUpdateCheck = AmeliaUpdater.lastCheck(),
                    // a file or progress of another version must not stay on screen
                    updateApkPath = if (same) it.updateApkPath else null,
                    updateSize = if (same) it.updateSize else null,
                )
            }
            withContext(Dispatchers.IO) {
                // the app shows the current state itself: no stale "вышла версия …" in the shade
                AmeliaUpdateWorker.cancelNotification(app)
                if (current == null && answered) AmeliaUpdater.deleteDownloads(app)
                current?.let { AmeliaUpdater.pruneDownloads(app, it) }
            }
            // 1.7.1: "Проверить обновления" always shows the Play Protect window again
            refreshInstallBlocked(manual)
            current?.let { onUpdateFound(it) }
            // "О программе" open: its "Обновления проверены …" line follows the new answer
            if (_state.value.about != null) loadAbout()
            if (manual && current == null) {
                showMessage(if (answered) R.string.amelia_update_none else R.string.amelia_update_check_failed)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // "О программе"
    // ---------------------------------------------------------------------------------------

    fun loadAbout() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) { AmeliaAbout.load(getApplication()) }
            _state.update { it.copy(about = info) }
        }
    }

    fun supportText(): String? = _state.value.about?.let { AmeliaAbout.supportText(getApplication(), it) }

    // ---------------------------------------------------------------------------------------
    // "Не работает — сообщить"
    // ---------------------------------------------------------------------------------------

    private var reportRequestId: String? = null
    private var reportStartedAt = 0L
    private var reportJob: Job? = null

    /** Checks every location with a real request through it, at most [AmeliaReport.TEST_TIMEOUT_MS]. */
    fun startReport() {
        if (speedJob?.isCompleted == false) return showMessage(R.string.amelia_speed_busy)
        val locations = _state.value.locations
        if (_state.value.pinging) {
            serviceEvents.cancelPingAll()
            finishPing()
        }
        val id = java.util.UUID.randomUUID().toString()
        reportRequestId = id
        reportStartedAt = System.currentTimeMillis()
        _state.update { it.copy(report = ReportUi(ReportPhase.TESTING, total = locations.size)) }
        if (locations.isEmpty()) {
            finishReportTest(id)
            return
        }
        serviceEvents.requestPingAll(id, AmeliaConfig.SUBSCRIPTION_ID)
        reportJob?.cancel()
        reportJob = viewModelScope.launch {
            delay(AmeliaReport.TEST_TIMEOUT_MS)
            if (reportRequestId == id) {
                serviceEvents.cancelPingAll()
                finishReportTest(id)
            }
        }
    }

    private fun onReportPing(e: AmeliaServiceEvents.Event.Ping) {
        val check = AmeliaReport.Check(e.guid, e.delayMs, e.stage ?: AmeliaPingStage.classify(e.delayMs, null, e.error), e.error)
        _state.update { s ->
            val r = s.report ?: return@update s
            s.copy(report = r.copy(checks = r.checks + (e.guid to check)), pings = s.pings + (e.guid to e.delayMs))
        }
        val r = _state.value.report ?: return
        if (r.checks.size >= r.total) finishReportTest(e.requestId)
    }

    private fun finishReportTest(id: String) {
        if (reportRequestId != id) return
        reportRequestId = null
        reportJob?.cancel()
        viewModelScope.launch {
            val servers = withContext(Dispatchers.IO) {
                AmeliaReport.servers(AmeliaReport.locations(), _state.value.report?.checks.orEmpty())
            }
            val checkMs = System.currentTimeMillis() - reportStartedAt
            withContext(Dispatchers.IO) { AmeliaChecks.putFull(checkMs) }
            _state.update { s -> s.copy(report = s.report?.copy(phase = ReportPhase.RESULT, servers = servers, checkMs = checkMs)) }
            reloadChecks()
            // With the VPN on, let the daemon move to a location that works
            val s = _state.value
            if (s.isRunning && s.phase != ConnPhase.CONNECTED && servers.any { it.ok }) recheck()
        }
    }

    fun sendReport(comment: String) {
        val r = _state.value.report ?: return
        if (r.phase != ReportPhase.RESULT && r.phase != ReportPhase.FAILED) return
        // 1.10.1: a site in "Адрес сайта" goes with the report: its line in the report and /app/sitecheck
        // (once: not again when "Проверить этот сайт" already sent it in this window)
        val site = AmeliaSiteCheck.withReport(_state.value.siteInput, siteSentDomain)
        val text = AmeliaSiteCheck.reportComment(comment, site.domain)
        _state.update {
            it.copy(
                report = r.copy(phase = ReportPhase.SENDING),
                siteOutcome = if (site.notASite) AmeliaSiteCheck.Outcome.NOT_A_SITE else it.siteOutcome,
            )
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val key = AmeliaManager.getKey().orEmpty()
            val active = _state.value.selectedName
            val vpn = _state.value.isRunning
            val siteCheck = site.domain?.takeIf { site.sendSiteCheck && !_state.value.siteSending }?.let { domain ->
                _state.update { it.copy(siteSending = true, siteOutcome = null) }
                async(Dispatchers.IO) { domain to AmeliaSiteCheck.send(app, domain, vpn = vpn, location = active) }
            }
            val id = withContext(Dispatchers.IO) {
                AmeliaReport.send(app, key, r.servers, active, text, r.checkMs, vpn)
                    // 1.8.0: the report is in the "Поддержка" thread; its answer is awaited there
                    ?.also { if (key.isNotEmpty()) AmeliaSupport.reportSent(app, key) }
            }
            siteCheck?.await()?.let { (domain, outcome) -> siteAnswered(domain, outcome) }
            if (id != null) {
                _state.update { it.copy(report = it.report?.copy(phase = ReportPhase.SENT, reportId = id)) }
            } else {
                val text = withContext(Dispatchers.IO) {
                    AmeliaReport.plainText(
                        AmeliaReport.body(app, key, r.servers, active, text, AmeliaNetwork.info(app), AmeliaNetwork.PATH_DIRECT, r.checkMs, vpn),
                    )
                }
                _state.update { it.copy(report = it.report?.copy(phase = ReportPhase.FAILED, fallbackText = text)) }
            }
        }
    }

    fun closeReport() {
        if (reportRequestId != null) {
            reportRequestId = null
            reportJob?.cancel()
            serviceEvents.cancelPingAll()
        }
        outsideJob?.cancel()
        servicesJob?.cancel()
        siteSentDomain = null
        _state.update { it.copy(report = null, outside = null, services = null, siteInput = "", siteOutcome = null, siteSending = false) }
    }

    // ---------------------------------------------------------------------------------------
    // 1.10.0: "Проверка сервисов", "Сайт не открывается"
    // ---------------------------------------------------------------------------------------

    private var servicesJob: Job? = null

    /** Each service through the tunnel at once, 8 s each. With the VPN off: only that line and "Включить VPN". */
    fun checkServices() {
        if (servicesJob?.isActive == true) return
        if (!_state.value.isRunning) {
            _state.update { it.copy(services = ServicesUi(vpnOff = true)) }
            return
        }
        _state.update { it.copy(services = ServicesUi(running = true)) }
        servicesJob = viewModelScope.launch {
            val results = AmeliaServices.checkAll()
            _state.update { it.copy(services = ServicesUi(results = results)) }
        }
    }

    /** 1.10.1: the site /app/sitecheck took in this window (by "Проверить этот сайт" or with the report). */
    private var siteSentDomain: String? = null

    /** "Проверить этот сайт": the site the person typed, with the location on screen; no key and no address go with it. */
    fun sendSite(input: String) {
        if (_state.value.siteSending) return
        val s = _state.value
        _state.update { it.copy(siteSending = true, siteOutcome = null) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                AmeliaSiteCheck.send(getApplication(), input, vpn = s.isRunning, location = s.selectedName)
            }
            siteAnswered(AmeliaSiteCheck.cleanDomain(input), outcome)
        }
    }

    /** The answer under the field; a site the server took is not sent again with the report. */
    private fun siteAnswered(domain: String?, outcome: AmeliaSiteCheck.Outcome) {
        if (outcome == AmeliaSiteCheck.Outcome.SENT) siteSentDomain = domain
        _state.update { it.copy(siteSending = false, siteOutcome = outcome) }
    }

    /** The address field changed: the old answer goes. */
    fun siteEdited(text: String) {
        _state.update { it.copy(siteInput = text.take(300), siteOutcome = if (text == it.siteInput) it.siteOutcome else null) }
    }

    // ---------------------------------------------------------------------------------------
    // 1.9.0: "Что видно снаружи", Russian apps around the VPN
    // ---------------------------------------------------------------------------------------

    private var outsideJob: Job? = null

    /**
     * "Что видно снаружи": with the VPN on, /app/whoami through the tunnel at the foreign main domain;
     * off, the same request directly. Nothing is stored, no key or id goes with it.
     */
    fun checkOutside() {
        if (outsideJob?.isActive == true) return
        val vpnOn = _state.value.isRunning
        _state.update { it.copy(outside = OutsideUi()) }
        outsideJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val (answer, local) = withContext(Dispatchers.IO) {
                val a = if (vpnOn) AmeliaWhoami.throughTunnel() else AmeliaWhoami.direct(app)
                a to (if (vpnOn) AmeliaWhoami.localNow() else null)
            }
            _state.update { it.copy(outside = OutsideUi(loading = false, verdict = AmeliaWhoami.verdict(answer, vpnOn), local = local)) }
        }
    }

    /** "Российские приложения — мимо VPN": the list from the server (or the built-in one), installed apps only. */
    fun setRuApps(on: Boolean) {
        _state.update { it.copy(ruAppsOn = on) }
        viewModelScope.launch {
            val (rows, added) = withContext(appsWriter) {
                AmeliaApps.setRuEnabled(getApplication(), on)
                installedApps() to AmeliaApps.ruAdded()
            }
            _state.update { s ->
                s.copy(apps = if (s.apps == null) null else rows, ruAdded = added, bypassCount = rows.count { it.bypass })
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // "Поддержка" (1.8.0)
    // ---------------------------------------------------------------------------------------

    private var supportJob: Job? = null

    /** Opens the screen with the kept thread; the screen then asks the server ([pollSupport]). */
    fun openSupport() {
        _state.update { it.copy(support = it.support ?: SupportUi()) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val kept = withContext(Dispatchers.IO) { AmeliaManager.getKey()?.let { AmeliaSupport.markSeen(app, it) } }
            if (kept == null) {
                // no key (e.g. a notification after logout): nothing to show
                _state.update { it.copy(support = null) }
                return@launch
            }
            _state.update { s -> s.copy(support = s.support?.copy(items = kept.items), supportUnread = false) }
        }
    }

    fun closeSupport() {
        supportJob?.cancel()
        _state.update { it.copy(support = null) }
    }

    /** The open screen asks every 30 s (AmeliaSupport.SCREEN_POLL_MS); one request at a time. */
    fun pollSupport() {
        if (_state.value.support == null || supportJob?.isActive == true) return
        supportJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val (fresh, kept) = withContext(Dispatchers.IO) {
                val key = AmeliaManager.getKey() ?: return@withContext null to null
                val fresh = AmeliaSupport.refresh(app, key)
                fresh to AmeliaSupport.markSeen(app, key)
            }
            _state.update { s ->
                s.copy(
                    support = s.support?.let { it.copy(items = kept?.items ?: it.items, loading = false, stale = fresh == null) },
                    supportUnread = false,
                )
            }
        }
    }

    /** Blocking: the kept thread of the current key has an answer the screen has not shown. */
    private fun supportUnread(): Boolean = AmeliaManager.getKey()?.let { AmeliaSupport.unread(AmeliaSupport.current(it)) } ?: false

    fun setSupportDraft(text: String) {
        _state.update { s -> s.copy(support = s.support?.copy(draft = text.take(AmeliaSupport.MAX_TEXT), error = null)) }
    }

    /** "Отправить": the text with "about" (no key in it, no personal data) to /app/support. */
    fun sendSupport() {
        val sup = _state.value.support ?: return
        val text = AmeliaSupport.cut(sup.draft)
        if (text.isEmpty() || sup.sending) return
        _state.update { s -> s.copy(support = s.support?.copy(sending = true, error = null)) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val location = _state.value.selectedName
            val vpn = _state.value.isRunning
            val (result, kept) = withContext(Dispatchers.IO) {
                val key = AmeliaManager.getKey() ?: return@withContext AmeliaSupport.SendResult.BadKey to null
                AmeliaSupport.send(app, key, text, AmeliaSupport.aboutFor(app, location, vpn)) to AmeliaSupport.current(key)
            }
            _state.update { s ->
                val cur = s.support ?: return@update s
                s.copy(
                    support = when (result) {
                        is AmeliaSupport.SendResult.Sent -> cur.copy(sending = false, draft = "", items = kept?.items ?: cur.items)
                        AmeliaSupport.SendResult.Empty -> cur.copy(sending = false, error = R.string.amelia_support_err_empty)
                        AmeliaSupport.SendResult.BadKey -> cur.copy(sending = false, error = R.string.amelia_support_err_key)
                        AmeliaSupport.SendResult.TooOften -> cur.copy(sending = false, error = R.string.amelia_support_err_often)
                        AmeliaSupport.SendResult.Failed -> cur.copy(sending = false, error = R.string.amelia_support_err_failed)
                    },
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // "Приложения мимо VPN" (1.5.0)
    // ---------------------------------------------------------------------------------------

    /** The list when the screen opened: the tunnel is rebuilt on close only if it changed. */
    private var appsAtOpen: Set<String>? = null

    /** Writes of the list one after another, in the order the person tapped. */
    private val appsWriter = Dispatchers.IO.limitedParallelism(1)

    fun loadApps() {
        _state.update { it.copy(apps = null) }
        viewModelScope.launch {
            val (before, rows) = withContext(appsWriter) {
                // removed apps leave the list before it is shown
                AmeliaApps.apply(getApplication())
                AmeliaApps.bypassed() to installedApps()
            }
            val (ruOn, ruAdded) = withContext(appsWriter) { AmeliaApps.ruEnabled() to AmeliaApps.ruAdded() }
            // 1.10.0: the switch only where the geo bases are there to send Russian sites anywhere
            val (ruDirect, geo) = withContext(appsWriter) { AmeliaRouting.ruDirect() to AmeliaRouting.geoFilesReady(getApplication()) }
            appsAtOpen = before
            ruDirectAtOpen = ruDirect
            _state.update {
                it.copy(
                    apps = rows, bypassCount = before.size, ruAppsOn = ruOn, ruAdded = ruAdded,
                    ruDirect = ruDirect, ruDirectAvailable = geo,
                )
            }
        }
    }

    fun setAppBypass(pkg: String, bypass: Boolean) {
        _state.update { s -> s.copy(apps = s.apps?.map { if (it.pkg == pkg) it.copy(bypass = bypass) else it }) }
        saveApps()
    }

    /** "Банки", "Госуслуги", "Маркетплейсы": installed apps of the set on (or off when all are on). */
    fun applyPreset(preset: AmeliaApps.Preset) {
        val apps = _state.value.apps ?: return
        val installed = apps.mapTo(HashSet()) { it.pkg }
        val selected = apps.filter { it.bypass }.mapTo(HashSet()) { it.pkg }
        val next = AmeliaApps.applyPreset(selected, preset, installed)
        _state.update { s -> s.copy(apps = s.apps?.map { it.copy(bypass = it.pkg in next) }) }
        saveApps()
    }

    private fun selectedApps(): Set<String>? = _state.value.apps?.filter { it.bypass }?.mapTo(LinkedHashSet()) { it.pkg }

    private fun saveApps() {
        val list = selectedApps() ?: return
        _state.update { it.copy(bypassCount = list.size) }
        viewModelScope.launch {
            // 1.9.0: an app the Russian-apps switch added and the person took off is not put back by it
            val added = withContext(appsWriter) { AmeliaApps.save(list); AmeliaApps.ruAdded() }
            _state.update { it.copy(ruAdded = added) }
        }
    }

    /** 1.10.0: "Российские сайты — напрямую" when the screen opened. */
    private var ruDirectAtOpen: Boolean? = null

    /** "Российские сайты — напрямую": the rules are rewritten now, the tunnel rebuilt when the screen closes. */
    fun setRuDirect(on: Boolean) {
        _state.update { it.copy(ruDirect = on) }
        viewModelScope.launch(appsWriter) { AmeliaRouting.setRuDirect(getApplication(), on) }
    }

    /**
     * The screen was closed: a changed list (1.10.0: or "Российские сайты — напрямую") reaches a running VPN
     * with one quiet tunnel rebuild.
     */
    fun appsClosed() {
        val before = appsAtOpen ?: return
        appsAtOpen = null
        val ruChanged = ruDirectAtOpen?.let { it != _state.value.ruDirect } == true
        ruDirectAtOpen = null
        val after = selectedApps() ?: return
        if (AmeliaApps.shouldRecreateTunnel(before, after, _state.value.isRunning) || (ruChanged && _state.value.isRunning)) {
            viewModelScope.launch {
                // the rules of the switch are written before the rebuild reads them
                withContext(appsWriter) {}
                restartIfRunning()
            }
        }
    }

    /**
     * Same location, new tunnel (also after a settings change that needs it): the service is
     * restarted on the location it is on; no dialog, the button shows "Подключение…" briefly.
     */
    private fun restartIfRunning() {
        if (!_state.value.isRunning) return
        expectRestart = true
        _state.update { it.copy(phase = ConnPhase.STARTING, pingMs = null) }
        LauncherManager.restartService(getApplication())
    }

    private fun installedApps(): List<AppRow> {
        val app = getApplication<Application>()
        val pm = app.packageManager
        val bypassed = AmeliaApps.bypassed()
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        return AmeliaPackages.launcherActivities(pm, intent)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != app.packageName }
            .distinctBy { it.first }
            .map { (pkg, label) -> AppRow(pkg, label, pkg in bypassed) }
            .sortedWith(compareByDescending<AppRow> { it.bypass }.thenBy { it.label.lowercase() })
    }

    fun setProbeEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { AmeliaProbe.setEnabled(enabled) }
        _state.update { it.copy(probeEnabled = enabled) }
    }

    fun dismissAnnounce() {
        val text = _state.value.announce ?: return
        viewModelScope.launch(Dispatchers.IO) { AmeliaAnnounce.dismiss(text) }
        _state.update { it.copy(announceDismissed = AmeliaAnnounce.fingerprint(text)) }
    }

    private var lastResumeRefresh = 0L

    /** Back from the bot after paying: if the end was near, see whether it moved. */
    fun onResume() {
        val s = _state.value
        refreshInstallBlocked()
        // 1.3.1: back on the screen after more than an hour: ask the server again
        if (System.currentTimeMillis() - AmeliaUpdater.lastAttempt() > AmeliaUpdater.RESUME_CHECK_MS) checkUpdate(manual = false)
        viewModelScope.launch {
            val app = getApplication<Application>()
            val (ok, vpn) = withContext(Dispatchers.IO) { AmeliaBattery.isAllowed(app) to AmeliaBoot.hasVpnPermission(app) }
            // 1.8.0: the background check may have brought an answer while the app was away
            val (unread, manual) = withContext(Dispatchers.IO) { supportUnread() to AmeliaManual.load().name }
            _state.update {
                it.copy(
                    batteryOk = ok, showBatteryCard = it.showBatteryCard && !ok, vpnPermission = vpn,
                    supportUnread = unread && it.support == null,
                    // 1.8.2: the daemon may have left a location chosen by hand meanwhile
                    manualName = manual,
                )
            }
        }
        val now = System.currentTimeMillis()
        if (!s.hasKey || s.busy || now - lastResumeRefresh < 60_000L) return
        if (!AmeliaExpiry.needsRefresh(s.info, now)) return
        lastResumeRefresh = now
        refresh(silent = true)
    }

    // ---------------------------------------------------------------------------------------
    // 1.2.0: last known results, hints, best location
    // ---------------------------------------------------------------------------------------

    private class ChecksSnapshot(
        val pings: Map<String, Long>,
        val speedPings: Map<String, AmeliaSpeed.Ping>,
        val checkedAt: Long,
        val lastCheckMs: Long,
        val operatorMarks: Map<String, AmeliaHints.Mark>,
        val operatorNote: OperatorNote?,
        val lastFullAt: Long,
        val summary: AmeliaChecks.Summary?,
    )

    /** Blocking: what AmeliaChecks and AmeliaHints know about the current locations. */
    private fun checksSnapshot(): ChecksSnapshot {
        val app = getApplication<Application>()
        val store = AmeliaChecks.load()
        val locations = AmeliaQueue.locations()
        val names = locations.map { it.name }.toSet()
        val now = System.currentTimeMillis()
        val info = AmeliaNetwork.info(app)
        val hints = AmeliaHints.current(AmeliaProbe.netKey(info), now)
        val net = AmeliaHints.netKey(app)
        // 1.6.1: our own check on this network in the last 10 minutes beats the hint, both ways
        val marks = locations.mapNotNull { l ->
            AmeliaHints.mark(l.hostPort, hints, store.entries[l.name], net, now)?.let { l.guid to it }
        }.toMap()
        // A legacy name-only ping is usable only with a unique, matching endpoint on this network.
        val counts = locations.groupingBy { it.name }.eachCount()
        val known = AmeliaChecks.fresh(store, now, net)
        val speedPings = locations.mapNotNull { location ->
            val ping = known[location.name] ?: return@mapNotNull null
            if (counts[location.name] != 1 || !ping.ok || "${ping.host}:${ping.port}" != location.hostPort) return@mapNotNull null
            location.guid to AmeliaSpeed.Ping(ping.ms, ping.ts)
        }.toMap()
        return ChecksSnapshot(
            speedPings = speedPings,
            pings = AmeliaManager.getPings(),
            checkedAt = store.entries.values.filter { it.name in names }.maxOfOrNull { it.ts } ?: 0L,
            lastCheckMs = store.lastFullMs,
            operatorMarks = marks,
            operatorNote = if (!AmeliaHints.usable(hints)) null else OperatorNote(AmeliaHints.operatorName(hints?.asName), hints?.net ?: info.net),
            lastFullAt = store.lastFullAt,
            summary = AmeliaChecks.summary(store, locations.map { it.name }),
        )
    }

    /** New results from the daemon (or a finished round): refresh the list. */
    private fun reloadChecks() {
        viewModelScope.launch {
            val c = withContext(Dispatchers.IO) { checksSnapshot() }
            _state.update {
                it.copy(
                    pings = if (it.pinging) it.pings else c.pings,
                    speedPings = recentSpeedPings(c.speedPings, it.speedPings),
                    checkedAt = c.checkedAt,
                    lastCheckMs = c.lastCheckMs,
                    operatorMarks = c.operatorMarks,
                    operatorNote = c.operatorNote,
                    checkSummary = c.summary,
                )
            }
        }
    }

    /** App opened: hints for this provider, and fresh results in the background if they are old. */
    private fun refreshInBackground() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AmeliaHints.refreshIfStale(getApplication()) }
            reloadChecks()
            val s = _state.value
            val stale = withContext(Dispatchers.IO) {
                System.currentTimeMillis() - AmeliaChecks.load().lastFullAt > BACKGROUND_CHECK_AFTER_MS
            }
            // with the VPN on the daemon keeps the results fresh itself
            if (s.hasKey && s.locations.isNotEmpty() && !s.isRunning && stale && !s.pinging) pingAll(silent = true)
        }
    }

    /**
     * "⚡ Подключить лучший": the first location of the failover queue; [connect] starts the VPN.
     * 1.8.2: [why] goes to "Журнал" as a switch ("«from» why → «to»") when the location changes.
     */
    fun connectBest(why: String? = null, connect: () -> Unit) {
        viewModelScope.launch {
            val guid = withContext(Dispatchers.IO) { AmeliaQueue.current(getApplication()).firstOrNull() } ?: return@launch
            if (guid != _state.value.selectedGuid) {
                val fromName = _state.value.selectedName.orEmpty()
                withContext(Dispatchers.IO) {
                    AmeliaManager.select(guid)
                    AmeliaReserveState.setAuto(false)
                    // picked by the app, not by the person
                    AmeliaManual.markAutomatic()
                    if (why != null) AmeliaJournal.add("$fromName $why → ${MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()}")
                }
                _state.update { it.copy(selectedGuid = guid, reserveFallback = false, manualName = null) }
                if (_state.value.isRunning) {
                    restartIfRunning()
                    return@launch
                }
            }
            if (!_state.value.isRunning) connect()
        }
    }

    /**
     * 1.8.2: "Вернуться на обычную" under "Вы на резервной локации": the manual choice is dropped and
     * the first working regular location of the queue is picked, the same as "⚡ Подключить лучший"
     * (with a valid subscription the queue has no reserve or Moscow). The VPN on: it moves there;
     * off: only the location changes, the VPN is not started.
     */
    fun backFromReserve() = connectBest(AmeliaReserve.BACK_REASON) {}

    // ---------------------------------------------------------------------------------------
    // 1.3.0: crash reports, background work, speed test
    // ---------------------------------------------------------------------------------------

    /** 1.5.4: "Включать VPN при запуске телефона". */
    fun setStartOnBoot(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { AmeliaBoot.setEnabled(enabled) }
        _state.update { it.copy(bootEnabled = enabled) }
    }

    fun setCrashEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { AmeliaCrash.setEnabled(enabled) }
        _state.update { it.copy(crashEnabled = enabled) }
    }

    /** The card was closed or its button pressed: not shown again (settings keep the entry). */
    fun batteryCardDone() {
        viewModelScope.launch(Dispatchers.IO) { MmkvManager.encodeSettings(AmeliaBattery.PREF_CARD_SHOWN, true) }
        _state.update { it.copy(showBatteryCard = false) }
    }

    private var speedJob: Job? = null
    private var speedNetworkChangedAt = 0L

    private fun recentSpeedPings(
        cached: Map<String, AmeliaSpeed.Ping>,
        live: Map<String, AmeliaSpeed.Ping>,
    ): Map<String, AmeliaSpeed.Ping> {
        val result = cached.filterValues { it.at >= speedNetworkChangedAt }.toMutableMap()
        for ((guid, ping) in live) {
            if (ping.at >= (result[guid]?.at ?: speedNetworkChangedAt)) result[guid] = ping
        }
        return result
    }

    private fun speedLinkChanged(link: AmeliaSpeed.Link?) {
        if (_state.value.speedLink == link) return
        if (_state.value.speedLink != null) speedNetworkChangedAt = System.currentTimeMillis()
        stopSpeed()
        _state.update {
            it.copy(
                speedLink = link,
                speedRevision = it.speedRevision + 1,
                speedRound = it.speedRound?.invalidate(),
                speedPings = if (it.speedLink == null && speedNetworkChangedAt == 0L) it.speedPings else emptyMap(),
                singleSpeed = null,
            )
        }
    }

    fun measureSpeed(guid: String) {
        val state = _state.value
        startSpeed(AmeliaSpeed.Plan(state.locations, state.speedLink, listOf(guid), revision = state.speedRevision), batch = false)
    }

    fun measureAll(confirmed: AmeliaSpeed.Plan) = startSpeed(confirmed, batch = true)

    fun stopSpeed() {
        speedJob?.cancel()
    }

    private fun startSpeed(plan: AmeliaSpeed.Plan, batch: Boolean) {
        val state = _state.value
        if (!AmeliaSpeed.idle(state, speedJob)) return
        if (!plan.validFor(state)) {
            showMessage(if (state.speedLink == null) R.string.amelia_speed_offline else R.string.amelia_speed_changed)
            return
        }
        val link = plan.link ?: return
        val app = getApplication<Application>()
        _state.update { it.copy(speedRevision = it.speedRevision + 1) }
        speedJob = viewModelScope.launch {
            try {
                AmeliaSpeed.runRound(
                    plan.selected,
                    mode = plan.mode,
                    resume = plan.previous?.takeIf { plan.continuing },
                    measure = { guid ->
                        withContext(Dispatchers.IO) {
                            if (AmeliaSpeed.link(app) != link) throw AmeliaSpeed.LinkChanged()
                            if (AmeliaManager.getLocations() != plan.locations) throw AmeliaSpeed.ListChanged()
                            val value = AmeliaSpeed.measure(app, guid, plan.mode, link)
                            if (AmeliaManager.getLocations() != plan.locations) throw AmeliaSpeed.ListChanged()
                            value
                        }
                    },
                    onFailure = { guid, e ->
                        withContext(Dispatchers.IO) {
                            LogUtil.w(AppConfig.TAG, "Amelia speed measurement failed ($guid, ${e.javaClass.simpleName})")
                        }
                    },
                ) { round ->
                    _state.update { old ->
                        old.copy(
                            speedTesting = round.current,
                            speedRound = if (batch) round else old.speedRound,
                            singleSpeed = if (!batch && round.finished) {
                                plan.selected.single() to round.results[plan.selected.single()]
                            } else null,
                            speeds = if (plan.mode == AmeliaSpeed.Mode.QUICK) old.speeds
                            else old.speeds - round.results.keys + round.measured,
                        )
                    }
                    if (!batch && round.finished && round.best == null) showMessage(R.string.amelia_speed_failed)
                }
            } catch (e: AmeliaSpeed.Changed) {
                _state.update { it.copy(speedRound = it.speedRound?.invalidate()) }
                if (e is AmeliaSpeed.ListChanged) reload()
                showMessage(R.string.amelia_speed_changed)
            } finally {
                _state.update { it.copy(speedTesting = null, speedRound = it.speedRound?.stop()) }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // 1.4.0: auto-switch mode, journal, install help
    // ---------------------------------------------------------------------------------------

    fun setAutoMode(mode: AmeliaPolicy.Mode) {
        viewModelScope.launch(Dispatchers.IO) { AmeliaPolicy.setMode(mode) }
        _state.update { it.copy(autoMode = mode) }
    }

    fun loadJournal() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { AmeliaJournal.list().reversed() }
            _state.update { it.copy(journal = list) }
        }
    }

    /** The journal as text for support (newest first). */
    fun journalText(): String = _state.value.journal.orEmpty().joinToString("\n") {
        "${AmeliaFormat.dateTime(it.ts)}  ${it.text}"
    }

    private var pendingInstallPath: String? = null

    fun askInstallPermission(path: String) {
        pendingInstallPath = path
        _state.update { it.copy(installPermissionFor = path) }
    }

    /** Back on screen: the APK to install now that installing is allowed ([allowed]), once. */
    fun pendingInstall(allowed: Boolean): String? {
        val p = pendingInstallPath ?: return null
        if (!allowed) return null
        pendingInstallPath = null
        _state.update { it.copy(installPermissionFor = null) }
        return p
    }

    fun installPermissionDismissed() {
        pendingInstallPath = null
        _state.update { it.copy(installPermissionFor = null) }
    }

    /** The downloaded file is not ours or not the promised version: say so, download again later. */
    fun apkRejected(text: String) {
        _state.update { it.copy(messageText = text, updateApkPath = null, updateProgress = null) }
    }

    /**
     * The phone refused the install of the version on offer (AmeliaInstaller). Never for a
     * version that is installed already, and not while an install is running.
     */
    private fun refreshInstallBlocked(manual: Boolean = false) {
        viewModelScope.launch {
            // 1.5.3: also drops sessions nobody leads and gives up a stuck install
            val (code, phase) = withContext(Dispatchers.IO) {
                AmeliaInstaller.blockedCode() to AmeliaInstaller.check(getApplication())
            }
            val cancelledAt = withContext(Dispatchers.IO) { AmeliaInstaller.cancelledAt() }
            val busy = phase == AmeliaInstaller.Phase.INSTALLING
            // 1.7.1: Play Protect window: at once after a block, on a manual check, else once a day
            val play = withContext(Dispatchers.IO) { AmeliaInstaller.playBlock() }
            val offered = _state.value.update?.versionCode
            val now = System.currentTimeMillis()
            val applies = AmeliaInstaller.playBlockApplies(play, BuildConfig.VERSION_CODE, offered)
            val offerNow = AmeliaInstaller.offerPlayProtect(play, BuildConfig.VERSION_CODE, offered, busy, now, manual)
            if (offerNow) withContext(Dispatchers.IO) { AmeliaInstaller.playOffered(now) }
            val playOfferedAt = when {
                !applies -> 0L
                offerNow -> now
                else -> play?.offeredAt ?: 0L
            }
            _state.update {
                it.copy(
                    installBlocked = AmeliaInstaller.showBlocked(code, BuildConfig.VERSION_CODE, it.update?.versionCode, busy),
                    installing = busy,
                    awaitingConfirm = phase == AmeliaInstaller.Phase.AWAITING_CONFIRM,
                    installCancelledAt = cancelledAt,
                    playProtect = !busy && applies && (it.playProtect || offerNow),
                    playOfferedAt = playOfferedAt,
                )
            }
            if (busy) watchInstall()
        }
    }

    /**
     * 1.5.1: one install at a time. False (and "Устанавливается…") while one is running: a
     * second tap, the notification and the dialog's button all land here.
     */
    fun beginInstall(): Boolean {
        if (_state.value.installing) {
            showMessage(R.string.amelia_update_installing)
            return false
        }
        _state.update { it.copy(installing = true) }
        return true
    }

    /** The install did not start (bad file, the system installer screen took over, or a confirmation opened). */
    fun installNotStarted() = _state.update { it.copy(installing = false) }

    /** A session runs: wait for its end (or the 3-minute limit), then show the real state. */
    fun installRunning(alreadyRunning: Boolean) {
        if (alreadyRunning) showMessage(R.string.amelia_update_installing)
        watchInstall()
    }

    /** 1.5.3: the system confirmation screen was opened (again); "Установить" stays available. */
    fun installAwaitsConfirm() = _state.update { it.copy(installing = false, awaitingConfirm = true) }

    private var installWatch: Job? = null

    private fun watchInstall() {
        if (installWatch?.isActive == true) return
        installWatch = viewModelScope.launch {
            delay(INSTALL_POLL_MS)
            // AmeliaInstaller.check gives up after AmeliaInstaller.STUCK_MS: never "Устанавливается…" for ever
            while (withContext(Dispatchers.IO) { AmeliaInstaller.check(getApplication()) } == AmeliaInstaller.Phase.INSTALLING) {
                delay(INSTALL_POLL_MS)
            }
            _state.update { it.copy(installing = false) }
            refreshInstallBlocked()
        }
    }

    /** 1.7.1: the Play Protect window closed ("Позже", the bot, or a new try); it waits a day now. */
    fun playProtectClosed() = _state.update { it.copy(playProtect = false) }

    fun installHelpDone() {
        viewModelScope.launch(Dispatchers.IO) { AmeliaInstaller.clearBlocked() }
        _state.update { it.copy(installBlocked = false) }
    }

    /** "Скачать вручную": the universal APK on the mirror that answered last, for the browser. */
    fun manualDownloadUrl(): String? {
        val v = _state.value.update ?: return null
        val url = v.url ?: return null
        return AmeliaHttp.rewriteOrigin(url, AmeliaHttp.lastBase() ?: AmeliaConfig.SUB_BASE_URLS.first())
    }

    // ---------------------------------------------------------------------------------------
    // Settings: what bypasses the VPN
    // ---------------------------------------------------------------------------------------

    private var routeJob: Job? = null

    /** Settings screen opened: geo base info and the last update check time. */
    fun loadSettingsInfo() {
        loadSiteRules()
        viewModelScope.launch {
            val (lastCheck, geoInfo) = withContext(Dispatchers.IO) {
                val dir = File(Utils.userAssetPath(getApplication()))
                val sites = runCatching {
                    AmeliaRouteCheck.parseGeoSite(File(dir, AppConfig.GEOSITE_DAT).readBytes(), "CATEGORY-RU")?.size
                }.getOrNull()
                val ips = runCatching {
                    AmeliaRouteCheck.parseGeoIp(File(dir, AppConfig.GEOIP_DAT).readBytes(), "RU")?.size
                }.getOrNull()
                AmeliaUpdater.lastCheck() to GeoInfo(sites ?: 0, ips ?: 0, AmeliaGeoUpdater.lastUpdated())
            }
            _state.update { it.copy(lastUpdateCheck = lastCheck, geoInfo = geoInfo) }
        }
    }

    /** Where does [input] go — directly or through the VPN — and, if directly, does it open. */
    fun checkRoute(input: String) {
        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            _state.update { it.copy(routeChecking = true, routeCheck = null, routeDirectMs = null) }
            val app = getApplication<Application>()
            val result = try {
                withContext(Dispatchers.IO) {
                    val rules = checkNotNull(MmkvManager.decodeRoutingRulesets()?.takeIf { it.isNotEmpty() })
                    val dir = File(Utils.userAssetPath(app))
                    val siteData by lazy { File(dir, AppConfig.GEOSITE_DAT).readBytes() }
                    val ipData by lazy { File(dir, AppConfig.GEOIP_DAT).readBytes() }
                    AmeliaRouteCheck.classify(
                        input, rules,
                        geoSite = { code -> AmeliaRouteCheck.parseGeoSite(siteData, code) },
                        geoIp = { code -> AmeliaRouteCheck.parseGeoIp(ipData, code) },
                        resolve = { host ->
                            try {
                                InetAddress.getAllByName(host).toList()
                            } catch (_: UnknownHostException) {
                                null
                            }
                        },
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                LogUtil.w(AppConfig.TAG, "Amelia: UI classify site route failed", e)
                AmeliaRouteCheck.Result(input.trim(), null, AmeliaRouteCheck.Reason.UNAVAILABLE)
            }
            _state.update { it.copy(routeCheck = result) }
            val directMs = if (result.route == AmeliaRouteCheck.Route.DIRECT) {
                // The app's own traffic bypasses the VPN, so this is exactly the direct path
                withContext(Dispatchers.IO) { AmeliaFailover.directReachMs(result.host) }
            } else null
            _state.update { it.copy(routeChecking = false, routeDirectMs = directMs) }
        }
    }

    private val siteRulesWriter = Dispatchers.IO.limitedParallelism(1)

    /** Loading and changing durable rules belongs to this ViewModel, never to the composable. */
    fun loadSiteRules() {
        if (_state.value.siteRulesBusy) return
        _state.update { it.copy(siteRulesBusy = true, siteRulesError = null) }
        viewModelScope.launch {
            try {
                val rules = withContext(siteRulesWriter) { AmeliaRouting.loadSiteRules() }
                _state.update { it.copy(siteRules = rules, siteRulesReady = true) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                LogUtil.w(AppConfig.TAG, "Amelia: UI load personal site rules failed", e)
                _state.update { it.copy(siteRulesReady = false, siteRulesError = R.string.amelia_sites_failed) }
            } finally {
                _state.update { it.copy(siteRulesBusy = false) }
            }
        }
    }

    /** Null removes the rule. Persist and rebuild routing before asking the daemon to restart. */
    fun setSiteRule(input: String, viaVpn: Boolean?) {
        if (_state.value.siteRulesBusy || !_state.value.siteRulesReady) return
        val domain = AmeliaRouting.siteDomain(input)
        if (domain == null) {
            _state.update { it.copy(siteRulesError = R.string.amelia_site_bad) }
            return
        }
        if (viaVpn != null && AmeliaRouting.editableSiteDomain(domain) == null) {
            _state.update { it.copy(siteRulesError = R.string.amelia_sites_protected) }
            return
        }
        if (AmeliaRouting.changeSiteRules(_state.value.siteRules, domain, viaVpn) == _state.value.siteRules) {
            _state.update { it.copy(siteRulesError = null) }
            return
        }
        val checkedHost = _state.value.routeCheck?.host
        routeJob?.cancel()
        _state.update { it.copy(siteRulesBusy = true, siteRulesError = null, routeChecking = false) }
        viewModelScope.launch {
            try {
                val rules = withContext(siteRulesWriter) {
                    AmeliaRouting.saveSiteRule(getApplication(), domain, viaVpn)
                }
                _state.update { it.copy(siteRules = rules) }
                restartIfRunning()
                if (checkedHost != null) checkRoute(checkedHost)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                LogUtil.w(AppConfig.TAG, "Amelia: UI save or apply personal site rule failed", e)
                _state.update { it.copy(siteRulesError = R.string.amelia_sites_failed) }
                if (checkedHost != null) showMessage(R.string.amelia_sites_failed)
            } finally {
                _state.update { it.copy(siteRulesBusy = false) }
            }
        }
    }

    /**
     * 1.3.0: an APK downloaded earlier (Wi-Fi in the background) is offered right away; on Wi-Fi
     * the download starts by itself; on mobile data the dialog asks and shows the size.
     */
    private fun onUpdateFound(v: AmeliaUpdater.AppVersion) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val (ready, size, unmetered) = withContext(Dispatchers.IO) {
                Triple(AmeliaUpdater.readyApk(app, v), AmeliaUpdater.downloadSize(v), AmeliaUpdater.isUnmetered(app))
            }
            // 1.9.2: only the checked file of this version; a path kept from before may point to nothing now
            _state.update { it.copy(updateSize = size, updateApkPath = ready?.absolutePath) }
            if (ready == null && unmetered) {
                updateJob?.join() // the check that found it must finish first
                if (_state.value.updateProgress == null && _state.value.updateApkPath == null) downloadUpdate()
            }
        }
    }

    /**
     * Opened from "Обновление … готово — установить": [install] once the APK is known. 1.9.2: the APK of
     * the newest known version; gone (the phone cleaned the cache, a newer version replaced it) — it is
     * downloaded again ([apkMissing]) instead of the tap doing nothing.
     */
    fun installWhenReady(install: (String) -> Unit) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val v = withContext(Dispatchers.IO) { offeredVersion() } ?: return@launch
            val f = withContext(Dispatchers.IO) { AmeliaUpdater.readyApk(app, v) }
            if (f == null) {
                _state.update { it.copy(update = v) }
                apkMissing(apkAction(null), install)
                return@launch
            }
            _state.update { it.copy(update = v, updateApkPath = f.absolutePath) }
            install(f.absolutePath)
        }
    }

    fun downloadUpdate() {
        val v = _state.value.update ?: return
        if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch {
            if (fetchApk(v) == null) showMessage(R.string.amelia_update_failed)
        }
    }

    /** The one way the screen downloads an APK (AmeliaUpdater.download), with the progress on the card. */
    private suspend fun fetchApk(v: AmeliaUpdater.AppVersion): java.io.File? {
        _state.update { it.copy(updateProgress = 0, updateApkPath = null) }
        val file = withContext(Dispatchers.IO) {
            AmeliaUpdater.download(getApplication(), v) { p -> _state.update { it.copy(updateProgress = p) } }
        }
        _state.update { it.copy(updateProgress = null, updateApkPath = file?.absolutePath) }
        return file
    }

    // ---- 1.9.2: the downloaded APK went missing --------------------------------------------------

    /**
     * The newest version known now: this screen's offer, or a newer one the background check found
     * meanwhile (its download pruned the older file). Blocking (settings).
     */
    private fun offeredVersion(): AmeliaUpdater.AppVersion? =
        listOfNotNull(_state.value.update, AmeliaUpdater.cached()).maxByOrNull { it.versionCode }

    /**
     * What "Установить" does with [path] (the button, the update window, the notification, the return
     * from the install permission, "Попробовать ещё раз"): install only an existing file of the version
     * on offer now. Short (a file and settings).
     */
    fun apkAction(path: String?): AmeliaUpdater.ApkAction {
        val f = path?.let { java.io.File(it) }
        return AmeliaUpdater.apkAction(
            exists = f?.isFile == true,
            fileCode = f?.name?.let(AmeliaUpdater::apkCodeOf),
            offeredCode = offeredVersion()?.versionCode,
            missesInRow = AmeliaUpdater.apkMisses(),
        )
    }

    /**
     * The file is gone or of another version: no install, no system screen, no error report. version.json
     * is asked again and the current APK downloaded ("Файл обновления пропал — скачиваю заново"), then
     * [install] goes on as usual. Gone again: the manual download page instead ([AmeliaUiState.apkGone]).
     */
    fun apkMissing(action: AmeliaUpdater.ApkAction, install: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { AmeliaUpdater.noteApkMiss() }
        _state.update { it.copy(updateApkPath = null, installing = false) }
        if (action == AmeliaUpdater.ApkAction.MANUAL) {
            _state.update { it.copy(apkGone = true) }
            return
        }
        if (updateJob?.isActive == true) return
        showMessage(R.string.amelia_update_apk_missing)
        updateJob = viewModelScope.launch {
            val app = getApplication<Application>()
            _state.update { it.copy(updateChecking = true) }
            val before = AmeliaUpdater.lastCheck()
            val v = withContext(Dispatchers.IO) { AmeliaUpdater.check() ?: AmeliaUpdater.cached() }
            val answered = AmeliaUpdater.lastCheck() != before
            _state.update {
                it.copy(update = v, updateChecking = false, lastUpdateCheck = AmeliaUpdater.lastCheck(), updateSize = null)
            }
            if (v == null) {
                // installed meanwhile, or no server answers now
                showMessage(if (answered) R.string.amelia_update_none else R.string.amelia_update_check_failed)
                return@launch
            }
            withContext(Dispatchers.IO) { AmeliaUpdater.pruneDownloads(app, v) }
            val file = fetchApk(v)
            if (file == null) {
                showMessage(R.string.amelia_update_failed)
                return@launch
            }
            install(file.absolutePath)
        }
    }

    /** The manual download window closed (the page opened, or "Закрыть"). */
    fun apkGoneClosed() = _state.update { it.copy(apkGone = false) }

    /** First start and then once a day; the background worker covers days the app is not opened. */
    private fun updateGeoIfDue() {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val switchedOn = withContext(Dispatchers.IO) {
                AmeliaGeoUpdater.isDue(app) && AmeliaGeoUpdater.update(app)
            }
            // Russian sites go direct only after the core reloads with the geo rules.
            if (switchedOn && _state.value.isRunning) LauncherManager.restartService(app)
        }
    }

    fun submitKey(raw: String) = runLoad(silent = false, isRefresh = false) { AmeliaManager.activate(raw) }

    /** 1.7.0: the key from an amelia://key/… link, until the person answers "Заменить ключ на новый?". */
    private var linkKey: String? = null

    /**
     * 1.7.0: amelia://key/… opens the app from any site or app. With no key yet it is entered as
     * before; the same key changes nothing; another key is only taken after "Заменить".
     */
    fun onKeyLink(raw: String) {
        viewModelScope.launch {
            val current = withContext(Dispatchers.IO) { AmeliaManager.getKey() }
            when (AmeliaKey.linkAction(current, raw)) {
                AmeliaKey.LinkAction.SUBMIT -> submitKey(raw)
                AmeliaKey.LinkAction.ASK -> {
                    linkKey = raw
                    _state.update { it.copy(pendingKeyReplace = true) }
                }
                AmeliaKey.LinkAction.SAME, AmeliaKey.LinkAction.INVALID -> Unit
            }
        }
    }

    fun replaceKeyFromLink() {
        val key = linkKey
        linkKey = null
        _state.update { it.copy(pendingKeyReplace = false) }
        key?.let { submitKey(it) }
    }

    fun keepKey() {
        linkKey = null
        _state.update { it.copy(pendingKeyReplace = false) }
    }

    fun refresh(silent: Boolean = false) = runLoad(silent, isRefresh = true) { AmeliaManager.refresh() }

    fun select(guid: String) {
        if (guid == _state.value.selectedGuid) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                AmeliaManager.select(guid)
                // the person chose: no longer an automatic fallback to a reserve location
                AmeliaReserveState.setAuto(false)
                // 1.4.0: a choice made by hand is respected (AmeliaPolicy)
                AmeliaManual.markChosen(guid)
            }
            _state.update { it.copy(selectedGuid = guid, reserveFallback = false, manualName = it.locations.firstOrNull { l -> l.guid == guid }?.name) }
            if (_state.value.isRunning) {
                // The daemon checks the new location after the restart (a fresh round of failover).
                expectRestart = true
                _state.update { it.copy(phase = ConnPhase.STARTING, pingMs = null) }
                LauncherManager.restartService(getApplication())
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Connection state. The internet check and the switch to the next location run in the
    // VPN daemon (AmeliaDaemon), also with the app closed; the app only shows what it reports.
    // ---------------------------------------------------------------------------------------

    /** A restart is in flight (user picked a location or the daemon switched): ignore its "stopped". */
    private var expectRestart = false
    // ---------------------------------------------------------------------------------------
    // Ping all locations (like Happ)
    // ---------------------------------------------------------------------------------------

    private var pingRequestId: String? = null
    private var pingTimeoutJob: Job? = null

    private var pingStartedAt = 0L
    private var pingSpeedRevision = 0L

    /**
     * Starts measuring every location; a second tap cancels. [silent]: refresh in the background
     * without clearing the last known results first.
     */
    fun pingAll(silent: Boolean = false) {
        if (speedJob?.isCompleted == false) return
        if (_state.value.pinging) {
            serviceEvents.cancelPingAll()
            finishPing()
            return
        }
        if (_state.value.locations.isEmpty()) return
        val id = java.util.UUID.randomUUID().toString()
        pingRequestId = id
        pingStartedAt = System.currentTimeMillis()
        pingSpeedRevision = _state.value.speedRevision
        _state.update { it.copy(pinging = true, pings = if (silent) it.pings else emptyMap()) }
        serviceEvents.requestPingAll(id, AmeliaConfig.SUBSCRIPTION_ID)
        pingTimeoutJob?.cancel()
        pingTimeoutJob = viewModelScope.launch {
            // safety net if the test service never reports back
            delay(PING_ALL_TIMEOUT_MS)
            if (pingRequestId == id) {
                serviceEvents.cancelPingAll()
                finishPing()
            }
        }
    }

    private fun finishPing(completed: Boolean = false) {
        pingRequestId = null
        pingTimeoutJob?.cancel()
        _state.update { it.copy(pinging = false) }
        if (completed) {
            val ms = System.currentTimeMillis() - pingStartedAt
            viewModelScope.launch {
                withContext(Dispatchers.IO) { AmeliaChecks.putFull(ms) }
                reloadChecks()
            }
        }
    }

    /** Called by the activity right before it starts the VPN. */
    fun onUserConnect() {
        // the person passed Android's VPN question (the activity calls this after prepare)
        _state.update { it.copy(phase = ConnPhase.STARTING, pingMs = null, startFailed = false, vpnPermission = true) }
    }

    /** Called by the activity right before it stops the VPN. */
    fun onUserDisconnect() {
        expectRestart = false
        _state.update { it.copy(phase = ConnPhase.OFF, pingMs = null) }
    }

    /** "Не работает?" with the VPN on: the daemon re-checks now and tries every location again. */
    fun recheck() {
        if (!_state.value.isRunning) return
        _state.update { it.copy(phase = ConnPhase.CHECKING) }
        serviceEvents.requestRecheck()
    }

    private var batteryChecked = false

    private fun onHealth(h: AmeliaDaemon.Health) {
        val phase = when (h.phase) {
            AmeliaDaemon.Phase.CHECKING.name -> ConnPhase.CHECKING
            AmeliaDaemon.Phase.CONNECTED.name -> ConnPhase.CONNECTED
            AmeliaDaemon.Phase.SWITCHING.name -> ConnPhase.SWITCHING
            AmeliaDaemon.Phase.NO_INTERNET.name -> ConnPhase.NO_INTERNET
            AmeliaDaemon.Phase.ALL_FAILED.name -> ConnPhase.ALL_FAILED
            AmeliaDaemon.Phase.MANUAL_FAILED.name -> ConnPhase.MANUAL_FAILED
            AmeliaDaemon.Phase.WHITELIST.name -> ConnPhase.WHITELIST
            else -> return
        }
        if (phase == ConnPhase.SWITCHING) expectRestart = true
        if (phase == ConnPhase.CONNECTED && !batteryChecked) {
            batteryChecked = true
            viewModelScope.launch {
                val show = withContext(Dispatchers.IO) {
                    !AmeliaBattery.isAllowed(getApplication()) && !MmkvManager.decodeSettingsBool(AmeliaBattery.PREF_CARD_SHOWN, false)
                }
                if (show) _state.update { it.copy(showBatteryCard = true, batteryOk = false) }
            }
        }
        _state.update {
            it.copy(
                phase = phase,
                pingMs = h.pingMs.takeIf { ms -> phase == ConnPhase.CONNECTED && ms >= 0 },
                selectedGuid = h.guid ?: it.selectedGuid,
                reserveFallback = phase == ConnPhase.CONNECTED && h.reserveFallback,
                switchFrom = h.fromName.takeIf { phase == ConnPhase.SWITCHING },
                autoSwitch = phase == ConnPhase.CHECKING && h.autoSwitch,
            )
        }
    }

    fun logout() {
        stopSpeed()
        loadJob?.cancel()
        closeSupport()
        viewModelScope.launch {
            onUserDisconnect()
            if (_state.value.isRunning) LauncherManager.stopService(getApplication())
            withContext(Dispatchers.IO) { AmeliaManager.logout() }
            reload()
        }
    }

    fun messageShown() = _state.update { it.copy(message = null, messageText = null) }

    fun showMessage(@StringRes res: Int) = _state.update { it.copy(message = res) }

    fun setSitePageError(page: AmeliaSite.Page?) = _state.update { it.copy(sitePageError = page) }

    private fun runLoad(silent: Boolean, isRefresh: Boolean, block: () -> AmeliaManager.Outcome) {
        stopSpeed()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val before = _state.value.selectedName
            val (outcome, routingChanged) = withContext(Dispatchers.IO) { block() to AmeliaManager.takeRoutingChanged() }
            reload()
            // e.g. renewed after a fallback to a reserve location: move the VPN to the new choice;
            // 1.5.2: or the subscription's routing lists changed: same location, new tunnel
            if (outcome == AmeliaManager.Outcome.OK &&
                ((before != null && _state.value.selectedName != before) || routingChanged)
            ) {
                restartIfRunning()
            }
            val msg = when (outcome) {
                AmeliaManager.Outcome.OK -> if (silent) null else R.string.amelia_updated
                AmeliaManager.Outcome.INVALID_FORMAT -> R.string.amelia_err_invalid_format
                AmeliaManager.Outcome.UNKNOWN_KEY -> R.string.amelia_err_unknown_key
                // A failed refresh is always reported (also the silent one on app start): the app
                // keeps working on old locations, and the person should know it is stale.
                AmeliaManager.Outcome.NETWORK_ERROR ->
                    if (isRefresh) R.string.amelia_err_sub_refresh else R.string.amelia_err_network
                AmeliaManager.Outcome.EMPTY -> R.string.amelia_err_empty
            }
            _state.update { it.copy(busy = false, message = msg ?: it.message) }
        }
    }

    private suspend fun reload() {
        val snapshot = withContext(Dispatchers.IO) {
            AmeliaUiState(
                loaded = true,
                hasKey = AmeliaManager.hasKey(),
                locations = AmeliaManager.getLocations(),
                selectedGuid = AmeliaManager.getSelectedGuid(),
                info = AmeliaManager.getSubInfo(),
                subUpdatedAt = AmeliaManager.lastSubscriptionUpdate(),
                pings = AmeliaManager.getPings(),
                bypassCount = AmeliaApps.bypassed().size,
                probeEnabled = AmeliaProbe.isEnabled(),
                crashEnabled = AmeliaCrash.isEnabled(),
                autoMode = AmeliaPolicy.mode(),
                batteryOk = AmeliaBattery.isAllowed(getApplication()),
                bootEnabled = AmeliaBoot.isEnabled(),
                vpnPermission = AmeliaBoot.hasVpnPermission(getApplication()),
                speeds = AmeliaSpeed.byGuid(),
                announceDismissed = AmeliaAnnounce.dismissed(),
                supportUnread = supportUnread(),
                manualName = AmeliaManual.load().name,
                ruAppsOn = AmeliaApps.ruEnabled(),
            ).also { AmeliaExpiry.check(getApplication(), it.info) }
        }
        val checks = withContext(Dispatchers.IO) { checksSnapshot() }
        val sameLocations = _state.value.locations == snapshot.locations
        if (!sameLocations) stopSpeed()
        _state.update {
            it.copy(
                loaded = true,
                hasKey = snapshot.hasKey,
                locations = snapshot.locations,
                selectedGuid = snapshot.selectedGuid,
                info = snapshot.info,
                subUpdatedAt = snapshot.subUpdatedAt,
                // keep live results while a ping round is running
                pings = if (it.pinging) it.pings else snapshot.pings,
                bypassCount = snapshot.bypassCount,
                probeEnabled = snapshot.probeEnabled,
                crashEnabled = snapshot.crashEnabled,
                bootEnabled = snapshot.bootEnabled,
                vpnPermission = snapshot.vpnPermission,
                autoMode = snapshot.autoMode,
                batteryOk = snapshot.batteryOk,
                speeds = if (sameLocations && it.speedTesting != null) it.speeds else snapshot.speeds,
                speedRevision = if (sameLocations) it.speedRevision else it.speedRevision + 1,
                speedRound = when {
                    !snapshot.hasKey -> null
                    sameLocations -> it.speedRound
                    else -> it.speedRound?.invalidate()
                },
                singleSpeed = if (sameLocations && it.speedTesting != null) it.singleSpeed else null,
                speedPings = recentSpeedPings(checks.speedPings, if (sameLocations) it.speedPings else emptyMap()),
                announceDismissed = snapshot.announceDismissed,
                // the open screen shows the thread: nothing unread there
                supportUnread = snapshot.supportUnread && it.support == null,
                manualName = snapshot.manualName,
                ruAppsOn = snapshot.ruAppsOn,
                checkedAt = checks.checkedAt,
                lastCheckMs = checks.lastCheckMs,
                operatorMarks = checks.operatorMarks,
                operatorNote = checks.operatorNote,
                checkSummary = checks.summary,
            )
        }
    }

    private fun onServiceEvent(event: AmeliaServiceEvents.Event) {
        when (event) {
            AmeliaServiceEvents.Event.Running -> {
                expectRestart = false
                _state.update {
                    // the daemon's first health report follows within seconds
                    it.copy(isRunning = true, phase = if (it.phase == ConnPhase.OFF) ConnPhase.CHECKING else it.phase)
                }
            }

            AmeliaServiceEvents.Event.Stopped -> {
                _state.update { it.copy(isRunning = false) }
                if (!expectRestart) {
                    _state.update { it.copy(phase = ConnPhase.OFF, pingMs = null, traffic = null) }
                }
            }

            is AmeliaServiceEvents.Event.StartFailed -> {
                expectRestart = false
                _state.update {
                    it.copy(isRunning = false, phase = ConnPhase.OFF, pingMs = null, messageText = event.message, startFailed = true)
                }
            }

            is AmeliaServiceEvents.Event.Health -> onHealth(event.health)

            is AmeliaServiceEvents.Event.Traffic -> _state.update { it.copy(traffic = event.traffic) }

            is AmeliaServiceEvents.Event.Ping -> when (event.requestId) {
                pingRequestId -> _state.update {
                    it.copy(
                        pings = it.pings + (event.guid to event.delayMs),
                        speedPings = if (pingSpeedRevision == it.speedRevision) {
                            it.speedPings + (event.guid to AmeliaSpeed.Ping(event.delayMs, System.currentTimeMillis()))
                        } else it.speedPings,
                    )
                }
                reportRequestId -> onReportPing(event)
            }

            AmeliaServiceEvents.Event.ChecksUpdated -> reloadChecks()


            is AmeliaServiceEvents.Event.PingDone -> when (event.requestId) {
                pingRequestId -> finishPing(completed = true)
                reportRequestId -> finishReportTest(event.requestId)
            }
        }
    }

    override fun onCleared() {
        serviceEvents.close()
        super.onCleared()
    }
}
