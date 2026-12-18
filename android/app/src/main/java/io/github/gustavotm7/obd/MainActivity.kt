package io.github.gustavotm7.obd

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.gustavotm7.obd.ui.AppScaffold
import io.github.gustavotm7.obd.ui.MainViewModel
import io.github.gustavotm7.obd.ui.ObdTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObdTheme { AppScaffold(vm) }
        }
    }
}
