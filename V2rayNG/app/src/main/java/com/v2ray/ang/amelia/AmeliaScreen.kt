package com.v2ray.ang.amelia

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.amelia.AmeliaConfig.BotScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- Brand palette, taken from the logo ------------------------------------------------------

internal object Brand {
    val Night = Color(0xFF0B1336)
    val Navy = Color(0xFF1B2266)
    val Indigo = Color(0xFF483ED5)
    val Sky = Color(0xFF59ABFF)
    val Text = Color(0xFFF2F4FF)
    val Muted = Color(0xFFA9B1D6)
    val Glass = Color(0x1AFFFFFF)
    val GlassBorder = Color(0x26FFFFFF)
    val Green = Color(0xFF3DDC97)
    val Amber = Color(0xFFFFB547)
    val Red = Color(0xFFFF6B6B)
}

internal val BrandColors = darkColorScheme(
    primary = Brand.Sky,
    onPrimary = Brand.Night,
    secondary = Brand.Indigo,
    background = Brand.Night,
    surface = Color(0xFF151C4D),
    onSurface = Brand.Text,
    surfaceVariant = Color(0xFF222A62),
    onSurfaceVariant = Brand.Muted,
    surfaceContainerLow = Color(0xFF151C4D),
    surfaceContainer = Color(0xFF1A2256),
    surfaceContainerHigh = Color(0xFF20285E),
    error = Brand.Red,
)

class UpdateCallbacks(
    val onCheck: () -> Unit,
    val onDownload: () -> Unit,
    val onInstall: (String) -> Unit,
)

class SettingsCallbacks(
    /** Settings opened: load geo base info and the last update check time. */
    val onOpen: () -> Unit,
    val onCheckRoute: (String) -> Unit,
    val onRefreshSubscription: () -> Unit,
    val onSetSiteRule: (String, Boolean?) -> Unit,
    val onReloadSiteRules: () -> Unit,
)

@Composable
fun AmeliaApp(
    state: AmeliaUiState,
    onSubmitKey: (String) -> Unit,
    onToggle: () -> Unit,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onRecheck: () -> Unit,
    onPingAll: () -> Unit,
    onLogout: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onMessageShown: () -> Unit,
    onRetrySitePage: (AmeliaSite.Page) -> Unit,
    onDismissSitePageError: () -> Unit,
    updates: UpdateCallbacks,
    settings: SettingsCallbacks,
    extra: ExtraCallbacks,
) {
    MaterialTheme(colorScheme = BrandColors) {
        val snackbar = remember { SnackbarHostState() }
        val resources = LocalResources.current
        val scope = rememberCoroutineScope()
        LaunchedEffect(state.message, state.messageText) {
            val text = state.message?.let { resources.getString(it) } ?: state.messageText
            if (text != null) {
                // Shown in a separate scope: clearing the message restarts this effect.
                scope.launch { snackbar.showSnackbar(text) }
                onMessageShown()
            }
        }
        var showAbout by rememberSaveable { mutableStateOf(false) }
        var showSettings by rememberSaveable { mutableStateOf(false) }
        var showApps by rememberSaveable { mutableStateOf(false) }
        var showJournal by rememberSaveable { mutableStateOf(false) }
        val openAbout = { extra.onOpenAbout(); showAbout = true }
        val openJournal = { extra.onOpenJournal(); showJournal = true }
        state.sitePageError?.let { page ->
            AlertDialog(
                onDismissRequest = onDismissSitePageError,
                title = { Text(stringResource(R.string.amelia_site_page_failed)) },
                text = { Text(stringResource(R.string.amelia_site_page_retry_explanation)) },
                confirmButton = {
                    TextButton(onClick = { onRetrySitePage(page) }) {
                        Text(stringResource(R.string.amelia_site_page_retry))
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        onDismissSitePageError()
                        onOpenUrl(AmeliaConfig.botUrl(page.botScreen))
                    }) {
                        Text(stringResource(R.string.amelia_report_bot))
                    }
                },
            )
        }

        BrandBackground {
            val support = state.support
            when {
                !state.loaded -> Unit
                // 1.8.0: also opened by the notification about an answer, over any other screen
                support != null && state.hasKey -> {
                    BackHandler(onBack = extra.onCloseSupport)
                    SupportScreen(
                        support,
                        onBack = extra.onCloseSupport,
                        onDraft = extra.onSupportDraft,
                        onSend = extra.onSendSupport,
                        onPoll = extra.onPollSupport,
                        onTelegram = { onOpenUrl(AmeliaConfig.botUrl(BotScreen.SUPPORT)) },
                    )
                }
                showAbout -> {
                    BackHandler { showAbout = false }
                    AboutScreen(
                        state.about, onBack = { showAbout = false }, onOpenUrl = onOpenUrl,
                        onCopySupport = extra.onCopySupport, onCheckUpdate = updates.onCheck,
                    )
                }
                !state.hasKey -> KeyScreen(state.busy, onSubmitKey, onOpenUrl, onShop = extra.onShop, onAbout = openAbout)
                showJournal -> {
                    BackHandler { showJournal = false }
                    JournalScreen(state.journal, onBack = { showJournal = false }, onCopy = extra.onCopyJournal)
                }
                showApps -> {
                    val close = { showApps = false; extra.onAppsClosed() }
                    BackHandler(onBack = close)
                    AppsScreen(
                        state.apps, extra.onAppBypass, extra.onAppsPreset, onBack = close,
                        ruOn = state.ruAppsOn, ruAdded = state.ruAdded, onRuApps = extra.onRuApps,
                        ruDirect = state.ruDirect.takeIf { state.ruDirectAvailable }, onRuDirect = extra.onRuDirect,
                    )
                }
                showSettings -> {
                    BackHandler { showSettings = false }
                    SettingsScreen(
                        state, updates, settings, extra,
                        onAbout = openAbout,
                        onOpenApps = { extra.onOpenApps(); showApps = true },
                        onOpenJournal = openJournal,
                        onBack = { showSettings = false },
                    )
                }
                else -> HomeScreen(
                    state, onToggle, onSelect, onRefresh, onRecheck, onPingAll, onLogout, onOpenUrl, updates, extra,
                    onAbout = openAbout,
                    onJournal = openJournal,
                    onSettings = { settings.onOpen(); showSettings = true },
                )
            }
            SnackbarHost(
                snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(16.dp),
            )
        }
        // Offered once per version per app start; a required update cannot be put off.
        var postponed by rememberSaveable { mutableStateOf(0) }
        val update = state.update
        // 1.5.5: after "Отмена" in the system window the window does not pop up by itself for a day
        // 1.7.1: after a Play Protect block its own window instead, and the same day-long pause
        if (state.playProtect && update != null) {
            PlayProtectDialog(extra)
        } else if (update != null && (state.updateRequired || postponed != update.versionCode) &&
            AmeliaInstaller.offerUpdateDialog(state.installCancelledAt, System.currentTimeMillis(), state.updateRequired, state.playOfferedAt)
        ) {
            UpdateDialog(
                state, updates,
                onLater = if (state.updateRequired) null else ({ postponed = update.versionCode }),
            )
        }
        state.installPermissionFor?.let {
            InstallPermissionDialog(onOpen = extra.onInstallPermissionOpen, onDismiss = extra.onInstallPermissionDismiss)
        }
        if (state.installBlocked && state.update != null) {
            InstallBlockedDialog(extra, canDownload = state.update.url != null)
        }
        if (state.apkGone) ApkGoneDialog(extra)
        // 1.7.0: a link with another key; "Оставить нынешний" and closing keep the key
        if (state.pendingKeyReplace) {
            ReplaceKeyDialog(onReplace = extra.onReplaceKey, onKeep = extra.onKeepKey)
        }
        state.report?.let { r ->
            ReportDialog(
                r, onSend = extra.onSendReport, onClose = extra.onCloseReport, onCopy = extra.onCopyText,
                onOpenBot = { onOpenUrl(AmeliaConfig.botUrl(BotScreen.SUPPORT)) },
                onOpenBotHome = { onOpenUrl(AmeliaConfig.BOT_URL) },
                onOpenSupport = { extra.onCloseReport(); extra.onOpenSupport() },
                outside = state.outside,
                onCheckOutside = extra.onCheckOutside,
                more = { HelpSections(state, extra, onConnect = onToggle) },
            )
        }
    }
}

