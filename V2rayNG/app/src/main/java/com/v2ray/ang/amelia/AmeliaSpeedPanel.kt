package com.v2ray.ang.amelia

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.v2ray.ang.R
import kotlinx.coroutines.delay
import java.util.Date

/** Labels distinguish duplicate names on screen. Every operation still uses the GUID. */
internal fun speedLabels(locations: List<AmeliaManager.Location>): Map<String, String> {
    val distinct = locations.distinctBy { it.guid }
    val counts = distinct.groupingBy { it.name }.eachCount()
    val seen = mutableMapOf<String, Int>()
    return distinct.associate { location ->
        val name = location.name
        val number = seen.getOrDefault(name, 0) + 1
        seen[name] = number
        location.guid to if (counts[name] == 1) name else "$name · $number"
    }
}

@Composable
internal fun SpeedPlanDialog(
    initial: AmeliaSpeed.Plan,
    state: AmeliaUiState,
    canTest: Boolean,
    onStart: (AmeliaSpeed.Plan) -> Unit,
    onDismiss: () -> Unit,
) {
    var plan by remember(initial) { mutableStateOf(initial) }
    val labels = remember(initial) { speedLabels(initial.locations) }
    val selectedGuids = remember(plan.selected) { plan.selected.toSet() }
    val unchanged = initial.validFor(state)
    val title = when {
        initial.continuing -> R.string.amelia_speed_resume
        initial.previous != null -> R.string.amelia_speed_retry
        else -> R.string.amelia_speed_all
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = Brand.Navy, contentColor = Brand.Text,
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    item {
                        Text(
                            stringResource(title), style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
                        )
                        if (!initial.continuing) {
                            Column(Modifier.selectableGroup()) {
                                AmeliaSpeed.Mode.entries.forEach { mode ->
                                    val selected = mode == plan.mode
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .selectable(selected, role = Role.RadioButton) { plan = plan.copy(mode = mode) },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 10.dp))
                                        Text(stringResource(mode.label(), mode.megabytes))
                                    }
                                }
                            }
                        } else {
                            Text(stringResource(plan.mode.label(), plan.mode.megabytes))
                        }
                        if (plan.mode == AmeliaSpeed.Mode.QUICK) {
                            Text(stringResource(R.string.amelia_speed_preview), color = Brand.Amber)
                        }
                        Text(
                            stringResource(R.string.amelia_speed_notice), color = Brand.Muted,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp),
                        )
                        if (!initial.continuing) {
                            val all = plan.selected.size == initial.selected.size
                            TextButton(onClick = { plan = plan.copy(selected = if (all) emptyList() else initial.selected) }) {
                                Text(stringResource(if (all) R.string.amelia_speed_clear else R.string.amelia_speed_select_all))
                            }
                        }
                    }
                    items(initial.selected, key = { it }) { guid ->
                        val checked = guid in selectedGuids
                        val toggle = if (initial.continuing) Modifier else Modifier.toggleable(checked, role = Role.Checkbox) { include ->
                            plan = plan.copy(selected = initial.selected.filter { if (it == guid) include else it in selectedGuids })
                        }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).then(toggle),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!initial.continuing) Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 10.dp))
                            Text(labels.getValue(guid), modifier = Modifier.weight(1f))
                        }
                    }
                }
                val estimate = when {
                    state.speedLink == null -> stringResource(R.string.amelia_speed_offline)
                    !unchanged -> stringResource(R.string.amelia_speed_changed)
                    else -> stringResource(
                        if (state.speedLink.metered) R.string.amelia_speed_mobile else R.string.amelia_speed_total,
                        plan.selected.size, plan.megabytes,
                    )
                }
                Text(
                    estimate, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    color = if (!unchanged || state.speedLink?.metered == true) Brand.Amber else Brand.Sky,
                    modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.amelia_speed_cancel))
                    }
                    Button(
                        onClick = { onStart(plan) }, modifier = Modifier.weight(1f),
                        enabled = canTest && unchanged && plan.selected.isNotEmpty(),
                    ) { Text(stringResource(R.string.amelia_speed_start)) }
                }
            }
        }
    }
}

