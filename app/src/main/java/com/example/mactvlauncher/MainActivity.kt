package com.example.mactvlauncher

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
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

@Composable
fun MacTvLauncherApp() {
    val context = LocalContext.current
    val prefs = remember { LauncherPrefs(context) }

    var config by remember { mutableStateOf(prefs.load()) }
    var allApps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var weatherText by remember { mutableStateOf("Загрузка...") }
    var systemText by remember { mutableStateOf("") }
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }

    var showAllApps by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var dockActionApp by remember { mutableStateOf<AppItem?>(null) }
    var drawerActionApp by remember { mutableStateOf<AppItem?>(null) }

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
                onConfigUpdated = { config = prefs.load() }
            )
            try { server.start() } catch (_: Exception) {}
        }
        onDispose { server?.stop() }
    }

    BackHandler {
        when {
            dockActionApp != null -> dockActionApp = null
            drawerActionApp != null -> drawerActionApp = null
            showSettings -> showSettings = false
            showAllApps -> showAllApps = false
        }
    }

    val wallpaperBitmap = remember(config.wallpaperVersion) {
        val file = prefs.getWallpaperFile()
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }

    val visibleApps = remember(allApps, config.hiddenPackages) {
        allApps.filter { !config.hiddenPackages.contains(it.packageName) }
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

        // 2. Верхняя панель с виджетами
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

        // 3. Нижний macOS Док (долгое нажатие OK на иконке -> переместить / убрать)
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
                    .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(28.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    DockIconButton(
                        boxSizeDp = boxSize,
                        fastMode = config.fastMode,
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

                dockApps.forEach { app ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DockIconButton(
                            boxSizeDp = boxSize,
                            fastMode = config.fastMode,
                            onClick = { launchApp(context, app.packageName) },
                            onLongClick = { dockActionApp = app }
                        ) {
                            Image(
                                bitmap = app.icon.asImageBitmap(),
                                contentDescription = app.name,
                                modifier = Modifier
                                    .size(config.iconSizeDp.dp)
                                    .clip(RoundedCornerShape(14.dp))
                            )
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

        // 4. Экран "Все приложения" (долгое нажатие OK -> добавить в док / скрыть)
        if (showAllApps) {
            AllAppsOverlay(
                apps = visibleApps,
                dockPackages = config.dockPackages,
                fastMode = config.fastMode,
                onAppClick = {
                    showAllApps = false
                    launchApp(context, it.packageName)
                },
                onAppLongClick = { drawerActionApp = it }
            )
        }

        // 5. Контекстное меню для иконки В ДОКЕ (перемещение влево/вправо, удаление)
        dockActionApp?.let { app ->
            val currentIdx = config.dockPackages.indexOf(app.packageName)
            ActionMenuDialog(
                title = app.name,
                subtitle = "Управление в доке",
                actions = buildList {
                    if (currentIdx > 0) {
                        add("⬅️ Сдвинуть влево" to {
                            val list = config.dockPackages.toMutableList()
                            Collections.swap(list, currentIdx, currentIdx - 1)
                            prefs.saveDock(list)
                            config = prefs.load()
                            dockActionApp = null
                        })
                    }
                    if (currentIdx in 0 until config.dockPackages.lastIndex) {
                        add("➡️ Сдвинуть вправо" to {
                            val list = config.dockPackages.toMutableList()
                            Collections.swap(list, currentIdx, currentIdx + 1)
                            prefs.saveDock(list)
                            config = prefs.load()
                            dockActionApp = null
                        })
                    }
                    add("🗑 Убрать из дока" to {
                        val list = config.dockPackages.toMutableList()
                        list.remove(app.packageName)
                        prefs.saveDock(list)
                        config = prefs.load()
                        dockActionApp = null
                    })
                    add("ℹ️ О приложении" to {
                        dockActionApp = null
                        openAppInfo(context, app.packageName)
                    })
                    add("Отмена" to { dockActionApp = null })
                }
            )
        }

        // 6. Контекстное меню для иконки во "ВСЕХ ПРИЛОЖЕНИЯХ" (добавить в док / скрыть)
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
                    "🙈 Скрыть из списка" to {
                        val hidden = config.hiddenPackages.toMutableList()
                        hidden.add(app.packageName)
                        prefs.saveHidden(hidden)
                        config = prefs.load()
                        drawerActionApp = null
                    },
                    "ℹ️ О приложении" to {
                        drawerActionApp = null
                        openAppInfo(context, app.packageName)
                    },
                    "Отмена" to { drawerActionApp = null }
                )
            )
        }

        // 7. Расширенные настройки
        if (showSettings) {
            SettingsOverlay(
                config = config,
                prefs = prefs,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DockIconButton(
    boxSizeDp: Int,
    fastMode: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale = if (fastMode) {
        if (focused) 1.1f else 1f
    } else {
        animateFloatAsState(if (focused) 1.16f else 1f, label = "dockScale").value
    }

    Box(
        modifier = Modifier
            .scale(scale)
            .size(boxSizeDp.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (focused) Color(0x55FFFFFF) else Color(0x22FFFFFF))
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) Color.White else Color.Transparent,
                shape = RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AllAppsOverlay(
    apps: List<AppItem>,
    dockPackages: List<String>,
    fastMode: Boolean,
    onAppClick: (AppItem) -> Unit,
    onAppLongClick: (AppItem) -> Unit
) {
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
                Text("Все приложения", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Зажми OK на иконке → добавить в док", color = Color(0xFF8AB4F8), fontSize = 15.sp)
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                items(apps, key = { it.packageName }) { app ->
                    var focused by remember { mutableStateOf(false) }
                    val inDock = dockPackages.contains(app.packageName)
                    val scale = if (fastMode) 1f else animateFloatAsState(if (focused) 1.08f else 1f, label = "appScale").value

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .scale(scale)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (focused) Color(0x33FFFFFF) else Color.Transparent)
                            .border(
                                if (focused) 2.dp else 0.dp,
                                if (focused) Color.White else Color.Transparent,
                                RoundedCornerShape(16.dp)
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .combinedClickable(
                                onClick = { onAppClick(app) },
                                onLongClick = { onAppLongClick(app) }
                            )
                            .padding(10.dp)
                    ) {
                        Image(
                            bitmap = app.icon.asImageBitmap(),
                            contentDescription = app.name,
                            modifier = Modifier
                                .size(62.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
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
            actions.forEach { (label, onClick) ->
                SettingsButton(text = label, fullWidth = true, onClick = onClick)
            }
        }
    }
}

@Composable
fun SettingsOverlay(
    config: LauncherConfig,
    prefs: LauncherPrefs,
    onConfigChanged: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onClose: () -> Unit
) {
    val url = remember { "http://${getLocalIpAddress()}:8080" }
    val qrBitmap = remember(url) { generateQrBitmap(url).asImageBitmap() }
    val scrollState = rememberScrollState()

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
            // Левая колонка: QR-код и быстрые кнопки
            Column(
                modifier = Modifier.width(240.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("MacTV v2.0", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Image(
                    bitmap = qrBitmap,
                    contentDescription = "QR",
                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(14.dp))
                )
                Text(url, color = Color(0xFF64B5F6), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("Настройка обоев и города с телефона", color = Color.Gray, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                SettingsButton("⚙️ Настройки Android", fullWidth = true, onClick = onOpenAndroidSettings)
                SettingsButton("Закрыть", fullWidth = true, onClick = onClose)
            }

            // Правая колонка: все настройки со скроллом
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
fun SettingsButton(text: String, fullWidth: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color(0xFF0A84FF) else Color(0xFF2A2A38))
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
