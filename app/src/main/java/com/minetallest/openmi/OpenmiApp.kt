package com.minetallest.openmi

import android.app.Application
import com.minetallest.openmi.agent.OpenmiAgentController
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.browser.BrowserController
import com.minetallest.openmi.data.OpenmiApi
import com.minetallest.openmi.data.OpenmiNotifications
import com.minetallest.openmi.data.SettingsStore
import com.minetallest.openmi.termux.OpenmiBootstrapManager
import com.minetallest.openmi.termux.OpenmiPaths
import com.minetallest.openmi.termux.OpenmiShellEngine
import com.minetallest.openmi.termux.OpenmiTerminalService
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
    lateinit var browserController: BrowserController
        private set
    lateinit var toolExecutor: OpenmiToolExecutor
        private set
    lateinit var api: OpenmiApi
        private set
    lateinit var updater: OpenmiUpdater
        private set
    lateinit var agentController: OpenmiAgentController
        private set

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        paths = OpenmiPaths(this).apply { ensureBaseDirs() }
        bootstrapManager = OpenmiBootstrapManager(this, paths)
        shellEngine = OpenmiShellEngine(paths)
        api = OpenmiApi { settingsStore.settings.value }
        browserController = BrowserController(this)
        toolExecutor = OpenmiToolExecutor(
            paths = paths,
            shellEngine = shellEngine,
            api = api,
            browserController = browserController,
        ) { settingsStore.settings.value }
        updater = OpenmiUpdater(this)
        agentController = OpenmiAgentController(
            store = settingsStore,
            api = api,
            toolExecutor = toolExecutor,
            shellEngine = shellEngine,
            paths = paths,
            browserController = browserController,
            ensureForegroundService = { OpenmiTerminalService.ensureStarted(this) },
            notifyBackgroundComplete = { convId, title, preview, isError ->
                OpenmiNotifications.showAgentCompleted(this, convId, title, preview, isError)
            },
            notifyApprovalNeeded = { convId, command, reason ->
                OpenmiNotifications.showAgentApprovalNeeded(this, convId, command, reason)
            },
            notifyQuestionNeeded = { convId, question, options ->
                OpenmiNotifications.showAgentQuestionNeeded(this, convId, question, options)
            },
            cancelQuestionNotification = {
                OpenmiNotifications.cancelAgentQuestionNotification(this)
            },
        )
    }
}
