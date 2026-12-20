package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState

enum class Tab(val label: String, val icon: ImageVector) {
    CONNECT("Connect", Icons.Filled.Settings),
    WHEELS("Wheels", Icons.Filled.Refresh),
    DIAG("Diag", Icons.Filled.Warning),
    TERMINAL("Terminal", Icons.Filled.Build),
    LOG("Log", Icons.Filled.Info),
}

@Composable
fun AppScaffold(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.CONNECT) }
    val state by vm.session.state.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = Palette.bg,
        topBar = { StatusBar(state) },
        bottomBar = {
            NavigationBar(containerColor = Palette.card) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                Tab.CONNECT -> ConnectScreen(vm, onConnected = { tab = Tab.WHEELS })
                Tab.WHEELS -> WheelsScreen(vm, onGoConnect = { tab = Tab.CONNECT })
                Tab.DIAG -> DiagScreen(vm, onGoConnect = { tab = Tab.CONNECT })
                Tab.TERMINAL -> TerminalScreen(vm)
                Tab.LOG -> LogScreen(vm)
            }
        }
    }
}

@Composable
private fun StatusBar(state: SessionState) {
    val (color, text) = when (state) {
        SessionState.Disconnected -> Palette.muted to "Not connected"
        is SessionState.Connecting -> Palette.warn to "Connecting · ${state.label}"
        is SessionState.Initialising -> Palette.warn to state.step
        is SessionState.Ready -> Palette.ok to "${state.info.version} · ${state.info.transport}"
        is SessionState.Failed -> Palette.bad to state.message
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Palette.card)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
