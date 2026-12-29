package com.example.mactvlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.view.KeyEvent
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileOutputStream

class WebConfigServer(
    private val context: Context,
    private val prefs: LauncherPrefs,
    private val allAppsProvider: () -> List<AppItem>,
    private val onConfigUpdated: () -> Unit,
    private val onInstallApk: (File) -> Unit,
    port: Int = 8765
) : NanoHTTPD("0.0.0.0", port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.GET && session.uri == "/backup") {
            val json = prefs.exportBackupJson()
            val resp = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json)
            resp.addHeader("Content-Disposition", "attachment; filename=\"mactv-backup.json\"")
            return resp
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
                    "play_pause" -> {
                        am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                        am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                    }
                    "back" -> MacTvRemoteService.instance?.pressBack()
                    "home" -> MacTvRemoteService.instance?.pressHome()
                    "text" -> if (value.isNotBlank()) MacTvRemoteService.instance?.inputText(value)
                    "launch" -> if (value.isNotBlank()) launchApp(context, value)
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
                    params["autoLaunchPackage"]?.firstOrNull()?.let { prefs.saveAutoLaunchPackage(it) }
                    params["wallpaperIntervalMin"]?.firstOrNull()?.toIntOrNull()?.let { prefs.saveWallpaperIntervalMin(it) }

                    prefs.saveShowWeather(params["showWeather"] != null)
                    prefs.saveShowClock(params["showClock"] != null)
                    prefs.saveShowSeconds(params["showSeconds"] != null)
                    prefs.saveShowSystemWidget(params["showSystemWidget"] != null)
                    prefs.saveShowDockLabels(params["showDockLabels"] != null)
                    prefs.saveFastMode(params["fastMode"] != null)
                    prefs.saveAlwaysOnServer(params["alwaysOnServer"] != null)

                    params["dockOrder"]?.firstOrNull()?.let { raw ->
                        val list = raw.split(",").filter { it.isNotBlank() }
                        prefs.saveDock(list)
                    }
                    onConfigUpdated()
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
            .replace("<", "<")
            .replace(">", ">")
    }

    private fun buildHtml(showToast: Boolean): String {
        val cfg = prefs.load()
        val apps = allAppsProvider()
        val alphaPct = (cfg.dockAlpha * 100).toInt()
        val customList = prefs.listCustomWallpapers()
        val isRandomMode = cfg.wallpaperMode == WP_MODE_INTERNET_RANDOM || cfg.wallpaperMode == WP_MODE_CUSTOM_RANDOM
        val remoteReady = MacTvRemoteService.instance != null

        val remoteStatusHtml = if (remoteReady) {
            """<div class="mode-pill" style="color:#30d158;">🟢 Клавиатура и Назад активны</div>"""
        } else {
            """<div class="mode-pill" style="color:#ffd60a;">🟡 Включи «MacTV Пульт» в Спец. возможностях ТВ (для Назад и ввода текста)</div>"""
        }

        val allAppsJs = buildList {
            cfg.folders.forEach { f ->
                add("""{"pkg":"$FOLDER_PREFIX${escapeJs(f.id)}","name":"📁 ${escapeJs(f.name)}","isFolder":true}""")
            }
            apps.forEach { app ->
                add("""{"pkg":"${escapeJs(app.packageName)}","name":"${escapeJs(app.name)}","isFolder":false}""")
            }
        }.joinToString(",")

        val dockJs = cfg.dockPackages.joinToString(",") { pkg ->
            """"${escapeJs(pkg)}""""
        }

        val autoLaunchOptions = buildString {
            append("""<option value="">Выключен (обычный старт)</option>""")
            apps.forEach { app ->
                val sel = if (cfg.autoLaunchPackage == app.packageName) "selected" else ""
                append("""<option value="${escapeJs(app.packageName)}" $sel>${escapeJs(app.name)}</option>""")
            }
        }

        val intervalOptions = WALLPAPER_INTERVALS.joinToString("") { min ->
            val sel = if (cfg.wallpaperIntervalMin == min) "selected" else ""
            """<option value="$min" $sel>${formatWallpaperInterval(min)}</option>"""
        }

        val wpModeLabel = when (cfg.wallpaperMode) {
            WP_MODE_INTERNET_RANDOM -> "🌐 Случайные из интернета"
            WP_MODE_CUSTOM_RANDOM -> "🖼 Свои случайные (${customList.size}/10)"
            WP_MODE_SINGLE -> "🖼 Своя картинка"
            else -> "🌈 Встроенный градиент"
        }

        val customWpListHtml = if (customList.isEmpty()) {
            """<div style="color:#888;font-size:13px;margin-bottom:10px;">Пока не загружено ни одной картинки (макс. 10)</div>"""
        } else {
            customList.mapIndexed { i, file ->
                """
                <div class="app-item" style="margin-bottom:6px;">
                    <span>🖼 Обои #${i + 1}</span>
                    <form action="/delete-custom-random" method="POST" style="margin:0;">
                        <input type="hidden" name="fileName" value="${escapeJs(file.name)}">
                        <button type="submit" class="mini-btn del">Удалить</button>
                    </form>
                </div>
                """.trimIndent()
            }.joinToString("")
        }

        val uploadCustomRandomForm = if (customList.size < 10) {
            """
            <form action="/upload-custom-random" method="POST" enctype="multipart/form-data">
                <label class="file-box">
                    <input type="file" name="customWallpaper" accept="image/*" required style="width:100%;color:#fff;">
                </label>
                <button class="btn secondary" type="submit">➕ Добавить в коллекцию (${customList.size}/10)</button>
            </form>
            """.trimIndent()
        } else {
            """<div style="color:#30d158;font-size:13px;margin-bottom:10px;">✅ Загружен максимум (10 из 10)</div>"""
        }

        val useCustomRandomBtn = if (customList.isNotEmpty()) {
            """
            <form action="/use-custom-random" method="POST" style="margin-top:10px;">
                <button class="btn purple" type="submit">🔀 Включить свои случайные обои</button>
            </form>
            """.trimIndent()
        } else ""

        val intervalCardSection = if (isRandomMode) {
            """
            <div style="margin-top:14px;padding-top:14px;border-top:1px solid rgba(255,255,255,0.08);">
                <p class="card-title" style="margin-bottom:8px;">⏱ Интервал автосмены обоев</p>
                <select name="wallpaperIntervalMin">$intervalOptions</select>
            </div>
            """.trimIndent()
        } else ""

        val folderAppCheckboxes = apps.joinToString("") { app ->
            """<label class="chk-row"><input type="checkbox" name="folderApps" value="${escapeJs(app.packageName)}"> <span>${escapeJs(app.name)}</span></label>"""
        }

        val existingFoldersHtml = if (cfg.folders.isEmpty()) {
            """<div style="color:#888;font-size:14px;margin-bottom:12px;">Папок пока нет — создай ниже</div>"""
        } else {
            cfg.folders.joinToString("") { f ->
                """
                <div class="app-item" style="margin-bottom:8px;">
                    <span>📁 ${escapeJs(f.name)} (${f.packages.size} шт.)</span>
                    <form action="/delete-folder" method="POST" style="margin:0;">
                        <input type="hidden" name="folderId" value="${escapeJs(f.id)}">
                        <button type="submit" class="mini-btn del">Удалить</button>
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
            """
            <form action="/unhide-all" method="POST" style="margin-top:10px;">
                <button class="btn secondary" type="submit">👁 Вернуть скрытые приложения (${cfg.hiddenPackages.size})</button>
            </form>
            """.trimIndent()
        } else ""

        val resetWpBtn = if (cfg.wallpaperMode != WP_MODE_THEME) {
            """
            <form action="/reset-wallpaper" method="POST" style="margin-top:10px;">
                <button class="btn danger" type="submit">🗑 Сбросить на встроенный градиент</button>
            </form>
            """.trimIndent()
        } else ""

        val toastHtml = if (showToast) {
            """<div id="toast" class="toast">✅ Готово и применено на ТВ</div>"""
        } else ""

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
                    background: #0b0b10; color: #f5f5f7; margin: 0; padding: 18px 16px 100px;
                }
                .header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 20px; }
                .header h1 { margin: 0; font-size: 24px; font-weight: 700; letter-spacing: -0.5px; }
                .badge { background: rgba(10, 132, 255, 0.2); color: #64b5f6; padding: 5px 10px; border-radius: 20px; font-size: 12px; font-weight: 600; }
                .card { background: #171720; border: 1px solid rgba(255,255,255,0.08); border-radius: 20px; padding: 18px; margin-bottom: 16px; }
                .card-title { font-size: 13px; text-transform: uppercase; letter-spacing: 0.8px; color: #8e8e93; margin: 0 0 14px; font-weight: 600; }
                .mode-pill { display: inline-block; background: #232330; color: #8ab4f8; padding: 6px 12px; border-radius: 10px; font-size: 13px; font-weight: 600; margin-bottom: 14px; }
                .remote-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-bottom: 14px; }
                .r-btn { background: #262636; color: #fff; border: 1px solid rgba(255,255,255,0.08); border-radius: 14px; padding: 16px 8px; font-size: 15px; font-weight: 600; cursor: pointer; }
                .r-btn:active { background: #0a84ff; transform: scale(0.96); }
                .kbd-row { display: flex; gap: 8px; }
                .kbd-row input { margin-bottom: 0; flex: 1; }
                .kbd-row button { width: auto; padding: 0 18px; flex-shrink: 0; }
                input[type="text"], select {
                    width: 100%; padding: 13px 14px; border-radius: 12px;
                    border: 1px solid rgba(255,255,255,0.1); background: #232330; color: #fff;
                    font-size: 16px; outline: none; margin-bottom: 14px;
                }
                input[type="text"]:focus, select:focus { border-color: #0a84ff; }
                .slider-block { margin-bottom: 16px; }
                .slider-head { display: flex; justify-content: space-between; font-size: 15px; margin-bottom: 8px; }
                .slider-val { color: #0a84ff; font-weight: 600; }
                input[type="range"] { width: 100%; accent-color: #0a84ff; height: 6px; }
                .row-toggle { display: flex; align-items: center; justify-content: space-between; padding: 12px 0; border-bottom: 1px solid rgba(255,255,255,0.06); font-size: 16px; }
                .row-toggle:last-child { border-bottom: none; padding-bottom: 0; }
                .switch { position: relative; width: 50px; height: 28px; flex-shrink: 0; }
                .switch input { opacity: 0; width: 0; height: 0; }
                .slider-sw { position: absolute; cursor: pointer; inset: 0; background: #333344; border-radius: 28px; transition: .2s; }
                .slider-sw:before { position: absolute; content: ""; height: 22px; width: 22px; left: 3px; bottom: 3px; background: white; border-radius: 50%; transition: .2s; }
                .switch input:checked + .slider-sw { background: #30d158; }
                .switch input:checked + .slider-sw:before { transform: translateX(22px); }

                .swatches { display: grid; grid-template-columns: repeat(5, 1fr); gap: 8px; margin-bottom: 12px; }
                .swatch { height: 56px; border-radius: 12px; display: flex; align-items: flex-end; justify-content: center; padding-bottom: 6px; font-size: 11px; font-weight: 600; border: 2px solid transparent; cursor: pointer; }
                .swatch.active { border-color: #fff; box-shadow: 0 0 0 2px #0a84ff; }

                .file-box { display: block; background: #232330; border: 1px dashed rgba(255,255,255,0.2); border-radius: 14px; padding: 14px; text-align: center; margin-bottom: 10px; font-size: 14px; color: #ccc; }
                .dock-list, .all-apps-list { display: flex; flex-direction: column; gap: 8px; }
                .all-apps-list, .chk-box { max-height: 220px; overflow-y: auto; margin-top: 10px; }
                .chk-box { background: #1f1f2b; border-radius: 12px; padding: 10px; margin-bottom: 12px; }
                .chk-row { display: flex; align-items: center; gap: 10px; padding: 7px 4px; font-size: 15px; border-bottom: 1px solid rgba(255,255,255,0.05); }
                .app-item { display: flex; align-items: center; justify-content: space-between; background: #232330; padding: 10px 12px; border-radius: 12px; font-size: 15px; }
                .app-actions { display: flex; gap: 6px; }
                .mini-btn { background: #323244; color: #fff; border: none; border-radius: 8px; padding: 6px 10px; font-size: 14px; font-weight: 600; cursor: pointer; }
                .mini-btn.add { background: #0a84ff; }
                .mini-btn.play { background: #30d158; color: #000; }
                .mini-btn.del { background: rgba(255, 69, 58, 0.25); color: #ff6961; }

                .btn { display: block; text-align: center; text-decoration: none; width: 100%; padding: 15px; border: none; border-radius: 14px; background: #0a84ff; color: #fff; font-size: 16px; font-weight: 700; cursor: pointer; }
                .btn.secondary { background: #2c2c3a; }
                .btn.green { background: #30d158; color: #000; }
                .btn.purple { background: #5e5ce6; margin-top: 10px; }
                .btn.danger { background: rgba(255, 69, 58, 0.2); color: #ff6961; }

                .save-bar { position: fixed; bottom: 0; left: 0; right: 0; padding: 14px 16px 22px; background: rgba(11, 11, 16, 0.92); backdrop-filter: blur(12px); border-top: 1px solid rgba(255,255,255,0.08); }
                .toast { position: fixed; top: 16px; left: 50%; transform: translateX(-50%); background: #30d158; color: #000; padding: 10px 18px; border-radius: 20px; font-weight: 700; font-size: 14px; z-index: 99; }
            </style>
        </head>
        <body>
            $toastHtml
            <div class="header">
                <h1>MacTV Control</h1>
                <span class="badge">v2.7 Online</span>
            </div>

            <div class="card">
                <p class="card-title">🎮 Пульт и Клавиатура ТВ</p>
                $remoteStatusHtml
                <div class="remote-grid">
                    <button type="button" class="r-btn" onclick="sendRemote('back')">⬅️ Назад</button>
                    <button type="button" class="r-btn" onclick="sendRemote('home')">🏠 Домой</button>
                    <button type="button" class="r-btn" onclick="sendRemote('play_pause')">⏯ Пауза</button>
                    <button type="button" class="r-btn" onclick="sendRemote('vol_down')">🔉 Тише</button>
                    <button type="button" class="r-btn" onclick="sendRemote('mute')">🔇 Звук</button>
                    <button type="button" class="r-btn" onclick="sendRemote('vol_up')">🔊 Громче</button>
                </div>
                <div class="kbd-row">
                    <input type="text" id="tvTextInput" placeholder="Ввести текст в YouTube / поиск..." onkeydown="if(event.key==='Enter'){sendTvText();}">
                    <button type="button" class="btn" onclick="sendTvText()">Отправить</button>
                </div>
            </div>

            <div class="card">
                <p class="card-title">📦 Установить APK на телевизор</p>
                <form action="/install-apk" method="POST" enctype="multipart/form-data">
                    <label class="file-box">
                        <input type="file" name="apk" accept=".apk,application/vnd.android.package-archive" required style="width:100%;color:#fff;">
                    </label>
                    <button class="btn green" type="submit">📲 Отправить и установить APK</button>
                </form>
            </div>

            <div class="card">
                <p class="card-title">🖼 Обои на телевизоре</p>
                <div class="mode-pill">Сейчас: $wpModeLabel</div>

                <form action="/random-wallpaper" method="POST" style="margin-bottom:14px;">
                    <button class="btn purple" style="margin-top:0;" type="submit">🎲 Случайные обои из интернета</button>
                </form>

                <p class="card-title" style="margin-top:14px;">📁 Свои случайные обои (${customList.size} из 10)</p>
                $customWpListHtml
                $uploadCustomRandomForm
                $useCustomRandomBtn

                <p class="card-title" style="margin-top:18px;">🖼 Одна постоянная картинка</p>
                <form action="/wallpaper" method="POST" enctype="multipart/form-data">
                    <label class="file-box">
                        <input type="file" name="wallpaper" accept="image/*" required style="width:100%;color:#fff;">
                    </label>
                    <button class="btn" type="submit">Поставить одну картинку</button>
                </form>
                $resetWpBtn
            </div>

            <div class="card">
                <p class="card-title">📁 Папки в доке</p>
                $existingFoldersHtml
                <form action="/create-folder" method="POST">
                    <input type="text" name="folderName" placeholder="Название новой папки (напр. Кино)" required>
                    <div class="chk-box">$folderAppCheckboxes</div>
                    <button class="btn secondary" type="submit">➕ Создать папку и добавить в док</button>
                </form>
            </div>

            <form id="mainForm" action="/save" method="POST">
                <input type="hidden" name="themeIndex" id="themeIndex" value="${cfg.themeIndex}">
                <input type="hidden" name="dockOrder" id="dockOrder" value="">

                <div class="card">
                    <p class="card-title">🎨 Стиль и Док</p>
                    <div class="swatches">$themeSwatches</div>

                    <div class="slider-block">
                        <div class="slider-head"><span>Размер иконок</span><span class="slider-val" id="szVal">${cfg.iconSizeDp} px</span></div>
                        <input type="range" name="iconSize" min="40" max="96" step="4" value="${cfg.iconSizeDp}" oninput="document.getElementById('szVal').innerText=this.value+' px'">
                    </div>

                    <div class="slider-block">
                        <div class="slider-head"><span>Макс. иконок в доке</span><span class="slider-val" id="cntVal">${cfg.maxDockApps}</span></div>
                        <input type="range" name="maxDock" min="3" max="10" step="1" value="${cfg.maxDockApps}" oninput="document.getElementById('cntVal').innerText=this.value">
                    </div>

                    <div class="slider-block" style="margin-bottom:6px;">
                        <div class="slider-head"><span>Прозрачность панелей</span><span class="slider-val" id="alVal">$alphaPct%</span></div>
                        <input type="range" name="dockAlpha" min="15" max="95" step="5" value="$alphaPct" oninput="document.getElementById('alVal').innerText=this.value+'%'">
                    </div>

                    <label class="row-toggle">
                        <span>Подписи под иконками</span>
                        <span class="switch"><input type="checkbox" name="showDockLabels" ${if (cfg.showDockLabels) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>

                    $intervalCardSection
                </div>

                <div class="card">
                    <p class="card-title">🧩 Виджеты и Система</p>
                    <input type="text" name="city" value="${escapeJs(cfg.city)}" placeholder="Город для погоды">

                    <label class="row-toggle">
                        <span>🌤 Погода</span>
                        <span class="switch"><input type="checkbox" name="showWeather" ${if (cfg.showWeather) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>
                    <label class="row-toggle">
                        <span>🕒 Часы и дата</span>
                        <span class="switch"><input type="checkbox" name="showClock" ${if (cfg.showClock) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>
                    <label class="row-toggle">
                        <span>⏱ Секунды на часах</span>
                        <span class="switch"><input type="checkbox" name="showSeconds" ${if (cfg.showSeconds) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>
                    <label class="row-toggle">
                        <span>⚡ Виджет ОЗУ и Wi-Fi</span>
                        <span class="switch"><input type="checkbox" name="showSystemWidget" ${if (cfg.showSystemWidget) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>
                    <label class="row-toggle">
                        <span>🌐 Веб-сервер всегда включён</span>
                        <span class="switch"><input type="checkbox" name="alwaysOnServer" ${if (cfg.alwaysOnServer) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>
                    <label class="row-toggle">
                        <span>🚀 Режим «Ракета» (без анимаций)</span>
                        <span class="switch"><input type="checkbox" name="fastMode" ${if (cfg.fastMode) "checked" else ""}><span class="slider-sw"></span></span>
                    </label>

                    <p class="card-title" style="margin-top:16px;">⚡ Автозапуск при старте (доп. настройка)</p>
                    <select name="autoLaunchPackage">$autoLaunchOptions</select>
                </div>

                <div class="card">
                    <p class="card-title">🚀 Порядок иконок в доке</p>
                    <div id="dockList" class="dock-list"></div>
                    <p class="card-title" style="margin-top:18px;">➕ Все приложения (запуск / в док)</p>
                    <input type="text" id="appSearch" placeholder="Поиск приложения или папки..." oninput="renderApps()" style="margin-bottom:8px;">
                    <div id="allAppsList" class="all-apps-list"></div>
                </div>

                <div class="save-bar">
                    <button class="btn" type="submit">💾 Сохранить и применить на ТВ</button>
                </div>
            </form>

            <div class="card">
                <p class="card-title">📦 Бэкап настроек</p>
                <a class="btn secondary" href="/backup" style="margin-bottom:12px;">⬇️ Скачать бэкап (JSON)</a>
                <form action="/restore" method="POST" enctype="multipart/form-data">
                    <label class="file-box">
                        <input type="file" name="backup" accept=".json,application/json" required style="width:100%;color:#fff;">
                    </label>
                    <button class="btn secondary" type="submit">⬆️ Восстановить из бэкапа</button>
                </form>
                $hiddenBtn
            </div>

            <script>
                var allApps = [$allAppsJs];
                var dockPkgs = [$dockJs];

                function sendRemote(action, value) {
                    var body = 'action=' + encodeURIComponent(action);
                    if (value) body += '&value=' + encodeURIComponent(value);
                    fetch('/remote', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                        body: body
                    });
                }

                function sendTvText() {
                    var inp = document.getElementById('tvTextInput');
                    var txt = inp.value.trim();
                    if (!txt) return;
                    sendRemote('text', txt);
                    inp.value = '';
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
                        dockHtml = '<div style="color:#888;font-size:14px;">Док пуст — добавь приложения ниже</div>';
                    }
                    for (var i = 0; i < dockPkgs.length; i++) {
                        var pkg = dockPkgs[i];
                        var playBtn = pkg.indexOf('folder:') === 0 ? '' : '<button type="button" class="mini-btn play" onclick="sendRemote(\'launch\',\'' + pkg + '\')">▶️</button>';
                        dockHtml += '<div class="app-item">' +
                            '<span>' + (i + 1) + '. ' + findAppName(pkg) + '</span>' +
                            '<div class="app-actions">' +
                                playBtn +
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
                        var pBtn = a.isFolder ? '' : '<button type="button" class="mini-btn play" onclick="sendRemote(\'launch\',\'' + a.pkg + '\')">▶️</button>';
                        availHtml += '<div class="app-item">' +
                            '<span>' + a.name + '</span>' +
                            '<div class="app-actions">' +
                                pBtn +
                                '<button type="button" class="mini-btn add" onclick="addDock(\'' + a.pkg + '\')">+ В док</button>' +
                            '</div>' +
                        '</div>';
                    }
                    document.getElementById('allAppsList').innerHTML = availHtml;
                }

                renderApps();
                var toast = document.getElementById('toast');
                if (toast) { setTimeout(function() { toast.style.display = 'none'; }, 2500); }
            </script>
        </body>
        </html>
        """.trimIndent()
    }
}
