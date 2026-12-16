package com.aracayansit

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import java.text.Collator
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Telefondaki uygulamalar ve kullanıcının "Uygulamalarım" listesi.
 *
 * Liste kullanıcı düzenleyene kadar, telefonda yüklü olan şu uygulamalardan kendiliğinden oluşur:
 * Netflix, YouTube, beIN, Exxen, Disney+, Tabii, Spotify, Gain, Alfa IPTV, BluTV, HBO Max.
 */
object AppCatalog {

    /**
     * Bir kutucuk: telefondaki bir uygulama ya da (url doluysa) tarayıcıda açılan bir web sitesi.
     * Web kutucuklarında packageName "web:..." biçimindedir, component tarayıcıyı gösterir.
     */
    data class AppEntry(
        val packageName: String,
        val label: String,
        val component: ComponentName,
        val url: String? = null,
        val iconPackage: String = packageName,
    )

    /** Tarayıcıda açılan hazır kısayollar. */
    private val WEB_SHORTCUTS = listOf(
        Triple("web:netflix", "Netflix (Web)", "https://www.netflix.com/browse") to "com.netflix.mediaclient",
    )

    /** Tercih sırasına göre tarayıcılar. */
    private val BROWSERS = listOf("com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox")

    private const val PREFS = "ayna"
    private const val KEY_FAVORITES = "favorites"
    private const val KEY_WEB_ADDED = "web_shortcuts_added_v1"

    /** Varsayılan sıra: kullanıcının istediği sırayla, etikete göre eşleşir. */
    private val DEFAULT_PATTERNS = listOf(
        Regex("netflix", RegexOption.IGNORE_CASE),
        Regex("^youtube$", RegexOption.IGNORE_CASE),
        Regex("youtube", RegexOption.IGNORE_CASE),
        Regex("\\bbein\\b", RegexOption.IGNORE_CASE),
        Regex("exxen", RegexOption.IGNORE_CASE),
        Regex("disney", RegexOption.IGNORE_CASE),
        Regex("tabii", RegexOption.IGNORE_CASE),
        Regex("spotify", RegexOption.IGNORE_CASE),
        Regex("^gain\\b", RegexOption.IGNORE_CASE),
        Regex("alfa", RegexOption.IGNORE_CASE),
        Regex("blu ?tv", RegexOption.IGNORE_CASE),
        Regex("hbo", RegexOption.IGNORE_CASE),
        Regex("^max$", RegexOption.IGNORE_CASE),
    )

    private val DEFAULT_PACKAGES = listOf(
        "com.netflix.mediaclient",
        "com.google.android.youtube",
        "com.disney.disneyplus",
        "com.spotify.music",
        "com.wbd.stream",
        "com.hbo.hbonow",
    )

    private lateinit var appContext: Context
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val iconCache = LruCache<String, Bitmap>(48)

    @Volatile
    private var installedCache: List<AppEntry>? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyListeners() = listeners.forEach { it() }

