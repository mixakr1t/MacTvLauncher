package com.example.mactvlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder

const val FOLDER_PREFIX = "folder:"
const val WP_MODE_THEME = "theme"
const val WP_MODE_SINGLE = "single"
const val WP_MODE_INTERNET_RANDOM = "internet_random"
const val WP_MODE_CUSTOM_RANDOM = "custom_random"

val WALLPAPER_INTERVALS = listOf(0, 1, 5, 15, 30, 60, 360, 1440)
val AMBIENT_TIMEOUTS = listOf(0, 1, 3, 5, 10)

fun formatWallpaperInterval(min: Int): String = when (min) {
    0 -> "Выкл (вручную)"
    1 -> "1 минута"
    5 -> "5 минут"
    15 -> "15 минут"
    30 -> "30 минут"
    60 -> "1 час"
    360 -> "6 часов"
    1440 -> "24 часа"
    else -> "$min мин"
}

fun formatAmbientTimeout(min: Int): String = when (min) {
    0 -> "Выкл"
    1 -> "1 мин"
    else -> "$min мин"
}

data class AppItem(
    val name: String,
    val packageName: String,
    val icon: Bitmap
)

data class DockFolder(
    val id: String,
    val name: String,
    val packages: List<String>
)

data class WeatherData(
    val temp: String,
    val condition: String,
    val icon: String,
    val city: String,
    val code: Int = -1
)

data class TvSourceItem(
    val id: String,
    val label: String,
    val type: Int
)

data class LauncherConfig(
    val dockPackages: List<String>,
    val folders: List<DockFolder>,
    val customNames: Map<String, String>,
    val allAppsOrder: List<String>,
    val hiddenPackages: List<String>,
    val city: String,
    val githubRepo: String,
    val fastMode: Boolean,
    val alwaysOnServer: Boolean,
    val nightDimming: Boolean,
    val ambientTimeoutMin: Int,
    val autoLaunchPackage: String,
    val showWeather: Boolean,
    val showClock: Boolean,
    val showSeconds: Boolean,
    val showSystemWidget: Boolean,
    val showDockLabels: Boolean,
    val dockAlpha: Float,
    val themeIndex: Int,
    val iconSizeDp: Int,
    val maxDockApps: Int,
    val wallpaperMode: String,
    val wallpaperIntervalMin: Int,
    val currentCustomWallpaper: String,
    val wallpaperVersion: Long
)

class LauncherPrefs(private val context: Context) {
    private val prefs = context.getSharedPreferences("mactv_prefs", Context.MODE_PRIVATE)

    fun load(): LauncherConfig {
        val dockRaw = prefs.getString("dock", "") ?: ""
        val dockList = if (dockRaw.isBlank()) emptyList() else dockRaw.split(",").filter { it.isNotBlank() }

        val orderRaw = prefs.getString("apps_order", "") ?: ""
        val orderList = if (orderRaw.isBlank()) emptyList() else orderRaw.split(",").filter { it.isNotBlank() }

        val hiddenRaw = prefs.getString("hidden", "") ?: ""
        val hiddenList = if (hiddenRaw.isBlank()) emptyList() else hiddenRaw.split(",").filter { it.isNotBlank() }

        val folders = parseFolders(prefs.getString("folders_json", "[]") ?: "[]")
        val customNames = parseCustomNames(prefs.getString("custom_names_json", "{}") ?: "{}")

        return LauncherConfig(
            dockPackages = dockList,
            folders = folders,
            customNames = customNames,
            allAppsOrder = orderList,
            hiddenPackages = hiddenList,
            city = prefs.getString("city", "Санкт-Петербург") ?: "Санкт-Петербург",
            githubRepo = prefs.getString("github_repo", "") ?: "",
            fastMode = prefs.getBoolean("fast_mode", false),
            alwaysOnServer = prefs.getBoolean("always_on_server", false),
            nightDimming = prefs.getBoolean("night_dimming", false),
            ambientTimeoutMin = prefs.getInt("ambient_timeout_min", 0),
            autoLaunchPackage = prefs.getString("auto_launch_pkg", "") ?: "",
            showWeather = prefs.getBoolean("show_weather", true),
            showClock = prefs.getBoolean("show_clock", true),
            showSeconds = prefs.getBoolean("show_seconds", false),
            showSystemWidget = prefs.getBoolean("show_sys_widget", true),
            showDockLabels = prefs.getBoolean("show_dock_labels", false),
            dockAlpha = prefs.getFloat("dock_alpha", 0.55f).coerceIn(0.15f, 0.95f),
            themeIndex = prefs.getInt("theme_idx", 0).coerceIn(0, 4),
            iconSizeDp = prefs.getInt("icon_size", 56).coerceIn(40, 96),
            maxDockApps = prefs.getInt("max_dock", 7).coerceIn(3, 10),
            wallpaperMode = prefs.getString("wp_mode", WP_MODE_THEME) ?: WP_MODE_THEME,
            wallpaperIntervalMin = prefs.getInt("wp_interval_min", 30),
            currentCustomWallpaper = prefs.getString("wp_custom_current", "") ?: "",
            wallpaperVersion = prefs.getLong("wp_ver", 0L)
        )
    }

