package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.R
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes

enum class Tab(val label: String, val icon: ImageVector) {
    CAR("Car", Symbols.car),
    LIVE("Live", Symbols.live),
    TOOLS("Tools", Symbols.tools),
    LOGS("Logs", Symbols.logs),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.CAR) }
    // A test opened from a code leads back to the codes.
    var openedFromCar by rememberSaveable { mutableStateOf(false) }
    var showConnection by rememberSaveable { mutableStateOf(false) }
    val state by vm.session.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.connection.maybeAutoConnect() }
    // Close the connection sheet once connected.
    LaunchedEffect(state is SessionState.Ready) { if (state is SessionState.Ready) showConnection = false }

    // A phone on its side has no height to give away: there the tabs stand at the side.
    val low = isLow()
    val select = { t: Tab ->
        if (t != Tab.TOOLS) vm.leaveTools()
        tab = t
        openedFromCar = false
    }
    Scaffold(
        containerColor = Palette.bg,
        topBar = { TopBar(vm, state, onConnection = { showConnection = true }) },
        bottomBar = { if (!low) BottomTabs(tab, select) },
    ) { pad ->
        Row(Modifier.fillMaxSize().padding(pad)) {
            if (low) SideTabs(tab, select)
            Box(Modifier.weight(1f).fillMaxHeight()) {
                when (tab) {
                    Tab.CAR -> CarTab(vm, onConnect = { showConnection = true }, onTool = { vm.open(it); openedFromCar = true; tab = Tab.TOOLS })
                    Tab.LIVE -> LiveScreen(vm, onConnect = { showConnection = true })
                    Tab.TOOLS -> ToolsScreen(vm, onConnect = { showConnection = true }, onClosed = { if (openedFromCar) { openedFromCar = false; tab = Tab.CAR } })
                    Tab.LOGS -> LogScreen(vm)
                }
            }
        }
    }

    ClearDialog(vm)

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

/** A window without much height, such as a phone on its side. */
@Composable
fun isLow(): Boolean = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp

@Composable
private fun BottomTabs(tab: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = Palette.card, tonalElevation = 0.dp) {
        Tab.entries.forEach { t ->
            NavigationBarItem(
                selected = tab == t, onClick = { onSelect(t) }, icon = { Icon(t.icon, contentDescription = null, Modifier.size(26.dp)) }, label = { Text(t.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Palette.ink, selectedTextColor = Palette.ink, indicatorColor = Palette.accent.copy(alpha = 0.35f),
                    unselectedIconColor = Palette.muted, unselectedTextColor = Palette.muted,
                ),
            )
        }
    }
}

@Composable
private fun SideTabs(tab: Tab, onSelect: (Tab) -> Unit) {
    NavigationRail(containerColor = Palette.card, windowInsets = WindowInsets(0)) {
        Tab.entries.forEach { t ->
            NavigationRailItem(
                selected = tab == t, onClick = { onSelect(t) }, icon = { Icon(t.icon, contentDescription = null, Modifier.size(26.dp)) }, label = { Text(t.label) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = Palette.ink, selectedTextColor = Palette.ink, indicatorColor = Palette.accent.copy(alpha = 0.35f),
                    unselectedIconColor = Palette.muted, unselectedTextColor = Palette.muted,
                ),
            )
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
        is SessionState.Ready -> Palette.ok to state.info.voltage.ifBlank { "Connected" } + if (state.info.simulated) " · Demo" else ""
        is SessionState.Failed -> Palette.bad to "Not connected"
    }
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().background(Palette.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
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
                val year = engine.vin?.let(ObdService::modelYear)
                engine.vin?.let { Makes.brand(it) }?.takeIf { it != Brand.OTHER }?.let { listOfNotNull(year?.toString(), it.label).joinToString(" ") }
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
            FitText(text, 14.sp, Modifier.widthIn(max = 120.dp))
        }
    }
    // A running module scan shows on every tab as a hairline, so it is never forgotten.
    val p = scan.fraction
    if (scan.busy != null) {
        if (p != null) {
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Palette.accent, trackColor = Palette.card)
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
