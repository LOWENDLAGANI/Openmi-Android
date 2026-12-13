package com.minetallest.openmi

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.minetallest.openmi.data.ChatAttachmentStore
import com.minetallest.openmi.data.ReceiptFileDraft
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
    private var pendingDirectoryCallback: ((File?) -> Unit)? = null
    private var pendingReceiptCallback: ((ReceiptFileDraft?) -> Unit)? = null
    private var pendingCameraCaptureFile: File? = null
    private var wentToBackground = false
    private var returningFromInternalPicker = false

    private val pickChatImagesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.stageChatAttachmentsFromUris(uris, forceImages = true)
        }
    }

    private val pickChatFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.stageChatAttachmentsFromUris(uris, forceImages = false)
        }
    }

    private val captureChatPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { captured ->
        val file = pendingCameraCaptureFile
        pendingCameraCaptureFile = null
        if (captured && file != null) {
            vm.stageChatCameraPhoto(file)
        } else {
            runCatching { file?.delete() }
        }
    }

    private val pickReceiptFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val cb = pendingReceiptCallback
        pendingReceiptCallback = null
        if (uri == null) {
            cb?.invoke(null)
            return@registerForActivityResult
        }
        val draft = readReceiptDraft(uri)
        cb?.invoke(draft)
    }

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

    private val pickDirectoryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val cb = pendingDirectoryCallback
        pendingDirectoryCallback = null
        if (treeUri == null) {
            cb?.invoke(null)
            return@registerForActivityResult
        }
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        val resolved = resolveTreeUriToFile(treeUri)
        if (resolved == null) {
            vm.showToast("Could not resolve folder path — pick a folder on Internal Storage or SD card")
        }
        cb?.invoke(resolved)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* optional notification permission for foreground terminal service */ }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        if (results.values.any { it }) {
            vm.workspaceRefreshTick++
            vm.showToast("Storage access granted")
        } else {
            vm.showToast("Storage permission denied")
        }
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        startAndBindTerminalService()
        handleIncomingIntent(intent)

        val bridge = AndroidBridge(
            openUrl = ::openExternalUrl,
            installApk = ::installApkFile,
            pickFilesToImport = { dir ->
                returningFromInternalPicker = true
                pendingImportDir = dir
                importFilesLauncher.launch(arrayOf("*/*"))
            },
            pickZipToExport = { dir ->
                returningFromInternalPicker = true
                pendingBackupDir = dir
                exportZipLauncher.launch("openmi-${dir.name}-backup.zip")
            },
            pickZipToRestore = { dir ->
                returningFromInternalPicker = true
                pendingRestoreDir = dir
                restoreZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            },
            shareFile = ::shareWorkspaceFile,
            pickDirectory = { onPicked ->
                returningFromInternalPicker = true
                pendingDirectoryCallback = onPicked
                pickDirectoryLauncher.launch(null)
            },
            hasStorageAccess = ::hasPhoneStorageAccess,
            requestStorageAccess = {
                returningFromInternalPicker = true
                requestPhoneStorageAccess()
            },
            pickReceiptFile = { onPicked ->
                returningFromInternalPicker = true
                pendingReceiptCallback = onPicked
                pickReceiptFileLauncher.launch(
                    arrayOf("image/png", "image/jpeg", "image/webp", "application/pdf"),
                )
            },
            pickChatImages = {
                returningFromInternalPicker = true
                pickChatImagesLauncher.launch(arrayOf("image/*"))
            },
            captureChatPhoto = {
                runCatching {
                    val photoFile = ChatAttachmentStore.createCameraCaptureFile(this)
                    val photoUri = FileProvider.getUriForFile(
                        this,
                        "${BuildConfig.APPLICATION_ID}.fileprovider",
                        photoFile,
                    )
                    returningFromInternalPicker = true
                    pendingCameraCaptureFile = photoFile
                    captureChatPhotoLauncher.launch(photoUri)
                }.onFailure { err ->
                    returningFromInternalPicker = false
                    pendingCameraCaptureFile = null
                    vm.showToast(err.message ?: "Could not open camera")
                }
            },
            pickChatFiles = {
                returningFromInternalPicker = true
                pickChatFilesLauncher.launch(arrayOf("*/*"))
            },
        )

        setContent {
            OpenmiRoot(
                vm = vm,
                android = bridge,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (wentToBackground) {
            wentToBackground = false
            vm.startFreshChatOnReopen()
        }
        returningFromInternalPicker = false
    }

    override fun onStop() {
        if (!isChangingConfigurations && !returningFromInternalPicker) {
            wentToBackground = true
        }
        super.onStop()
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
                        "pay" -> vm.openPayDeepLink(data.getQueryParameter("plan"))
                        "receipt" -> vm.openReceiptDeepLink(data.getQueryParameter("plan"))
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

    override fun onResume() {
        super.onResume()
        vm.workspaceRefreshTick++
        if (vm.awaitingCheckoutReturn) {
            vm.awaitingCheckoutReturn = false
            vm.refreshAccountData()
        }
    }

    private fun readReceiptDraft(uri: Uri): ReceiptFileDraft? {
        val maxBytes = 5L * 1024L * 1024L
        var displayName = "receipt"
        var declaredSize = -1L
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) displayName = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: displayName
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) declaredSize = c.getLong(sizeIdx)
                    }
                }
        }
        if (declaredSize > maxBytes) {
            vm.showToast("Receipt file must be 5 MB or smaller.")
            return null
        }
        val mime = (contentResolver.getType(uri) ?: inferReceiptMime(displayName)).lowercase()
        val allowed = setOf("image/png", "image/jpeg", "image/webp", "application/pdf")
        if (mime !in allowed) {
            vm.showToast("Receipt must be PNG, JPEG, WEBP, or PDF.")
            return null
        }
        val bytes = runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        vm.showToast("Receipt file must be 5 MB or smaller.")
                        return null
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            vm.showToast("Could not read selected receipt file.")
            return null
        }
        return ReceiptFileDraft(
            displayName = displayName,
            mimeType = mime,
            bytes = bytes,
            sizeBytes = bytes.size.toLong(),
        )
    }

    private fun inferReceiptMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    private fun hasPhoneStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestPhoneStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }.onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
        } else {
            storagePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ),
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveTreeUriToFile(treeUri: Uri): File? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        if (docId.startsWith("raw:")) {
            return File(docId.removePrefix("raw:"))
        }
        val colon = docId.indexOf(':')
        val volume = if (colon >= 0) docId.substring(0, colon) else docId
        val relPath = if (colon >= 0) docId.substring(colon + 1).trimStart('/') else ""
        return when {
            volume.equals("primary", ignoreCase = true) -> {
                val base = Environment.getExternalStorageDirectory()
                if (relPath.isEmpty()) base else File(base, relPath)
            }
            volume.equals("home", ignoreCase = true) -> {
                val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                if (relPath.isEmpty()) base else File(base, relPath)
            }
            else -> {
                val mount = File("/storage/$volume")
                if (mount.exists()) {
                    if (relPath.isEmpty()) mount else File(mount, relPath)
                } else {
                    null
                }
            }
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