/**
 * The avatar as the screen background (1.0.2): its exact top-to-bottom gradient, and the
 * artwork itself (ring, "A", ".Net") large and faded in the middle.
 */
@Composable
private fun BrandBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Avatar.Top, Avatar.Middle, Avatar.Bottom))),
    ) {
        Image(
            painter = painterResource(R.drawable.amelia_watermark),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.92f)
                .aspectRatio(1f)
                .alpha(0.11f),
        )
        content()
    }
}

/** Colors sampled from the avatar (docs/brand/icon-source.jpg). */
private object Avatar {
    val Top = Color(0xFF111C49)
    val Middle = Color(0xFF2D2D91)
    val Bottom = Color(0xFF483ED5)
}

@Composable
internal fun AppMark(size: Int) {
    Image(
        painter = painterResource(R.drawable.ic_amelia_logo),
        contentDescription = null,
        modifier = Modifier.size(size.dp).clip(CircleShape),
    )
}

/** Translucent card used everywhere on the brand background. */
@Composable
internal fun Glass(
    modifier: Modifier = Modifier,
    tint: Color = Brand.Glass,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .clip(shape)
            .background(tint, shape)
            .border(BorderStroke(1.dp, Brand.GlassBorder), shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) { content() }
}

// ---- Key entry -------------------------------------------------------------------------------

