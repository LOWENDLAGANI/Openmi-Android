package com.minetallest.openmi

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.minetallest.openmi.data.WorkspaceTransfer
import com.minetallest.openmi.termux.OpenmiTerminalService
import com.minetallest.openmi.ui.AndroidBridge
import com.minetallest.openmi.ui.MainTab
import com.minetallest.openmi.ui.MainViewModel
import com.minetallest.openmi.ui.OpenmiRoot
import java.io.File

class OpenmiActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private var serviceBound = false
    private var pendingImportDir: File? = null
    private var pendingBackupDir: File? = null
    private var pendingRestoreDir: File? = null

    private val importFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.importFilesToWorkspace(uris, pendingImportDir ?: vm.activeWorkspaceDir())
        }
        pendingImportDir = null
    }

    private val exportZipLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            vm.exportWorkspaceToZip(uri, pendingBackupDir ?: vm.activeWorkspaceDir())
        }
        pendingBackupDir = null
    }

    private val restoreZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.restoreWorkspaceFromZip(uri, pendingRestoreDir ?: vm.activeWorkspaceDir())
        }
        pendingRestoreDir = null
    }

    private val terminalConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? OpenmiTerminalService.LocalBinder ?: return
            vm.attachTerminalService(binder.service)
            serviceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            vm.detachTerminalService()
            serviceBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        startAndBindTerminalService()
        handleIncomingIntent(intent)

        val bridge = AndroidBridge(
            openUrl = ::openExternalUrl,
            installApk = ::installApkFile,
            pickFilesToImport = { dir ->
                pendingImportDir = dir
                importFilesLauncher.launch(arrayOf("*/*"))
            },
            pickZipToExport = { dir ->
                pendingBackupDir = dir
                exportZipLauncher.launch("openmi-${dir.name}-backup.zip")
            },
            pickZipToRestore = { dir ->
                pendingRestoreDir = dir
                restoreZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            },
            shareFile = ::shareWorkspaceFile,
        )

        setContent {
            OpenmiRoot(
                vm = vm,
                android = bridge,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        if (serviceBound) {
            runCatching { unbindService(terminalConnection) }
            serviceBound = false
        }
        super.onDestroy()
    }

    private fun startAndBindTerminalService() {
        val svcIntent = Intent(this, OpenmiTerminalService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            bindService(svcIntent, terminalConnection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data: Uri = intent.data ?: return
                if (data.scheme == "openmi") {
                    when (data.host) {
                        "auth-callback" -> vm.handleOAuthCallback(data)
                        "shortcut" -> vm.handleShortcut(data.lastPathSegment.orEmpty())
                    }
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim()
                if (!selected.isNullOrBlank()) {
                    vm.openPromptInChat(selected, autoSend = false)
                }
            }
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                val streamUri = getParcelableExtraCompat<Uri>(intent, Intent.EXTRA_STREAM)
                if (streamUri != null) {
                    vm.importFilesToWorkspace(listOf(streamUri))
                    vm.currentTab = MainTab.WORKSPACE
                }
                if (!sharedText.isNullOrBlank()) {
                    vm.openPromptInChat(sharedText, autoSend = false)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getParcelableArrayListExtraCompat<Uri>(intent, Intent.EXTRA_STREAM).orEmpty()
                if (uris.isNotEmpty()) {
                    vm.importFilesToWorkspace(uris)
                    vm.currentTab = MainTab.WORKSPACE
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private inline fun <reified T> getParcelableExtraCompat(intent: Intent, key: String): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, T::class.java)
        } else {
            intent.getParcelableExtra(key) as? T
        }
    }

    @Suppress("DEPRECATION")
    private inline fun <reified T : android.os.Parcelable> getParcelableArrayListExtraCompat(intent: Intent, key: String): ArrayList<T>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, T::class.java)
        } else {
            intent.getParcelableArrayListExtra(key)
        }
    }

    private fun installApkFile(apkFile: File) {
        if (!apkFile.exists()) {
            vm.showToast("Update APK not found — please download again")
            return
        }
        if (!vm.updater.canRequestPackageInstalls()) {
            vm.showToast("Allow Openmi to install updates, then tap Install again")
            runCatching { startActivity(vm.updater.buildUnknownSourcesSettingsIntent()) }
            return
        }
        runCatching {
            startActivity(vm.updater.buildInstallIntent(apkFile))
        }.onFailure { err ->
            vm.showToast("Could not start installer: ${err.message}")
        }
    }

    private fun shareWorkspaceFile(file: File) {
        runCatching {
            startActivity(WorkspaceTransfer.buildShareFileIntent(this, file))
        }.onFailure { err ->
            vm.showToast("Could not share file: ${err.message}")
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            val tabs = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
            tabs.launchUrl(this, Uri.parse(url))
        }.onFailure {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }
}
