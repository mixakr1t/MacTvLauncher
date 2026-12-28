package com.example.mactvlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder

data class AppItem(
    val name: String,
    val packageName: String,
    val icon: Bitmap
)

data class LauncherConfig(
    val dockPackages: List<String>,
    val allAppsOrder: List<String>,
    val hiddenPackages: List<String>,
    val city: String,
    val fastMode: Boolean,
    val showWeather: Boolean,
    val showClock: Boolean,
    val showSeconds: Boolean,
    val showSystemWidget: Boolean,
    val showDockLabels: Boolean,
    val dockAlpha: Float,
    val themeIndex: Int,
    val iconSizeDp: Int,
    val maxDockApps: Int,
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

        return LauncherConfig(
            dockPackages = dockList,
            allAppsOrder = orderList,
            hiddenPackages = hiddenList,
            city = prefs.getString("city", "Санкт-Петербург") ?: "Санкт-Петербург",
            fastMode = prefs.getBoolean("fast_mode", false),
            showWeather = prefs.getBoolean("show_weather", true),
            showClock = prefs.getBoolean("show_clock", true),
            showSeconds = prefs.getBoolean("show_seconds", false),
            showSystemWidget = prefs.getBoolean("show_sys_widget", true),
            showDockLabels = prefs.getBoolean("show_dock_labels", false),
            dockAlpha = prefs.getFloat("dock_alpha", 0.55f).coerceIn(0.15f, 0.95f),
            themeIndex = prefs.getInt("theme_idx", 0).coerceIn(0, 4),
            iconSizeDp = prefs.getInt("icon_size", 56).coerceIn(40, 96),
            maxDockApps = prefs.getInt("max_dock", 7).coerceIn(3, 10),
            wallpaperVersion = prefs.getLong("wp_ver", 0L)
        )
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

    fun saveFastMode(enabled: Boolean) {
        prefs.edit().putBoolean("fast_mode", enabled).apply()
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

    fun bumpWallpaperVersion() {
        prefs.edit().putLong("wp_ver", System.currentTimeMillis()).apply()
    }

    fun clearCustomWallpaper() {
        val f = getWallpaperFile()
        if (f.exists()) f.delete()
        bumpWallpaperVersion()
    }

    fun getWallpaperFile(): File = File(context.filesDir, "custom_wallpaper.jpg")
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
    return "⚡ $net • ОЗУ ${usedMb}/${totalMb} МБ"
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

suspend fun fetchWeather(city: String): String = withContext(Dispatchers.IO) {
    try {
        val enc = URLEncoder.encode(city, "UTF-8")
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=1&language=ru"
        val geoJson = JSONObject(URL(geoUrl).readText())
        val first = geoJson.getJSONArray("results").getJSONObject(0)
        val lat = first.getDouble("latitude")
        val lon = first.getDouble("longitude")

        val wUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current_weather=true"
        val wJson = JSONObject(URL(wUrl).readText())
        val temp = wJson.getJSONObject("current_weather").getDouble("temperature").toInt()
        val sign = if (temp > 0) "+" else ""
        "$sign${temp}°C • $city"
    } catch (e: Exception) {
        "Нет сети • $city"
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
