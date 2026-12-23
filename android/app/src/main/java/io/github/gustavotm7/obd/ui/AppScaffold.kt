package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.R
import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes

enum class Tab(val label: String, val icon: ImageVector) {
    OVERVIEW("Overview", Icons.Filled.Home),
    CODES("Codes", Icons.Filled.Warning),
    LIVE("Live", Icons.AutoMirrored.Filled.List),
    TOOLS("Tools", Icons.Filled.Build),
    LOGS("Logs", Icons.Filled.DateRange),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    var showConnection by rememberSaveable { mutableStateOf(false) }
    val state by vm.session.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.connection.maybeAutoConnect() }
    // Close the connection sheet once connected.
    LaunchedEffect(state is SessionState.Ready) { if (state is SessionState.Ready) showConnection = false }

    Scaffold(
        containerColor = Palette.bg,
        topBar = { TopBar(vm, state, onConnection = { showConnection = true }) },
        bottomBar = {
            NavigationBar(containerColor = Palette.card, tonalElevation = 0.dp) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Palette.ink,
                            selectedTextColor = Palette.ink,
                            indicatorColor = Palette.accent.copy(alpha = 0.35f),
                            unselectedIconColor = Palette.muted,
                            unselectedTextColor = Palette.muted,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                Tab.OVERVIEW -> OverviewScreen(
                    vm,
                    onConnect = { showConnection = true },
                    onScan = { tab = Tab.CODES; vm.diag.scan() },
                    onCodes = { tab = Tab.CODES },
                    onLive = { tab = Tab.LIVE },
                    onPrePurchase = { tab = Tab.TOOLS; vm.workflows.start(WorkflowId.PRE_PURCHASE) },
                    onWheels = { tab = Tab.TOOLS; vm.openTool(ToolId.WHEELS) },
                )
                Tab.CODES -> CodesScreen(vm, onConnect = { showConnection = true })
                Tab.LIVE -> LiveScreen(vm, onConnect = { showConnection = true })
                Tab.TOOLS -> ToolsScreen(vm, onConnect = { showConnection = true })
                Tab.LOGS -> LogScreen(vm)
            }
        }
    }

    if (showConnection) {
        ModalBottomSheet(
            onDismissRequest = { showConnection = false },
            sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true), // the replacement API is new; this one is stable
            containerColor = Palette.bg,
        ) {
            ConnectScreen(vm, onConnected = { showConnection = false })
        }
    }
}

/** Vehicle on the left, connection state on the right; tapping it opens the connection sheet. */
@Composable
private fun TopBar(vm: MainViewModel, state: SessionState, onConnection: () -> Unit) {
    val (dot, text) = when (state) {
        SessionState.Disconnected -> Palette.muted to "Connect"
        is SessionState.Connecting -> Palette.warn to "Connecting…"
        is SessionState.Initialising -> Palette.warn to "Initialising…"
        is SessionState.Ready -> Palette.ok to listOf(state.info.voltage, state.info.transport.substringBefore(" (")).filter { it.isNotBlank() }.joinToString(" · ")
        is SessionState.Failed -> Palette.bad to "Not connected"
    }
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().background(Palette.bg).statusBarsPadding()) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // App mark and name: small and always in the same place, so they cost no screen height.
        AppMark(Modifier.size(26.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "OBD BENCH", style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            val title = if (vm.profile.generic) {
                engine.vin?.let { Makes.brand(it) }?.takeIf { it != Brand.OTHER }?.label
                    ?: "Any OBD-II car"
            } else {
                vm.profile.displayName
            }
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Palette.card)
                .clickable(onClick = onConnection)
                .heightIn(min = 40.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp))
        }
    }
    // A running module scan shows on every tab as a hairline, so it is never forgotten.
    val p = scan.progress
    if (scan.busy != null) {
        if (p != null && p.total > 0) {
            LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Palette.accent, trackColor = Palette.card)
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Palette.accent, trackColor = Palette.card)
        }
    } else {
        Spacer(Modifier.height(2.dp))
    }
    }
}

/** The launcher icon, cropped to its visible part, for the top bar. */
@Composable
fun AppMark(modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(7.dp))) {
        val crop = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }
        Image(
            painterResource(R.drawable.ic_launcher_background), null, crop,
        )
        Image(
            painterResource(R.drawable.ic_launcher_foreground), null, crop,
        )
    }
}
