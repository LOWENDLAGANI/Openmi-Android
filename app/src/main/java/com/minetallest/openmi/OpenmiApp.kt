package com.minetallest.openmi

import android.app.Application
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.data.OpenmiApi
import com.minetallest.openmi.data.SettingsStore
import com.minetallest.openmi.termux.OpenmiBootstrapManager
import com.minetallest.openmi.termux.OpenmiPaths
import com.minetallest.openmi.termux.OpenmiShellEngine
import com.minetallest.openmi.update.OpenmiUpdater

class OpenmiApp : Application() {
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var paths: OpenmiPaths
        private set
    lateinit var bootstrapManager: OpenmiBootstrapManager
        private set
    lateinit var shellEngine: OpenmiShellEngine
        private set
    lateinit var toolExecutor: OpenmiToolExecutor
        private set
    lateinit var api: OpenmiApi
        private set
    lateinit var updater: OpenmiUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        paths = OpenmiPaths(this).apply { ensureBaseDirs() }
        bootstrapManager = OpenmiBootstrapManager(this, paths)
        shellEngine = OpenmiShellEngine(paths)
        toolExecutor = OpenmiToolExecutor(paths, shellEngine) { settingsStore.settings.value }
        api = OpenmiApi { settingsStore.settings.value }
        updater = OpenmiUpdater(this)
    }
}
