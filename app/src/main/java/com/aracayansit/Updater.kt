package com.aracayansit

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.widget.Toast
import com.aracayansit.shell.ShellClient
import androidx.core.content.IntentCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases üzerinden kendi kendini güncelleme.
 * Her derleme "vNN" etiketiyle bir sürüm yayınlar; NN = versionCode.
 */
object Updater {

    data class Release(val versionCode: Int, val apkUrl: String, val notes: String)

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private const val ACTION_INSTALL_STATUS = "com.aracayansit.INSTALL_STATUS"

    /** Daha yeni bir sürüm varsa onu, yoksa null döner. */
    fun checkForUpdate(callback: (Result<Release?>) -> Unit) {
        executor.execute {
            val result = runCatching {
                val latest = fetchLatest()
                if (latest != null && latest.versionCode > BuildConfig.VERSION_CODE) latest else null
            }
            main.post { callback(result) }
        }
    }

    private fun fetchLatest(): Release? {
        val url = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "AracaYansit")
        try {
            val code = conn.responseCode
            if (code == 404) {
                throw IOException("Sürüm bulunamadı. GitHub deposu herkese açık (Public) olmalı.")
            }
            if (code != 200) throw IOException("GitHub yanıt vermedi (kod $code).")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val versionCode = json.optString("tag_name").trimStart('v', 'V').toIntOrNull()
                ?: return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name").endsWith(".apk")) {
                    return Release(
                        versionCode,
                        asset.getString("browser_download_url"),
                        json.optString("body")
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** APK'yı indirir; ilerleme 0-100 olarak bildirilir. */
    fun download(
        context: Context,
        release: Release,
        onProgress: (Int) -> Unit,
        onDone: (Result<File>) -> Unit
    ) {
        val appContext = context.applicationContext
        executor.execute {
            val result = runCatching {
                val dir = File(appContext.cacheDir, "guncelleme").apply { mkdirs() }
                val target = File(dir, "AracaYansit.apk")
                val conn = URL(release.apkUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "AracaYansit")
                try {
                    if (conn.responseCode != 200) throw IOException("İndirme başarısız (kod ${conn.responseCode}).")
                    val total = conn.contentLengthLong
                    var done = 0L
                    var lastPercent = -1
                    conn.inputStream.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                done += n
                                if (total > 0) {
                                    val percent = (done * 100 / total).toInt()
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        main.post { onProgress(percent) }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                target
            }
            main.post { onDone(result) }
        }
    }

    /** İndirilen APK'yı Android'in kurulum ekranıyla kurar. */
    fun install(context: Context, apk: File) {
        val appContext = context.applicationContext
        executor.execute {
            // Shizuku varsa "Google Play'den kurulmuş" olarak kur: Android Auto ancak o zaman gösterir.
            if (ShellClient.isConnected) {
                try {
                    val out = ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        ShellClient.installApk(pfd, apk.length())
                    }
                    if (out.contains("Success")) return@execute
                    main.post {
                        Toast.makeText(appContext, "Shizuku ile kurulamadı: $out", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    // Kurulum başarılıysa uygulama bu sırada kapanır; hata gelirse normal kuruluma geç.
                }
            }
            try {
                val installer = appContext.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(appContext.packageName)
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val intent = Intent(appContext, InstallResultReceiver::class.java)
                        .setAction(ACTION_INSTALL_STATUS)
                    var flags = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
                    val pending = PendingIntent.getBroadcast(appContext, sessionId, intent, flags)
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                main.post {
                    Toast.makeText(appContext, "Kurulum başlatılamadı: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Kurulum sonucunu alır; onay gerekiyorsa sistemin kurulum ekranını açar. */
    class InstallResultReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(confirm)
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    Toast.makeText(context, "Güncelleme kuruldu.", Toast.LENGTH_SHORT).show()
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT,
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                    Toast.makeText(
                        context,
                        "Kurulamadı: imza farklı. Uygulamayı bir kez kaldırıp yeni APK'yı elle kurun.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    Toast.makeText(context, "Kurulum iptal edildi.", Toast.LENGTH_SHORT).show()
                }
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "bilinmeyen hata"
                    Toast.makeText(context, "Kurulum başarısız: $msg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
