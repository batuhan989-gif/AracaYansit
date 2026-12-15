package com.aracayansit

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.aracayansit.shell.ShellClient
import com.aracayansit.ui.AynaActions
import com.aracayansit.ui.AynaScreen
import com.aracayansit.ui.AynaTheme
import com.aracayansit.ui.UiState

class MainActivity : ComponentActivity(), AynaActions {

    private val projectionManager by lazy { getSystemService(MediaProjectionManager::class.java) }

    private val ui = mutableStateOf(UiState())

    // Güncelleme durumu
    private var updateStatus = ""
    private var updateButton = "GÜNCELLEMELERİ DENETLE"
    private var updateBusy = false
    private var pendingRelease: Updater.Release? = null

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                ContextCompat.startForegroundService(this, MirrorService.startIntent(this, result.resultCode, data))
            } else {
                toast("Ekran paylaşım izni verilmedi.")
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestProjection() }

    private val refreshListener: () -> Unit = { refresh() }
    private val messageListener: (String) -> Unit = { toast(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            AynaTheme {
                AynaScreen(ui.value, this)
            }
        }
        checkForUpdate(silent = true)
    }

    override fun onStart() {
        super.onStart()
        AynaEngine.addListener(refreshListener)
        AynaEngine.addMessageListener(messageListener)
        PhoneControls.addListener(refreshListener)
        ShellClient.addListener(refreshListener)
        AppCatalog.addListener(refreshListener)
        ShellClient.connect()
        AppCatalog.installedApps(refresh = true)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        AynaEngine.removeListener(refreshListener)
        AynaEngine.removeMessageListener(messageListener)
        PhoneControls.removeListener(refreshListener)
        ShellClient.removeListener(refreshListener)
        AppCatalog.removeListener(refreshListener)
        super.onStop()
    }

    private fun refresh() {
        ui.value = UiState(
            carConnected = AynaEngine.isCarConnected,
            projecting = AynaEngine.isProjecting,
            mode = AynaEngine.mode,
            stageApp = AynaEngine.stageApp,
            shizukuRunning = ShellClient.isShizukuRunning,
            shizukuPermission = ShellClient.hasPermission,
            shizukuConnected = ShellClient.isConnected,
            overlayPermission = PhoneControls.hasOverlayPermission,
            dimmed = PhoneControls.isDimmed,
            phoneScreenOff = AynaEngine.isPhoneDark,
            favorites = AppCatalog.favorites(),
            autoScreenOff = AppCatalog.autoScreenOff,
            keepRunningLocked = AppCatalog.keepRunningWhenLocked,
            forceLandscape = AppCatalog.forceLandscape,
            versionCode = BuildConfig.VERSION_CODE,
            updateStatus = updateStatus,
            updateButton = updateButton,
            updateBusy = updateBusy,
        )
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------------
    // Ekran paylaşımı
    // ------------------------------------------------------------------

    override fun toggleShare() {
        if (AynaEngine.isProjecting) {
            startService(MirrorService.stopIntent(this))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestProjection()
        }
    }

    private fun requestProjection() {
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            // Doğrudan "tüm ekran" paylaşımı iste.
            projectionManager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    // ------------------------------------------------------------------
    // Uygulamalar
    // ------------------------------------------------------------------

    override fun openApp(packageName: String) {
        if (!AynaEngine.isCarConnected) {
            // Araç bağlı değilken telefonda açmak yeterli.
            AppCatalog.find(packageName)?.let { PhoneControls.launchOnPhone(it) }
            return
        }
        AynaEngine.openApp(packageName, fromCar = false)
    }

    override fun toggleFavorite(packageName: String) = AppCatalog.toggleFavorite(packageName)
    override fun moveFavorite(packageName: String, delta: Int) = AppCatalog.move(packageName, delta)
    override fun resetFavorites() = AppCatalog.resetFavorites()
    override fun installedApps(): List<AppCatalog.AppEntry> = AppCatalog.installedApps()

    // ------------------------------------------------------------------
    // Gelişmiş mod ve izinler
    // ------------------------------------------------------------------

    override fun shizukuAction() {
        when {
            !ShellClient.isShizukuRunning -> {
                val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (launch != null) startActivity(launch)
                else {
                    toast("Shizuku yüklü değil. Play Store'dan kurun.")
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=moe.shizuku.privileged.api")))
                    } catch (_: Exception) {}
                }
            }
            !ShellClient.hasPermission -> ShellClient.requestPermission()
            else -> ShellClient.connect()
        }
    }

    override fun requestOverlayPermission() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    override fun setAutoScreenOff(v: Boolean) { AppCatalog.autoScreenOff = v }
    override fun setKeepRunningLocked(v: Boolean) { AppCatalog.keepRunningWhenLocked = v }
    override fun setForceLandscape(v: Boolean) { AppCatalog.forceLandscape = v }

    override fun togglePhoneScreen() = AynaEngine.togglePhoneScreen()

    override fun logLines(): List<String> = AynaLog.snapshot()

    override fun copyLog() {
        val text = "Ayna sürüm ${BuildConfig.VERSION_CODE}\n" + AynaLog.snapshot().joinToString("\n")
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Ayna günlüğü", text))
        toast("Günlük kopyalandı.")
    }
    override fun toggleDim() = PhoneControls.setDimmed(!PhoneControls.isDimmed)

    // ------------------------------------------------------------------
    // Güncelleme
    // ------------------------------------------------------------------

    override fun updateAction() {
        if (updateBusy) return
        val release = pendingRelease
        if (release == null) checkForUpdate(silent = false) else runUpdate(release)
    }

    private fun setUpdate(status: String, button: String = updateButton, busy: Boolean = updateBusy) {
        updateStatus = status
        updateButton = button
        updateBusy = busy
        refresh()
    }

    private fun checkForUpdate(silent: Boolean) {
        setUpdate(if (silent) updateStatus else "Güncellemeler denetleniyor…", busy = true)
        Updater.checkForUpdate { result ->
            result.onSuccess { release ->
                pendingRelease = release
                if (release != null) {
                    val how = if (ShellClient.isConnected) "GÜNCELLE (TEK DOKUNUŞ)" else "YENİ SÜRÜMÜ İNDİR"
                    setUpdate(
                        "Yeni sürüm var: ${release.versionCode}" + if (release.notes.isNotBlank()) "\n${release.notes.trim()}" else "",
                        how, false
                    )
                } else {
                    setUpdate("Sürüm ${BuildConfig.VERSION_CODE} — en güncel sürümü kullanıyorsunuz.", "GÜNCELLEMELERİ DENETLE", false)
                }
            }.onFailure { e ->
                setUpdate(
                    if (silent) "" else "Denetlenemedi: ${e.message ?: "internet bağlantısını kontrol edin"}",
                    "GÜNCELLEMELERİ DENETLE", false
                )
            }
        }
    }

    private fun runUpdate(release: Updater.Release) {
        setUpdate("İndiriliyor… %0", busy = true)
        Updater.update(
            this, release,
            onProgress = { setUpdate("İndiriliyor… %$it") },
            onDone = { result ->
                result.onSuccess { outcome ->
                    when (outcome) {
                        is Updater.Outcome.Installed ->
                            setUpdate("Kuruldu. Ayna yeniden açılıyor…", busy = false)
                        is Updater.Outcome.Downloaded -> setUpdate(
                            "İndirildi: İndirilenler/${outcome.fileName}\nAndroid Auto'da görünmesi için bu dosyayı UnknownAuto ile kurun " +
                                "(normal kurulumda uygulama Android Auto'dan kaybolur).",
                            busy = false
                        )
                    }
                }.onFailure { e ->
                    setUpdate("Güncellenemedi: ${e.message ?: "bağlantı hatası"}", busy = false)
                }
            }
        )
    }
}
