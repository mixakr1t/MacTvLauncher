package com.example.mactvlauncher

import android.graphics.BitmapFactory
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
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MacTvLauncherApp()
        }
    }
}

private val ThemeNames = listOf("macOS Sonoma", "Ночной неон", "Глубокий космос", "Графит", "Закат")
private val ThemeGradients = listOf(
    listOf(Color(0xFF1A1C2E), Color(0xFF3B2854), Color(0xFF6B3E5E), Color(0xFF1B2338)),
    listOf(Color(0xFF0D0B1E), Color(0xFF1B1445), Color(0xFF0F3D5E), Color(0xFF0A1220)),
    listOf(Color(0xFF090A0F), Color(0xFF1B2735), Color(0xFF101820)),
    listOf(Color(0xFF16161A), Color(0xFF24262E), Color(0xFF121216)),
    listOf(Color(0xFF2B1055), Color(0xFF753A88), Color(0xFFCC2B5E), Color(0xFF1C1026))
)

// Обработка пульта: защита от ложного клика при отпускании OK + перехват стрелок в режиме перемещения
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

            // Если иконка "захвачена" в режиме перемещения — стрелки двигают её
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
                    // Срабатывает ТОЛЬКО если нажатие началось именно на этой кнопке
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

    var config by remember { mutableStateOf(prefs.load()) }
    var allApps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var weatherText by remember { mutableStateOf("Загрузка...") }
    var systemText by remember { mutableStateOf("") }
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }
    var serverStatus by remember { mutableStateOf("🟢 Сервер готов") }

    var showAllApps by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var dockActionApp by remember { mutableStateOf<AppItem?>(null) }
    var drawerActionApp by remember { mutableStateOf<AppItem?>(null) }

    // Режим перемещения для Дока и для Всех приложений
    var isDockReorderMode by remember { mutableStateOf(false) }
    var grabbedDockPkg by remember { mutableStateOf<String?>(null) }

    var isDrawerReorderMode by remember { mutableStateOf(false) }
    var grabbedDrawerPkg by remember { mutableStateOf<String?>(null) }

    val homeInteractive = !showAllApps && !showSettings && dockActionApp == null && drawerActionApp == null

    LaunchedEffect(homeInteractive) {
        if (homeInteractive && !isDockReorderMode) {
            delay(80)
            runCatching { homeFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(Unit) {
        allApps = loadInstalledApps(context)
        if (config.dockPackages.isEmpty() && allApps.isNotEmpty()) {
            val defaultDock = allApps.take(5).map { it.packageName }
            prefs.saveDock(defaultDock)
            config = prefs.load()
        }
    }

    LaunchedEffect(config.showSeconds) {
        val timeFmt = SimpleDateFormat(if (config.showSeconds) "HH:mm:ss" else "HH:mm", Locale("ru"))
        val dateFmt = SimpleDateFormat("EE, d MMMM", Locale("ru"))
        while (true) {
            val now = Date()
            currentTime = timeFmt.format(now)
            currentDate = dateFmt.format(now)
            delay(1000)
        }
    }

    LaunchedEffect(config.showSystemWidget) {
        while (config.showSystemWidget) {
            systemText = getSystemStatsText(context)
            delay(5000)
        }
    }

    LaunchedEffect(config.city, config.showWeather) {
        if (config.showWeather) {
            weatherText = fetchWeather(config.city)
        }
    }

    DisposableEffect(showSettings) {
        var server: WebConfigServer? = null
        if (showSettings) {
            server = WebConfigServer(
                context = context,
                prefs = prefs,
                allAppsProvider = { allApps },
                onConfigUpdated = {
                    mainHandler.post { config = prefs.load() }
                },
                port = 8765
            )
            try {
                server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                serverStatus = "🟢 Открывай с телефона (один Wi-Fi)"
            } catch (e: Exception) {
                serverStatus = "🔴 Ошибка порта: ${e.message}"
            }
        }
        onDispose { server?.stop() }
    }

    BackHandler {
        when {
            dockActionApp != null -> dockActionApp = null
            drawerActionApp != null -> drawerActionApp = null
            grabbedDockPkg != null -> grabbedDockPkg = null
            isDockReorderMode -> isDockReorderMode = false
            grabbedDrawerPkg != null -> grabbedDrawerPkg = null
            isDrawerReorderMode -> isDrawerReorderMode = false
            showSettings -> showSettings = false
            showAllApps -> showAllApps = false
        }
    }

    val wallpaperBitmap = remember(config.wallpaperVersion) {
        val file = prefs.getWallpaperFile()
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }

    // Сортировка всех приложений с учётом пользовательского порядка
    val visibleApps = remember(allApps, config.hiddenPackages, config.allAppsOrder) {
        val filtered = allApps.filter { !config.hiddenPackages.contains(it.packageName) }
        if (config.allAppsOrder.isEmpty()) {
            filtered
        } else {
            val orderMap = config.allAppsOrder.withIndex().associate { it.value to it.index }
            filtered.sortedWith(compareBy({ orderMap[it.packageName] ?: Int.MAX_VALUE }, { it.name.lowercase() }))
        }
    }

    val dockApps = remember(allApps, config.dockPackages, config.maxDockApps) {
        config.dockPackages
            .mapNotNull { pkg -> allApps.find { it.packageName == pkg } }
            .take(config.maxDockApps)
    }

    Box(modifier = Modifier.fillMaxSize()) {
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

        // 2. Верхняя панель
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (config.showWeather) {
                    GlassWidget(alpha = config.dockAlpha) {
                        Text(weatherText, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
                if (config.showClock) {
                    GlassWidget(alpha = config.dockAlpha) {
                        Column {
                            Text(currentTime, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Text(currentDate, color = Color(0xCCFFFFFF), fontSize = 13.sp)
                        }
                    }
                }
                if (config.showSystemWidget && systemText.isNotBlank()) {
                    GlassWidget(alpha = config.dockAlpha) {
                        Text(systemText, color = Color(0xFFE0E0FF), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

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

        // Подсказка в режиме перемещения дока
        if (isDockReorderMode && homeInteractive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 130.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDD0A84FF))
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            ) {
                val hint = if (grabbedDockPkg != null) {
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

                dockApps.forEachIndexed { idx, app ->
                    key(app.packageName) {
                        val isGrabbed = isDockReorderMode && grabbedDockPkg == app.packageName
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
                                        grabbedDockPkg = if (isGrabbed) null else app.packageName
                                    } else {
                                        launchApp(context, app.packageName)
                                    }
                                },
                                onLongClick = if (isDockReorderMode) null else ({ dockActionApp = app }),
                                onMove = if (isGrabbed) { dx, _ ->
                                    if (dx != 0) {
                                        val list = dockApps.map { it.packageName }.toMutableList()
                                        val target = idx + dx
                                        if (target in 0..list.lastIndex) {
                                            Collections.swap(list, idx, target)
                                            // Сохраняем также скрытые за лимитом maxDockApps элементы, если были
                                            val rest = config.dockPackages.filter { !list.contains(it) }
                                            prefs.saveDock(list + rest)
                                            config = prefs.load()
                                        }
                                    }
                                } else null
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Image(
                                        bitmap = app.icon.asImageBitmap(),
                                        contentDescription = app.name,
                                        modifier = Modifier
                                            .size(config.iconSizeDp.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                    )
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
                                    text = app.name,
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

        // 4. Экран "Все приложения"
        if (showAllApps) {
            AllAppsOverlay(
                apps = visibleApps,
                dockPackages = config.dockPackages,
                fastMode = config.fastMode,
                enabled = drawerActionApp == null,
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

        // 5. Единое меню для иконки В ДОКЕ
        dockActionApp?.let { app ->
            ActionMenuDialog(
                title = app.name,
                subtitle = "Управление в доке",
                actions = listOf(
                    "➖ Убрать из дока" to {
                        val list = config.dockPackages.toMutableList()
                        list.remove(app.packageName)
                        prefs.saveDock(list)
                        config = prefs.load()
                        dockActionApp = null
                    },
                    "🔀 Изменить расположение" to {
                        dockActionApp = null
                        isDockReorderMode = true
                        grabbedDockPkg = app.packageName
                    },
                    "ℹ️ О приложении" to {
                        dockActionApp = null
                        openAppInfo(context, app.packageName)
                    },
                    "Отмена" to { dockActionApp = null }
                )
            )
        }

        // 6. Единое меню для иконки во "ВСЕХ ПРИЛОЖЕНИЯХ"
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

        // 7. Настройки
        if (showSettings) {
            SettingsOverlay(
                config = config,
                prefs = prefs,
                serverStatus = serverStatus,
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
fun GlassWidget(alpha: Float, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF161620).copy(alpha = alpha))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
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
        animateFloatAsState(
            targetValue = if (isGrabbed) 1.2f else if (focused && enabled) 1.16f else 1f,
            label = "dockScale"
        ).value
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
                            delay(30)
                            runCatching { grabFocus.requestFocus() }
                        }
                    }

                    val scale = if (fastMode) {
                        if (isGrabbed) 1.08f else 1f
                    } else {
                        animateFloatAsState(
                            targetValue = if (isGrabbed) 1.12f else if (focused && enabled) 1.08f else 1f,
                            label = "appScale"
                        ).value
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
                                modifier = Modifier
                                    .size(62.dp)
                                    .clip(RoundedCornerShape(14.dp))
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
fun ActionMenuDialog(
    title: String,
    subtitle: String,
    actions: List<Pair<String, () -> Unit>>
) {
    val firstBtnFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(80)
        runCatching { firstBtnFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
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
    onConfigChanged: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onClose: () -> Unit
) {
    val url = remember { "http://${getLocalIpAddress()}:8765" }
    val qrBitmap = remember(url) { generateQrBitmap(url).asImageBitmap() }
    val scrollState = rememberScrollState()
    val closeBtnFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(80)
        runCatching { closeBtnFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE60C0C12)),
        contentAlignment = Alignment.Center
    ) {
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
                Text("MacTV v2.2", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Image(
                    bitmap = qrBitmap,
                    contentDescription = "QR",
                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(14.dp))
                )
                Text(url, color = Color(0xFF64B5F6), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(serverStatus, color = Color(0xFFB0B0C0), fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                SettingsButton("⚙️ Настройки Android", fullWidth = true, onClick = onOpenAndroidSettings)
                SettingsButton(
                    text = "Закрыть",
                    fullWidth = true,
                    modifier = Modifier.focusRequester(closeBtnFocus),
                    onClick = onClose
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("🎨 Внешний вид и Док", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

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

                SettingsButton(
                    text = "🌈 Тема фона: ${ThemeNames.getOrElse(config.themeIndex) { ThemeNames[0] }}",
                    fullWidth = true
                ) {
                    prefs.saveThemeIndex((config.themeIndex + 1) % ThemeNames.size)
                    prefs.clearCustomWallpaper()
                    onConfigChanged()
                }

                SettingsButton(
                    text = if (config.showDockLabels) "🏷 Подписи в доке: ВКЛ" else "🏷 Подписи в доке: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveShowDockLabels(!config.showDockLabels); onConfigChanged()
                }

                Spacer(Modifier.height(6.dp))
                Text("🧩 Виджеты на главном экране", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                SettingsButton(
                    text = if (config.showWeather) "🌤 Виджет погоды: ВКЛ" else "🌤 Виджет погоды: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveShowWeather(!config.showWeather); onConfigChanged()
                }

                SettingsButton(
                    text = if (config.showClock) "🕒 Виджет часов: ВКЛ" else "🕒 Виджет часов: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveShowClock(!config.showClock); onConfigChanged()
                }

                SettingsButton(
                    text = if (config.showSeconds) "⏱ Секунды на часах: ВКЛ" else "⏱ Секунды на часах: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveShowSeconds(!config.showSeconds); onConfigChanged()
                }

                SettingsButton(
                    text = if (config.showSystemWidget) "⚡ Виджет ОЗУ и Wi-Fi: ВКЛ" else "⚡ Виджет ОЗУ и Wi-Fi: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveShowSystemWidget(!config.showSystemWidget); onConfigChanged()
                }

                Spacer(Modifier.height(6.dp))
                Text("🚀 Система и скорость", color = Color(0xFF8AB4F8), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                SettingsButton(
                    text = if (config.fastMode) "🚀 Режим «Ракета»: ВКЛ" else "🚀 Режим «Ракета»: ВЫКЛ",
                    fullWidth = true
                ) {
                    prefs.saveFastMode(!config.fastMode); onConfigChanged()
                }

                if (config.hiddenPackages.isNotEmpty()) {
                    SettingsButton(
                        text = "👁 Показать скрытые приложения (${config.hiddenPackages.size})",
                        fullWidth = true
                    ) {
                        prefs.saveHidden(emptyList()); onConfigChanged()
                    }
                }
            }
        }
    }
}

@Composable
fun SettingStepperRow(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = Color.White, fontSize = 16.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(" − ", onClick = onMinus)
            SettingsButton(" + ", onClick = onPlus)
        }
    }
}

@Composable
fun SettingsButton(
    text: String,
    fullWidth: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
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
