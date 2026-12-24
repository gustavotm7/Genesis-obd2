package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.SessionState

/** Tools: the grid, or the guided test or instrument that is open. */
@Composable
fun ToolsScreen(vm: MainViewModel, onConnect: () -> Unit, onClosed: () -> Unit) {
    val page by vm.tool.collectAsStateWithLifecycle()
    val running by vm.workflows.running.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val close = { vm.closeTool(); onClosed() }
    BackHandler(enabled = page != null || running != null, onBack = close)

    val test = running
    val open = page
    when {
        test != null -> WorkflowScreen(test.workflow, Tools.of(test.id), onClose = close, onRestart = { vm.workflows.start(test.id) })
        open != null -> Column(Modifier.fillMaxSize()) {
            val t = Tools.of(open)
            BackRow("‹ Tools", t.label, t.help, close)
            ToolPage(open, vm, onConnect)
        }
        else -> ToolGrid(vm.tools()) { t -> if (t.test != null && !connected) onConnect() else vm.open(t) }
    }
}

@Composable
private fun ToolPage(id: ToolId, vm: MainViewModel, onConnect: () -> Unit) = when (id) {
    ToolId.WHEELS -> WheelsScreen(vm, onGoConnect = onConnect)
    ToolId.PERFORMANCE -> PerformanceScreen(vm, onGoConnect = onConnect)
    ToolId.TERMINAL -> TerminalScreen(vm)
    ToolId.EXPLORER -> ExplorerScreen(vm)
    ToolId.MONITORS -> MonitorTestsScreen(vm, onConnect)
    ToolId.CUSTOM_PIDS -> CustomPidsScreen(vm, onConnect)
    ToolId.CAR_RECORD -> CarRecordScreen(vm, onConnect)
    ToolId.FINDER -> ValueFinderScreen(vm, onConnect)
    ToolId.CAPTURE -> CaptureScreen(vm, onConnect)
    ToolId.LINK -> LinkSpeedScreen(vm, onConnect)
    ToolId.TRACK -> TrackScreen(vm)
    ToolId.PROCEDURES -> if (BuildConfig.DEBUG) ProceduresScreen(vm, onConnect) else Unit
}

private val GAP = 6.dp

/** Every tool on one page, always in the same place, by the ECU it is about. */
@Composable
internal fun ToolGrid(tools: List<Tool>, onOpen: (Tool) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = tileColumns(maxWidth - 32.dp, 116.dp, atLeast = 3, atMost = 6)
        val width = (maxWidth - 32.dp - GAP * (columns - 1)) / columns
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(GAP)) {
            for (line in sideBySide(tools.groupBy { it.group }.toList(), columns)) {
                Row(horizontalArrangement = Arrangement.spacedBy(GAP)) { line.forEach { (group, list) -> Group(group, list, columns, width, onOpen) } }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Small groups share a line, so that no line is left half empty. */
private fun sideBySide(groups: List<Pair<ToolGroup, List<Tool>>>, columns: Int): List<List<Pair<ToolGroup, List<Tool>>>> {
    val lines = mutableListOf<MutableList<Pair<ToolGroup, List<Tool>>>>()
    for (g in groups) {
        val line = lines.lastOrNull()
        if (line != null && line.sumOf { it.second.size } + g.second.size <= columns) line += g else lines += mutableListOf(g)
    }
    return lines
}

@Composable
private fun Group(group: ToolGroup, tools: List<Tool>, columns: Int, width: Dp, onOpen: (Tool) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(group.symbol, null, Modifier.size(16.dp), tint = Palette.muted)
            Spacer(Modifier.width(6.dp))
            Text(group.title, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        }
        tools.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(GAP)) { row.forEach { t -> ToolTile(t, Modifier.width(width)) { onOpen(t) } } }
        }
    }
}

@Composable
private fun ToolTile(t: Tool, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).background(Palette.card).clickable(role = Role.Button, onClick = onClick).heightIn(min = 68.dp).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(t.symbol, null, Modifier.size(30.dp), tint = Palette.ink)
        FitText(t.label, 14.sp)
    }
}
