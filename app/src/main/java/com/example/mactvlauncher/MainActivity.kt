package com.example.mactvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.media.tv.TvInputInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    companion object {
        var hasAutoLaunched = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MacTvLauncherApp()
        }
    }
}

private sealed class DockEntry(val key: String, val label: String) {
    class App(val app: AppItem) : DockEntry(app.packageName, app.name)
    class Folder(val folder: DockFolder, val apps: List<AppItem>) : DockEntry("$FOLDER_PREFIX${folder.id}", folder.name)
}

private val ThemeNames = listOf("macOS Sonoma", "Ночной неон", "Глубокий космос", "Графит", "Закат")
private val ThemeGradients = listOf(
    listOf(Color(0xFF1A1C2E), Color(0xFF3B2854), Color(0xFF6B3E5E), Color(0xFF1B2338)),
    listOf(Color(0xFF0D0B1E), Color(0xFF1B1445), Color(0xFF0F3D5E), Color(0xFF0A1220)),
    listOf(Color(0xFF090A0F), Color(0xFF1B2735), Color(0xFF101820)),
    listOf(Color(0xFF16161A), Color(0xFF24262E), Color(0xFF121216)),
    listOf(Color(0xFF2B1055), Color(0xFF753A88), Color(0xFFCC2B5E), Color(0xFF1C1026))
)

