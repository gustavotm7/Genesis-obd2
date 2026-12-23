package io.github.gustavotm7.obd.control

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An on/off setting that is saved at once and can be observed by the UI. */
class PrefToggle(private val prefs: SharedPreferences, private val key: String, default: Boolean) {
    private val _on = MutableStateFlow(prefs.getBoolean(key, default))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    fun set(v: Boolean) {
        prefs.edit().putBoolean(key, v).apply()
        _on.value = v
    }
}
