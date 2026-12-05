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
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.minetallest.openmi.termux.OpenmiTerminalService
import com.minetallest.openmi.ui.MainViewModel
import com.minetallest.openmi.ui.OpenmiRoot

class OpenmiActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private var serviceBound = false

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
        handleAuthIntent(intent)

        setContent {
            OpenmiRoot(
                vm = vm,
                onLaunchCustomTab = ::openExternalUrl,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthIntent(intent)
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

    private fun handleAuthIntent(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        if (data.scheme == "openmi" && data.host == "auth-callback") {
            vm.handleOAuthCallback(data)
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
