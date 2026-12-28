package com.example.mactvlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileOutputStream

class WebConfigServer(
    private val context: Context,
    private val prefs: LauncherPrefs,
    private val allAppsProvider: () -> List<AppItem>,
    private val onConfigUpdated: () -> Unit,
    port: Int = 8080
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.POST) {
            val files = HashMap<String, String>()
            try {
                session.parseBody(files)
            } catch (_: Exception) {}

            when (session.uri) {
                "/save" -> {
                    val params = session.parameters
                    params["city"]?.firstOrNull()?.let { prefs.saveCity(it) }
                    prefs.saveFastMode(params["fastMode"] != null)
                    prefs.saveShowWeather(params["showWeather"] != null)
                    val selectedDock = params["dock"] ?: emptyList()
                    prefs.saveDock(selectedDock)
                    onConfigUpdated()
                }
                "/wallpaper" -> {
                    val tempPath = files["wallpaper"]
                    if (tempPath != null) {
                        saveCompressedWallpaper(File(tempPath), prefs.getWallpaperFile())
                        prefs.bumpWallpaperVersion()
                        onConfigUpdated()
                    }
                }
            }
            val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
            resp.addHeader("Location", "/")
            return resp
        }

        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", buildHtml())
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

    private fun buildHtml(): String {
        val cfg = prefs.load()
        val apps = allAppsProvider()
        val appsHtml = apps.joinToString("") { app ->
            val checked = if (cfg.dockPackages.contains(app.packageName)) "checked" else ""
            """
            <label class="app-row">
                <input type="checkbox" name="dock" value="${app.packageName}" $checked>
                <span>${app.name}</span>
            </label>
            """.trimIndent()
        }

        return """
        <!DOCTYPE html>
        <html lang="ru">
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <title>MacTV Панель</title>
            <style>
                body { font-family: -apple-system, sans-serif; background: #121216; color: #fff; padding: 20px; margin: 0; }
                .card { background: #1e1e26; border-radius: 16px; padding: 18px; margin-bottom: 16px; }
                h2 { margin-top: 0; font-size: 18px; }
                input[type="text"] { width: 100%; padding: 12px; border-radius: 10px; border: none; background: #2c2c38; color: #fff; box-sizing: border-box; font-size: 16px; }
                .toggle { display: flex; align-items: center; gap: 10px; margin: 12px 0; font-size: 16px; }
                .btn { width: 100%; padding: 14px; border: none; border-radius: 12px; background: #0a84ff; color: #fff; font-size: 16px; font-weight: bold; margin-top: 10px; }
                .app-list { max-height: 280px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
                .app-row { display: flex; align-items: center; gap: 10px; background: #262632; padding: 10px; border-radius: 10px; }
            </style>
        </head>
        <body>
            <h2>🖥 Настройка MacTV Launcher</h2>

            <div class="card">
                <h2>🖼 Загрузить обои</h2>
                <form action="/wallpaper" method="POST" enctype="multipart/form-data">
                    <input type="file" name="wallpaper" accept="image/*" required style="margin-bottom:10px;width:100%;">
                    <button class="btn" type="submit">Поставить обои</button>
                </form>
            </div>

            <form action="/save" method="POST">
                <div class="card">
                    <h2>⚙️ Общие и скорость</h2>
                    <input type="text" name="city" value="${cfg.city}" placeholder="Город для погоды">
                    <label class="toggle">
                        <input type="checkbox" name="showWeather" ${if (cfg.showWeather) "checked" else ""}>
                        Показывать виджет погоды
                    </label>
                    <label class="toggle">
                        <input type="checkbox" name="fastMode" ${if (cfg.fastMode) "checked" else ""}>
                        🚀 Режим «Ракета» (откл. анимации)
                    </label>
                </div>

                <div class="card">
                    <h2>🚀 Приложения в доке</h2>
                    <div class="app-list">$appsHtml</div>
                    <button class="btn" type="submit">Сохранить всё</button>
                </div>
            </form>
        </body>
        </html>
        """.trimIndent()
    }
}
