package io.github.gustavotm7.obd

import android.content.Context

/** The app as the tests start it: metric, wherever the computer that runs them stands. */
class TestApp : ObdApp() {
    override fun onCreate() {
        getSharedPreferences("obd", Context.MODE_PRIVATE).edit().putString("units", "METRIC").commit()
        super.onCreate()
    }
}
