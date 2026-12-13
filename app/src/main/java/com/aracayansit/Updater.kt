package com.aracayansit

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.aracayansit.shell.ShellClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases üzerinden güncelleme.
 * Her derleme "vNN" etiketiyle bir sürüm yayınlar; NN = versionCode.
 *
 * Android Auto yalnızca "Google Play'den kurulmuş" görünen uygulamaları gösterir:
 *  - Shizuku bağlıysa yeni sürüm bu işaretle doğrudan kurulur (tek dokunuş).
 *  - Değilse APK İndirilenler klasörüne kaydedilir; UnknownAuto ile kurulur.
 */
object Updater {

    data class Release(val versionCode: Int, val apkUrl: String, val notes: String)

    sealed class Outcome {
        /** Kuruldu; uygulama birazdan kendiliğinden yeniden açılabilir. */
        object Installed : Outcome()
        data class Downloaded(val fileName: String) : Outcome()
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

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
        conn.setRequestProperty("User-Agent", "Ayna")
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
                    return Release(versionCode, asset.getString("browser_download_url"), json.optString("body"))
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** Yeni sürümü indirir; Shizuku varsa kurar, yoksa İndirilenler'e kaydeder. */
    fun update(
        context: Context,
        release: Release,
        onProgress: (Int) -> Unit,
        onDone: (Result<Outcome>) -> Unit
    ) {
        val appContext = context.applicationContext
        executor.execute {
            val result = runCatching {
                if (ShellClient.isConnected) installWithShizuku(appContext, release, onProgress)
                else saveToDownloads(appContext, release, onProgress)
            }
            main.post { onDone(result) }
        }
    }

    private fun installWithShizuku(context: Context, release: Release, onProgress: (Int) -> Unit): Outcome {
        val dir = File(context.cacheDir, "guncelleme").apply { mkdirs() }
        val apk = File(dir, "Ayna.apk")
        apk.outputStream().use { download(release.apkUrl, it, onProgress) }
        val out = ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            ShellClient.installApk(pfd, apk.length())
        }
        if (!out.contains("Success")) throw IOException("Kurulamadı: $out")
        return Outcome.Installed
    }

    private fun saveToDownloads(context: Context, release: Release, onProgress: (Int) -> Unit): Outcome {
        val resolver = context.contentResolver
        val fileName = "Ayna-${release.versionCode}.apk"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("İndirilenler klasörüne yazılamadı.")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Dosya açılamadı.")
            output.use { download(release.apkUrl, it, onProgress) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Outcome.Downloaded(fileName)
    }

    private fun download(url: String, out: OutputStream, onProgress: (Int) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Ayna")
        try {
            if (conn.responseCode != 200) throw IOException("İndirme başarısız (kod ${conn.responseCode}).")
            val total = conn.contentLengthLong
            var done = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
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
        } finally {
            conn.disconnect()
        }
    }
}
