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

    // --- Ek özellikler ---
    private lateinit var overlayStatus: TextView
    private lateinit var overlayButton: Button
    private lateinit var dimButton: Button
    private lateinit var mapsButton: Button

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

    private fun onUpdateButtonClick() {
        if (updateBusy) return
        val release = pendingRelease
        if (release == null) {
            checkForUpdate(silent = false)
            return
        }
        downloadApk(release)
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
                    updateButton.text = "YENİ SÜRÜMÜ İNDİR"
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

    private fun downloadApk(release: Updater.Release) {
        updateBusy = true
        updateStatus.text = "İndiriliyor… %0"
        Updater.download(
            this, release,
            onProgress = { updateStatus.text = "İndiriliyor… %$it" },
            onDone = { result ->
                updateBusy = false
                result.onSuccess { name ->
                    updateStatus.text = "İndirildi: İndirilenler/$name\n" +
                        "Android Auto'da görünmesi için bu dosyayı UnknownAuto ile kurun " +
                        "(normal kurulumda uygulama Android Auto'dan kaybolur)."
                }.onFailure { e ->
                    updateStatus.text = "İndirilemedi: ${e.message ?: "bağlantı hatası"}"
                }
            }
        )
    }

    override fun onStart() {
        super.onStart()
        MirrorManager.addListener(stateListener)
        PhoneControls.addListener(stateListener)
        PhoneControls.addMessageListener(messageListener)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        // İzin ekranından dönüldüğünde durumu tazele.
        refreshUi()
    }

    override fun onStop() {
        MirrorManager.removeListener(stateListener)
        PhoneControls.removeListener(stateListener)
        PhoneControls.removeMessageListener(messageListener)
        super.onStop()
    }

    private fun requestOverlayPermission() {
        startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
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

        val permitted = PhoneControls.hasOverlayPermission
        overlayStatus.text = if (permitted) "İzin verildi ✓"
        else "Karartma ve harita düğmesi için \"Diğer uygulamaların üzerinde göster\" izni gerekli."
        overlayButton.visibility = if (permitted) android.view.View.GONE else android.view.View.VISIBLE
        dimButton.isEnabled = permitted && projecting
        dimButton.text = if (PhoneControls.isDimmed) "EKRANI AYDINLAT" else "EKRANI KARART"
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

                Ekranı karart
                • Araçtaki "Karart" ya da buradaki "EKRANI KARART" düğmesi telefonun parlaklığını en alta indirir ve ekranın kendiliğinden kapanmasını engeller. Araçtaki görüntü etkilenmez.
                • "Aydınlat" ile normale döner. Güç tuşuna basmayın: telefon kilitlenir ve görüntü durur.

                Harita
                • Araçtaki "Harita" düğmesi Google Haritalar'ı telefonda küçük bir pencerede açar; araç ekranında da görünür.
                • Pencereyi telefondan taşıyıp boyutlandırabilirsiniz. Tam ekran açılırsa Samsung'un "Açılır pencere" özelliğini kullanın.

                İpuçları
                • Telefonu yatay çevirirseniz görüntü araç ekranını neredeyse tamamen doldurur; dikeyde kenarlarda siyah boşluk kalır.
                • Netflix gibi korumalı uygulamalar araç ekranında siyah görünür (sistem kısıtlaması).
                • Telefon kilitlenirse yansıtma durabilir; yansıtma sürerken ekran kendiliğinden kapanmaz (izin verildiyse).
                • Ses, Android Auto üzerinden zaten aracın hoparlörlerine gider.
                • Güvenliğiniz için video vb. içerikleri yalnızca araç park halindeyken kullanın.
            """.trimIndent()
        }

        val extrasTitle = TextView(this).apply {
            text = "Ek özellikler"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, pad * 2, 0, pad / 2)
        }
        overlayStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, pad / 2)
        }
        overlayButton = Button(this).apply {
            text = "İZİN VER"
            setOnClickListener { requestOverlayPermission() }
        }
        dimButton = Button(this).apply {
            setOnClickListener { PhoneControls.setDimmed(!PhoneControls.isDimmed) }
        }
        mapsButton = Button(this).apply {
            text = "HARİTAYI KÜÇÜK PENCEREDE AÇ"
            setOnClickListener { PhoneControls.openMaps() }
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
            addView(extrasTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(overlayStatus, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(overlayButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(dimButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(mapsButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