    /** Telefonda başlatılabilen tüm uygulamalar (Ayna hariç), ada göre sıralı. */
    fun installedApps(refresh: Boolean = false): List<AppEntry> {
        if (!refresh) installedCache?.let { return it }
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance(Locale("tr", "TR"))
        val list = pm.queryIntentActivities(intent, 0)
            .asSequence()
            .filter { it.activityInfo.packageName != appContext.packageName }
            .map {
                AppEntry(
                    it.activityInfo.packageName,
                    it.loadLabel(pm).toString(),
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name)
                )
            }
            .distinctBy { it.packageName }
            .toMutableList()
        list += webShortcuts(list)
        list.sortWith { a, b -> collator.compare(a.label, b.label) }
        installedCache = list
        return list
    }

    private fun webShortcuts(apps: List<AppEntry>): List<AppEntry> {
        val browser = BROWSERS.firstNotNullOfOrNull { pkg -> apps.firstOrNull { it.packageName == pkg } }
            ?: return emptyList()
        return WEB_SHORTCUTS.map { (info, iconPkg) ->
            val (id, label, url) = info
            val icon = if (apps.any { it.packageName == iconPkg }) iconPkg else browser.packageName
            AppEntry(id, label, browser.component, url, icon)
        }
    }

    fun find(packageName: String): AppEntry? = installedApps().firstOrNull { it.packageName == packageName }

    private val prefs get() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** "Uygulamalarım" listesi (yalnızca hâlâ yüklü olanlar). */
    fun favorites(): List<AppEntry> {
        val installed = installedApps()
        val saved = prefs.getString(KEY_FAVORITES, null)
        if (saved != null) {
            val byPackage = installed.associateBy { it.packageName }
            val ids = saved.split(',').filter { it.isNotBlank() }.toMutableList()
            // Yeni gelen web kısayollarını, düzenlenmiş listeye de bir kez ekle (Netflix'in hemen yanına).
            if (!prefs.getBoolean(KEY_WEB_ADDED, false)) {
                prefs.edit().putBoolean(KEY_WEB_ADDED, true).apply()
                var changed = false
                for ((info, nativePkg) in WEB_SHORTCUTS) {
                    val id = info.first
                    if (id in ids || byPackage[id] == null) continue
                    val at = ids.indexOf(nativePkg)
                    if (at >= 0) ids.add(at + 1, id) else ids.add(0, id)
                    changed = true
                }
                if (changed) prefs.edit().putString(KEY_FAVORITES, ids.joinToString(",")).apply()
            }
            return ids.mapNotNull { byPackage[it] }
        }
        return defaultFavorites(installed)
    }

    private fun defaultFavorites(installed: List<AppEntry>): List<AppEntry> {
        val result = LinkedHashMap<String, AppEntry>()
        for (pattern in DEFAULT_PATTERNS) {
            installed.filter { pattern.containsMatchIn(it.label) }.forEach { result.putIfAbsent(it.packageName, it) }
        }
        for (pkg in DEFAULT_PACKAGES) {
            installed.firstOrNull { it.packageName == pkg }?.let { result.putIfAbsent(it.packageName, it) }
        }
        return result.values.toList()
    }

    fun isFavorite(packageName: String) = favorites().any { it.packageName == packageName }

    fun setFavorites(packages: List<String>) {
        prefs.edit().putString(KEY_FAVORITES, packages.distinct().joinToString(",")).apply()
        notifyListeners()
    }

    fun toggleFavorite(packageName: String) {
        val current = favorites().map { it.packageName }.toMutableList()
        if (!current.remove(packageName)) current.add(packageName)
        setFavorites(current)
    }

    fun move(packageName: String, delta: Int) {
        val current = favorites().map { it.packageName }.toMutableList()
        val i = current.indexOf(packageName)
        if (i < 0) return
        val j = (i + delta).coerceIn(0, current.lastIndex)
        if (i == j) return
        current.removeAt(i)
        current.add(j, packageName)
        setFavorites(current)
    }

    fun resetFavorites() {
        prefs.edit().remove(KEY_FAVORITES).apply()
        notifyListeners()
    }

    /** Uygulama simgesi (önbellekli). */
    fun icon(packageName: String, sizePx: Int): Bitmap? {
        val key = "$packageName@$sizePx"
        iconCache.get(key)?.let { return it }
        val iconPackage = if (packageName.startsWith("web:")) find(packageName)?.iconPackage ?: return null else packageName
        return try {
            val bmp = appContext.packageManager.getApplicationIcon(iconPackage).toBitmap(sizePx, sizePx)
            iconCache.put(key, bmp)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    // --- Ayarlar ---

    /** Araçta uygulama açılınca telefonu kilitle (varsayılan kapalı: telefon özgürce kullanılsın). */
    var autoScreenOff: Boolean
        get() = prefs.getBoolean("auto_screen_off_v2", false)
        set(v) { prefs.edit().putBoolean("auto_screen_off_v2", v).apply(); notifyListeners() }

    var keepRunningWhenLocked: Boolean
        get() = prefs.getBoolean("keep_running_locked", true)
        set(v) { prefs.edit().putBoolean("keep_running_locked", v).apply(); notifyListeners() }

    /** Ekran paylaşımında telefonu yataya zorla (varsayılan kapalı: telefon dönmesin). */
    var forceLandscape: Boolean
        get() = prefs.getBoolean("force_landscape_v2", false)
        set(v) { prefs.edit().putBoolean("force_landscape_v2", v).apply(); notifyListeners() }

    var safetyNoticeShown: Boolean
        get() = prefs.getBoolean("safety_notice", false)
        set(v) { prefs.edit().putBoolean("safety_notice", v).apply() }
}
