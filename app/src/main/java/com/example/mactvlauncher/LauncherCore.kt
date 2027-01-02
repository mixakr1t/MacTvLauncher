package com.example.mactvlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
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
val WIDGET_STYLE_NAMES = listOf("macOS Glass", "Неон", "Минимализм", "Светлый Frost")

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

data class CustomWidget(
    val id: String,
    val icon: String,
    val title: String,
    val subtitle: String,
    val accentHex: String = "#0A84FF"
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
    val customWidgets: List<CustomWidget>,
    val allAppsOrder: List<String>,
    val hiddenPackages: List<String>,
    val city: String,
    val fastMode: Boolean,
    val alwaysOnServer: Boolean,
    val nightDimming: Boolean,
    val ambientTimeoutMin: Int,
    val autoLaunchPackage: String,
    val showWeather: Boolean,
    val showClock: Boolean,
    val showSeconds: Boolean,
    val showSystemWidget: Boolean,
    val showStorageWidget: Boolean,
    val showDockLabels: Boolean,
    val dockAlpha: Float,
    val themeIndex: Int,
    val widgetStyleIndex: Int,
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
        val customWidgets = parseCustomWidgets(prefs.getString("custom_widgets_json", "[]") ?: "[]")

        return LauncherConfig(
            dockPackages = dockList,
            folders = folders,
            customNames = customNames,
            customWidgets = customWidgets,
            allAppsOrder = orderList,
            hiddenPackages = hiddenList,
            city = prefs.getString("city", "Санкт-Петербург") ?: "Санкт-Петербург",
            fastMode = prefs.getBoolean("fast_mode", false),
            alwaysOnServer = prefs.getBoolean("always_on_server", false),
            nightDimming = prefs.getBoolean("night_dimming", false),
            ambientTimeoutMin = prefs.getInt("ambient_timeout_min", 0),
            autoLaunchPackage = prefs.getString("auto_launch_pkg", "") ?: "",
            showWeather = prefs.getBoolean("show_weather", true),
            showClock = prefs.getBoolean("show_clock", true),
            showSeconds = prefs.getBoolean("show_seconds", false),
            showSystemWidget = prefs.getBoolean("show_sys_widget", true),
            showStorageWidget = prefs.getBoolean("show_storage_widget", false),
            showDockLabels = prefs.getBoolean("show_dock_labels", false),
            dockAlpha = prefs.getFloat("dock_alpha", 0.55f).coerceIn(0.15f, 0.95f),
            themeIndex = prefs.getInt("theme_idx", 0).coerceIn(0, 4),
            widgetStyleIndex = prefs.getInt("widget_style_idx", 0).coerceIn(0, WIDGET_STYLE_NAMES.lastIndex),
            iconSizeDp = prefs.getInt("icon_size", 56).coerceIn(40, 96),
            maxDockApps = prefs.getInt("max_dock", 7).coerceIn(3, 10),
            wallpaperMode = prefs.getString("wp_mode", WP_MODE_THEME) ?: WP_MODE_THEME,
            wallpaperIntervalMin = prefs.getInt("wp_interval_min", 30),
            currentCustomWallpaper = prefs.getString("wp_custom_current", "") ?: "",
            wallpaperVersion = prefs.getLong("wp_ver", 0L)
        )
    }

    private fun parseCustomWidgets(raw: String): List<CustomWidget> {
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<CustomWidget>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    CustomWidget(
                        id = obj.optString("id", "w_$i"),
                        icon = obj.optString("icon", "✨"),
                        title = obj.optString("title", "Виджет"),
                        subtitle = obj.optString("subtitle", ""),
                        accentHex = obj.optString("accentHex", "#0A84FF")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun serializeCustomWidgets(widgets: List<CustomWidget>): String {
        val arr = JSONArray()
        widgets.forEach { w ->
            arr.put(
                JSONObject().apply {
                    put("id", w.id)
                    put("icon", w.icon)
                    put("title", w.title)
                    put("subtitle", w.subtitle)
                    put("accentHex", w.accentHex)
                }
            )
        }
        return arr.toString()
    }

    fun saveCustomWidgets(widgets: List<CustomWidget>) {
        prefs.edit().putString("custom_widgets_json", serializeCustomWidgets(widgets)).apply()
    }

    fun importCustomWidgetFromJson(jsonStr: String): Boolean {
        return try {
            val trimmed = jsonStr.trim()
            val current = load().customWidgets.toMutableList()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    current.add(
                        CustomWidget(
                            id = "w_${System.currentTimeMillis()}_$i",
                            icon = o.optString("icon", "✨").ifBlank { "✨" },
                            title = o.optString("title", "Виджет").ifBlank { "Виджет" },
                            subtitle = o.optString("subtitle", ""),
                            accentHex = o.optString("accentHex", "#0A84FF").ifBlank { "#0A84FF" }
                        )
                    )
                }
            } else {
                val o = JSONObject(trimmed)
                current.add(
                    CustomWidget(
                        id = "w_${System.currentTimeMillis()}",
                        icon = o.optString("icon", "✨").ifBlank { "✨" },
                        title = o.optString("title", "Виджет").ifBlank { "Виджет" },
                        subtitle = o.optString("subtitle", ""),
                        accentHex = o.optString("accentHex", "#0A84FF").ifBlank { "#0A84FF" }
                    )
                )
            }
            saveCustomWidgets(current.takeLast(6))
            true
        } catch (_: Exception) {
            false
        }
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

    fun saveShowStorageWidget(show: Boolean) {
        prefs.edit().putBoolean("show_storage_widget", show).apply()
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

    fun saveWidgetStyleIndex(index: Int) {
        prefs.edit().putInt("widget_style_idx", index.coerceIn(0, WIDGET_STYLE_NAMES.lastIndex)).apply()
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
        } catch (_: Throwable) {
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
            put("custom_widgets_json", serializeCustomWidgets(c.customWidgets))
            put("apps_order", c.allAppsOrder.joinToString(","))
            put("hidden", c.hiddenPackages.joinToString(","))
            put("city", c.city)
            put("fast_mode", c.fastMode)
            put("always_on_server", c.alwaysOnServer)
            put("night_dimming", c.nightDimming)
            put("ambient_timeout_min", c.ambientTimeoutMin)
            put("auto_launch_pkg", c.autoLaunchPackage)
            put("show_weather", c.showWeather)
            put("show_clock", c.showClock)
            put("show_seconds", c.showSeconds)
            put("show_sys_widget", c.showSystemWidget)
            put("show_storage_widget", c.showStorageWidget)
            put("show_dock_labels", c.showDockLabels)
            put("dock_alpha", c.dockAlpha.toDouble())
            put("theme_idx", c.themeIndex)
            put("widget_style_idx", c.widgetStyleIndex)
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
                if (j.has("custom_widgets_json")) putString("custom_widgets_json", j.optString("custom_widgets_json", "[]"))
                if (j.has("apps_order")) putString("apps_order", j.optString("apps_order"))
                if (j.has("hidden")) putString("hidden", j.optString("hidden"))
                if (j.has("city")) putString("city", j.optString("city", "Санкт-Петербург"))
                if (j.has("fast_mode")) putBoolean("fast_mode", j.optBoolean("fast_mode"))
                if (j.has("always_on_server")) putBoolean("always_on_server", j.optBoolean("always_on_server"))
                if (j.has("night_dimming")) putBoolean("night_dimming", j.optBoolean("night_dimming"))
                if (j.has("ambient_timeout_min")) putInt("ambient_timeout_min", j.optInt("ambient_timeout_min", 0))
                if (j.has("auto_launch_pkg")) putString("auto_launch_pkg", j.optString("auto_launch_pkg"))
                if (j.has("show_weather")) putBoolean("show_weather", j.optBoolean("show_weather", true))
                if (j.has("show_clock")) putBoolean("show_clock", j.optBoolean("show_clock", true))
                if (j.has("show_seconds")) putBoolean("show_seconds", j.optBoolean("show_seconds", false))
                if (j.has("show_sys_widget")) putBoolean("show_sys_widget", j.optBoolean("show_sys_widget", true))
                if (j.has("show_storage_widget")) putBoolean("show_storage_widget", j.optBoolean("show_storage_widget", false))
                if (j.has("show_dock_labels")) putBoolean("show_dock_labels", j.optBoolean("show_dock_labels", false))
                if (j.has("dock_alpha")) putFloat("dock_alpha", j.optDouble("dock_alpha", 0.55).toFloat())
                if (j.has("theme_idx")) putInt("theme_idx", j.optInt("theme_idx", 0))
                if (j.has("widget_style_idx")) putInt("widget_style_idx", j.optInt("widget_style_idx", 0))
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

fun dispatchPlayPauseRobust(context: Context) {
    Thread {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@Thread
            val downTime = SystemClock.uptimeMillis()
            val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
            am.dispatchMediaKeyEvent(downEvent)
            Thread.sleep(50)
            val upTime = SystemClock.uptimeMillis()
            val upEvent = KeyEvent(downTime, upTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
            am.dispatchMediaKeyEvent(upEvent)
        } catch (_: Exception) {}
    }.start()
}

fun buildStyledTvOverlayCard(context: Context, rawText: String): View {
    val density = context.resources.displayMetrics.density
    val cleanText = rawText.removePrefix("📩 ").trim()
    val isUserMsg = rawText.startsWith("📩 ")

    val root = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = (34 * density).toInt()
        val padV = (24 * density).toInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#F5171924"), Color.parseColor("#F510111A"))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28 * density
            setStroke((1.5f * density).toInt(), Color.parseColor("#44FFFFFF"))
        }
        elevation = 24 * density
    }

    val iconBadge = TextView(context).apply {
        text = if (isUserMsg) "💬" else "⚡"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        gravity = Gravity.CENTER
        val size = (58 * density).toInt()
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginEnd = (20 * density).toInt()
        }
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#330A84FF"))
        }
    }

    val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        maxWidth = (context.resources.displayMetrics.widthPixels * 0.65f).toInt()
    }

    val header = TextView(context).apply {
        text = if (isUserMsg) "СООБЩЕНИЕ С ТЕЛЕФОНА" else "MACTV LAUNCHER"
        setTextColor(Color.parseColor("#FF64B5F6"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.12f
    }

    val body = TextView(context).apply {
        text = cleanText
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        typeface = Typeface.DEFAULT_BOLD
        maxWidth = (context.resources.displayMetrics.widthPixels * 0.65f).toInt()
        setPadding(0, (4 * density).toInt(), 0, 0)
    }

    textCol.addView(header)
    textCol.addView(body)
    root.addView(iconBadge)
    root.addView(textCol)
    return root
}

private var directOverlayView: View? = null
private var directOverlayRunnable: Runnable? = null
private val directOverlayHandler = Handler(Looper.getMainLooper())

fun showBigOverlayDirect(context: Context, text: String, durationMs: Long = 5000L): Boolean {
    if (!Settings.canDrawOverlays(context)) return false
    return try {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        directOverlayRunnable?.let { directOverlayHandler.removeCallbacks(it) }
        directOverlayView?.let { runCatching { wm.removeView(it) } }
        directOverlayView = null

        val card = buildStyledTvOverlayCard(context, text)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        card.alpha = 0f
        card.scaleX = 0.9f
        card.scaleY = 0.9f
        wm.addView(card, params)
        directOverlayView = card
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).start()

        val r = Runnable {
            val v = directOverlayView ?: return@Runnable
            v.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(220).withEndAction {
                directOverlayView?.let { runCatching { wm.removeView(it) } }
                directOverlayView = null
            }.start()
        }
        directOverlayRunnable = r
        directOverlayHandler.postDelayed(r, durationMs)
        true
    } catch (_: Exception) {
        false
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

fun uninstallApp(context: Context, packageName: String) {
    try {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}

private fun downloadBitmapWithRedirects(startUrl: String): Bitmap? {
    var currentUrl = startUrl
    repeat(5) {
        val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 12000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
        }
        try {
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return null
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else if (code == 200) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.isEmpty()) return null
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } else {
                return null
            }
        } finally {
            conn.disconnect()
        }
    }
    return null
}

