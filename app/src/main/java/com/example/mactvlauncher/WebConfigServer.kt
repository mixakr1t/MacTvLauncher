package com.example.mactvlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

object WebServerManager {
    private var server: WebConfigServer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    @Volatile var sleepTimerEndMs: Long = 0L
    @Volatile var cachedApps: List<AppItem> = emptyList()
    @Volatile var onConfigUpdatedCallback: (() -> Unit)? = null
    @Volatile var onInstallApkCallback: ((File) -> Unit)? = null

    @Synchronized
    fun start(context: Context): String {
        val appCtx = context.applicationContext
        val prefs = LauncherPrefs(appCtx)
        if (prefs.load().alwaysOnServer && !WebServerForegroundService.isRunning) {
            WebServerForegroundService.start(appCtx)
        }
        if (server != null) {
            return "🟢 Сервер активен (24/7 в фоне)"
        }
        val srv = WebConfigServer(
            context = appCtx,
            prefs = prefs,
            allAppsProvider = {
                val fresh = loadInstalledApps(appCtx)
                cachedApps = fresh
                fresh
            },
            onConfigUpdated = { onConfigUpdatedCallback?.invoke() },
            onInstallApk = { file ->
                val cb = onInstallApkCallback
                if (cb != null) cb(file) else installApkFile(appCtx, file)
            },
            port = 8765
        )
        return try {
            srv.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = srv
            if (prefs.load().alwaysOnServer) "🟢 Всегда активен (один Wi-Fi)" else "🟢 Открывай с телефона (один Wi-Fi)"
        } catch (e: Exception) {
            "🔴 Ошибка порта: ${e.message}"
        }
    }

    @Synchronized
    fun stopIfNotAlwaysOn(context: Context) {
        val appCtx = context.applicationContext
        val prefs = LauncherPrefs(appCtx)
        if (!prefs.load().alwaysOnServer) {
            WebServerForegroundService.stop(appCtx)
            server?.stop()
            server = null
        }
    }

    fun setSleepTimer(context: Context, minutes: Int) {
        val appCtx = context.applicationContext
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepRunnable = null
        if (minutes <= 0) {
            sleepTimerEndMs = 0L
            showTvNotification(appCtx, "😴 Таймер сна отключён")
            return
        }
        sleepTimerEndMs = System.currentTimeMillis() + minutes * 60_000L
        val r = Runnable {
            sleepTimerEndMs = 0L
            dispatchPlayPauseRobust(appCtx)
            if (MacTvRemoteService.instance?.pressHome() != true) {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { appCtx.startActivity(homeIntent) }
            }
            showTvNotification(appCtx, "😴 Таймер сна сработал")
        }
        sleepRunnable = r
        mainHandler.postDelayed(r, minutes * 60_000L)
        showTvNotification(appCtx, "😴 Таймер сна: $minutes мин")
    }

    fun getRemainingSleepMinutes(): Int {
        val diff = sleepTimerEndMs - System.currentTimeMillis()
        if (diff <= 0) return 0
        return ((diff + 59_999L) / 60_000L).toInt()
    }

    fun showTvNotification(context: Context, text: String) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val svc = MacTvRemoteService.instance
            if (svc != null) {
                svc.showBigOverlayMessage(text)
            } else if (!showBigOverlayDirect(appCtx, text)) {
                Toast.makeText(appCtx, text, Toast.LENGTH_LONG).show()
            }
        }
    }
}