@Composable
private fun KeyScreen(
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onShop: () -> Unit,
    onAbout: () -> Unit,
) {
    var key by rememberSaveable { mutableStateOf("") }
    var payChoice by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AppMark(132)
        Spacer(Modifier.height(20.dp))
        Text("Amelia.Net", color = Brand.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.amelia_key_prompt),
            color = Brand.Muted,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Glass(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.trim() },
                    label = { Text(stringResource(R.string.amelia_key_hint)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (key.isNotEmpty()) onSubmit(key) }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Brand.Sky,
                        unfocusedBorderColor = Brand.GlassBorder,
                        focusedLabelColor = Brand.Sky,
                        cursorColor = Brand.Sky,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                GradientButton(
                    text = stringResource(R.string.amelia_key_submit),
                    enabled = !busy && key.isNotEmpty(),
                    busy = busy,
                    onClick = { onSubmit(key) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { onOpenUrl(AmeliaConfig.BOT_URL) }) {
            Text(stringResource(R.string.amelia_open_bot), color = Brand.Sky)
        }
        // 1.5.8: without Telegram the bot cannot be reached, so the site's shop; with it, a choice
        TextButton(onClick = {
            scope.launch {
                val telegram = withContext(Dispatchers.IO) { AmeliaPackages.telegram(context.packageManager) != null }
                when (AmeliaSite.keyPay(telegram)) {
                    AmeliaSite.KeyPay.ASK -> payChoice = true
                    AmeliaSite.KeyPay.SITE -> onShop()
                }
            }
        }) {
            Text(stringResource(R.string.amelia_act_pay), color = Brand.Muted)
        }
        Text(
            stringResource(R.string.amelia_key_pay_hint),
            color = Brand.Muted,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(24.dp))
        TextButton(onClick = onAbout) {
            Text(stringResource(R.string.amelia_based_on), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (payChoice) {
        AlertDialog(
            onDismissRequest = { payChoice = false },
            title = { Text(stringResource(R.string.amelia_act_pay)) },
            confirmButton = {
                TextButton(onClick = { payChoice = false; onOpenUrl(AmeliaConfig.botUrl(BotScreen.PAY)) }) {
                    Text(stringResource(R.string.amelia_key_pay_bot))
                }
            },
            dismissButton = {
                TextButton(onClick = { payChoice = false; onShop() }) {
                    Text(stringResource(R.string.amelia_key_pay_site))
                }
            },
        )
    }
}

@Composable
internal fun GradientButton(text: String, enabled: Boolean, busy: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(shape)
            .background(
                Brush.horizontalGradient(listOf(Brand.Sky, Brand.Indigo)),
                shape,
            )
            .alpha(if (enabled || busy) 1f else 0.45f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            Text(text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        }
    }
}

// ---- Home ------------------------------------------------------------------------------------

@Composable
private fun HomeScreen(
    state: AmeliaUiState,
    onToggle: () -> Unit,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onRecheck: () -> Unit,
    onPingAll: () -> Unit,
    onLogout: () -> Unit,
    onOpenUrl: (String) -> Unit,
    updates: UpdateCallbacks,
    extra: ExtraCallbacks,
    onAbout: () -> Unit,
    onJournal: () -> Unit,
    onSettings: () -> Unit,
) {
    var showLocations by rememberSaveable { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var showMine by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TopBar(
            title = state.info?.title ?: "Amelia.Net",
            busy = state.busy,
            canRecheck = state.isRunning,
            onRefresh = onRefresh,
            onRecheck = onRecheck,
            onCheckUpdate = updates.onCheck,
            onChangeKey = { confirmLogout = true },
            onAbout = onAbout,
            onSettings = onSettings,
            onReport = extra.onStartReport,
            onJournal = onJournal,
            onCabinet = extra.onCabinet,
        )
        if (state.update != null) {
            UpdateCard(state, updates)
            Spacer(Modifier.height(10.dp))
        }
        if (state.onReserveFallback) {
            ReserveFallbackBanner(onRenew = extra.onRenew)
        } else {
            SubscriptionLine(state.info, onRenew = extra.onRenew, onPayOnSite = extra.onPayOnSite)
        }
        if (state.onManualReserve) {
            Spacer(Modifier.height(10.dp))
            ManualReserveBanner(onBack = extra.onBackFromReserve)
        }
        BootPermissionLine(state)
        if (state.showBatteryCard) {
            Spacer(Modifier.height(10.dp))
            BatteryCard(
                onAllow = { extra.onBatteryCardDone(); extra.onAllowBackground() },
                onClose = extra.onBatteryCardDone,
            )
        }

        Spacer(Modifier.height(16.dp))
        // 1.10.0: a long press shows "Как у меня"
        PowerButton(state.phase, enabled = state.locations.isNotEmpty(), onClick = onToggle, onLongClick = { showMine = true })
        Spacer(Modifier.height(16.dp))
        PhaseText(state)
        if (state.phase == ConnPhase.WHITELIST) {
            // 1.5.9: instead of error texts: what is going on and what helps
            Spacer(Modifier.height(12.dp))
            WhitelistCard()
        }
        state.traffic?.takeIf { state.isRunning }?.let {
            Spacer(Modifier.height(10.dp))
            TrafficPanel(it)
        }
        if (state.showReportButton) {
            Spacer(Modifier.height(12.dp))
            ReportButton(extra.onStartReport)
        }
        Spacer(Modifier.height(20.dp))

        state.announce?.let {
            AnnounceBanner(it, onOpenUrl, onClose = extra.onDismissAnnounce)
            Spacer(Modifier.height(12.dp))
        }
        LocationSelector(state, onClick = { showLocations = true }, onStopSpeed = extra.onStopSpeed)
        if (state.locations.size > 1) {
            Spacer(Modifier.height(10.dp))
            ConnectBestButton(extra.onConnectBest)
        }
        Spacer(Modifier.height(10.dp))
        TelegramProxyItem(
            state.info,
            onOpen = extra.onTelegramProxy,
            onRenew = extra.onRenew,
        )
        Spacer(Modifier.height(16.dp))
        ActionGrid(
            onAction = { screen -> onOpenUrl(AmeliaConfig.botUrl(screen)) },
            onPay = extra.onRenew,
            // Checks every location, shows which work, offers to send the result to support;
            // 1.8.0: the VPN off and no Telegram — the service's state page on the site
            onNotWorking = extra.onNotWorking,
            onGroup = { onOpenUrl(AmeliaConfig.GROUP_URL) },
            // 1.8.0: the chat in the app while there is a key (always, on this screen); the bot without one
            onSupport = if (state.hasKey) extra.onOpenSupport else ({ onOpenUrl(AmeliaConfig.botUrl(BotScreen.SUPPORT)) }),
            supportDot = state.supportUnread,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onAbout) {
            Text(stringResource(R.string.amelia_based_on), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(72.dp)) // room for the snackbar
    }

    if (showLocations) {
        LocationsSheet(
            state,
            onSelect = { onSelect(it); showLocations = false },
            onRefresh = onRefresh,
            onPingAll = onPingAll,
            onMeasureSpeed = extra.onMeasureSpeed,
            onMeasureAll = extra.onMeasureAll,
            onStopSpeed = extra.onStopSpeed,
            onDismiss = { showLocations = false },
        )
    }
    if (showMine) MineDialog(state, onClose = { showMine = false })
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(stringResource(R.string.amelia_logout_title)) },
            text = { Text(stringResource(R.string.amelia_logout_text)) },
            confirmButton = {
                TextButton(onClick = { confirmLogout = false; onLogout() }) {
                    Text(stringResource(R.string.amelia_logout_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.amelia_cancel)) }
            },
        )
    }
}

@Composable
private fun TopBar(
    title: String,
    busy: Boolean,
    canRecheck: Boolean,
    onRefresh: () -> Unit,
    onRecheck: () -> Unit,
    onCheckUpdate: () -> Unit,
    onChangeKey: () -> Unit,
    onAbout: () -> Unit,
    onSettings: () -> Unit,
    onReport: () -> Unit,
    onJournal: () -> Unit,
    onCabinet: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppMark(36)
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            color = Brand.Text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Brand.Sky, strokeWidth = 2.dp)
        IconButton(onClick = onSettings) {
            Icon(
                painterResource(R.drawable.ic_settings_24dp),
                contentDescription = stringResource(R.string.amelia_settings),
                tint = Brand.Text,
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    painterResource(R.drawable.ic_more_vert_24dp),
                    contentDescription = stringResource(R.string.amelia_menu),
                    tint = Brand.Text,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_site_cabinet)) },
                    onClick = { menuOpen = false; onCabinet() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_menu_refresh)) },
                    enabled = !busy,
                    onClick = { menuOpen = false; onRefresh() },
                )
                if (canRecheck) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.amelia_menu_recheck)) },
                        onClick = { menuOpen = false; onRecheck() },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_menu_report)) },
                    onClick = { menuOpen = false; onReport() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_journal)) },
                    onClick = { menuOpen = false; onJournal() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_menu_check_update)) },
                    onClick = { menuOpen = false; onCheckUpdate() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_menu_change_key)) },
                    onClick = { menuOpen = false; onChangeKey() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amelia_menu_about)) },
                    onClick = { menuOpen = false; onAbout() },
                )
            }
        }
    }
}

