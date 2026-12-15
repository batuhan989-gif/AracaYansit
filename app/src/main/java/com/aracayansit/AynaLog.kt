package com.aracayansit

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Küçük olay günlüğü: ekran açılıp kapanması, sahne durumu, hatalar.
 * Telefondaki "Tanılama" kartında görünür; sorun bildirirken kopyalanabilir.
 */
object AynaLog {
    private const val TAG = "Ayna"
    private const val MAX = 200
    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss", Locale("tr", "TR"))

    @Synchronized
    fun log(message: String) {
        Log.i(TAG, message)
        lines.addLast("${format.format(Date())}  $message")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()
}