    private fun parseCustomNames(raw: String): Map<String, String> {
        return try {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k).trim()
                if (v.isNotBlank()) map[k] = v
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun serializeCustomNames(map: Map<String, String>): String {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            if (v.isNotBlank()) obj.put(k, v.trim())
        }
        return obj.toString()
    }

    fun setCustomAppName(pkg: String, newName: String) {
        val map = load().customNames.toMutableMap()
        val trimmed = newName.trim()
        if (trimmed.isBlank()) map.remove(pkg) else map[pkg] = trimmed
        prefs.edit().putString("custom_names_json", serializeCustomNames(map)).apply()
    }

    private fun parseFolders(raw: String): List<DockFolder> {
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<DockFolder>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val pkgsArr = obj.optJSONArray("packages") ?: JSONArray()
                val pkgs = mutableListOf<String>()
                for (j in 0 until pkgsArr.length()) {
                    val p = pkgsArr.optString(j)
                    if (p.isNotBlank()) pkgs.add(p)
                }
                result.add(
                    DockFolder(
                        id = obj.optString("id", "f_$i"),
                        name = obj.optString("name", "Папка"),
                        packages = pkgs.distinct()
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun serializeFolders(folders: List<DockFolder>): String {
        val arr = JSONArray()
        folders.forEach { f ->
            val obj = JSONObject().apply {
                put("id", f.id)
                put("name", f.name)
                val pArr = JSONArray()
                f.packages.distinct().forEach { pArr.put(it) }
                put("packages", pArr)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun saveFolders(folders: List<DockFolder>) {
        prefs.edit().putString("folders_json", serializeFolders(folders)).apply()
    }

    fun saveDock(packages: List<String>) {
        prefs.edit().putString("dock", packages.distinct().joinToString(",")).apply()
    }

    fun saveAllAppsOrder(packages: List<String>) {
        prefs.edit().putString("apps_order", packages.distinct().joinToString(",")).apply()
    }

    fun saveHidden(packages: List<String>) {
        prefs.edit().putString("hidden", packages.distinct().joinToString(",")).apply()
    }

    fun saveCity(city: String) {
        prefs.edit().putString("city", city.trim()).apply()
    }

    fun saveGithubRepo(repo: String) {
        val clean = repo.trim().removePrefix("https://github.com/").removePrefix("http://github.com/").trim('/')
        prefs.edit().putString("github_repo", clean).apply()
    }

    fun saveFastMode(enabled: Boolean) {
        prefs.edit().putBoolean("fast_mode", enabled).apply()
    }

    fun saveAlwaysOnServer(enabled: Boolean) {
        prefs.edit().putBoolean("always_on_server", enabled).apply()
    }

    fun saveNightDimming(enabled: Boolean) {
        prefs.edit().putBoolean("night_dimming", enabled).apply()
    }

    fun saveAmbientTimeoutMin(minutes: Int) {
        prefs.edit().putInt("ambient_timeout_min", minutes).apply()
    }

    fun saveAutoLaunchPackage(pkg: String) {
        prefs.edit().putString("auto_launch_pkg", pkg.trim()).apply()
    }

    fun saveShowWeather(show: Boolean) {
        prefs.edit().putBoolean("show_weather", show).apply()
    }

    fun saveShowClock(show: Boolean) {
        prefs.edit().putBoolean("show_clock", show).apply()
    }

    fun saveShowSeconds(show: Boolean) {
        prefs.edit().putBoolean("show_seconds", show).apply()
    }

    fun saveShowSystemWidget(show: Boolean) {
        prefs.edit().putBoolean("show_sys_widget", show).apply()
    }

    fun saveShowDockLabels(show: Boolean) {
        prefs.edit().putBoolean("show_dock_labels", show).apply()
    }

    fun saveDockAlpha(alpha: Float) {
        prefs.edit().putFloat("dock_alpha", alpha.coerceIn(0.15f, 0.95f)).apply()
    }

    fun saveThemeIndex(index: Int) {
        prefs.edit().putInt("theme_idx", index.coerceIn(0, 4)).apply()
    }

    fun saveIconSize(size: Int) {
        prefs.edit().putInt("icon_size", size.coerceIn(40, 96)).apply()
    }

    fun saveMaxDockApps(count: Int) {
        prefs.edit().putInt("max_dock", count.coerceIn(3, 10)).apply()
    }

    fun saveWallpaperMode(mode: String) {
        prefs.edit().putString("wp_mode", mode).apply()
        bumpWallpaperVersion()
    }

    fun saveWallpaperIntervalMin(minutes: Int) {
        prefs.edit().putInt("wp_interval_min", minutes).apply()
    }

    fun bumpWallpaperVersion() {
        prefs.edit().putLong("wp_ver", System.currentTimeMillis()).apply()
    }

    fun clearCustomWallpaper() {
        val f = getWallpaperFile()
        if (f.exists()) f.delete()
        prefs.edit().putString("wp_mode", WP_MODE_THEME).apply()
        bumpWallpaperVersion()
    }

    fun getWallpaperFile(): File = File(context.filesDir, "custom_wallpaper.jpg")

    fun getCustomWallpapersDir(): File {
        val dir = File(context.filesDir, "custom_wallpapers")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listCustomWallpapers(): List<File> {
        return getCustomWallpapersDir().listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jpg") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun addCustomWallpaper(src: File): Boolean {
        val existing = listCustomWallpapers()
        if (existing.size >= 10) return false
        return try {
            val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return false
            val scaled = Bitmap.createScaledBitmap(bmp, 1920, 1080, true)
            val dst = File(getCustomWallpapersDir(), "wp_${System.currentTimeMillis()}.jpg")
            FileOutputStream(dst).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            bmp.recycle()
            scaled.recycle()
            if (prefs.getString("wp_custom_current", "").isNullOrBlank()) {
                prefs.edit().putString("wp_custom_current", dst.name).apply()
            }
            bumpWallpaperVersion()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deleteCustomWallpaper(fileName: String) {
        val f = File(getCustomWallpapersDir(), fileName)
        if (f.exists()) f.delete()
        val remaining = listCustomWallpapers()
        if (remaining.isEmpty() && load().wallpaperMode == WP_MODE_CUSTOM_RANDOM) {
            saveWallpaperMode(WP_MODE_THEME)
        } else {
            if (load().currentCustomWallpaper == fileName) {
                prefs.edit().putString("wp_custom_current", remaining.firstOrNull()?.name ?: "").apply()
            }
            bumpWallpaperVersion()
        }
    }

    fun pickNextCustomWallpaper(): Boolean {
        val list = listCustomWallpapers()
        if (list.isEmpty()) return false
        val current = load().currentCustomWallpaper
        val candidates = if (list.size > 1) list.filter { it.name != current } else list
        val picked = candidates.random()
        prefs.edit().putString("wp_custom_current", picked.name).apply()
        bumpWallpaperVersion()
        return true
    }

    fun getCurrentCustomWallpaperFile(): File? {
        val list = listCustomWallpapers()
        if (list.isEmpty()) return null
        val current = load().currentCustomWallpaper
        return list.find { it.name == current } ?: list.first()
    }

    fun exportBackupJson(): String {
        val c = load()
        return JSONObject().apply {
            put("dock", c.dockPackages.joinToString(","))
            put("folders_json", serializeFolders(c.folders))
            put("custom_names_json", serializeCustomNames(c.customNames))
            put("apps_order", c.allAppsOrder.joinToString(","))
            put("hidden", c.hiddenPackages.joinToString(","))
            put("city", c.city)
            put("github_repo", c.githubRepo)
            put("fast_mode", c.fastMode)
            put("always_on_server", c.alwaysOnServer)
            put("night_dimming", c.nightDimming)
            put("ambient_timeout_min", c.ambientTimeoutMin)
            put("auto_launch_pkg", c.autoLaunchPackage)
            put("show_weather", c.showWeather)
            put("show_clock", c.showClock)
            put("show_seconds", c.showSeconds)
            put("show_sys_widget", c.showSystemWidget)
            put("show_dock_labels", c.showDockLabels)
            put("dock_alpha", c.dockAlpha.toDouble())
            put("theme_idx", c.themeIndex)
            put("icon_size", c.iconSizeDp)
            put("max_dock", c.maxDockApps)
            put("wp_mode", c.wallpaperMode)
            put("wp_interval_min", c.wallpaperIntervalMin)
        }.toString(2)
    }

    fun importBackupJson(jsonStr: String): Boolean {
        return try {
            val j = JSONObject(jsonStr)
            prefs.edit().apply {
                if (j.has("dock")) putString("dock", j.optString("dock"))
                if (j.has("folders_json")) putString("folders_json", j.optString("folders_json", "[]"))
                if (j.has("custom_names_json")) putString("custom_names_json", j.optString("custom_names_json", "{}"))
                if (j.has("apps_order")) putString("apps_order", j.optString("apps_order"))
                if (j.has("hidden")) putString("hidden", j.optString("hidden"))
                if (j.has("city")) putString("city", j.optString("city", "Санкт-Петербург"))
                if (j.has("github_repo")) putString("github_repo", j.optString("github_repo", ""))
                if (j.has("fast_mode")) putBoolean("fast_mode", j.optBoolean("fast_mode"))
                if (j.has("always_on_server")) putBoolean("always_on_server", j.optBoolean("always_on_server"))
                if (j.has("night_dimming")) putBoolean("night_dimming", j.optBoolean("night_dimming"))
                if (j.has("ambient_timeout_min")) putInt("ambient_timeout_min", j.optInt("ambient_timeout_min", 0))
                if (j.has("auto_launch_pkg")) putString("auto_launch_pkg", j.optString("auto_launch_pkg"))
                if (j.has("show_weather")) putBoolean("show_weather", j.optBoolean("show_weather", true))
                if (j.has("show_clock")) putBoolean("show_clock", j.optBoolean("show_clock", true))
                if (j.has("show_seconds")) putBoolean("show_seconds", j.optBoolean("show_seconds", false))
                if (j.has("show_sys_widget")) putBoolean("show_sys_widget", j.optBoolean("show_sys_widget", true))
                if (j.has("show_dock_labels")) putBoolean("show_dock_labels", j.optBoolean("show_dock_labels", false))
                if (j.has("dock_alpha")) putFloat("dock_alpha", j.optDouble("dock_alpha", 0.55).toFloat())
                if (j.has("theme_idx")) putInt("theme_idx", j.optInt("theme_idx", 0))
                if (j.has("icon_size")) putInt("icon_size", j.optInt("icon_size", 56))
                if (j.has("max_dock")) putInt("max_dock", j.optInt("max_dock", 7))
                if (j.has("wp_mode")) putString("wp_mode", j.optString("wp_mode", WP_MODE_THEME))
                if (j.has("wp_interval_min")) putInt("wp_interval_min", j.optInt("wp_interval_min", 30))
            }.apply()
            true
        } catch (_: Exception) {
            false
        }
    }
}

fun downloadLatestGithubApk(repo: String, dstFile: File): Pair<Boolean, String> {
    if (repo.isBlank() || !repo.contains("/")) {
        return false to "Укажи репозиторий в формате user/repo"
    }
    return try {
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MacTvLauncher/3.0")
        }
        if (conn.responseCode != 200) {
            return false to "Релиз не найден (HTTP ${conn.responseCode})"
        }
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        val assets = json.optJSONArray("assets") ?: return false to "В релизе нет файлов"
        var apkUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = a.optString("browser_download_url")
                break
            }
        }
        if (apkUrl.isNullOrBlank()) return false to "В релизе не найден .apk файл"

        var currentUrl = apkUrl
        var downloaded = false
        repeat(5) {
            if (downloaded) return@repeat
            val dlConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 60000
                setRequestProperty("User-Agent", "MacTvLauncher/3.0")
            }
            val code = dlConn.responseCode
            if (code in 300..399) {
                currentUrl = dlConn.getHeaderField("Location") ?: return false to "Ошибка редиректа"
                dlConn.disconnect()
            } else if (code == 200) {
                dlConn.inputStream.use { input ->
                    FileOutputStream(dstFile).use { output -> input.copyTo(output) }
                }
                downloaded = true
            } else {
                dlConn.disconnect()
                return false to "Ошибка скачивания (HTTP $code)"
            }
        }
        if (downloaded) true to (json.optString("tag_name", "обновление")) else false to "Не удалось скачать APK"
    } catch (e: Exception) {
        false to "Ошибка сети: ${e.message}"
    }
}

fun installApkFile(context: Context, apkFile: File) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}

private fun downloadBitmapWithRedirects(startUrl: String): Bitmap? {
    var currentUrl = startUrl
    repeat(5) {
        val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 12000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV) MacTvLauncher/3.0")
        }
        val code = conn.responseCode
        if (code in 300..399) {
            val loc = conn.getHeaderField("Location") ?: return null
            currentUrl = URL(URL(currentUrl), loc).toString()
            conn.disconnect()
        } else if (code == 200) {
            return conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } else {
            conn.disconnect()
            return null
        }
    }
    return null
}

fun downloadRandomWallpaperSync(prefs: LauncherPrefs): Boolean {
    val seed = System.currentTimeMillis()
    val sources = listOf(
        "https://picsum.photos/1920/1080?random=$seed",
        "https://bing.biturl.top/?resolution=1920&format=image&index=random&mkt=en-US",
        "https://loremflickr.com/1920/1080/landscape,nature?lock=${seed % 10000}"
    )
    for (url in sources) {
        try {
            val bmp = downloadBitmapWithRedirects(url) ?: continue
            val scaled = Bitmap.createScaledBitmap(bmp, 1920, 1080, true)
            val dst = prefs.getWallpaperFile()
            FileOutputStream(dst).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            bmp.recycle()
            scaled.recycle()
            prefs.saveWallpaperMode(WP_MODE_INTERNET_RANDOM)
            return true
        } catch (_: Exception) {
            continue
        }
    }
    return false
}

suspend fun downloadRandomWallpaper(prefs: LauncherPrefs): Boolean = withContext(Dispatchers.IO) {
    downloadRandomWallpaperSync(prefs)
}

fun loadInstalledApps(context: Context): List<AppItem> {
    val pm = context.packageManager
    val found = LinkedHashMap<String, AppItem>()

    val intents = listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    )

    for (intent in intents) {
        val list = pm.queryIntentActivities(intent, 0)
        for (ri in list) {
            val pkg = ri.activityInfo.packageName
            if (pkg == context.packageName || found.containsKey(pkg)) continue
            val label = ri.loadLabel(pm).toString()
            val icon = drawableToBitmap(ri.loadIcon(pm))
            found[pkg] = AppItem(label, pkg, icon)
        }
    }
    return found.values.sortedBy { it.name.lowercase() }
}

fun launchApp(context: Context, packageName: String) {
    val pm = context.packageManager
    val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
        ?: pm.getLaunchIntentForPackage(packageName)
    if (intent != null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

fun loadTvSources(context: Context): List<TvSourceItem> {
    return try {
        val tvManager = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
            ?: return emptyList()
        tvManager.tvInputList
            .filter { it.isPassthroughInput }
            .map { info ->
                val customLabel = info.loadCustomLabel(context)?.toString()
                val baseLabel = info.loadLabel(context)?.toString() ?: "Источник"
                val label = if (!customLabel.isNullOrBlank() && customLabel != baseLabel) {
                    "$baseLabel ($customLabel)"
                } else {
                    baseLabel
                }
                TvSourceItem(id = info.id, label = label, type = info.type)
            }
            .sortedBy { it.label }
    } catch (_: Exception) {
        emptyList()
    }
}

fun switchTvSource(context: Context, inputId: String) {
    try {
        val uri = TvContract.buildChannelUriForPassthroughInput(inputId)
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}

fun openSystemSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

fun openAppInfo(context: Context, packageName: String) {
    try {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}

fun getSystemStatsText(context: Context): String {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    val availMb = mi.availMem / (1024 * 1024)
    val totalMb = mi.totalMem / (1024 * 1024)
    val usedMb = (totalMb - availMb).coerceAtLeast(0)

    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val net = when {
        caps == null -> "Нет сети"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        else -> "Онлайн"
    }
    val vpnActive = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    val vpnBadge = if (vpnActive) " • 🔒 VPN" else ""
    return "⚡ $net$vpnBadge • ОЗУ ${usedMb}/${totalMb} МБ"
}

fun cleanRamMemory(context: Context): Int {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
    System.gc()
    Runtime.getRuntime().gc()
    val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
    return ((after - before) / (1024 * 1024)).toInt().coerceAtLeast(0)
}

fun getStorageStats(): Triple<Double, Double, Int> {
    return try {
        val stat = StatFs(Environment.getDataDirectory().path)
        val totalBytes = stat.totalBytes.toDouble()
        val availBytes = stat.availableBytes.toDouble()
        val usedBytes = (totalBytes - availBytes).coerceAtLeast(0.0)
        val gb = 1024.0 * 1024.0 * 1024.0
        val freeGb = availBytes / gb
        val totalGb = totalBytes / gb
        val pct = if (totalBytes > 0) ((usedBytes / totalBytes) * 100).toInt().coerceIn(0, 100) else 0
        Triple(freeGb, totalGb, pct)
    } catch (_: Exception) {
        Triple(0.0, 0.0, 0)
    }
}

private fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return Bitmap.createScaledBitmap(drawable.bitmap, 160, 160, true)
    }
    val bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp
}

private fun httpGet(urlStr: String): String {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
        requestMethod = "GET"
        setRequestProperty("User-Agent", "MacTvLauncher/3.0")
    }
    return conn.inputStream.bufferedReader().use { it.readText() }
}

private fun mapWeatherCode(code: Int): Pair<String, String> = when (code) {
    0 -> "☀️" to "Ясно"
    1, 2 -> "⛅" to "Малооблачно"
    3 -> "☁️" to "Пасмурно"
    45, 48 -> "🌫" to "Туман"
    51, 53, 55, 56, 57 -> "🌦" to "Морось"
    61, 63, 65, 66, 67, 80, 81, 82 -> "🌧" to "Дождь"
    71, 73, 75, 77, 85, 86 -> "❄️" to "Снег"
    95, 96, 99 -> "⛈" to "Гроза"
    else -> "🌤" to "Облачно"
}

suspend fun fetchWeatherData(city: String): WeatherData = withContext(Dispatchers.IO) {
    try {
        val enc = URLEncoder.encode(city.ifBlank { "Санкт-Петербург" }, "UTF-8")
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=1&language=ru"
        val geoJson = JSONObject(httpGet(geoUrl))
        val results = geoJson.optJSONArray("results")
        if (results == null || results.length() == 0) {
            return@withContext WeatherData("--°", "Город не найден", "❓", city, -1)
        }
        val first = results.getJSONObject(0)
        val lat = first.getDouble("latitude")
        val lon = first.getDouble("longitude")
        val resolvedName = first.optString("name", city)

        val wUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code"
        val wJson = JSONObject(httpGet(wUrl))
        val current = wJson.getJSONObject("current")
        val temp = current.getDouble("temperature_2m").toInt()
        val code = current.optInt("weather_code", 0)
        val (icon, cond) = mapWeatherCode(code)
        val sign = if (temp > 0) "+" else ""
        WeatherData(temp = "$sign${temp}°", condition = cond, icon = icon, city = resolvedName, code = code)
    } catch (e: Exception) {
        WeatherData("--°", "Нет сети", "📡", city, -1)
    }
}

fun getLocalIpAddress(): String {
    return try {
        val interfaces = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .filterNot {
                val n = it.name.lowercase()
                n.startsWith("tun") || n.startsWith("wg") || n.startsWith("ppp") || n.startsWith("dummy")
            }

        val preferred = interfaces.sortedByDescending {
            val n = it.name.lowercase()
            n.startsWith("wlan") || n.startsWith("eth")
        }

        preferred
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress ?: "127.0.0.1"
    } catch (e: Exception) {
        "127.0.0.1"
    }
}

fun generateQrBitmap(text: String, size: Int = 360): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
    for (x in 0 until size) {
        for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
    }
    return bmp
}