@Composable
private fun formatBytes(value: Long): String {
    val (num, unit) = AmeliaFormat.bytes(value)
    val unitRes = when (unit) {
        0 -> R.string.amelia_unit_b
        1 -> R.string.amelia_unit_kb
        2 -> R.string.amelia_unit_mb
        3 -> R.string.amelia_unit_gb
        else -> R.string.amelia_unit_tb
    }
    return "$num ${stringResource(unitRes)}"
}

// ---- Power button ----------------------------------------------------------------------------

private fun phaseColor(phase: ConnPhase): Color = when (phase) {
    ConnPhase.OFF -> Brand.Muted
    ConnPhase.STARTING, ConnPhase.CHECKING, ConnPhase.SWITCHING -> Brand.Sky
    ConnPhase.CONNECTED -> Brand.Green
    ConnPhase.NO_INTERNET, ConnPhase.ALL_FAILED, ConnPhase.MANUAL_FAILED, ConnPhase.WHITELIST -> Brand.Amber
}

private fun ConnPhase.inProgress() =
    this == ConnPhase.STARTING || this == ConnPhase.CHECKING || this == ConnPhase.SWITCHING

@Composable
private fun PowerButton(phase: ConnPhase, enabled: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val color by animateColorAsState(phaseColor(phase), label = "power-color")
    val transition = rememberInfiniteTransition(label = "power")
    val sweepStart by transition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "spin",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.85f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
        label = "pulse",
    )
    val on = phase != ConnPhase.OFF
    val label = stringResource(if (on) R.string.amelia_disconnect else R.string.amelia_connect)

    Box(
        Modifier
            .size(210.dp)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // outer glow / progress ring
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val glowAlpha = if (phase == ConnPhase.CONNECTED) 0.35f * pulse else 0.18f
            drawCircle(color.copy(alpha = glowAlpha), radius = size.minDimension / 2)
            if (phase.inProgress()) {
                drawArc(
                    color = color,
                    startAngle = sweepStart,
                    sweepAngle = 90f,
                    useCenter = false,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                    topLeft = Offset(stroke, stroke),
                    size = androidx.compose.ui.geometry.Size(size.width - 2 * stroke, size.height - 2 * stroke),
                )
            } else {
                drawCircle(
                    color.copy(alpha = 0.7f),
                    radius = size.minDimension / 2 - stroke,
                    style = Stroke(stroke / 2),
                )
            }
        }
        // the button itself
        Box(
            Modifier
                .size(158.dp)
                .clip(CircleShape)
                .background(
                    if (on) Brush.verticalGradient(listOf(color.copy(alpha = 0.95f), Brand.Indigo))
                    else Brush.verticalGradient(listOf(Color(0xFF2A3275), Color(0xFF1A2058))),
                )
                .border(2.dp, color.copy(alpha = 0.8f), CircleShape)
                .combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PowerGlyph(if (on) Color.White else Brand.Sky, Modifier.size(54.dp))
                Spacer(Modifier.height(6.dp))
                Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
        }
    }
}

