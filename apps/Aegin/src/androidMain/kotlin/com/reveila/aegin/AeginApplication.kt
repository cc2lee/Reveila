package com.reveila.aegin

import android.app.Application
import android.util.Log
import androidx.work.Configuration

/**
 * Custom [Application] providing on-demand WorkManager configuration so Jetpack App Startup
 * does not initialize Room/SQLite/JobScheduler synchronously on the main thread at cold launch.
 */
class AeginApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(Log.INFO)
            .build()
}