fun Modifier.tvClickable(
    enabled: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMove: ((dx: Int, dy: Int) -> Unit)? = null
): Modifier = composed {
    val scope = rememberCoroutineScope()
    var longPressJob by remember { mutableStateOf<Job?>(null) }
    var longPressTriggered by remember { mutableStateOf(false) }
    var keyDownHere by remember { mutableStateOf(false) }

    this
        .focusProperties { canFocus = enabled }
        .onPreviewKeyEvent { event ->
            if (!enabled) return@onPreviewKeyEvent false
            val keyCode = event.nativeKeyEvent.keyCode

            if (onMove != null && event.type == KeyEventType.KeyDown) {
                when (keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { onMove(-1, 0); return@onPreviewKeyEvent true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { onMove(1, 0); return@onPreviewKeyEvent true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> { onMove(0, -1); return@onPreviewKeyEvent true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { onMove(0, 1); return@onPreviewKeyEvent true }
                }
            }

            val isOkKey = keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
                keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
            val isMenuKey = keyCode == AndroidKeyEvent.KEYCODE_MENU

            if (isMenuKey && event.type == KeyEventType.KeyDown && onLongClick != null) {
                onLongClick()
                return@onPreviewKeyEvent true
            }

            if (!isOkKey) return@onPreviewKeyEvent false

            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (event.nativeKeyEvent.repeatCount == 0) {
                        keyDownHere = true
                        longPressTriggered = false
                        longPressJob?.cancel()
                        if (onLongClick != null) {
                            longPressJob = scope.launch {
                                delay(480)
                                longPressTriggered = true
                                keyDownHere = false
                                onLongClick()
                            }
                        }
                    }
                    true
                }
                KeyEventType.KeyUp -> {
                    longPressJob?.cancel()
                    longPressJob = null
                    if (keyDownHere && !longPressTriggered) {
                        onClick()
                    }
                    keyDownHere = false
                    longPressTriggered = false
                    true
                }
                else -> false
            }
        }
        .clickable(enabled = enabled, onClick = onClick)
}

@Composable
fun MacTvLauncherApp() {
    val context = LocalContext.current
    val prefs = remember { LauncherPrefs(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val homeFocusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    var config by remember { mutableStateOf(prefs.load()) }
    var rawApps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var tvSources by remember { mutableStateOf<List<TvSourceItem>>(emptyList()) }
    var weather by remember { mutableStateOf(WeatherData("...", "Обновление", "🌤", config.city)) }
    var systemText by remember { mutableStateOf("") }
    var storageWidgetText by remember { mutableStateOf("") }
    var ramToastText by remember { mutableStateOf<String?>(null) }
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }
    var currentHour by remember { mutableStateOf(12) }
    var serverStatus by remember { mutableStateOf("🟢 Сервер готов") }
    var isLoadingWallpaper by remember { mutableStateOf(false) }

    var lastInteractionMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var isAmbientMode by remember { mutableStateOf(false) }

    var showAllApps by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(false) }
    var openedFolderId by remember { mutableStateOf<String?>(null) }

    var dockActionEntry by remember { mutableStateOf<DockEntry?>(null) }
    var drawerActionApp by remember { mutableStateOf<AppItem?>(null) }
    var folderPickerApp by remember { mutableStateOf<AppItem?>(null) }

    var isDockReorderMode by remember { mutableStateOf(false) }
    var grabbedDockKey by remember { mutableStateOf<String?>(null) }

    var isDrawerReorderMode by remember { mutableStateOf(false) }
    var grabbedDrawerPkg by remember { mutableStateOf<String?>(null) }

    val allApps = remember(rawApps, config.customNames) {
        rawApps.map { app ->
            val custom = config.customNames[app.packageName]
            if (!custom.isNullOrBlank()) app.copy(name = custom) else app
        }
    }

    val homeInteractive = !isAmbientMode && !showAllApps && !showSettings && !showSources &&
        openedFolderId == null && dockActionEntry == null && drawerActionApp == null && folderPickerApp == null

    LaunchedEffect(homeInteractive) {
        if (homeInteractive && !isDockReorderMode) {
            delay(80)
            runCatching { homeFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(Unit) {
        rawApps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
        tvSources = loadTvSources(context)
        if (config.dockPackages.isEmpty() && rawApps.isNotEmpty()) {
            val defaultDock = rawApps.take(5).map { it.packageName }
            prefs.saveDock(defaultDock)
            config = prefs.load()
        }
        if (!MainActivity.hasAutoLaunched && config.autoLaunchPackage.isNotBlank()) {
            MainActivity.hasAutoLaunched = true
            delay(1500)
            launchApp(context, config.autoLaunchPackage)
        }
    }

    // Автоматически обновляем список приложений при установке или удалении любой программы
    DisposableEffect(Unit) {
        val pkgReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                scope.launch {
                    val fresh = withContext(Dispatchers.IO) { loadInstalledApps(context) }
                    rawApps = fresh
                    WebServerManager.cachedApps = fresh
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        runCatching { context.registerReceiver(pkgReceiver, filter) }
        onDispose {
            runCatching { context.unregisterReceiver(pkgReceiver) }
        }
    }

    LaunchedEffect(showAllApps) {
        if (showAllApps) {
            val fresh = withContext(Dispatchers.IO) { loadInstalledApps(context) }
            rawApps = fresh
            WebServerManager.cachedApps = fresh
        }
    }

    LaunchedEffect(rawApps) {
        if (rawApps.isNotEmpty()) {
            WebServerManager.cachedApps = rawApps
        }
    }

    LaunchedEffect(config.showSeconds) {
        val timeFmt = SimpleDateFormat(if (config.showSeconds) "HH:mm:ss" else "HH:mm", Locale("ru"))
        val dateFmt = SimpleDateFormat("EE, d MMMM", Locale("ru"))
        while (true) {
            val cal = Calendar.getInstance()
            currentHour = cal.get(Calendar.HOUR_OF_DAY)
            val now = cal.time
            currentTime = timeFmt.format(now)
            currentDate = dateFmt.format(now)
            delay(1000)
        }
    }

    LaunchedEffect(config.ambientTimeoutMin, homeInteractive, isDockReorderMode) {
        if (config.ambientTimeoutMin > 0 && homeInteractive && !isDockReorderMode) {
            val timeoutMs = config.ambientTimeoutMin * 60_000L
            while (true) {
                delay(5000)
                if (System.currentTimeMillis() - lastInteractionMs >= timeoutMs) {
                    isAmbientMode = true
                    break
                }
            }
        }
    }

    LaunchedEffect(config.showSystemWidget, config.showStorageWidget) {
        while (config.showSystemWidget || config.showStorageWidget) {
            if (config.showSystemWidget) {
                systemText = getSystemStatsText(context)
            }
            if (config.showStorageWidget) {
                val (freeGb, totalGb, _) = getStorageStats()
                storageWidgetText = String.format(Locale.US, "💾 %.1f / %.1f ГБ", freeGb, totalGb)
            }
            delay(5000)
        }
    }

    LaunchedEffect(config.city, config.showWeather) {
        while (config.showWeather) {
            val result = fetchWeatherData(config.city)
            weather = result
            delay(if (result.code == -1) 10_000L else 20 * 60 * 1000L)
        }
    }

    LaunchedEffect(config.wallpaperMode, config.wallpaperIntervalMin) {
        val isRandom = config.wallpaperMode == WP_MODE_INTERNET_RANDOM || config.wallpaperMode == WP_MODE_CUSTOM_RANDOM
        if (isRandom && config.wallpaperIntervalMin > 0) {
            val intervalMs = config.wallpaperIntervalMin * 60_000L
            while (true) {
                delay(intervalMs)
                if (config.wallpaperMode == WP_MODE_INTERNET_RANDOM) {
                    if (downloadRandomWallpaper(prefs)) {
                        config = prefs.load()
                    }
                } else if (config.wallpaperMode == WP_MODE_CUSTOM_RANDOM) {
                    if (prefs.pickNextCustomWallpaper()) {
                        config = prefs.load()
                    }
                }
            }
        }
    }

    val serverShouldRun = showSettings || config.alwaysOnServer
    DisposableEffect(serverShouldRun) {
        WebServerManager.onConfigUpdatedCallback = {
            mainHandler.post { config = prefs.load() }
        }
        WebServerManager.onInstallApkCallback = { apkFile ->
            mainHandler.post { installApkFile(context, apkFile) }
        }
        if (serverShouldRun) {
            serverStatus = WebServerManager.start(context)
        } else {
            WebServerManager.stopIfNotAlwaysOn(context)
        }
        onDispose {
            WebServerManager.stopIfNotAlwaysOn(context)
        }
    }

    BackHandler {
        lastInteractionMs = System.currentTimeMillis()
        when {
            isAmbientMode -> isAmbientMode = false
            folderPickerApp != null -> folderPickerApp = null
            dockActionEntry != null -> dockActionEntry = null
            drawerActionApp != null -> drawerActionApp = null
            openedFolderId != null -> openedFolderId = null
            showSources -> showSources = false
            grabbedDockKey != null -> grabbedDockKey = null
            isDockReorderMode -> isDockReorderMode = false
            grabbedDrawerPkg != null -> grabbedDrawerPkg = null
            isDrawerReorderMode -> isDrawerReorderMode = false
            showSettings -> showSettings = false
            showAllApps -> showAllApps = false
        }
    }

    val wallpaperBitmap = remember(config.wallpaperVersion, config.wallpaperMode, config.currentCustomWallpaper) {
        val file = when (config.wallpaperMode) {
            WP_MODE_THEME -> null
            WP_MODE_CUSTOM_RANDOM -> prefs.getCurrentCustomWallpaperFile()
            else -> prefs.getWallpaperFile()
        }
        if (file != null && file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }

    val visibleApps = remember(allApps, config.hiddenPackages, config.allAppsOrder) {
        val filtered = allApps.filter { !config.hiddenPackages.contains(it.packageName) }
        if (config.allAppsOrder.isEmpty()) {
            filtered
        } else {
            val orderMap = config.allAppsOrder.withIndex().associate { it.value to it.index }
            filtered.sortedWith(compareBy({ orderMap[it.packageName] ?: Int.MAX_VALUE }, { it.name.lowercase() }))
        }
    }

    val dockEntries = remember(allApps, config.dockPackages, config.folders, config.maxDockApps) {
        config.dockPackages.mapNotNull { key ->
            if (key.startsWith(FOLDER_PREFIX)) {
                val id = key.removePrefix(FOLDER_PREFIX)
                val folder = config.folders.find { it.id == id }
                folder?.let { f ->
                    val fApps = f.packages.mapNotNull { pkg -> allApps.find { it.packageName == pkg } }
                    DockEntry.Folder(f, fApps)
                }
            } else {
                allApps.find { it.packageName == key }?.let { DockEntry.App(it) }
            }
        }.take(config.maxDockApps)
    }

    val openedFolder = remember(openedFolderId, config.folders) {
        config.folders.find { it.id == openedFolderId }
    }

    val isNightTime = currentHour >= 22 || currentHour < 7
    val primaryTextColor = if (config.widgetStyleIndex == 3) Color(0xFF14141C) else Color.White
    val secondaryTextColor = if (config.widgetStyleIndex == 3) Color(0xBB14141C) else Color(0xCCFFFFFF)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                lastInteractionMs = System.currentTimeMillis()
                if (isAmbientMode && event.type == KeyEventType.KeyDown) {
                    isAmbientMode = false
                    true
                } else {
                    false
                }
            }
    ) {
        // 1. Фон
        if (wallpaperBitmap != null) {
            Image(
                bitmap = wallpaperBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val colors = ThemeGradients.getOrElse(config.themeIndex) { ThemeGradients[0] }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(colors = colors))
            )
        }

        if (config.nightDimming && isNightTime) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000))
            )
        }

        if (isAmbientMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x44000000))
                    .clickable {
                        lastInteractionMs = System.currentTimeMillis()
                        isAmbientMode = false
                    }
                    .padding(64.dp),
                contentAlignment = Alignment.BottomStart
            ) {
                Column {
                    Text(currentTime, color = Color.White, fontSize = 86.sp, fontWeight = FontWeight.Light)
                    Text(currentDate, color = Color(0xCCFFFFFF), fontSize = 26.sp, fontWeight = FontWeight.Normal)
                    if (config.showWeather && weather.code != -1) {
                        Spacer(Modifier.height(10.dp))
                        Text("${weather.icon} ${weather.temp} • ${weather.condition}", color = Color(0xBBFFFFFF), fontSize = 20.sp)
                    }
                }
            }
            return@Box
        }

        // 2. Верхняя панель и кастомные виджеты
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (config.showWeather) {
                        WeatherCardWidget(weather = weather, alpha = config.dockAlpha, styleIdx = config.widgetStyleIndex)
                    }
                    if (config.showClock) {
                        StyledWidgetCard(alpha = config.dockAlpha, styleIdx = config.widgetStyleIndex) {
                            Column {
                                Text(currentTime, color = primaryTextColor, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                Text(currentDate, color = secondaryTextColor, fontSize = 13.sp)
                            }
                        }
                    }
                    if (config.showSystemWidget && systemText.isNotBlank()) {
                        ClickableSystemWidget(
                            text = ramToastText ?: systemText,
                            alpha = config.dockAlpha,
                            styleIdx = config.widgetStyleIndex,
                            enabled = homeInteractive && !isDockReorderMode,
                            onClick = {
                                scope.launch {
                                    ramToastText = "⏳ Ускоряю..."
                                    val (freed, _) = withContext(Dispatchers.IO) { cleanRamMemory(context) }
                                    systemText = getSystemStatsText(context)
                                    ramToastText = if (freed > 0) "🚀 Освобождено ~$freed МБ ОЗУ" else "🚀 Фоновые процессы очищены"
                                    delay(2500)
                                    ramToastText = null
                                }
                            }
                        )
                    }
                    if (config.showStorageWidget && storageWidgetText.isNotBlank()) {
                        StyledWidgetCard(alpha = config.dockAlpha, styleIdx = config.widgetStyleIndex) {
                            Text(storageWidgetText, color = primaryTextColor, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TopPillButton(
                        text = "📺 HDMI",
                        enabled = homeInteractive && !isDockReorderMode,
                        fastMode = config.fastMode,
                        onClick = {
                            tvSources = loadTvSources(context)
                            showSources = true
                        }
                    )

                    DockIconButton(
                        boxSizeDp = 54,
                        fastMode = config.fastMode,
                        enabled = homeInteractive && !isDockReorderMode,
                        onClick = { showSettings = true }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Настройки",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }

            if (config.customWidgets.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    config.customWidgets.forEach { w ->
                        val accentColor = remember(w.accentHex) {
                            runCatching { Color(android.graphics.Color.parseColor(w.accentHex)) }
                                .getOrDefault(Color(0xFF0A84FF))
                        }
                        StyledWidgetCard(
                            alpha = config.dockAlpha,
                            styleIdx = config.widgetStyleIndex,
                            accentColor = accentColor
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(w.icon, fontSize = 24.sp)
                                Column {
                                    Text(w.title, color = primaryTextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    if (w.subtitle.isNotBlank()) {
                                        Text(w.subtitle, color = secondaryTextColor, fontSize = 13.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isDockReorderMode && homeInteractive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 130.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDD0A84FF))
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            ) {
                val hint = if (grabbedDockKey != null) {
                    "◀ ▶ Двигай иконку стрелками • OK — поставить • Назад — выход"
                } else {
                    "Режим перемещения: выбери любую иконку и нажми OK • Назад — выход"
                }
                Text(hint, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // 3. Нижний macOS Док
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp)
        ) {
            val boxSize = config.iconSizeDp + 10
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF14141C).copy(alpha = config.dockAlpha))
                    .border(
                        width = if (isDockReorderMode) 2.dp else 1.dp,
                        color = if (isDockReorderMode) Color(0xFF0A84FF) else Color(0x40FFFFFF),
                        shape = RoundedCornerShape(28.dp)
                    )
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    DockIconButton(
                        boxSizeDp = boxSize,
                        fastMode = config.fastMode,
                        enabled = homeInteractive && !isDockReorderMode,
                        modifier = Modifier.focusRequester(homeFocusRequester),
                        onClick = { showAllApps = true }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Apps,
                            contentDescription = "Все приложения",
                            tint = Color.White,
                            modifier = Modifier.size((config.iconSizeDp * 0.68f).dp)
                        )
                    }
                    if (config.showDockLabels) {
                        Spacer(Modifier.height(4.dp))
                        Text("Все", color = Color.White, fontSize = 11.sp, maxLines = 1)
                    }
                }

                dockEntries.forEachIndexed { idx, entry ->
                    key(entry.key) {
                        val isGrabbed = isDockReorderMode && grabbedDockKey == entry.key
                        val grabFocus = remember { FocusRequester() }

                        LaunchedEffect(isGrabbed, idx) {
                            if (isGrabbed) {
                                delay(30)
                                runCatching { grabFocus.requestFocus() }
                            }
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            DockIconButton(
                                boxSizeDp = boxSize,
                                fastMode = config.fastMode,
                                enabled = homeInteractive,
                                isGrabbed = isGrabbed,
                                modifier = if (isGrabbed) Modifier.focusRequester(grabFocus) else Modifier,
                                onClick = {
                                    if (isDockReorderMode) {
                                        grabbedDockKey = if (isGrabbed) null else entry.key
                                    } else {
                                        when (entry) {
                                            is DockEntry.App -> launchApp(context, entry.app.packageName)
                                            is DockEntry.Folder -> openedFolderId = entry.folder.id
                                        }
                                    }
                                },
                                onLongClick = if (isDockReorderMode) null else ({ dockActionEntry = entry }),
                                onMove = if (isGrabbed) { dx, _ ->
                                    if (dx != 0) {
                                        val list = dockEntries.map { it.key }.toMutableList()
                                        val target = idx + dx
                                        if (target in 0..list.lastIndex) {
                                            Collections.swap(list, idx, target)
                                            val rest = config.dockPackages.filter { !list.contains(it) }
                                            prefs.saveDock(list + rest)
                                            config = prefs.load()
                                        }
                                    }
                                } else null
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    when (entry) {
                                        is DockEntry.App -> {
                                            Image(
                                                bitmap = entry.app.icon.asImageBitmap(),
                                                contentDescription = entry.app.name,
                                                modifier = Modifier
                                                    .size(config.iconSizeDp.dp)
                                                    .clip(RoundedCornerShape(14.dp))
                                            )
                                        }
                                        is DockEntry.Folder -> {
                                            FolderMiniIcon(apps = entry.apps, sizeDp = config.iconSizeDp)
                                        }
                                    }
                                    if (isGrabbed) {
                                        Text(
                                            text = "◀ ▶",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xCC0A84FF))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            if (config.showDockLabels) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = entry.label,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(boxSize.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Открытая папка
        openedFolder?.let { folder ->
            val folderApps = folder.packages.mapNotNull { pkg -> allApps.find { it.packageName == pkg } }
            FolderOverlay(
                folder = folder,
                apps = folderApps,
                fastMode = config.fastMode,
                onLaunchApp = { app ->
                    openedFolderId = null
                    launchApp(context, app.packageName)
                },
                onRemoveApp = { app ->
                    val updated = config.folders.map { f ->
                        if (f.id == folder.id) f.copy(packages = f.packages.filterNot { it == app.packageName }) else f
                    }
                    prefs.saveFolders(updated)
                    config = prefs.load()
                },
                onClose = { openedFolderId = null }
            )
        }

        // 5. Все приложения
        if (showAllApps) {
            AllAppsOverlay(
                apps = visibleApps,
                dockPackages = config.dockPackages,
                fastMode = config.fastMode,
                enabled = drawerActionApp == null && folderPickerApp == null,
                isReorderMode = isDrawerReorderMode,
                grabbedPkg = grabbedDrawerPkg,
                onAppClick = { app ->
                    if (isDrawerReorderMode) {
                        grabbedDrawerPkg = if (grabbedDrawerPkg == app.packageName) null else app.packageName
                    } else {
                        showAllApps = false
                        launchApp(context, app.packageName)
                    }
                },
                onAppLongClick = { app ->
                    if (!isDrawerReorderMode) drawerActionApp = app
                },
                onMoveApp = { idx, dx, dy ->
                    val list = visibleApps.map { it.packageName }.toMutableList()
                    val target = idx + dx + (dy * 6)
                    if (target in 0..list.lastIndex) {
                        Collections.swap(list, idx, target)
                        prefs.saveAllAppsOrder(list)
                        config = prefs.load()
                    }
                }
            )
        }

        // 6. Выбор HDMI
        if (showSources) {
            SourcePickerDialog(
                sources = tvSources,
                onSelect = { source ->
                    showSources = false
                    switchTvSource(context, source.id)
                },
                onClose = { showSources = false }
            )
        }

        // 7. Меню дока
        dockActionEntry?.let { entry ->
            val actions = buildList {
                add("➖ Убрать из дока" to {
                    val list = config.dockPackages.toMutableList()
                    list.remove(entry.key)
                    prefs.saveDock(list)
                    config = prefs.load()
                    dockActionEntry = null
                })
                add("🔀 Изменить расположение" to {
                    dockActionEntry = null
                    isDockReorderMode = true
                    grabbedDockKey = entry.key
                })
                if (entry is DockEntry.App) {
                    add("ℹ️ О приложении" to {
                        dockActionEntry = null
                        openAppInfo(context, entry.app.packageName)
                    })
                } else if (entry is DockEntry.Folder) {
                    add("🗑 Удалить папку целиком" to {
                        prefs.saveFolders(config.folders.filterNot { it.id == entry.folder.id })
                        prefs.saveDock(config.dockPackages.filterNot { it == entry.key })
                        config = prefs.load()
                        dockActionEntry = null
                    })
                }
                add("Отмена" to { dockActionEntry = null })
            }
            ActionMenuDialog(
                title = entry.label,
                subtitle = if (entry is DockEntry.Folder) "Управление папкой" else "Управление в доке",
                actions = actions
            )
        }

        // 8. Меню всех приложений
        drawerActionApp?.let { app ->
            val inDock = config.dockPackages.contains(app.packageName)
            ActionMenuDialog(
                title = app.name,
                subtitle = "Действия с приложением",
                actions = listOf(
                    (if (inDock) "➖ Убрать из дока" else "➕ Добавить в док") to {
                        val list = config.dockPackages.toMutableList()
                        if (inDock) list.remove(app.packageName) else list.add(app.packageName)
                        prefs.saveDock(list)
                        config = prefs.load()
                        drawerActionApp = null
                    },
                    "📁 В папку..." to {
                        drawerActionApp = null
                        folderPickerApp = app
                    },
                    "🔀 Изменить расположение" to {
                        drawerActionApp = null
                        isDrawerReorderMode = true
                        grabbedDrawerPkg = app.packageName
                    },
                    "ℹ️ О приложении" to {
                        drawerActionApp = null
                        openAppInfo(context, app.packageName)
                    },
                    "🙈 Скрыть из списка" to {
                        val hidden = config.hiddenPackages.toMutableList()
                        hidden.add(app.packageName)
                        prefs.saveHidden(hidden)
                        config = prefs.load()
                        drawerActionApp = null
                    },
                    "Отмена" to { drawerActionApp = null }
                )
            )
        }

        // 9. Диалог папок
        folderPickerApp?.let { app ->
            val actions = buildList {
                config.folders.forEach { folder ->
                    val inside = folder.packages.contains(app.packageName)
                    val prefix = if (inside) "✅ " else "➕ "
                    add("$prefix📁 ${folder.name}" to {
                        val updated = config.folders.map { f ->
                            if (f.id == folder.id) {
                                val next = if (inside) f.packages - app.packageName else f.packages + app.packageName
                                f.copy(packages = next)
                            } else f
                        }
                        prefs.saveFolders(updated)
                        config = prefs.load()
                        folderPickerApp = null
                    })
                }
                listOf("Кино", "Игры", "ТВ и Инструменты").forEach { preset ->
                    if (config.folders.none { it.name.equals(preset, ignoreCase = true) }) {
                        add("✨ Создать папку «$preset»" to {
                            val id = "f_${System.currentTimeMillis()}"
                            prefs.saveFolders(config.folders + DockFolder(id, preset, listOf(app.packageName)))
                            prefs.saveDock(config.dockPackages + "$FOLDER_PREFIX$id")
                            config = prefs.load()
                            folderPickerApp = null
                        })
                    }
                }
                add("Отмена" to { folderPickerApp = null })
            }
            ActionMenuDialog(
                title = app.name,
                subtitle = "Выбери или создай папку для дока",
                actions = actions
            )
        }

        // 10. Настройки
        if (showSettings) {
            SettingsOverlay(
                config = config,
                prefs = prefs,
                serverStatus = serverStatus,
                isLoadingWallpaper = isLoadingWallpaper,
                onLoadRandomWallpaper = {
                    if (!isLoadingWallpaper) {
                        isLoadingWallpaper = true
                        scope.launch {
                            try {
                                val ok = downloadRandomWallpaper(prefs)
                                config = prefs.load()
                                if (!ok) {
                                    WebServerManager.showTvNotification(context, "❌ Не удалось загрузить обои")
                                }
                            } finally {
                                isLoadingWallpaper = false
                            }
                        }
                    }
                },
                onConfigChanged = { config = prefs.load() },
                onOpenAndroidSettings = {
                    showSettings = false
                    openSystemSettings(context)
                },
                onClose = { showSettings = false }
            )
        }
    }
}

@Composable
fun StyledWidgetCard(
    alpha: Float,
    styleIdx: Int,
    accentColor: Color = Color(0xFF0A84FF),
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    val mod = when (styleIdx) {
        1 -> Modifier
            .clip(shape)
            .background(Color(0xFF10101A).copy(alpha = (alpha + 0.25f).coerceAtMost(0.95f)))
            .border(1.5.dp, Brush.horizontalGradient(listOf(accentColor, Color(0xFFBF5AF2))), shape)
        2 -> Modifier
            .clip(shape)
            .background(Color.Transparent)
        3 -> Modifier
            .clip(shape)
            .background(Color(0xFFF2F2F7).copy(alpha = (alpha + 0.25f).coerceAtMost(0.92f)))
            .border(1.dp, Color(0x88FFFFFF), shape)
        else -> Modifier
            .clip(shape)
            .background(Color(0xFF161620).copy(alpha = alpha))
            .border(1.dp, Color(0x33FFFFFF), shape)
    }

    Box(
        modifier = mod.padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun ClickableSystemWidget(text: String, alpha: Float, styleIdx: Int, enabled: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val textColor = when {
        focused && enabled -> Color.White
        styleIdx == 3 -> Color(0xFF14141C)
        else -> Color(0xFFE0E0FF)
    }
    val bgColor = when {
        focused && enabled -> Color(0xFF0A84FF)
        styleIdx == 2 -> Color.Transparent
        styleIdx == 3 -> Color(0xFFF2F2F7).copy(alpha = (alpha + 0.25f).coerceAtMost(0.92f))
        styleIdx == 1 -> Color(0xFF10101A).copy(alpha = (alpha + 0.25f).coerceAtMost(0.95f))
        else -> Color(0xFF161620).copy(alpha = alpha)
    }
    val borderColor = when {
        focused && enabled -> Color.White
        styleIdx == 2 -> Color.Transparent
        styleIdx == 1 -> Color(0xFF0A84FF)
        else -> Color(0x33FFFFFF)
    }

    Box(
        modifier = Modifier
            .clip(shape)
            .background(bgColor)
            .border(if (focused && enabled) 2.dp else 1.dp, borderColor, shape)
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun WeatherCardWidget(weather: WeatherData, alpha: Float, styleIdx: Int) {
    val shape = RoundedCornerShape(20.dp)
    val textColor = if (styleIdx == 3) Color(0xFF14141C) else Color.White
    val subColor = if (styleIdx == 3) Color(0xAA14141C) else Color(0xBBFFFFFF)

    val bgMod = when (styleIdx) {
        2 -> Modifier.clip(shape).background(Color.Transparent)
        3 -> Modifier
            .clip(shape)
            .background(Color(0xFFF2F2F7).copy(alpha = (alpha + 0.25f).coerceAtMost(0.92f)))
            .border(1.dp, Color(0x88FFFFFF), shape)
        1 -> Modifier
            .clip(shape)
            .background(Color(0xFF10101A).copy(alpha = (alpha + 0.25f).coerceAtMost(0.95f)))
            .border(1.5.dp, Brush.horizontalGradient(listOf(Color(0xFF0A84FF), Color(0xFFBF5AF2))), shape)
        else -> {
            val bgColors = when (weather.code) {
                0 -> listOf(Color(0xFF1E88E5).copy(alpha = (alpha + 0.15f).coerceAtMost(0.95f)), Color(0xFFF57C00).copy(alpha = alpha))
                1, 2 -> listOf(Color(0xFF283593).copy(alpha = (alpha + 0.15f).coerceAtMost(0.95f)), Color(0xFF0288D1).copy(alpha = alpha))
                61, 63, 65, 80, 81, 82, 95, 96, 99 -> listOf(Color(0xFF1A237E).copy(alpha = (alpha + 0.15f).coerceAtMost(0.95f)), Color(0xFF37474F).copy(alpha = alpha))
                71, 73, 75, 77, 85, 86 -> listOf(Color(0xFF37474F).copy(alpha = (alpha + 0.15f).coerceAtMost(0.95f)), Color(0xFF546E7A).copy(alpha = alpha))
                else -> listOf(Color(0xFF1A1A28).copy(alpha = (alpha + 0.1f).coerceAtMost(0.95f)), Color(0xFF26263A).copy(alpha = alpha))
            }
            Modifier
                .clip(shape)
                .background(Brush.horizontalGradient(bgColors))
                .border(1.dp, Color(0x44FFFFFF), shape)
        }
    }

    Row(
        modifier = bgMod.padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = weather.icon, fontSize = 32.sp)
        Column {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(weather.temp, color = textColor, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(weather.condition, color = textColor.copy(alpha = 0.9f), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 2.dp))
            }
            Text(weather.city, color = subColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun FolderMiniIcon(apps: List<AppItem>, sizeDp: Int) {
    val preview = apps.take(4)
    val cellSize = (sizeDp * 0.42f).dp
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x44FFFFFF))
            .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(14.dp))
            .padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        if (preview.isEmpty()) {
            Text("📁", fontSize = (sizeDp * 0.45f).sp)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (row in 0..1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        for (col in 0..1) {
                            val idx = row * 2 + col
                            val item = preview.getOrNull(idx)
                            if (item != null) {
                                Image(
                                    bitmap = item.icon.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(cellSize).clip(RoundedCornerShape(4.dp))
                                )
                            } else {
                                Spacer(Modifier.size(cellSize))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FolderOverlay(
    folder: DockFolder,
    apps: List<AppItem>,
    fastMode: Boolean,
    onLaunchApp: (AppItem) -> Unit,
    onRemoveApp: (AppItem) -> Unit,
    onClose: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(apps.size) {
        delay(80)
        runCatching { firstFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC0A0A12)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(640.dp)
                .heightIn(max = 480.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xE61A1A26))
                .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(26.dp))
                .padding(28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("📁 ${folder.name}", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Зажми OK → убрать из папки", color = Color(0xFF8AB4F8), fontSize = 13.sp)
            }

            if (apps.isEmpty()) {
                Text("Папка пуста. Добавь приложения через «Все приложения» или с телефона.", color = Color.Gray, fontSize = 15.sp)
                Spacer(Modifier.height(16.dp))
                SettingsButton("Закрыть", fullWidth = true, modifier = Modifier.focusRequester(firstFocus), onClick = onClose)
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(apps, key = { _, a -> a.packageName }) { idx, app ->
                        var focused by remember { mutableStateOf(false) }
                        val scale = if (fastMode) 1f else animateFloatAsState(if (focused) 1.08f else 1f, label = "fAppScale").value
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .scale(scale)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (focused) Color(0x33FFFFFF) else Color.Transparent)
                                .border(if (focused) 2.dp else 0.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(16.dp))
                                .onFocusChanged { focused = it.isFocused }
                                .tvClickable(
                                    onClick = { onLaunchApp(app) },
                                    onLongClick = { onRemoveApp(app) }
                                )
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = app.icon.asImageBitmap(),
                                contentDescription = app.name,
                                modifier = Modifier.size(60.dp).clip(RoundedCornerShape(14.dp))
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(app.name, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TopPillButton(text: String, enabled: Boolean, fastMode: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale = if (fastMode) {
        if (focused && enabled) 1.06f else 1f
    } else {
        animateFloatAsState(if (focused && enabled) 1.08f else 1f, label = "pillScale").value
    }

    Box(
        modifier = Modifier
            .scale(scale)
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (focused && enabled) Color(0xFF0A84FF) else Color(0x55181824))
            .border(if (focused && enabled) 2.dp else 1.dp, if (focused && enabled) Color.White else Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SourcePickerDialog(sources: List<TvSourceItem>, onSelect: (TvSourceItem) -> Unit, onClose: () -> Unit) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { firstFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xCC0A0A10)), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF1A1A26))
                .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(24.dp))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("📺 Источники сигнала", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Выбери вход (HDMI / AV)", color = Color.Gray, fontSize = 14.sp)

            if (sources.isEmpty()) {
                Text("Внешние HDMI-входы не обнаружены (обычно доступно на встроенном Android TV, а не на приставке).", color = Color(0xFFB0B0C0), fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
            } else {
                sources.forEachIndexed { idx, src ->
                    val icon = when (src.type) {
                        TvInputInfo.TYPE_HDMI -> "🔌"
                        TvInputInfo.TYPE_COMPOSITE, TvInputInfo.TYPE_COMPONENT -> "🟡"
                        else -> "📺"
                    }
                    SettingsButton(
                        text = "$icon  ${src.label}",
                        fullWidth = true,
                        modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        onClick = { onSelect(src) }
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            SettingsButton("Закрыть", fullWidth = true, modifier = if (sources.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier, onClick = onClose)
        }
    }
}

@Composable
fun DockIconButton(
    boxSizeDp: Int,
    fastMode: Boolean,
    enabled: Boolean = true,
    isGrabbed: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMove: ((dx: Int, dy: Int) -> Unit)? = null,
    content: @Composable () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale = if (fastMode) {
        if (isGrabbed) 1.15f else if (focused && enabled) 1.1f else 1f
    } else {
        animateFloatAsState(if (isGrabbed) 1.2f else if (focused && enabled) 1.16f else 1f, label = "dockScale").value
    }

    Box(
        modifier = modifier
            .scale(scale)
            .size(boxSizeDp.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    isGrabbed -> Color(0x770A84FF)
                    focused && enabled -> Color(0x55FFFFFF)
                    else -> Color(0x22FFFFFF)
                }
            )
            .border(
                width = if (isGrabbed) 3.dp else if (focused && enabled) 2.5.dp else 0.dp,
                color = if (isGrabbed) Color(0xFF0A84FF) else if (focused && enabled) Color.White else Color.Transparent,
                shape = RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick, onMove = onMove),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun AllAppsOverlay(
    apps: List<AppItem>,
    dockPackages: List<String>,
    fastMode: Boolean,
    enabled: Boolean,
    isReorderMode: Boolean,
    grabbedPkg: String?,
    onAppClick: (AppItem) -> Unit,
    onAppLongClick: (AppItem) -> Unit,
    onMoveApp: (index: Int, dx: Int, dy: Int) -> Unit
) {
    val firstItemFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()

    val grabbedIndex = remember(apps, grabbedPkg) {
        if (grabbedPkg == null) -1 else apps.indexOfFirst { it.packageName == grabbedPkg }
    }

    LaunchedEffect(grabbedIndex, isReorderMode) {
        if (isReorderMode && grabbedIndex >= 0) {
            val scrollTarget = (grabbedIndex - 6).coerceAtLeast(0)
            if (fastMode) {
                gridState.scrollToItem(scrollTarget)
            } else {
                gridState.animateScrollToItem(scrollTarget)
            }
        }
    }

    LaunchedEffect(enabled, apps.isNotEmpty(), isReorderMode) {
        if (enabled && apps.isNotEmpty() && grabbedPkg == null) {
            delay(80)
            runCatching { firstItemFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEB101016))
            .padding(36.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isReorderMode) "🔀 Изменение расположения" else "Все приложения",
                    color = if (isReorderMode) Color(0xFF64B5F6) else Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                val hint = when {
                    isReorderMode && grabbedPkg != null -> "Стрелки — двигать • OK — поставить • Назад — выход"
                    isReorderMode -> "Выбери любое приложение → OK чтобы захватить • Назад — выход"
                    else -> "Зажми OK (или Menu) на иконке → меню действий"
                }
                Text(hint, color = Color(0xFF8AB4F8), fontSize = 15.sp)
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(6),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                itemsIndexed(apps, key = { _, app -> app.packageName }) { index, app ->
                    var focused by remember { mutableStateOf(false) }
                    val inDock = dockPackages.contains(app.packageName)
                    val isGrabbed = isReorderMode && grabbedPkg == app.packageName
                    val grabFocus = remember { FocusRequester() }

                    LaunchedEffect(isGrabbed, index) {
                        if (isGrabbed) {
                            delay(40)
                            runCatching { grabFocus.requestFocus() }
                        }
                    }

                    val scale = if (fastMode) {
                        if (isGrabbed) 1.08f else 1f
                    } else {
                        animateFloatAsState(if (isGrabbed) 1.12f else if (focused && enabled) 1.08f else 1f, label = "appScale").value
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .then(
                                when {
                                    isGrabbed -> Modifier.focusRequester(grabFocus)
                                    index == 0 -> Modifier.focusRequester(firstItemFocus)
                                    else -> Modifier
                                }
                            )
                            .scale(scale)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                when {
                                    isGrabbed -> Color(0x550A84FF)
                                    focused && enabled -> Color(0x33FFFFFF)
                                    else -> Color.Transparent
                                }
                            )
                            .border(
                                width = if (isGrabbed) 3.dp else if (focused && enabled) 2.dp else 0.dp,
                                color = if (isGrabbed) Color(0xFF0A84FF) else if (focused && enabled) Color.White else Color.Transparent,
                                shape = RoundedCornerShape(16.dp)
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .tvClickable(
                                enabled = enabled,
                                onClick = { onAppClick(app) },
                                onLongClick = if (isReorderMode) null else ({ onAppLongClick(app) }),
                                onMove = if (isGrabbed) { dx, dy -> onMoveApp(index, dx, dy) } else null
                            )
                            .padding(10.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Image(
                                bitmap = app.icon.asImageBitmap(),
                                contentDescription = app.name,
                                modifier = Modifier.size(62.dp).clip(RoundedCornerShape(14.dp))
                            )
                            if (isGrabbed) {
                                Text(
                                    text = "✥",
                                    color = Color.White,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xCC0A84FF))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (inDock) "★ ${app.name}" else app.name,
                            color = if (inDock) Color(0xFF90CAF9) else Color.White,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ActionMenuDialog(title: String, subtitle: String, actions: List<Pair<String, () -> Unit>>) {
    val firstBtnFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { firstBtnFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .width(380.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF1E1E2A))
                .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(22.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color.Gray, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
            actions.forEachIndexed { idx, (label, onClick) ->
                SettingsButton(
                    text = label,
                    fullWidth = true,
                    modifier = if (idx == 0) Modifier.focusRequester(firstBtnFocus) else Modifier,
                    onClick = onClick
                )
            }
        }
    }
}

@Composable
fun SettingsOverlay(
    config: LauncherConfig,
    prefs: LauncherPrefs,
    serverStatus: String,
    isLoadingWallpaper: Boolean,
    onLoadRandomWallpaper: () -> Unit,
    onConfigChanged: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onClose: () -> Unit
) {
    val url = remember { "http://${getLocalIpAddress()}:8765" }
    val qrBitmap = remember(url) { generateQrBitmap(url).asImageBitmap() }
    val scrollState = rememberScrollState()
    val closeBtnFocus = remember { FocusRequester() }
    val customCount = remember(config.wallpaperVersion) { prefs.listCustomWallpapers().size }
    val isRandomMode = config.wallpaperMode == WP_MODE_INTERNET_RANDOM || config.wallpaperMode == WP_MODE_CUSTOM_RANDOM

    LaunchedEffect(Unit) {
        delay(80)
        runCatching { closeBtnFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xE60C0C12)), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF1A1A24))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp))
                .padding(28.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            Column(
                modifier = Modifier.width(240.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("MacTV v3.3", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Image(bitmap = qrBitmap, contentDescription = "QR", modifier = Modifier.size(180.dp).clip(RoundedCornerShape(14.dp)))
                Text(url, color = Color(0xFF64B5F6), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(serverStatus, color = Color(0xFFB0B0C0), fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                SettingsButton("⚙️ Настройки Android", fullWidth = true, onClick = onOpenAndroidSettings)
                SettingsButton("Закрыть", fullWidth = true, modifier = Modifier.focusRequester(closeBtnFocus), onClick = onClose)
            }

            Column(
                modifier = Modifier.weight(1f).verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("🎨 Внешний вид и Обои", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                SettingStepperRow("Размер иконок: ${config.iconSizeDp}", {
                    prefs.saveIconSize(config.iconSizeDp - 4); onConfigChanged()
                }, {
                    prefs.saveIconSize(config.iconSizeDp + 4); onConfigChanged()
                })

                SettingStepperRow("Иконок в доке: ${config.maxDockApps}", {
                    prefs.saveMaxDockApps(config.maxDockApps - 1); onConfigChanged()
                }, {
                    prefs.saveMaxDockApps(config.maxDockApps + 1); onConfigChanged()
                })

                SettingStepperRow("Прозрачность: ${(config.dockAlpha * 100).toInt()}%", {
                    prefs.saveDockAlpha(config.dockAlpha - 0.1f); onConfigChanged()
                }, {
                    prefs.saveDockAlpha(config.dockAlpha + 0.1f); onConfigChanged()
                })

                SettingsButton("✨ Стиль виджетов: ${WIDGET_STYLE_NAMES.getOrElse(config.widgetStyleIndex) { WIDGET_STYLE_NAMES[0] }}", fullWidth = true) {
                    prefs.saveWidgetStyleIndex((config.widgetStyleIndex + 1) % WIDGET_STYLE_NAMES.size)
                    onConfigChanged()
                }

                SettingsButton("🌈 Тема фона: ${ThemeNames.getOrElse(config.themeIndex) { ThemeNames[0] }}", fullWidth = true) {
                    prefs.saveThemeIndex((config.themeIndex + 1) % ThemeNames.size)
                    prefs.clearCustomWallpaper()
                    onConfigChanged()
                }

                SettingsButton(
                    text = if (isLoadingWallpaper) "⏳ Качаю обои из сети..." else "🎲 Случайные обои из интернета",
                    fullWidth = true,
                    onClick = onLoadRandomWallpaper
                )

                if (customCount > 0) {
                    SettingsButton(
                        text = "🖼 Свои случайные обои ($customCount/10)",
                        fullWidth = true
                    ) {
                        prefs.pickNextCustomWallpaper()
                        prefs.saveWallpaperMode(WP_MODE_CUSTOM_RANDOM)
                        onConfigChanged()
                    }
                }

                if (isRandomMode) {
                    SettingsButton(
                        text = "⏱ Смена обоев: ${formatWallpaperInterval(config.wallpaperIntervalMin)}",
                        fullWidth = true
                    ) {
                        val curIdx = WALLPAPER_INTERVALS.indexOf(config.wallpaperIntervalMin).coerceAtLeast(0)
                        val nextVal = WALLPAPER_INTERVALS[(curIdx + 1) % WALLPAPER_INTERVALS.size]
                        prefs.saveWallpaperIntervalMin(nextVal)
                        onConfigChanged()
                    }
                }

                SettingsButton(if (config.nightDimming) "🌙 Ночное затемнение: ВКЛ" else "🌙 Ночное затемнение: ВЫКЛ", fullWidth = true) {
                    prefs.saveNightDimming(!config.nightDimming); onConfigChanged()
                }

                SettingsButton("🖼 Заставка (Ambient): ${formatAmbientTimeout(config.ambientTimeoutMin)}", fullWidth = true) {
                    val curIdx = AMBIENT_TIMEOUTS.indexOf(config.ambientTimeoutMin).coerceAtLeast(0)
                    val nextVal = AMBIENT_TIMEOUTS[(curIdx + 1) % AMBIENT_TIMEOUTS.size]
                    prefs.saveAmbientTimeoutMin(nextVal)
                    onConfigChanged()
                }

                SettingsButton(if (config.showDockLabels) "🏷 Подписи в доке: ВКЛ" else "🏷 Подписи в доке: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowDockLabels(!config.showDockLabels); onConfigChanged()
                }

                Spacer(Modifier.height(6.dp))
                Text("🧩 Виджеты на главном экране", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                SettingsButton(if (config.showWeather) "🌤 Виджет погоды: ВКЛ" else "🌤 Виджет погоды: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowWeather(!config.showWeather); onConfigChanged()
                }

                SettingsButton(if (config.showClock) "🕒 Виджет часов: ВКЛ" else "🕒 Виджет часов: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowClock(!config.showClock); onConfigChanged()
                }

                SettingsButton(if (config.showSeconds) "⏱ Секунды на часах: ВКЛ" else "⏱ Секунды на часах: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowSeconds(!config.showSeconds); onConfigChanged()
                }

                SettingsButton(if (config.showSystemWidget) "⚡ Виджет ОЗУ, Wi-Fi и VPN: ВКЛ" else "⚡ Виджет ОЗУ, Wi-Fi и VPN: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowSystemWidget(!config.showSystemWidget); onConfigChanged()
                }

                SettingsButton(if (config.showStorageWidget) "💾 Виджет памяти диска: ВКЛ" else "💾 Виджет памяти диска: ВЫКЛ", fullWidth = true) {
                    prefs.saveShowStorageWidget(!config.showStorageWidget); onConfigChanged()
                }

                Spacer(Modifier.height(6.dp))
                Text("🚀 Система и скорость", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                SettingsButton(if (config.alwaysOnServer) "🌐 Веб-сервер всегда: ВКЛ" else "🌐 Веб-сервер всегда: ВЫКЛ", fullWidth = true) {
                    prefs.saveAlwaysOnServer(!config.alwaysOnServer); onConfigChanged()
                }

                SettingsButton(if (config.fastMode) "🚀 Режим «Ракета»: ВКЛ" else "🚀 Режим «Ракета»: ВЫКЛ", fullWidth = true) {
                    prefs.saveFastMode(!config.fastMode); onConfigChanged()
                }

                if (config.hiddenPackages.isNotEmpty()) {
                    SettingsButton("👁 Показать скрытые приложения (${config.hiddenPackages.size})", fullWidth = true) {
                        prefs.saveHidden(emptyList()); onConfigChanged()
                    }
                }
            }
        }
    }
}

@Composable
fun SettingStepperRow(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.White, fontSize = 16.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(" − ", onClick = onMinus)
            SettingsButton(" + ", onClick = onPlus)
        }
    }
}

@Composable
fun SettingsButton(text: String, fullWidth: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color(0xFF0A84FF) else Color(0xFF2A2A38))
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