private fun fetchOfficialBingWallpaperUrl(): String? {
    return try {
        val idx = (0..7).random()
        val mkt = listOf("en-US", "de-DE", "ja-JP", "fr-FR").random()
        val apiUrl = "https://www.bing.com/HPImageArchive.aspx?format=js&idx=$idx&n=1&mkt=$mkt"
        val jsonStr = httpGet(apiUrl)
        val arr = JSONObject(jsonStr).optJSONArray("images") ?: return null
        if (arr.length() == 0) return null
        val path = arr.getJSONObject(0).optString("url")
        if (path.isBlank()) null else "https://www.bing.com$path"
    } catch (_: Exception) {
        null
    }
}

fun downloadRandomWallpaperSync(prefs: LauncherPrefs): Boolean {
    val seed = System.currentTimeMillis()
    val sources = buildList {
        fetchOfficialBingWallpaperUrl()?.let { add(it) }
        add("https://picsum.photos/1920/1080?random=$seed")
        add("https://loremflickr.com/1920/1080/landscape,nature?lock=${seed % 10000}")
    }
    for (url in sources) {
        try {
            val bmp = downloadBitmapWithRedirects(url) ?: continue
            val dst = prefs.getWallpaperFile()
            FileOutputStream(dst).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            bmp.recycle()
            prefs.saveWallpaperMode(WP_MODE_INTERNET_RANDOM)
            return true
        } catch (_: Throwable) {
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

fun cleanRamMemory(context: Context): Pair<Int, Int> {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem

    var killedCount = 0
    try {
        val pm = context.packageManager
        val packages = pm.getInstalledApplications(0)
        for (appInfo in packages) {
            val pkg = appInfo.packageName
            if (pkg == context.packageName) continue
            if (pkg.startsWith("com.android.systemui") || pkg.startsWith("com.google.android.tvlauncher")) continue
            runCatching {
                am.killBackgroundProcesses(pkg)
                killedCount++
            }
        }
    } catch (_: Exception) {}

    System.gc()
    Runtime.getRuntime().gc()

    val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
    val freedMb = ((after - before) / (1024 * 1024)).toInt().coerceAtLeast(0)
    return freedMb to killedCount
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
        setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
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