class WebConfigServer(
    private val context: Context,
    private val prefs: LauncherPrefs,
    private val allAppsProvider: () -> List<AppItem>,
    private val onConfigUpdated: () -> Unit,
    private val onInstallApk: (File) -> Unit,
    port: Int = 8765
) : NanoHTTPD("0.0.0.0", port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.GET) {
            if (session.uri == "/backup") {
                val json = prefs.exportBackupJson()
                val resp = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json)
                resp.addHeader("Content-Disposition", "attachment; filename=\"mactv-backup.json\"")
                return resp
            }
            if (session.uri == "/widget-template") {
                val sample = """
                {
                  "icon": "🔥",
                  "title": "Мой виджет",
                  "subtitle": "Загружен через JSON",
                  "accentHex": "#30D158"
                }
                """.trimIndent()
                val resp = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", sample)
                resp.addHeader("Content-Disposition", "attachment; filename=\"mactv-widget.json\"")
                return resp
            }
            if (session.uri == "/custom-wp") {
                val name = session.parameters["name"]?.firstOrNull().orEmpty()
                if (name.isNotBlank() && !name.contains("/") && !name.contains("..")) {
                    val file = File(prefs.getCustomWallpapersDir(), name)
                    if (file.exists()) {
                        return newChunkedResponse(Response.Status.OK, "image/jpeg", FileInputStream(file))
                    }
                }
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
            }
        }

        if (session.method == Method.POST) {
            val files = HashMap<String, String>()
            try {
                session.parseBody(files)
            } catch (_: Exception) {}

            val params = session.parameters

            if (session.uri == "/remote") {
                val action = params["action"]?.firstOrNull().orEmpty()
                val value = params["value"]?.firstOrNull().orEmpty()
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                when (action) {
                    "vol_up" -> am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "vol_down" -> am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "mute" -> am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                    "play_pause" -> dispatchPlayPauseRobust(context)
                    "back" -> {
                        val ok = MacTvRemoteService.instance?.pressBack() == true
                        if (!ok) {
                            WebServerManager.showTvNotification(context, "⚠️ Включи MacTV Пульт в Спец. возможностях")
                        }
                    }
                    "home" -> {
                        val ok = MacTvRemoteService.instance?.pressHome() == true
                        if (!ok) {
                            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                addCategory(Intent.CATEGORY_HOME)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(homeIntent) }
                        }
                    }
                    "launch" -> if (value.isNotBlank()) launchApp(context, value)
                    "uninstall" -> if (value.isNotBlank()) uninstallApp(context, value)
                    "boost" -> {
                        val (freed, _) = cleanRamMemory(context)
                        val msg = if (freed > 0) "🚀 Ускорено! Освобождено ~$freed МБ ОЗУ" else "🚀 Фоновые процессы очищены"
                        WebServerManager.showTvNotification(context, msg)
                        return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", msg)
                    }
                    "sleep" -> WebServerManager.setSleepTimer(context, value.toIntOrNull() ?: 0)
                    "notify" -> if (value.isNotBlank()) WebServerManager.showTvNotification(context, "📩 $value")
                }
                return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "OK")
            }

            if (session.uri == "/set-interval") {
                params["minutes"]?.firstOrNull()?.toIntOrNull()?.let {
                    prefs.saveWallpaperIntervalMin(it)
                    onConfigUpdated()
                }
                return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "OK")
            }

            when (session.uri) {
                "/save" -> {
                    params["city"]?.firstOrNull()?.let { prefs.saveCity(it) }
                    params["iconSize"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveIconSize(it) }
                    params["maxDock"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveMaxDockApps(it) }
                    params["dockAlpha"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveDockAlpha(it / 100f) }
                    params["themeIndex"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveThemeIndex(it) }
                    params["widgetStyleIndex"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveWidgetStyleIndex(it) }
                    params["autoLaunchPackage"]?.firstOrNull()?.let { prefs.saveAutoLaunchPackage(it) }
                    params["wallpaperIntervalMin"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveWallpaperIntervalMin(it) }
                    params["ambientTimeoutMin"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveAmbientTimeoutMin(it) }

                    prefs.saveShowWeather(params["showWeather"] != null)
                    prefs.saveShowClock(params["showClock"] != null)
                    prefs.saveShowSeconds(params["showSeconds"] != null)
                    prefs.saveShowSystemWidget(params["showSystemWidget"] != null)
                    prefs.saveShowStorageWidget(params["showStorageWidget"] != null)
                    prefs.saveShowDockLabels(params["showDockLabels"] != null)
                    prefs.saveFastMode(params["fastMode"] != null)
                    prefs.saveAlwaysOnServer(params["alwaysOnServer"] != null)
                    prefs.saveNightDimming(params["nightDimming"] != null)

                    params["dockOrder"]?.firstOrNull()?.let { raw ->
                        val list = raw.split(",").filter { it.isNotBlank() }
                        prefs.saveDock(list)
                    }
                    onConfigUpdated()
                }
                "/add-widget" -> {
                    val icon = params["wIcon"]?.firstOrNull()?.trim().orEmpty().ifBlank { "✨" }
                    val title = params["wTitle"]?.firstOrNull()?.trim().orEmpty()
                    val subtitle = params["wSub"]?.firstOrNull()?.trim().orEmpty()
                    val accent = params["wAccent"]?.firstOrNull()?.trim().orEmpty().ifBlank { "#0A84FF" }
                    if (title.isNotBlank()) {
                        val current = prefs.load().customWidgets.toMutableList()
                        current.add(CustomWidget("w_${System.currentTimeMillis()}", icon, title, subtitle, accent))
                        prefs.saveCustomWidgets(current.takeLast(6))
                        onConfigUpdated()
                    }
                }
                "/delete-widget" -> {
                    val id = params["widgetId"]?.firstOrNull().orEmpty()
                    if (id.isNotBlank()) {
                        prefs.saveCustomWidgets(prefs.load().customWidgets.filterNot { it.id == id })
                        onConfigUpdated()
                    }
                }
                "/upload-widget" -> {
                    val tempPath = files["widgetFile"]
                    if (tempPath != null) {
                        val text = runCatching { File(tempPath).readText() }.getOrNull()
                        if (text != null && prefs.importCustomWidgetFromJson(text)) {
                            onConfigUpdated()
                        }
                    }
                }
                "/rename-app" -> {
                    val pkg = params["pkg"]?.firstOrNull().orEmpty()
                    val newName = params["newName"]?.firstOrNull().orEmpty()
                    if (pkg.isNotBlank()) {
                        prefs.setCustomAppName(pkg, newName)
                        onConfigUpdated()
                    }
                }
                "/install-apk" -> {
                    val tempPath = files["apk"]
                    if (tempPath != null) {
                        val dst = File(context.cacheDir, "incoming.apk")
                        File(tempPath).copyTo(dst, overwrite = true)
                        onInstallApk(dst)
                    }
                }
                "/create-folder" -> {
                    val name = params["folderName"]?.firstOrNull()?.trim().orEmpty()
                    val pkgs = params["folderApps"]?.filter { it.isNotBlank() }.orEmpty()
                    if (name.isNotBlank()) {
                        val cfg = prefs.load()
                        val id = "f_${System.currentTimeMillis()}"
                        val updated = cfg.folders + DockFolder(id, name, pkgs)
                        prefs.saveFolders(updated)
                        prefs.saveDock(cfg.dockPackages + "$FOLDER_PREFIX$id")
                        onConfigUpdated()
                    }
                }
                "/delete-folder" -> {
                    val id = params["folderId"]?.firstOrNull().orEmpty()
                    if (id.isNotBlank()) {
                        val cfg = prefs.load()
                        prefs.saveFolders(cfg.folders.filterNot { it.id == id })
                        prefs.saveDock(cfg.dockPackages.filterNot { it == "$FOLDER_PREFIX$id" })
                        onConfigUpdated()
                    }
                }
                "/wallpaper" -> {
                    val tempPath = files["wallpaper"]
                    if (tempPath != null) {
                        saveCompressedWallpaper(File(tempPath), prefs.getWallpaperFile())
                        prefs.saveWallpaperMode(WP_MODE_SINGLE)
                        onConfigUpdated()
                    }
                }
                "/random-wallpaper" -> {
                    if (downloadRandomWallpaperSync(prefs)) {
                        onConfigUpdated()
                    } else {
                        WebServerManager.showTvNotification(context, "❌ Не удалось загрузить обои")
                    }
                }
                "/upload-custom-random" -> {
                    val tempPath = files["customWallpaper"]
                    if (tempPath != null && prefs.addCustomWallpaper(File(tempPath))) {
                        onConfigUpdated()
                    }
                }
                "/use-custom-random" -> {
                    if (prefs.listCustomWallpapers().isNotEmpty()) {
                        prefs.pickNextCustomWallpaper()
                        prefs.saveWallpaperMode(WP_MODE_CUSTOM_RANDOM)
                        onConfigUpdated()
                    }
                }
                "/delete-custom-random" -> {
                    val fileName = params["fileName"]?.firstOrNull().orEmpty()
                    if (fileName.isNotBlank()) {
                        prefs.deleteCustomWallpaper(fileName)
                        onConfigUpdated()
                    }
                }
                "/reset-wallpaper" -> {
                    prefs.clearCustomWallpaper()
                    onConfigUpdated()
                }
                "/restore" -> {
                    val tempPath = files["backup"]
                    if (tempPath != null) {
                        val text = runCatching { File(tempPath).readText() }.getOrNull()
                        if (text != null && prefs.importBackupJson(text)) {
                            onConfigUpdated()
                        }
                    }
                }
                "/unhide-all" -> {
                    prefs.saveHidden(emptyList())
                    onConfigUpdated()
                }
            }
            val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
            resp.addHeader("Location", "/?saved=1")
            return resp
        }

        val saved = session.parameters["saved"]?.firstOrNull() == "1"
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", buildHtml(saved))
    }

    private fun saveCompressedWallpaper(src: File, dst: File) {
        val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return
        val scaled = Bitmap.createScaledBitmap(bmp, 1920, 1080, true)
        FileOutputStream(dst).use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        }
        bmp.recycle()
        scaled.recycle()
    }

    private fun escapeJs(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", " ")
            .replace("\r", "")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    private fun buildHtml(showToast: Boolean): String {
        val cfg = prefs.load()
        val apps = allAppsProvider().map { app ->
            val custom = cfg.customNames[app.packageName]
            if (!custom.isNullOrBlank()) app.copy(name = custom) else app
        }
        val installedPkgSet = apps.map { it.packageName }.toSet()
        val validDockPkgs = cfg.dockPackages.filter { it.startsWith(FOLDER_PREFIX) || installedPkgSet.contains(it) }

        val alphaPct = (cfg.dockAlpha * 100).toInt()
        val customList = prefs.listCustomWallpapers()
        val isRandomMode = cfg.wallpaperMode == WP_MODE_INTERNET_RANDOM || cfg.wallpaperMode == WP_MODE_CUSTOM_RANDOM
        val remoteReady = MacTvRemoteService.instance != null
        val sleepLeft = WebServerManager.getRemainingSleepMinutes()
        val (freeGb, totalGb, usedPct) = getStorageStats()
        val storageText = String.format(Locale.US, "Свободно %.1f ГБ из %.1f ГБ", freeGb, totalGb)

        val remoteBadge = if (remoteReady) {
            """<span class="status-pill ok">● Пульт активен</span>"""
        } else {
            """<span class="status-pill warn">● Включи Спец. возможности</span>"""
        }

        val sleepStatusText = if (sleepLeft > 0) "Осталось: ~$sleepLeft мин" else "Выключен"

        val quickLaunchHtml = buildString {
            val dockAppItems = validDockPkgs
                .filterNot { it.startsWith(FOLDER_PREFIX) }
                .mapNotNull { pkg -> apps.find { it.packageName == pkg } }
            val listToShow = if (dockAppItems.isNotEmpty()) dockAppItems else apps.take(6)
            listToShow.forEach { app ->
                append("""<button type="button" class="q-tile" onclick="sendRemote('launch','${escapeJs(app.packageName)}')"><span>${escapeJs(app.name)}</span><span class="q-play">▶</span></button>""")
            }
        }

        val allAppsJs = buildList {
            cfg.folders.forEach { f ->
                add("""{"pkg":"$FOLDER_PREFIX${escapeJs(f.id)}","name":"📁 ${escapeJs(f.name)}","isFolder":true}""")
            }
            apps.forEach { app ->
                add("""{"pkg":"${escapeJs(app.packageName)}","name":"${escapeJs(app.name)}","isFolder":false}""")
            }
        }.joinToString(",")

        val dockJs = validDockPkgs.joinToString(",") { pkg -> """"${escapeJs(pkg)}"""" }

        val appSelectOptions = apps.joinToString("") { app ->
            """<option value="${escapeJs(app.packageName)}">${escapeJs(app.name)}</option>"""
        }

        val autoLaunchOptions = buildString {
            append("""<option value="">Выключен (обычный старт)</option>""")
            apps.forEach { app ->
                val sel = if (cfg.autoLaunchPackage == app.packageName) "selected" else ""
                append("""<option value="${escapeJs(app.packageName)}" $sel>${escapeJs(app.name)}</option>""")
            }
        }

        val widgetStyleOptions = WIDGET_STYLE_NAMES.mapIndexed { idx, name ->
            val sel = if (cfg.widgetStyleIndex == idx) "selected" else ""
            """<option value="$idx" $sel>$name</option>"""
        }.joinToString("")

        val customWidgetsListHtml = if (cfg.customWidgets.isEmpty()) {
            """<div class="muted" style="margin-bottom:10px;">Своих виджетов пока нет — создай ниже или загрузи JSON</div>"""
        } else {
            cfg.customWidgets.joinToString("") { w ->
                """
                <div class="app-item" style="margin-bottom:7px;border-left:4px solid ${escapeJs(w.accentHex)};">
                    <span>${escapeJs(w.icon)} <b>${escapeJs(w.title)}</b> <span class="muted">${escapeJs(w.subtitle)}</span></span>
                    <form action="/delete-widget" method="POST" style="margin:0;">
                        <input type="hidden" name="widgetId" value="${escapeJs(w.id)}">
                        <button type="submit" class="mini-btn del">✕</button>
                    </form>
                </div>
                """.trimIndent()
            }
        }

        val ambientOptions = AMBIENT_TIMEOUTS.joinToString("") { min ->
            val sel = if (cfg.ambientTimeoutMin == min) "selected" else ""
            """<option value="$min" $sel>${formatAmbientTimeout(min)}</option>"""
        }

        val intervalOptions = WALLPAPER_INTERVALS.joinToString("") { min ->
            val sel = if (cfg.wallpaperIntervalMin == min) "selected" else ""
            """<option value="$min" $sel>${formatWallpaperInterval(min)}</option>"""
        }

        val quickChips = listOf(15 to "15 мин", 30 to "30 мин", 60 to "1 час", 360 to "6 часов").joinToString("") { (m, label) ->
            val active = if (cfg.wallpaperIntervalMin == m) "active" else ""
            """<button type="button" class="chip $active" onclick="setIntervalQuick($m, this)">$label</button>"""
        }

        val wpModeLabel = when (cfg.wallpaperMode) {
            WP_MODE_INTERNET_RANDOM -> "🌐 Из интернета"
            WP_MODE_CUSTOM_RANDOM -> "🖼 Свои случайные"
            WP_MODE_SINGLE -> "🖼 Одна картинка"
            else -> "🌈 Градиент"
        }

        val customGridHtml = buildString {
            customList.forEach { file ->
                append("""
                <div class="wp-thumb">
                    <img src="/custom-wp?name=${escapeJs(file.name)}" loading="lazy" alt="Обои">
                    <form action="/delete-custom-random" method="POST" class="wp-del-form">
                        <input type="hidden" name="fileName" value="${escapeJs(file.name)}">
                        <button type="submit" class="wp-del-btn">✕</button>
                    </form>
                </div>
                """.trimIndent())
            }
            if (customList.size < 10) {
                append("""
                <label class="wp-add-slot">
                    <span>＋<br>Добавить</span>
                    <form id="customWpForm" action="/upload-custom-random" method="POST" enctype="multipart/form-data" style="display:none;">
                        <input type="file" name="customWallpaper" accept="image/*" onchange="document.getElementById('customWpForm').submit()">
                    </form>
                </label>
                """.trimIndent())
            }
        }

        val useCustomRandomBtn = if (customList.isNotEmpty()) {
            """<form action="/use-custom-random" method="POST" style="margin-top:12px;"><button class="btn purple" type="submit">🔀 Включить свои случайные (${customList.size}/10)</button></form>"""
        } else ""

        val intervalCardHtml = if (isRandomMode) {
            """
            <div class="card">
                <p class="card-title">⏱ Интервал автосмены обоев</p>
                <select id="intervalSelect" onchange="setIntervalQuick(this.value, null)">$intervalOptions</select>
                <div class="chips-row">$quickChips</div>
            </div>
            """.trimIndent()
        } else ""

        val folderAppCheckboxes = apps.joinToString("") { app ->
            """<label class="chk-row"><input type="checkbox" name="folderApps" value="${escapeJs(app.packageName)}"> <span>${escapeJs(app.name)}</span></label>"""
        }

        val existingFoldersHtml = if (cfg.folders.isEmpty()) {
            """<div class="muted" style="margin-bottom:12px;">Папок пока нет — создай ниже</div>"""
        } else {
            cfg.folders.joinToString("") { f ->
                """
                <div class="app-item" style="margin-bottom:8px;">
                    <span>📁 ${escapeJs(f.name)} <span class="muted">(${f.packages.size})</span></span>
                    <form action="/delete-folder" method="POST" style="margin:0;">
                        <input type="hidden" name="folderId" value="${escapeJs(f.id)}">
                        <button type="submit" class="mini-btn del">✕</button>
                    </form>
                </div>
                """.trimIndent()
            }
        }

        val themeSwatches = listOf(
            "Sonoma" to "linear-gradient(135deg,#1A1C2E,#3B2854,#6B3E5E)",
            "Неон" to "linear-gradient(135deg,#0D0B1E,#1B1445,#0F3D5E)",
            "Космос" to "linear-gradient(135deg,#090A0F,#1B2735,#101820)",
            "Графит" to "linear-gradient(135deg,#16161A,#24262E,#121216)",
            "Закат" to "linear-gradient(135deg,#2B1055,#753A88,#CC2B5E)"
        ).mapIndexed { idx, (name, grad) ->
            val active = if (cfg.themeIndex == idx) "active" else ""
            """<div class="swatch $active" data-idx="$idx" onclick="pickTheme($idx)" style="background:$grad"><span>$name</span></div>"""
        }.joinToString("")

        val hiddenBtn = if (cfg.hiddenPackages.isNotEmpty()) {
            """<form action="/unhide-all" method="POST" style="margin-top:10px;"><button class="btn secondary" type="submit">👁 Вернуть скрытые (${cfg.hiddenPackages.size})</button></form>"""
        } else ""

        val resetWpBtn = if (cfg.wallpaperMode != WP_MODE_THEME) {
            """<form action="/reset-wallpaper" method="POST" style="margin-top:10px;"><button class="btn danger" type="submit">🗑 Сбросить на градиент</button></form>"""
        } else ""

        val toastHtml = if (showToast) """<div id="toast" class="toast">✅ Применено на ТВ</div>""" else ""

        return """
        <!DOCTYPE html>
        <html lang="ru">
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
            <title>MacTV Control</title>
            <style>
                * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
                body {
                    font-family: -apple-system, BlinkMacSystemFont, "SF Pro Display", Roboto, sans-serif;
                    background: #0b0b10; color: #f5f5f7; margin: 0; padding: 14px 14px 140px;
                }
                .topbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; padding: 0 2px; }
                .topbar h1 { margin: 0; font-size: 21px; font-weight: 700; letter-spacing: -0.4px; }
                .topbar-sub { font-size: 12px; color: #8e8e93; margin-top: 2px; }
                .status-pill { font-size: 12px; font-weight: 600; padding: 5px 10px; border-radius: 20px; }
                .status-pill.ok { background: rgba(48, 209, 88, 0.16); color: #30d158; }
                .status-pill.warn { background: rgba(255, 214, 10, 0.16); color: #ffd60a; }
                .muted { color: #8e8e93; font-size: 13px; }

                .tab-pane { display: none; }
                .tab-pane.active { display: block; }

                .card { background: #171720; border: 1px solid rgba(255,255,255,0.08); border-radius: 20px; padding: 16px; margin-bottom: 14px; }
                .card-title { font-size: 12px; text-transform: uppercase; letter-spacing: 0.8px; color: #8e8e93; margin: 0 0 12px; font-weight: 600; display: flex; justify-content: space-between; align-items: center; }

                .remote-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
                .r-btn { background: #232332; color: #fff; border: 1px solid rgba(255,255,255,0.07); border-radius: 16px; padding: 18px 8px; font-size: 14px; font-weight: 600; cursor: pointer; display: flex; flex-direction: column; align-items: center; gap: 6px; }
                .r-btn .ic { font-size: 22px; }
                .r-btn:active { background: #0a84ff; transform: scale(0.96); }

                .quick-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; }
                .q-tile { background: #232332; color: #fff; border: 1px solid rgba(255,255,255,0.07); border-radius: 14px; padding: 13px 14px; font-size: 14px; font-weight: 600; cursor: pointer; display: flex; align-items: center; justify-content: space-between; text-align: left; }
                .q-tile:active { background: #0a84ff; }
                .q-play { color: #30d158; font-size: 12px; margin-left: 8px; }

                .inline-row { display: flex; gap: 8px; }
                .inline-row input { margin-bottom: 0; flex: 1; }
                .inline-row button { width: auto; padding: 0 16px; flex-shrink: 0; }

                .grid-2 { display: grid; grid-template-columns: 76px 1fr; gap: 8px; }
                .storage-bar { height: 8px; border-radius: 6px; background: #262634; overflow: hidden; margin-top: 8px; margin-bottom: 12px; }
                .storage-fill { height: 100%; background: linear-gradient(90deg, #0a84ff, #30d158); border-radius: 6px; }

                .wp-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
                .wp-thumb { position: relative; aspect-ratio: 16/10; border-radius: 12px; overflow: hidden; background: #232330; border: 1px solid rgba(255,255,255,0.1); }
                .wp-thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
                .wp-del-form { position: absolute; top: 4px; right: 4px; margin: 0; }
                .wp-del-btn { background: rgba(0,0,0,0.72); color: #fff; border: none; border-radius: 50%; width: 22px; height: 22px; font-size: 12px; cursor: pointer; line-height: 22px; padding: 0; }
                .wp-add-slot { aspect-ratio: 16/10; border-radius: 12px; border: 1.5px dashed rgba(255,255,255,0.22); background: #1e1e2b; display: flex; align-items: center; justify-content: center; text-align: center; font-size: 12px; color: #8ab4f8; font-weight: 600; cursor: pointer; }

                .chips-row { display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px; margin-top: 8px; }
                .chips-5 { display: grid; grid-template-columns: repeat(5, 1fr); gap: 6px; }
                .chip { background: #232330; color: #ccc; border: 1px solid rgba(255,255,255,0.08); border-radius: 10px; padding: 9px 4px; font-size: 12px; font-weight: 600; cursor: pointer; }
                .chip.active { background: #0a84ff; color: #fff; border-color: #0a84ff; }

                input[type="text"], select { width: 100%; padding: 12px 14px; border-radius: 12px; border: 1px solid rgba(255,255,255,0.1); background: #232330; color: #fff; font-size: 15px; outline: none; margin-bottom: 10px; }
                .slider-block { margin-bottom: 14px; }
                .slider-head { display: flex; justify-content: space-between; font-size: 14px; margin-bottom: 6px; }
                .slider-val { color: #0a84ff; font-weight: 600; }
                input[type="range"] { width: 100%; accent-color: #0a84ff; }
                .row-toggle { display: flex; align-items: center; justify-content: space-between; padding: 11px 0; border-bottom: 1px solid rgba(255,255,255,0.06); font-size: 15px; }
                .row-toggle:last-child { border-bottom: none; padding-bottom: 0; }
                .switch { position: relative; width: 48px; height: 26px; flex-shrink: 0; }
                .switch input { opacity: 0; width: 0; height: 0; }
                .slider-sw { position: absolute; cursor: pointer; inset: 0; background: #333344; border-radius: 26px; transition: .2s; }
                .slider-sw:before { position: absolute; content: ""; height: 20px; width: 20px; left: 3px; bottom: 3px; background: white; border-radius: 50%; transition: .2s; }
                .switch input:checked + .slider-sw { background: #30d158; }
                .switch input:checked + .slider-sw:before { transform: translateX(22px); }

                .swatches { display: grid; grid-template-columns: repeat(5, 1fr); gap: 6px; margin-bottom: 12px; }
                .swatch { height: 50px; border-radius: 10px; display: flex; align-items: flex-end; justify-content: center; padding-bottom: 5px; font-size: 10px; font-weight: 600; border: 2px solid transparent; cursor: pointer; }
                .swatch.active { border-color: #fff; box-shadow: 0 0 0 2px #0a84ff; }

                .file-box { display: block; background: #232330; border: 1px dashed rgba(255,255,255,0.2); border-radius: 12px; padding: 12px; text-align: center; margin-bottom: 10px; font-size: 13px; color: #ccc; }
                .dock-list, .all-apps-list { display: flex; flex-direction: column; gap: 7px; }
                .all-apps-list, .chk-box { max-height: 210px; overflow-y: auto; margin-top: 8px; }
                .chk-box { background: #1f1f2b; border-radius: 12px; padding: 8px; margin-bottom: 10px; }
                .chk-row { display: flex; align-items: center; gap: 10px; padding: 6px 4px; font-size: 14px; border-bottom: 1px solid rgba(255,255,255,0.05); }
                .app-item { display: flex; align-items: center; justify-content: space-between; background: #232330; padding: 9px 12px; border-radius: 12px; font-size: 14px; }
                .app-actions { display: flex; gap: 6px; }
                .mini-btn { background: #323244; color: #fff; border: none; border-radius: 8px; padding: 6px 9px; font-size: 13px; font-weight: 600; cursor: pointer; }
                .mini-btn.add { background: #0a84ff; }
                .mini-btn.del { background: rgba(255, 69, 58, 0.25); color: #ff6961; }

                .btn { display: block; text-align: center; text-decoration: none; width: 100%; padding: 13px; border: none; border-radius: 13px; background: #0a84ff; color: #fff; font-size: 15px; font-weight: 700; cursor: pointer; }
                .btn.secondary { background: #2c2c3a; }
                .btn.green { background: #30d158; color: #000; }
                .btn.purple { background: linear-gradient(90deg, #0a84ff, #8a2be2); }
                .btn.danger { background: rgba(255, 69, 58, 0.2); color: #ff6961; }

                .save-float { display: none; position: fixed; bottom: 72px; left: 14px; right: 14px; z-index: 40; }
                .save-float.visible { display: block; }
                .save-float .btn { box-shadow: 0 8px 24px rgba(10,132,255,0.4); }

                .tabbar {
                    position: fixed; bottom: 0; left: 0; right: 0; height: 64px;
                    background: rgba(16, 16, 24, 0.94); backdrop-filter: blur(16px);
                    border-top: 1px solid rgba(255,255,255,0.1);
                    display: grid; grid-template-columns: repeat(4, 1fr); z-index: 50;
                }
                .tab-btn { background: none; border: none; color: #8e8e93; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; font-size: 11px; font-weight: 600; cursor: pointer; }
                .tab-btn .t-ic { font-size: 20px; }
                .tab-btn.active { color: #0a84ff; }

                .toast { position: fixed; top: 14px; left: 50%; transform: translateX(-50%); background: #30d158; color: #000; padding: 9px 18px; border-radius: 20px; font-weight: 700; font-size: 13px; z-index: 99; }
            </style>
        </head>
        <body>
            $toastHtml
            <div class="topbar">
                <div>
                    <h1>MacTV Control</h1>
                    <div class="topbar-sub">v3.3 • $wpModeLabel</div>
                </div>
                $remoteBadge
            </div>

            <!-- ВКЛАДКА 1: ПУЛЬТ -->
            <div id="tab-remote" class="tab-pane">
                <div class="card">
                    <p class="card-title">🎮 Пульт управления ТВ</p>
                    <div class="remote-grid">
                        <button type="button" class="r-btn" onclick="sendRemote('back')"><span class="ic">⬅️</span>Назад</button>
                        <button type="button" class="r-btn" onclick="sendRemote('home')"><span class="ic">🏠</span>Домой</button>
                        <button type="button" class="r-btn" onclick="sendRemote('play_pause')"><span class="ic">⏯</span>Пауза</button>
                        <button type="button" class="r-btn" onclick="sendRemote('vol_down')"><span class="ic">🔉</span>Тише</button>
                        <button type="button" class="r-btn" onclick="sendRemote('mute')"><span class="ic">🔇</span>Звук</button>
                        <button type="button" class="r-btn" onclick="sendRemote('vol_up')"><span class="ic">🔊</span>Громче</button>
                    </div>
                </div>

                <div class="card">
                    <p class="card-title"><span>😴 Таймер сна</span><span id="sleepStatus" style="color:#64b5f6;">$sleepStatusText</span></p>
                    <div class="chips-5">
                        <button type="button" class="chip" onclick="setSleep(0)">Выкл</button>
                        <button type="button" class="chip" onclick="setSleep(15)">15м</button>
                        <button type="button" class="chip" onclick="setSleep(30)">30м</button>
                        <button type="button" class="chip" onclick="setSleep(45)">45м</button>
                        <button type="button" class="chip" onclick="setSleep(60)">60м</button>
                    </div>
                </div>

                <div class="card">
                    <p class="card-title">📩 Сообщение на экран ТВ</p>
                    <div class="inline-row">
                        <input type="text" id="notifyInput" placeholder="Напр. Иди ужинать!" onkeydown="if(event.key==='Enter'){sendNotify();}">
                        <button type="button" class="btn" onclick="sendNotify()">Отпр.</button>
                    </div>
                </div>

                <div class="card">
                    <p class="card-title">⚡ Быстрый запуск на ТВ</p>
                    <div class="quick-grid">$quickLaunchHtml</div>
                </div>
            </div>

            <!-- ВКЛАДКА 2: ОБОИ -->
            <div id="tab-wallpapers" class="tab-pane">
                <div class="card">
                    <p class="card-title">🌐 Случайные обои из сети</p>
                    <form action="/random-wallpaper" method="POST">
                        <button class="btn purple" type="submit">🎲 Загрузить случайные HD-обои</button>
                    </form>
                </div>

                <div class="card">
                    <p class="card-title"><span>🖼 Свои случайные обои</span><span>${customList.size} из 10</span></p>
                    <div class="wp-grid">$customGridHtml</div>
                    $useCustomRandomBtn
                </div>

                $intervalCardHtml

                <div class="card">
                    <p class="card-title">🖼 Одна постоянная картинка</p>
                    <form action="/wallpaper" method="POST" enctype="multipart/form-data">
                        <label class="file-box">
                            <input type="file" name="wallpaper" accept="image/*" required style="width:100%;color:#fff;">
                        </label>
                        <button class="btn secondary" type="submit">Поставить одну картинку</button>
                    </form>
                    $resetWpBtn
                </div>
            </div>

            <!-- ОБЩАЯ ФОРМА ДЛЯ ВКЛАДОК ДОК И СИСТЕМА -->
            <form id="mainForm" action="/save" method="POST">
                <input type="hidden" name="themeIndex" id="themeIndex" value="${cfg.themeIndex}">
                <input type="hidden" name="dockOrder" id="dockOrder" value="">
                <input type="hidden" name="wallpaperIntervalMin" id="hiddenInterval" value="${cfg.wallpaperIntervalMin}">

                <!-- ВКЛАДКА 3: ДОК -->
                <div id="tab-dock" class="tab-pane">
                    <div class="card">
                        <p class="card-title">🚀 Порядок иконок в доке</p>
                        <div id="dockList" class="dock-list"></div>
                    </div>

                    <div class="card">
                        <p class="card-title">➕ Добавить в док</p>
                        <input type="text" id="appSearch" placeholder="Поиск приложения или папки..." oninput="renderApps()">
                        <div id="allAppsList" class="all-apps-list"></div>
                    </div>
                </div>

                <!-- ВКЛАДКА 4: СИСТЕМА -->
                <div id="tab-system" class="tab-pane">
                    <div class="card">
                        <p class="card-title">🎨 Внешний вид и Дизайн виджетов</p>
                        <div class="swatches">$themeSwatches</div>

                        <p class="card-title" style="margin-top:8px;">✨ Стиль виджетов</p>
                        <select name="widgetStyleIndex">$widgetStyleOptions</select>

                        <div class="slider-block">
                            <div class="slider-head"><span>Размер иконок</span><span class="slider-val" id="szVal">${cfg.iconSizeDp} px</span></div>
                            <input type="range" name="iconSize" min="40" max="96" step="4" value="${cfg.iconSizeDp}" oninput="document.getElementById('szVal').innerText=this.value+' px'">
                        </div>
                        <div class="slider-block">
                            <div class="slider-head"><span>Макс. иконок в доке</span><span class="slider-val" id="cntVal">${cfg.maxDockApps}</span></div>
                            <input type="range" name="maxDock" min="3" max="10" step="1" value="${cfg.maxDockApps}" oninput="document.getElementById('cntVal').innerText=this.value">
                        </div>
                        <div class="slider-block" style="margin-bottom:4px;">
                            <div class="slider-head"><span>Прозрачность панелей</span><span class="slider-val" id="alVal">$alphaPct%</span></div>
                            <input type="range" name="dockAlpha" min="15" max="95" step="5" value="$alphaPct" oninput="document.getElementById('alVal').innerText=this.value+'%'">
                        </div>
                        <label class="row-toggle">
                            <span>Подписи под иконками</span>
                            <span class="switch"><input type="checkbox" name="showDockLabels" ${if (cfg.showDockLabels) "checked" else ""}><span class="slider-sw"></span></span>
                        </label>
                        <label class="row-toggle">
                            <span>🌙 Ночное затемнение (22:00–07:00)</span>
                            <span class="switch"><input type="checkbox" name="nightDimming" ${if (cfg.nightDimming) "checked" else ""}><span class="slider-sw"></span></span>
                        </label>
                        <p class="card-title" style="margin-top:12px;">🖼 Экранная заставка (Ambient Mode)</p>
                        <select name="ambientTimeoutMin">$ambientOptions</select>
                    </div>

                    <div class="card">
                        <p class="card-title">🧩 Виджеты и Система</p>
                        <input type="text" name="city" value="${escapeJs(cfg.city)}" placeholder="Город для погоды">
                        <label class="row-toggle"><span>🌤 Погода</span><span class="switch"><input type="checkbox" name="showWeather" ${if (cfg.showWeather) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>🕒 Часы и дата</span><span class="switch"><input type="checkbox" name="showClock" ${if (cfg.showClock) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>⏱ Секунды</span><span class="switch"><input type="checkbox" name="showSeconds" ${if (cfg.showSeconds) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>⚡ Виджет ОЗУ, Wi-Fi и VPN</span><span class="switch"><input type="checkbox" name="showSystemWidget" ${if (cfg.showSystemWidget) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>💾 Виджет памяти диска</span><span class="switch"><input type="checkbox" name="showStorageWidget" ${if (cfg.showStorageWidget) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>🌐 Веб-сервер всегда (24/7)</span><span class="switch"><input type="checkbox" name="alwaysOnServer" ${if (cfg.alwaysOnServer) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <label class="row-toggle"><span>🚀 Режим «Ракета»</span><span class="switch"><input type="checkbox" name="fastMode" ${if (cfg.fastMode) "checked" else ""}><span class="slider-sw"></span></span></label>
                        <p class="card-title" style="margin-top:14px;">⚡ Автозапуск при старте</p>
                        <select name="autoLaunchPackage">$autoLaunchOptions</select>
                    </div>
                </div>

                <div id="saveFloat" class="save-float">
                    <button class="btn" type="submit">💾 Сохранить и применить на ТВ</button>
                </div>
            </form>

            <!-- ПАПКИ И ПЕРЕИМЕНОВАНИЕ (вкладка Док) -->
            <div id="tab-dock-extra" class="tab-pane">
                <div class="card">
                    <p class="card-title">✏️ Переименовать приложение</p>
                    <form action="/rename-app" method="POST">
                        <select name="pkg">$appSelectOptions</select>
                        <input type="text" name="newName" placeholder="Новое имя (пусто — сбросить)">
                        <button class="btn secondary" type="submit">Сохранить название</button>
                    </form>
                </div>

                <div class="card">
                    <p class="card-title">📁 Папки в доке</p>
                    $existingFoldersHtml
                    <form action="/create-folder" method="POST">
                        <input type="text" name="folderName" placeholder="Название новой папки (напр. Кино)" required>
                        <div class="chk-box">$folderAppCheckboxes</div>
                        <button class="btn secondary" type="submit">➕ Создать папку</button>
                    </form>
                </div>
            </div>

            <!-- СВОИ ВИДЖЕТЫ, УСКОРЕНИЕ, УДАЛЕНИЕ, APK И БЭКАП (вкладка Система) -->
            <div id="tab-system-extra" class="tab-pane">
                <div class="card">
                    <p class="card-title"><span>🧩 Свои виджеты на экран ТВ</span><span>${cfg.customWidgets.size}/6</span></p>
                    $customWidgetsListHtml
                    <form action="/add-widget" method="POST" style="margin-bottom:12px;">
                        <div class="grid-2">
                            <input type="text" name="wIcon" value="✨" placeholder="Иконка">
                            <input type="text" name="wTitle" placeholder="Заголовок (напр. Заметка)" required>
                        </div>
                        <input type="text" name="wSub" placeholder="Текст виджета">
                        <select name="wAccent">
                            <option value="#0A84FF">🔵 Синий акцент</option>
                            <option value="#30D158">🟢 Зелёный акцент</option>
                            <option value="#BF5AF2">🟣 Фиолетовый акцент</option>
                            <option value="#FF9F0A">🟠 Оранжевый акцент</option>
                            <option value="#FF453A">🔴 Красный акцент</option>
                        </select>
                        <button class="btn secondary" type="submit">➕ Добавить виджет на ТВ</button>
                    </form>

                    <p class="card-title" style="margin-top:14px;">📤 Загрузить виджет файлом (JSON)</p>
                    <form action="/upload-widget" method="POST" enctype="multipart/form-data">
                        <label class="file-box">
                            <input type="file" name="widgetFile" accept=".json,application/json" required style="width:100%;color:#fff;">
                        </label>
                        <button class="btn secondary" type="submit">⬆️ Загрузить виджет (JSON)</button>
                    </form>
                    <a class="btn secondary" href="/widget-template" style="margin-top:8px;opacity:0.8;">⬇️ Скачать шаблон виджета (JSON)</a>
                </div>

                <div class="card">
                    <p class="card-title"><span>💾 Память и Ускорение ТВ</span><span>$usedPct% занято</span></p>
                    <div class="muted">$storageText</div>
                    <div class="storage-bar"><div class="storage-fill" style="width:$usedPct%"></div></div>
                    <button type="button" class="btn purple" id="boostBtn" onclick="boostTv()">🚀 Ускорить ТВ (очистить ОЗУ)</button>
                    <div id="boostStatus" class="muted" style="margin-top:8px;">Закрывает фоновые процессы и освобождает память</div>
                </div>

                <div class="card">
                    <p class="card-title">🗑 Удалить приложение с ТВ</p>
                    <select id="uninstallSelect">$appSelectOptions</select>
                    <button type="button" class="btn danger" onclick="uninstallSelectedApp()">🗑 Удалить выбранное приложение</button>
                </div>

                <div class="card">
                    <p class="card-title">📦 Установить APK на ТВ</p>
                    <form action="/install-apk" method="POST" enctype="multipart/form-data">
                        <label class="file-box">
                            <input type="file" name="apk" accept=".apk,application/vnd.android.package-archive" required style="width:100%;color:#fff;">
                        </label>
                        <button class="btn green" type="submit">📲 Отправить и установить APK</button>
                    </form>
                </div>

                <div class="card">
                    <p class="card-title">💾 Бэкап настроек</p>
                    <a class="btn secondary" href="/backup" style="margin-bottom:10px;">⬇️ Скачать бэкап (JSON)</a>
                    <form action="/restore" method="POST" enctype="multipart/form-data">
                        <label class="file-box">
                            <input type="file" name="backup" accept=".json,application/json" required style="width:100%;color:#fff;">
                        </label>
                        <button class="btn secondary" type="submit">⬆️ Восстановить из бэкапа</button>
                    </form>
                    $hiddenBtn
                </div>
            </div>

            <nav class="tabbar">
                <button type="button" class="tab-btn" data-tab="remote" onclick="switchTab('remote')"><span class="t-ic">🎮</span>Пульт</button>
                <button type="button" class="tab-btn" data-tab="wallpapers" onclick="switchTab('wallpapers')"><span class="t-ic">🖼</span>Обои</button>
                <button type="button" class="tab-btn" data-tab="dock" onclick="switchTab('dock')"><span class="t-ic">🚀</span>Док</button>
                <button type="button" class="tab-btn" data-tab="system" onclick="switchTab('system')"><span class="t-ic">⚙️</span>Система</button>
            </nav>

            <script>
                var allApps = [$allAppsJs];
                var dockPkgs = [$dockJs];

                function switchTab(name) {
                    localStorage.setItem('mactv_tab', name);
                    var panes = document.querySelectorAll('.tab-pane');
                    for (var i = 0; i < panes.length; i++) panes[i].classList.remove('active');

                    var mainPane = document.getElementById('tab-' + name);
                    if (mainPane) mainPane.classList.add('active');
                    var extraPane = document.getElementById('tab-' + name + '-extra');
                    if (extraPane) extraPane.classList.add('active');

                    var btns = document.querySelectorAll('.tab-btn');
                    for (var j = 0; j < btns.length; j++) {
                        btns[j].classList.toggle('active', btns[j].getAttribute('data-tab') === name);
                    }
                    document.getElementById('saveFloat').classList.toggle('visible', name === 'dock' || name === 'system');
                    window.scrollTo(0, 0);
                }

                function sendRemote(action, value) {
                    var body = 'action=' + encodeURIComponent(action);
                    if (value !== undefined) body += '&value=' + encodeURIComponent(value);
                    return fetch('/remote', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                        body: body
                    }).catch(function() {
                        alert('Нет связи с ТВ. Проверь, включён ли тумблер «Веб-сервер всегда (24/7)»');
                    });
                }

                function boostTv() {
                    var st = document.getElementById('boostStatus');
                    st.innerText = '⏳ Чищу фоновые процессы...';
                    fetch('/remote', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                        body: 'action=boost'
                    }).then(function(r) { return r.text(); }).then(function(txt) {
                        st.innerText = txt;
                    }).catch(function() {
                        st.innerText = '❌ Нет связи с ТВ';
                    });
                }

                function uninstallSelectedApp() {
                    var sel = document.getElementById('uninstallSelect');
                    var pkg = sel.value;
                    var name = sel.options[sel.selectedIndex].text;
                    if (!pkg) return;
                    if (confirm('Отправить запрос на удаление «' + name + '» на телевизор?')) {
                        sendRemote('uninstall', pkg);
                    }
                }

                function setSleep(min) {
                    sendRemote('sleep', min);
                    document.getElementById('sleepStatus').innerText = min > 0 ? ('Осталось: ~' + min + ' мин') : 'Выключен';
                }

                function sendNotify() {
                    var inp = document.getElementById('notifyInput');
                    var txt = inp.value.trim();
                    if (!txt) return;
                    sendRemote('notify', txt);
                    inp.value = '';
                }

                function setIntervalQuick(min, btnEl) {
                    document.getElementById('hiddenInterval').value = min;
                    var sel = document.getElementById('intervalSelect');
                    if (sel) sel.value = min;
                    if (btnEl) {
                        var chips = document.querySelectorAll('.chip');
                        for (var i = 0; i < chips.length; i++) chips[i].classList.remove('active');
                        btnEl.classList.add('active');
                    }
                    fetch('/set-interval', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                        body: 'minutes=' + encodeURIComponent(min)
                    });
                }

                function pickTheme(idx) {
                    document.getElementById('themeIndex').value = idx;
                    var els = document.querySelectorAll('.swatch');
                    for (var i = 0; i < els.length; i++) {
                        els[i].classList.toggle('active', parseInt(els[i].getAttribute('data-idx')) === idx);
                    }
                }

                function moveDock(idx, dir) {
                    var target = idx + dir;
                    if (target < 0 || target >= dockPkgs.length) return;
                    var tmp = dockPkgs[idx];
                    dockPkgs[idx] = dockPkgs[target];
                    dockPkgs[target] = tmp;
                    renderApps();
                }

                function removeDock(pkg) {
                    dockPkgs = dockPkgs.filter(function(p) { return p !== pkg; });
                    renderApps();
                }

                function addDock(pkg) {
                    if (dockPkgs.indexOf(pkg) === -1) {
                        dockPkgs.push(pkg);
                        renderApps();
                    }
                }

                function findAppName(pkg) {
                    for (var i = 0; i < allApps.length; i++) {
                        if (allApps[i].pkg === pkg) return allApps[i].name;
                    }
                    return pkg;
                }

                function renderApps() {
                    document.getElementById('dockOrder').value = dockPkgs.join(',');
                    var dockHtml = '';
                    if (dockPkgs.length === 0) {
                        dockHtml = '<div class="muted">Док пуст — добавь приложения ниже</div>';
                    }
                    for (var i = 0; i < dockPkgs.length; i++) {
                        var pkg = dockPkgs[i];
                        dockHtml += '<div class="app-item">' +
                            '<span>' + (i + 1) + '. ' + findAppName(pkg) + '</span>' +
                            '<div class="app-actions">' +
                                '<button type="button" class="mini-btn" onclick="moveDock(' + i + ',-1)">↑</button>' +
                                '<button type="button" class="mini-btn" onclick="moveDock(' + i + ',1)">↓</button>' +
                                '<button type="button" class="mini-btn del" onclick="removeDock(\'' + pkg + '\')">✕</button>' +
                            '</div>' +
                        '</div>';
                    }
                    document.getElementById('dockList').innerHTML = dockHtml;

                    var q = (document.getElementById('appSearch').value || '').toLowerCase();
                    var availHtml = '';
                    for (var j = 0; j < allApps.length; j++) {
                        var a = allApps[j];
                        if (dockPkgs.indexOf(a.pkg) !== -1) continue;
                        if (q && a.name.toLowerCase().indexOf(q) === -1) continue;
                        availHtml += '<div class="app-item">' +
                            '<span>' + a.name + '</span>' +
                            '<button type="button" class="mini-btn add" onclick="addDock(\'' + a.pkg + '\')">+ В док</button>' +
                        '</div>';
                    }
                    document.getElementById('allAppsList').innerHTML = availHtml;
                }

                renderApps();
                switchTab(localStorage.getItem('mactv_tab') || 'remote');
                var toast = document.getElementById('toast');
                if (toast) { setTimeout(function() { toast.style.display = 'none'; }, 2200); }
            </script>
        </body>
        </html>
        """.trimIndent()
    }
}
