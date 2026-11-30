package com.aracayansit

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aracayansit.shell.ShellClient

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var button: Button

    private val projectionManager by lazy { getSystemService(MediaProjectionManager::class.java) }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                ContextCompat.startForegroundService(
                    this, MirrorService.startIntent(this, result.resultCode, data)
                )
            } else {
                statusView.text = "Ekran paylaşım izni verilmedi."
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // İzin verilse de verilmese de devam et (bildirim yalnızca bilgi amaçlı).
            requestProjection()
        }

    private val stateListener: () -> Unit = { refreshUi() }
    private val messageListener: (String) -> Unit = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }

    // --- Shizuku ve ekran kapatma ---
    private lateinit var shizukuStatus: TextView
    private lateinit var shizukuButton: Button
    private lateinit var screenOffButton: Button

    // --- Güncelleme ---
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var pendingRelease: Updater.Release? = null
    private var updateBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        checkForUpdate(silent = true)
    }

    override fun onResume() {
        super.onResume()
        // Kullanıcı "bilinmeyen uygulama" iznini verip geri döndüyse kuruluma devam et.
        if (pendingInstallAfterPermission && packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = false
            pendingRelease?.let { downloadAndInstall(it) }
        }
    }

    private var pendingInstallAfterPermission = false

    private fun onUpdateButtonClick() {
        if (updateBusy) return
        val release = pendingRelease
        if (release == null) {
            checkForUpdate(silent = false)
            return
        }
        // Shizuku bağlıysa kurulum onu kullanır (Android Auto'da görünür kalması için); ek izin gerekmez.
        if (!ShellClient.isConnected && !packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = true
            updateStatus.text = "Kurulum için izin gerekiyor: açılan ekranda \"Araca Yansıt\" için izni açıp geri dönün."
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        downloadAndInstall(release)
    }

    private fun checkForUpdate(silent: Boolean) {
        updateBusy = true
        if (!silent) updateStatus.text = "Güncellemeler denetleniyor…"
        Updater.checkForUpdate { result ->
            updateBusy = false
            result.onSuccess { release ->
                pendingRelease = release
                if (release != null) {
                    updateStatus.text = "Yeni sürüm var: ${release.versionCode}" +
                        if (release.notes.isNotBlank()) "\n${release.notes.trim()}" else ""
                    updateButton.text = "İNDİR VE KUR"
                } else {
                    updateStatus.text = "Sürüm ${BuildConfig.VERSION_CODE} — en güncel sürümü kullanıyorsunuz."
                    updateButton.text = "GÜNCELLEMELERİ DENETLE"
                }
            }.onFailure { e ->
                updateStatus.text = if (silent) "Sürüm ${BuildConfig.VERSION_CODE}"
                else "Denetlenemedi: ${e.message ?: "internet bağlantısını kontrol edin"}"
            }
        }
    }

    private fun downloadAndInstall(release: Updater.Release) {
        updateBusy = true
        updateStatus.text = "İndiriliyor… %0"
        Updater.download(
            this, release,
            onProgress = { updateStatus.text = "İndiriliyor… %$it" },
            onDone = { result ->
                updateBusy = false
                result.onSuccess { file ->
                    updateStatus.text = if (ShellClient.isConnected) "İndirildi, kuruluyor… Uygulama kendiliğinden kapanıp güncellenecek."
                    else "İndirildi. Açılan pencerede \"Güncelle\"ye dokunun."
                    Updater.install(this, file)
                }.onFailure { e ->
                    updateStatus.text = "İndirilemedi: ${e.message ?: "bağlantı hatası"}"
                }
            }
        )
    }

    override fun onStart() {
        super.onStart()
        MirrorManager.addListener(stateListener)
        MirrorManager.addMessageListener(messageListener)
        ShellClient.addListener(stateListener)
        ShellClient.connect()
        refreshUi()
    }

    override fun onStop() {
        MirrorManager.removeListener(stateListener)
        MirrorManager.removeMessageListener(messageListener)
        ShellClient.removeListener(stateListener)
        super.onStop()
    }

    private fun onShizukuButtonClick() {
        when {
            !ShellClient.isShizukuRunning -> {
                val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (launch != null) startActivity(launch)
                else Toast.makeText(this, "Shizuku uygulaması yüklü değil (Play Store'dan kurun).", Toast.LENGTH_LONG).show()
            }
            !ShellClient.hasPermission -> ShellClient.requestPermission()
            else -> ShellClient.connect()
        }
    }

    private fun onButtonClick() {
        if (MirrorManager.isProjecting) {
            startService(MirrorService.stopIntent(this))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestProjection()
        }
    }

    private fun requestProjection() {
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            // Doğrudan "tüm ekran" paylaşımı iste (tek uygulama değil).
            projectionManager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    private fun refreshUi() {
        if (!::statusView.isInitialized) return
        val projecting = MirrorManager.isProjecting
        val car = MirrorManager.isCarConnected
        statusView.text = when {
            projecting && car -> "● Yansıtma AÇIK — araç ekranına gönderiliyor."
            projecting -> "● Yansıtma hazır. Araç ekranındaki Android Auto uygulama listesinde \"Araca Yansıt\" simgesine dokunun."
            car -> "Araç bağlı. Yansıtmayı başlatmak için BAŞLAT'a dokunun."
            else -> "Yansıtma kapalı."
        }
        button.text = if (projecting) "DURDUR" else "BAŞLAT"

        val shizukuOk = ShellClient.isConnected
        shizukuStatus.text = when {
            shizukuOk -> "Shizuku: bağlı ✓ (ekran kapatma ve harita penceresi kullanılabilir)"
            !ShellClient.isShizukuRunning -> "Shizuku: çalışmıyor. Shizuku uygulamasını açıp Başlat'a basın."
            !ShellClient.hasPermission -> "Shizuku: izin verilmedi."
            else -> "Shizuku: bağlanıyor…"
        }
        shizukuButton.text = when {
            !ShellClient.isShizukuRunning -> "SHIZUKU'YU AÇ"
            !ShellClient.hasPermission -> "SHIZUKU İZNİ VER"
            else -> "YENİDEN BAĞLAN"
        }
        shizukuButton.isEnabled = !shizukuOk

        screenOffButton.isEnabled = projecting && shizukuOk
        screenOffButton.text = if (MirrorManager.isPhoneScreenOff) "TELEFON EKRANINI AÇ" else "TELEFON EKRANINI KAPAT"
    }

    private fun buildLayout(): ScrollView {
        val pad = (20 * resources.displayMetrics.density).toInt()

        val title = TextView(this).apply {
            text = "Araca Yansıt"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        }
        statusView = TextView(this).apply {
            textSize = 16f
            setPadding(0, pad, 0, pad)
        }
        button = Button(this).apply {
            textSize = 20f
            minHeight = (64 * resources.displayMetrics.density).toInt()
            setOnClickListener { onButtonClick() }
        }
        val help = TextView(this).apply {
            textSize = 14f
            setPadding(0, pad, 0, 0)
            text = """
                Nasıl kullanılır?

                1. Telefonu araca Android Auto ile bağlayın (kablolu ya da kablosuz).
                2. Burada BAŞLAT'a dokunun ve açılan pencerede "Tüm ekranı paylaş"ı seçip onaylayın.
                3. Araç ekranındaki Android Auto uygulama listesinde "Araca Yansıt" simgesine dokunun.

                Telefon ekranını kapatma
                • "TELEFON EKRANINI KAPAT"a ya da araç ekranındaki "Ekranı kapat"a dokunun. Telefonun ekranı söner, araçta görüntü sürer.
                • Geri açmak için araçtaki "Ekranı aç"a dokunun. Güç tuşuna basmayın: telefon gerçekten kilitlenir ve görüntü durur.

                Harita penceresi
                • Araç ekranındaki "Harita" düğmesi Google Haritalar'ı küçük bir pencerede açar.
                • Sağ alttaki kaydırma (✥) düğmesine basın: sürükleyerek pencereyi taşıyın, iki parmakla büyütüp küçültün.
                • "Haritayı kullan"a basınca sürükleme haritayı kaydırır, iki parmak yakınlaştırır; dokunuşlar haritaya gider.

                İpuçları
                • Telefonu yatay çevirirseniz görüntü araç ekranını neredeyse tamamen doldurur; dikeyde kenarlarda siyah boşluk kalır.
                • Netflix gibi korumalı uygulamalar araç ekranında siyah görünür (sistem kısıtlaması).
                • Telefon kilitlenirse yansıtma durabilir; ekran zaman aşımını uzun tutun.
                • Ses, Android Auto üzerinden zaten aracın hoparlörlerine gider.
                • Güvenliğiniz için video vb. içerikleri yalnızca araç park halindeyken kullanın.
            """.trimIndent()
        }

        val shizukuTitle = TextView(this).apply {
            text = "Gelişmiş özellikler"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, pad * 2, 0, pad / 2)
        }
        shizukuStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, pad / 2)
        }
        shizukuButton = Button(this).apply {
            setOnClickListener { onShizukuButtonClick() }
        }
        screenOffButton = Button(this).apply {
            setOnClickListener { MirrorManager.setPhoneScreenOff(!MirrorManager.isPhoneScreenOff) }
        }

        val updateTitle = TextView(this).apply {
            text = "Güncelleme"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, pad * 2, 0, pad / 2)
        }
        updateStatus = TextView(this).apply {
            textSize = 14f
            text = "Sürüm ${BuildConfig.VERSION_CODE}"
            setPadding(0, 0, 0, pad / 2)
        }
        updateButton = Button(this).apply {
            text = "GÜNCELLEMELERİ DENETLE"
            setOnClickListener { onUpdateButtonClick() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(button, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(help, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(shizukuTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(shizukuStatus, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(shizukuButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(screenOffButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(updateTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(updateStatus, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(updateButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        return ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        }
    }
}