/** Standard power symbol, drawn so no icon library is needed. */
@Composable
private fun PowerGlyph(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.minDimension
        val stroke = w * 0.11f
        val pad = stroke
        drawArc(
            color = color,
            startAngle = -60f,
            sweepAngle = 300f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = androidx.compose.ui.geometry.Size(w - 2 * pad, w - 2 * pad),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
        drawLine(color, Offset(w / 2, pad * 0.4f), Offset(w / 2, w * 0.48f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun PhaseText(state: AmeliaUiState) {
    // 1.7.3: which location is checked, and which one did not answer
    val progress = state.progressText
    val text = if (progress != null) stringResource(progress.first, *progress.second.toTypedArray()) else when (state.phase) {
        ConnPhase.OFF -> stringResource(R.string.amelia_phase_off)
        ConnPhase.STARTING -> stringResource(R.string.amelia_phase_starting)
        ConnPhase.CHECKING -> stringResource(R.string.amelia_phase_checking)
        ConnPhase.SWITCHING -> stringResource(R.string.amelia_phase_switching)
        // 1.4.0: which location, and its ping, right under the button
        ConnPhase.CONNECTED -> {
            val name = state.selectedName
            val ping = state.pingMs
            when {
                name != null && ping != null -> stringResource(R.string.amelia_phase_connected_on_ping, name, ping.toInt())
                name != null -> stringResource(R.string.amelia_phase_connected_on, name)
                ping != null -> stringResource(R.string.amelia_phase_connected_ping, ping.toInt())
                else -> stringResource(R.string.amelia_phase_connected)
            }
        }
        ConnPhase.MANUAL_FAILED -> stringResource(R.string.amelia_phase_manual_failed)
        ConnPhase.NO_INTERNET -> stringResource(R.string.amelia_phase_no_internet)
        ConnPhase.ALL_FAILED -> stringResource(R.string.amelia_phase_all_failed)
        ConnPhase.WHITELIST -> stringResource(R.string.amelia_phase_whitelist)
    }
    Text(
        text,
        color = if (state.phase == ConnPhase.OFF) Brand.Muted else phaseColor(state.phase),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

// ---- Locations -------------------------------------------------------------------------------

/** Ping value with Happ-like colours; "…" while a round is running and this one has no result yet. */
@Composable
private fun PingBadge(ms: Long?, pinging: Boolean, reserve: Boolean = false) {
    if (ms == null) {
        if (pinging) Text("…", color = Brand.Muted, style = MaterialTheme.typography.labelLarge)
        return
    }
    // Reserve locations are checked through Telegram, the only thing they pass
    if (reserve) {
        Text(
            stringResource(R.string.amelia_reserve_label) + " · ",
            color = Brand.Muted,
            style = MaterialTheme.typography.labelMedium,
        )
    }
    val (text, color) = when (AmeliaFormat.pingLevel(ms)) {
        AmeliaFormat.PingLevel.GOOD -> stringResource(R.string.amelia_ping_ms, ms.toInt()) to Brand.Green
        AmeliaFormat.PingLevel.MEDIUM -> stringResource(R.string.amelia_ping_ms, ms.toInt()) to Brand.Amber
        AmeliaFormat.PingLevel.BAD -> stringResource(R.string.amelia_ping_ms, ms.toInt()) to Brand.Red
        AmeliaFormat.PingLevel.FAILED -> stringResource(R.string.amelia_ping_fail) to Brand.Red
    }
    Text(text, color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun LocationSelector(state: AmeliaUiState, onClick: () -> Unit, onStopSpeed: () -> Unit) {
    Glass(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.amelia_location), color = Brand.Muted, style = MaterialTheme.typography.labelMedium)
                Text(
                    state.selectedName ?: stringResource(R.string.amelia_choose_location),
                    color = Brand.Text,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.speedTesting == null) {
                    CheckedAgo(state.checkedAt, state.lastCheckMs)
                } else {
                    val round = state.speedRound
                    val name = speedLabels(state.locations)[state.speedTesting].orEmpty()
                    Text(
                        if (round?.current == null) stringResource(R.string.amelia_speed_testing)
                        else stringResource(R.string.amelia_speed_progress, round.results.size + 1, round.targets.size, name),
                        color = Brand.Sky, style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.speedTesting != null) {
                TextButton(onClick = onStopSpeed) {
                    Text(stringResource(R.string.amelia_speed_stop), color = Brand.Amber)
                }
            } else {
                PingBadge(
                    state.selectedGuid?.let { state.pings[it] }, pinging = false,
                    reserve = AmeliaReserve.isReserve(state.selectedName),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text("›", color = Brand.Sky, fontSize = 28.sp, fontWeight = FontWeight.Light)
        }
    }
}

/** Stack long action labels before a large font would break words across lines. */
@Composable
private fun LocationControlRow(modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth < 296.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { content(Modifier.fillMaxWidth()) }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { content(Modifier.weight(1f)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class) // ModalBottomSheet; no stable alternative in the pinned BOM
@Composable
internal fun LocationsSheet(
    state: AmeliaUiState,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onPingAll: () -> Unit,
    onMeasureSpeed: (String) -> Unit,
    onMeasureAll: (AmeliaSpeed.Plan) -> Unit,
    onStopSpeed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val locations = remember(state.locations) { state.locations.distinctBy { it.guid } }
    val targets = remember(locations) { AmeliaSpeed.targets(locations) }
    val round = state.speedRound
    val running = state.speedTesting != null
    val labels = remember(state.locations) { speedLabels(state.locations) }
    val canTest = AmeliaSpeed.idle(state, null)
    val canMeasure = canTest && state.speedLink != null
    var pending by remember { mutableStateOf<AmeliaSpeed.Plan?>(null) }
    pending?.let { plan ->
        SpeedPlanDialog(
            plan, state, canMeasure,
            onStart = { confirmed ->
                if (pending != null) {
                    pending = null
                    onMeasureAll(confirmed)
                }
            },
            onDismiss = { pending = null },
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF141B4A),
    ) {
        // Keep the stop control reachable while the list and results scroll together.
        if (running) {
            Button(
                onClick = onStopSpeed, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Brand.Amber, contentColor = Brand.Night),
            ) { Text(stringResource(R.string.amelia_speed_stop)) }
        }
        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                LocationControlRow(Modifier.padding(horizontal = 8.dp)) { cell ->
                    Text(
                        stringResource(R.string.amelia_locations),
                        color = Brand.Text, style = MaterialTheme.typography.titleLarge, modifier = cell,
                    )
                    TextButton(onClick = onRefresh, enabled = canTest) {
                        Text(stringResource(R.string.amelia_menu_refresh), color = Brand.Muted)
                    }
                }
                CheckedAgo(state.checkedAt, state.lastCheckMs, Modifier.padding(horizontal = 8.dp))
                if (!running) {
                    LocationControlRow(Modifier.padding(vertical = 8.dp)) { cell ->
                        Button(
                            onClick = onPingAll,
                            enabled = state.locations.isNotEmpty() && (canTest || state.pinging),
                            modifier = cell,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Brand.Glass, contentColor = Brand.Text),
                        ) {
                            Text(stringResource(if (state.pinging) R.string.amelia_ping_stop else R.string.amelia_ping_all), textAlign = TextAlign.Center)
                        }
                        Button(
                            onClick = { pending = AmeliaSpeed.Plan(state.locations, state.speedLink, targets, revision = state.speedRevision) },
                            enabled = canMeasure && targets.isNotEmpty(),
                            modifier = cell,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Brand.Sky, contentColor = Brand.Night),
                        ) { Text(stringResource(R.string.amelia_speed_all), textAlign = TextAlign.Center) }
                    }
                }
                if (state.speedLink == null) {
                    Text(stringResource(R.string.amelia_speed_offline), color = Brand.Amber)
                }
                if (state.pinging) {
                    LinearProgressIndicator(
                        progress = { if (state.locations.isEmpty()) 0f else state.pings.size.toFloat() / state.locations.size },
                        color = Brand.Sky, trackColor = Brand.Glass,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                }
                state.operatorNote?.let { OperatorNoteLine(it, Modifier.padding(horizontal = 8.dp)) }
                if (state.locations.isEmpty()) {
                    Text(stringResource(R.string.amelia_no_locations), color = Brand.Muted, modifier = Modifier.padding(8.dp))
                }
            }
            if (round != null) {
                item { SpeedResults(state, round, labels, canMeasure) { pending = it } }
            }
            items(locations, key = { it.guid }) { location ->
                val selected = location.guid == state.selectedGuid
                val shape = RoundedCornerShape(16.dp)
                var menu by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (selected) Color(0x3359ABFF) else Brand.Glass, shape)
                            // long press: "Замерить скорость" (1.3.0), never automatic
                            .combinedClickable(
                                role = Role.RadioButton,
                                onClick = { onSelect(location.guid) },
                                onLongClickLabel = stringResource(R.string.amelia_speed_measure),
                                onLongClick = if (canMeasure && location.guid in targets) ({ menu = true }) else null,
                            )
                            .semantics { this.selected = selected }
                            .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = Brand.Sky, unselectedColor = Brand.Muted),
                            modifier = Modifier.padding(8.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(labels.getValue(location.guid), color = Brand.Text, style = MaterialTheme.typography.bodyLarge)
                            if (round?.best == location.guid) {
                                Text(stringResource(R.string.amelia_speed_winner), color = Brand.Green, style = MaterialTheme.typography.labelLarge)
                            }
                            OperatorMark(state.operatorMarks[location.guid])
                            PingBadge(state.pings[location.guid], state.pinging)
                            when {
                                AmeliaReserve.isReserve(location.name) ->
                                    Text(stringResource(R.string.amelia_speed_reserve), color = Brand.Muted, style = MaterialTheme.typography.labelSmall)
                                state.speedTesting == location.guid -> SpeedBadge(null, true)
                                round == null -> SpeedBadge(state.speeds[location.guid], false)
                                // A recycled GUID or a different network must not inherit the old reading.
                                round.stale -> Unit
                                location.guid !in round.targets ->
                                    Text(stringResource(R.string.amelia_speed_skipped), color = Brand.Muted, style = MaterialTheme.typography.labelSmall)
                                location.guid !in round.results ->
                                    Text(stringResource(if (round.stopped) R.string.amelia_speed_skipped else R.string.amelia_speed_waiting),
                                        color = Brand.Muted, style = MaterialTheme.typography.labelSmall)
                                round.results[location.guid] == null ->
                                    Text(stringResource(R.string.amelia_speed_missing), color = Brand.Amber, style = MaterialTheme.typography.labelSmall)
                                else -> {
                                    SpeedBadge(round.results[location.guid], false)
                                    if (round.mode == AmeliaSpeed.Mode.QUICK) {
                                        Text(stringResource(R.string.amelia_speed_preview), color = Brand.Amber, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            if (state.singleSpeed?.first == location.guid && state.speedTesting == null) {
                                val speed = state.singleSpeed.second
                                if (speed == null) {
                                    Text(stringResource(R.string.amelia_speed_failed), color = Brand.Amber, style = MaterialTheme.typography.labelSmall)
                                } else if (round != null) {
                                    Text(
                                        stringResource(R.string.amelia_speed_solo, AmeliaSpeed.format(speed)),
                                        color = Brand.Sky, style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.amelia_speed_measure)) },
                            enabled = canMeasure && location.guid in targets,
                            onClick = { menu = false; onMeasureSpeed(location.guid) },
                        )
                    }
                }
            }
        }
    }
}

/** 1.6.1: one line under the name: "✓ работает у вашего оператора" or "⚠ у вашего оператора режут". */
@Composable
private fun OperatorMark(mark: AmeliaHints.Mark?) {
    val (text, color) = when (mark) {
        AmeliaHints.Mark.GOOD -> R.string.amelia_operator_good to Brand.Green
        AmeliaHints.Mark.BAD -> R.string.amelia_operator_bad to Brand.Amber
        null -> return
    }
    Text(
        stringResource(text),
        color = color,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 1.6.1: "Пометки — по проверкам других абонентов MTS, моб. сеть" (grey, above the list). */
@Composable
private fun OperatorNoteLine(note: OperatorNote, modifier: Modifier = Modifier) {
    val who = note.operator ?: stringResource(R.string.amelia_operator_yours)
    val net = when (note.net) {
        AmeliaNetwork.NET_MOBILE -> stringResource(R.string.amelia_net_mobile)
        AmeliaNetwork.NET_WIFI -> stringResource(R.string.amelia_net_wifi)
        else -> null
    }
    Text(
        if (net != null) stringResource(R.string.amelia_operator_note, who, net) else stringResource(R.string.amelia_operator_note_short, who),
        color = Brand.Muted,
        style = MaterialTheme.typography.labelSmall,
        modifier = modifier,
    )
}

/** "≈ 48 Мбит/с" from a speed test in the last 24 h, or "замеряю…" while it runs. */
@Composable
private fun SpeedBadge(mbps: Double?, testing: Boolean) {
    when {
        testing -> Text(stringResource(R.string.amelia_speed_testing), color = Brand.Muted, style = MaterialTheme.typography.labelSmall)
        mbps != null -> Text(
            stringResource(R.string.amelia_speed_value, AmeliaSpeed.format(mbps)),
            color = Brand.Muted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
// ---- Bot actions -----------------------------------------------------------------------------

/** [dot]: 1.8.0, something new behind the tile (an unread answer of support). */
private class ActionItem(val emoji: String, val label: Int, val dot: Boolean = false, val onClick: () -> Unit)

@Composable
private fun ActionGrid(
    onAction: (BotScreen) -> Unit,
    onPay: () -> Unit,
    onNotWorking: () -> Unit,
    onGroup: () -> Unit,
    onSupport: () -> Unit,
    supportDot: Boolean,
) {
    val items = listOf(
        ActionItem("💳", R.string.amelia_act_pay, onClick = onPay),
        ActionItem("🎁", R.string.amelia_act_referral) { onAction(BotScreen.REFERRAL) },
        ActionItem("🩺", R.string.amelia_act_not_working, onClick = onNotWorking),
        ActionItem("💬", R.string.amelia_act_support, dot = supportDot, onClick = onSupport),
        ActionItem("❓", R.string.amelia_act_help) { onAction(BotScreen.HELP) },
        ActionItem("📢", R.string.amelia_act_group, onClick = onGroup),
    )
    val newAnswer = stringResource(R.string.amelia_support_unread)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { item ->
                    Glass(Modifier.weight(1f), onClick = item.onClick) {
                        Box(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp, horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(item.emoji, fontSize = 24.sp)
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    stringResource(item.label),
                                    color = Brand.Text,
                                    style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                )
                            }
                            if (item.dot) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .size(10.dp)
                                        .background(Brand.Red, CircleShape)
                                        .semantics { contentDescription = newAnswer },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---- Update and about ------------------------------------------------------------------------

/** 1.3.1: "Обновление X готово — установить" once the APK is downloaded (e.g. on Wi-Fi in the background). */
private fun updateTitle(state: AmeliaUiState, required: Boolean): Int = when {
    required -> R.string.amelia_update_required_title
    state.updateApkPath != null -> R.string.amelia_update_ready
    else -> R.string.amelia_update_available
}

/** Download progress, then "Install"; or "Download" before that. */
@Composable
private fun UpdateActions(state: AmeliaUiState, updates: UpdateCallbacks) {
    val progress = state.updateProgress
    val apk = state.updateApkPath
    val colors = ButtonDefaults.buttonColors(containerColor = Brand.Sky, contentColor = Brand.Night)
    when {
        progress != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (progress >= 0) {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.amelia_update_downloading, progress), color = Brand.Muted)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.amelia_update_downloading_unknown), color = Brand.Muted)
            }
        }
        // 1.5.1: one install at a time; the button waits for the running one
        state.installing -> Button(onClick = {}, enabled = false, colors = colors) {
            Text(stringResource(R.string.amelia_update_installing))
        }
        // 1.5.4: what Android will ask, so nobody taps "Отмена" out of fear (also after a cancel)
        apk != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.amelia_update_install_hint), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
            Button(onClick = { updates.onInstall(apk) }, colors = colors) {
                Text(stringResource(R.string.amelia_update_install))
            }
        }
        else -> Button(onClick = updates.onDownload, colors = colors) {
            // on mobile data people see how much it costs before downloading
            Text(
                state.updateSize?.let { stringResource(R.string.amelia_update_download_size, AmeliaFormat.megabytes(it)) }
                    ?: stringResource(R.string.amelia_update_download),
            )
        }
    }
}

@Composable
private fun UpdateCard(state: AmeliaUiState, updates: UpdateCallbacks) {
    val v = state.update ?: return
    Glass(Modifier.fillMaxWidth(), tint = Color(0x3359ABFF)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(updateTitle(state, required = false), v.versionName ?: v.versionCode.toString()),
                color = Brand.Text,
                style = MaterialTheme.typography.titleSmall,
            )
            v.notes?.takeIf { it.isNotBlank() }?.let { Text(it, color = Brand.Muted, style = MaterialTheme.typography.bodySmall) }
            UpdateActions(state, updates)
        }
    }
}

/**
 * New version window. With [onLater] == null (required update) it has no "Later" button and
 * cannot be closed by back or a tap outside.
 */
@Composable
private fun UpdateDialog(state: AmeliaUiState, updates: UpdateCallbacks, onLater: (() -> Unit)?) {
    val v = state.update ?: return
    val name = v.versionName ?: v.versionCode.toString()
    AlertDialog(
        onDismissRequest = { onLater?.invoke() },
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = onLater != null,
            dismissOnClickOutside = onLater != null,
        ),
        icon = { AppMark(56) },
        title = {
            Text(
                stringResource(
                    updateTitle(state, required = onLater == null),
                    name,
                ),
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onLater == null) Text(stringResource(R.string.amelia_update_required_text))
                v.notes?.takeIf { it.isNotBlank() }?.let { Text(it, color = Brand.Muted) }
                UpdateActions(state, updates)
            }
        },
        confirmButton = {},
        dismissButton = {
            if (onLater != null) {
                TextButton(onClick = onLater) { Text(stringResource(R.string.amelia_update_later)) }
            }
        },
    )
}

// ---- Session traffic -------------------------------------------------------------------------

/** Traffic and time since the VPN was turned on; reported by the daemon every few seconds. */
@Composable
private fun TrafficPanel(t: AmeliaDaemon.Traffic) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(t.startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    Glass(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                stringResource(R.string.amelia_traffic_session, formatBytes(t.down), formatBytes(t.up)),
                color = Brand.Text,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(R.string.amelia_traffic_speed, formatBytes(t.downSpeed), formatBytes(t.upSpeed)) +
                    "   ·   " + stringResource(R.string.amelia_traffic_duration, AmeliaFormat.duration(now - t.startedAt)),
                color = Brand.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// ---- Settings --------------------------------------------------------------------------------

@Composable
private fun SettingsScreen(
    state: AmeliaUiState,
    updates: UpdateCallbacks,
    settings: SettingsCallbacks,
    extra: ExtraCallbacks,
    onAbout: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenJournal: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(stringResource(R.string.amelia_settings), onBack)

        SettingsSubscriptionSection(state, settings, extra)
        SettingsAppsSection(state, onOpenApps)
        SettingsBootSection(state, extra)
        SettingsBatterySection(state, extra)
        SettingsAutoSwitchSection(state, extra, onOpenJournal)
        SettingsUpdateSection(state, updates, onAbout)
        SettingsBypassSection(state, settings)
        SiteRulesSection(state, settings.onSetSiteRule, settings.onReloadSiteRules)
        SettingsProbeSection(state, extra)
        SettingsCrashSection(state, extra)
        TextButton(onClick = extra.onStartReport) {
            Text(stringResource(R.string.amelia_menu_report), color = Brand.Sky)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, color = Brand.Sky, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
}

/** When the locations were last downloaded, and a button to do it now. */
@Composable
private fun SettingsSubscriptionSection(state: AmeliaUiState, settings: SettingsCallbacks, extra: ExtraCallbacks) {
    Glass(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.amelia_settings_account))
            Text(
                if (state.subUpdatedAt > 0) {
                    stringResource(R.string.amelia_settings_sub_updated, AmeliaFormat.dateTime(state.subUpdatedAt))
                } else {
                    stringResource(R.string.amelia_settings_sub_never)
                },
                color = Brand.Text,
                style = MaterialTheme.typography.bodyMedium,
            )
            GradientButton(
                text = stringResource(R.string.amelia_settings_sub_refresh),
                enabled = !state.busy,
                busy = state.busy,
                onClick = settings.onRefreshSubscription,
            )
            // 1.5.7: the site (cabinet, payment without Telegram, gift); "Продлить" as on the main screen
            TextButton(onClick = extra.onCabinet) { Text(stringResource(R.string.amelia_site_cabinet), color = Brand.Sky) }
            TextButton(onClick = extra.onRenew) { Text(stringResource(R.string.amelia_site_renew), color = Brand.Sky) }
            TextButton(onClick = extra.onPayOnSite) { Text(stringResource(R.string.amelia_site_pay), color = Brand.Muted) }
            TextButton(onClick = extra.onGift) { Text(stringResource(R.string.amelia_site_gift), color = Brand.Sky) }
        }
    }
}

/** Current version, last check, and updating right from here. */
@Composable
private fun SettingsUpdateSection(state: AmeliaUiState, updates: UpdateCallbacks, onAbout: () -> Unit) {
    Glass(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.amelia_settings_app))
            Text(
                stringResource(R.string.amelia_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                color = Brand.Text,
                style = MaterialTheme.typography.titleMedium,
            )
            val v = state.update
            if (v != null) {
                Text(
                    stringResource(
                        updateTitle(state, required = state.updateRequired),
                        v.versionName ?: v.versionCode.toString(),
                    ),
                    color = Brand.Text,
                )
                v.notes?.takeIf { it.isNotBlank() }?.let { Text(it, color = Brand.Muted, style = MaterialTheme.typography.bodySmall) }
                UpdateActions(state, updates)
            } else {
                Text(
                    if (state.lastUpdateCheck > 0) {
                        stringResource(R.string.amelia_settings_up_to_date) + " · " +
                            stringResource(R.string.amelia_settings_last_check, AmeliaFormat.dateTime(state.lastUpdateCheck))
                    } else {
                        stringResource(R.string.amelia_settings_never_checked)
                    },
                    color = Brand.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                GradientButton(
                    text = stringResource(R.string.amelia_menu_check_update),
                    enabled = !state.updateChecking,
                    busy = state.updateChecking,
                    onClick = updates.onCheck,
                )
            }
            TextButton(onClick = onAbout) { Text(stringResource(R.string.amelia_menu_about), color = Brand.Sky) }
        }
    }
}

/** What goes around the VPN, and a checker for any site or address. */
@Composable
internal fun SettingsBypassSection(state: AmeliaUiState, settings: SettingsCallbacks) {
    var input by rememberSaveable { mutableStateOf("") }
    Glass(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.amelia_bypass_title))
            Text(stringResource(R.string.amelia_bypass_text), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
            val geo = state.geoInfo
            Text(
                if (geo != null && geo.sites > 0) {
                    stringResource(
                        R.string.amelia_bypass_geo, geo.sites, geo.networks,
                        if (geo.updatedAt > 0) AmeliaFormat.dateTime(geo.updatedAt) else "—",
                    )
                } else {
                    stringResource(R.string.amelia_bypass_geo_missing)
                },
                color = Brand.Text,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(R.string.amelia_bypass_direct_list, AmeliaRouting.DIRECT_SITES.joinToString(", ")),
                color = Brand.Text,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(stringResource(R.string.amelia_bypass_local), color = Brand.Text, style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(R.string.amelia_bypass_vpn_list, AmeliaRouting.PROXY_SITES.joinToString(", ")),
                color = Brand.Text,
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(4.dp))
            SectionTitle(stringResource(R.string.amelia_route_title))
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.amelia_route_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { if (input.isNotBlank() && !state.routeChecking && !state.siteRulesBusy) settings.onCheckRoute(input) },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Brand.Sky,
                    unfocusedBorderColor = Brand.GlassBorder,
                    focusedLabelColor = Brand.Sky,
                    cursorColor = Brand.Sky,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            GradientButton(
                text = stringResource(R.string.amelia_route_check),
                enabled = input.isNotBlank() && !state.routeChecking && !state.siteRulesBusy,
                busy = state.routeChecking && state.routeCheck == null,
                onClick = { settings.onCheckRoute(input) },
            )
            state.routeCheck?.let { result ->
                RouteResult(result, state.routeDirectMs, state.routeChecking)
                result.siteRuleDomain?.let { domain ->
                    val enabled = state.siteRulesReady && !state.siteRulesBusy
                    TextButton(onClick = { settings.onSetSiteRule(domain, true) }, enabled = enabled) {
                        Text(stringResource(R.string.amelia_route_set_vpn, domain))
                    }
                    TextButton(onClick = { settings.onSetSiteRule(domain, false) }, enabled = enabled) {
                        Text(stringResource(R.string.amelia_route_set_direct, domain))
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteResult(r: AmeliaRouteCheck.Result, directMs: Long?, checking: Boolean) {
    if (r.route == null) {
        val message = if (r.reason == AmeliaRouteCheck.Reason.BAD_INPUT) {
            R.string.amelia_reason_bad_input
        } else {
            R.string.amelia_route_unavailable
        }
        Text(stringResource(message), color = Brand.Amber)
        return
    }
    val direct = r.route == AmeliaRouteCheck.Route.DIRECT
    Glass(Modifier.fillMaxWidth(), tint = if (direct) Color(0x333DDC97) else Color(0x3359ABFF)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(
                    R.string.amelia_route_local_result, r.host,
                    stringResource(if (direct) R.string.amelia_route_direct else R.string.amelia_route_vpn),
                ),
                color = if (direct) Brand.Green else Brand.Sky,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val rule = r.rule.orEmpty()
            Text(
                when (r.reason) {
                    AmeliaRouteCheck.Reason.PERSONAL -> stringResource(R.string.amelia_reason_personal, rule)
                    AmeliaRouteCheck.Reason.PROXY_SITE -> stringResource(R.string.amelia_reason_proxy_site, rule)
                    AmeliaRouteCheck.Reason.DIRECT_SITE -> stringResource(R.string.amelia_reason_direct_site, rule)
                    AmeliaRouteCheck.Reason.RU_SITE -> stringResource(R.string.amelia_reason_ru_site, rule)
                    AmeliaRouteCheck.Reason.LOCAL_NETWORK -> stringResource(R.string.amelia_reason_local, rule)
                    AmeliaRouteCheck.Reason.RU_IP -> stringResource(R.string.amelia_reason_ru_ip, rule)
                    AmeliaRouteCheck.Reason.PROXY_IP -> stringResource(R.string.amelia_route_proxy_ip, rule)
                    AmeliaRouteCheck.Reason.DIRECT_IP -> stringResource(R.string.amelia_route_direct_ip, rule)
                    AmeliaRouteCheck.Reason.DEFAULT -> stringResource(R.string.amelia_reason_default)
                    AmeliaRouteCheck.Reason.UNAVAILABLE -> stringResource(R.string.amelia_route_unavailable)
                    AmeliaRouteCheck.Reason.BAD_INPUT -> stringResource(R.string.amelia_reason_bad_input)
                } + (r.ip?.let { " · " + stringResource(R.string.amelia_route_resolved, it) } ?: ""),
                color = Brand.Text,
                style = MaterialTheme.typography.bodySmall,
            )
            if (direct) {
                when {
                    directMs == null && checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    directMs != null && directMs >= 0 ->
                        Text(stringResource(R.string.amelia_route_direct_ok, directMs.toInt()), color = Brand.Green)
                    directMs != null ->
                        Text(stringResource(R.string.amelia_route_direct_fail), color = Brand.Amber)
                }
            }
        }
    }
}
