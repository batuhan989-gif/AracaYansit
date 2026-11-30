package com.aracayansit

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases üzerinden güncelleme denetimi.
 * Her derleme "vNN" etiketiyle bir sürüm yayınlar; NN = versionCode.
 *
 * Android Auto yalnızca "Google Play'den kurulmuş" görünen uygulamaları gösterdiği için
 * yeni APK kurulmaz, İndirilenler klasörüne kaydedilir; kurulum UnknownAuto ile yapılır.
 */
object Updater {

    data class Release(val versionCode: Int, val apkUrl: String, val notes: String)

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

    /**
     * APK'yı İndirilenler klasörüne kaydeder; ilerleme 0-100 olarak bildirilir.
     * Başarılı olursa dosya adını döner.
     */
    fun download(
        context: Context,
        release: Release,
        onProgress: (Int) -> Unit,
        onDone: (Result<String>) -> Unit
    ) {
        val resolver = context.applicationContext.contentResolver
        executor.execute {
            val fileName = "AracaYansit-${release.versionCode}.apk"
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("İndirilenler klasörüne yazılamadı.")
                try {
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
                        val output = resolver.openOutputStream(uri) ?: throw IOException("Dosya açılamadı.")
                        conn.inputStream.use { input ->
                            output.use { out ->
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
                        }
                    } finally {
                        conn.disconnect()
                    }
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                fileName
            }
            main.post { onDone(result) }
        }
    }
}