private fun AmeliaSpeed.Mode.label() =
    if (this == AmeliaSpeed.Mode.QUICK) R.string.amelia_speed_quick else R.string.amelia_speed_normal

@Composable
internal fun SpeedResults(
    state: AmeliaUiState,
    round: AmeliaSpeed.Round,
    labels: Map<String, String>,
    canTest: Boolean,
    onPlan: (AmeliaSpeed.Plan) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Brand.Glass, RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (round.stale) {
            Text(stringResource(R.string.amelia_speed_changed), color = Brand.Amber)
            TextButton(
                enabled = canTest && AmeliaSpeed.targets(state.locations).isNotEmpty(),
                onClick = { onPlan(AmeliaSpeed.Plan(state.locations, state.speedLink, AmeliaSpeed.targets(state.locations), revision = state.speedRevision)) },
            ) { Text(stringResource(R.string.amelia_speed_new)) }
        }
        val current = round.current
        val status = when {
            current != null -> stringResource(
                R.string.amelia_speed_progress, round.results.size + 1, round.targets.size, labels[current].orEmpty(),
            )
            else -> stringResource(
                if (round.stopped) R.string.amelia_speed_stopped else R.string.amelia_speed_done,
                round.results.size, round.targets.size,
            )
        }
        Text(
            status, color = Brand.Text, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Text(
            stringResource(R.string.amelia_speed_success, round.successful),
            color = Brand.Muted, style = MaterialTheme.typography.bodyMedium,
        )
        if (round.finished && round.successful == 0) {
            Text(stringResource(R.string.amelia_speed_none), color = Brand.Amber)
        }
        if (current != null) {
            LinearProgressIndicator(
                progress = { round.results.size.toFloat() / round.targets.size },
                color = Brand.Sky, trackColor = Brand.Glass, modifier = Modifier.fillMaxWidth(),
            )
        }
        if (round.mode == AmeliaSpeed.Mode.QUICK) {
            Text(stringResource(R.string.amelia_speed_preview), color = Brand.Amber, style = MaterialTheme.typography.labelLarge)
        }
        if (round.leaders.isNotEmpty()) {
            Text(
                stringResource(R.string.amelia_speed_top), color = Brand.Text, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            val context = LocalContext.current
            val clock = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
            round.leaders.forEachIndexed { index, guid ->
                val ping = state.speedPings[guid]
                var now by remember(guid, ping) { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(guid, ping) {
                    if (ping?.fresh(now) != null) {
                        delay((ping.at + AmeliaChecks.FRESH_MS - System.currentTimeMillis() + 1).coerceAtLeast(1))
                        now = System.currentTimeMillis()
                    }
                }
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 3.dp)) {
                    val name = labels[guid].orEmpty()
                    val title = if (guid == state.selectedGuid) stringResource(R.string.amelia_speed_current, name) else name
                    Text("${index + 1}. $title", color = Brand.Text, fontWeight = FontWeight.SemiBold)
                    val value = stringResource(R.string.amelia_speed_value, AmeliaSpeed.format(round.measured.getValue(guid)))
                    val time = round.times[guid]?.let { clock.format(Date(it)) }
                    val delay = ping?.fresh(now)?.let { stringResource(R.string.amelia_speed_ping, it.toInt()) }
                    Text(
                        listOfNotNull(value, time, delay).joinToString("  ·  "),
                        color = if (index == 0) Brand.Green else Brand.Sky, style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (round.close) Text(stringResource(R.string.amelia_speed_close), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (round.resume.isNotEmpty() || round.retry.isNotEmpty()) {
            TextButton(
                enabled = canTest,
                onClick = {
                    val selected = if (round.stopped) round.resume else round.retry
                    onPlan(AmeliaSpeed.Plan(state.locations, state.speedLink, selected, round.mode, round, state.speedRevision))
                },
            ) {
                Text(stringResource(if (round.stopped) R.string.amelia_speed_resume else R.string.amelia_speed_retry))
            }
        }
    }
}
