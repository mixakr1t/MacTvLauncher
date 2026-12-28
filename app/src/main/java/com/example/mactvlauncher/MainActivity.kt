package com.example.mactvlauncher

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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

@Composable
fun MacTvLauncherApp() {
    val context = LocalContext.current
    val prefs = remember { LauncherPrefs(context) }

    var config by remember { mutableStateOf(prefs.load()) }
    var allApps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var weatherText by remember { mutableStateOf("Загрузка...") }
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }

    var showAllApps by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDockEditor by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        allApps = loadInstalledApps(context)
        if (config.dockPackages.isEmpty() && allApps.isNotEmpty()) {
            val defaultDock = allApps.take(config.maxDockApps).map { it.packageName }
            prefs.saveDock(defaultDock)
            config = prefs.load()
        }
    }

    LaunchedEffect(Unit) {
        val timeFmt = SimpleDateFormat("HH:mm", Locale("ru"))
        val dateFmt = SimpleDateFormat("EE, d MMMM", Locale("ru"))
        while (true) {
            val now = Date()
            currentTime = timeFmt.format(now)
            currentDate = dateFmt.format(now)
            delay(1000)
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
            showDockEditor -> showDockEditor = false
            showSettings -> showSettings = false
            showAllApps -> showAllApps = false
        }
    }

    val wallpaperBitmap = remember(config.wallpaperVersion) {
        val file = prefs.getWallpaperFile()
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }

    val dockApps = remember(allApps, config.dockPackages, config.maxDockApps) {
        config.dockPackages
            .mapNotNull { pkg -> allApps.find { it.packageName == pkg } }
            .take(config.maxDockApps)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (wallpaperBitmap != null) {
            Image(
                bitmap = wallpaperBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF1A1C2E),
                                Color(0xFF3B2854),
                                Color(0xFF6B3E5E),
                                Color(0xFF1B2338)
                            )
                        )
                    )
            )
        }

        // Верхняя панель
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (config.showWeather) {
                    GlassWidget {
                        Text(weatherText, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                    }
                }
                GlassWidget {
                    Column {
                        Text(currentTime, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(currentDate, color = Color(0xCCFFFFFF), fontSize = 14.sp)
                    }
                }
            }

            DockIconButton(
                boxSizeDp = 56,
                fastMode = config.fastMode,
                onClick = { showSettings = true }
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Настройки",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        // Нижний macOS Док с настраиваемым размером и количеством иконок
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 28.dp)
        ) {
            val boxSize = config.iconSizeDp + 10
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0x80181822))
                    .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(28.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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

                dockApps.forEach { app ->
                    DockIconButton(
                        boxSizeDp = boxSize,
                        fastMode = config.fastMode,
                        onClick = { launchApp(context, app.packageName) }
                    ) {
                        Image(
                            bitmap = app.icon.asImageBitmap(),
                            contentDescription = app.name,
                            modifier = Modifier
                                .size(config.iconSizeDp.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                    }
                }
            }
        }

        if (showAllApps) {
            AllAppsOverlay(
                apps = allApps,
                fastMode = config.fastMode,
                onAppClick = {
                    showAllApps = false
                    launchApp(context, it.packageName)
                }
            )
        }

        if (showSettings && !showDockEditor) {
            SettingsOverlay(
                config = config,
                onToggleFastMode = {
                    prefs.saveFastMode(!config.fastMode)
                    config = prefs.load()
                },
                onChangeIconSize = { delta ->
                    prefs.saveIconSize(config.iconSizeDp + delta)
                    config = prefs.load()
                },
                onChangeMaxDock = { delta ->
                    prefs.saveMaxDockApps(config.maxDockApps + delta)
                    config = prefs.load()
                },
                onOpenDockEditor = { showDockEditor = true },
                onClose = { showSettings = false }
            )
        }

        if (showDockEditor) {
            DockEditorOverlay(
                dockPackages = config.dockPackages,
                allApps = allApps,
                onUpdateDock = { newList ->
                    prefs.saveDock(newList)
                    config = prefs.load()
                },
                onClose = { showDockEditor = false }
            )
        }
    }
}

@Composable
fun GlassWidget(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x701A1A24))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun DockIconButton(
    boxSizeDp: Int,
    fastMode: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale = if (fastMode) {
        if (focused) 1.12f else 1f
    } else {
        animateFloatAsState(if (focused) 1.18f else 1f, label = "dockScale").value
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
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun AllAppsOverlay(apps: List<AppItem>, fastMode: Boolean, onAppClick: (AppItem) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE6101016))
            .padding(40.dp)
    ) {
        Column {
            Text(
                text = "Все приложения",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 20.dp)
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                items(apps, key = { it.packageName }) { app ->
                    var focused by remember { mutableStateOf(false) }
                    val scale = if (fastMode) 1f else animateFloatAsState(if (focused) 1.1f else 1f, label = "appScale").value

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
                            .clickable { onAppClick(app) }
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = app.icon.asImageBitmap(),
                            contentDescription = app.name,
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = app.name,
                            color = Color.White,
                            fontSize = 14.sp,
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
fun SettingsOverlay(
    config: LauncherConfig,
    onToggleFastMode: () -> Unit,
    onChangeIconSize: (Int) -> Unit,
    onChangeMaxDock: (Int) -> Unit,
    onOpenDockEditor: () -> Unit,
    onClose: () -> Unit
) {
    val url = remember { "http://${getLocalIpAddress()}:8080" }
    val qrBitmap = remember(url) { generateQrBitmap(url).asImageBitmap() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xDD0E0E14)),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF1E1E28))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp))
                .padding(32.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    bitmap = qrBitmap,
                    contentDescription = "QR",
                    modifier = Modifier
                        .size(200.dp)
                        .clip(RoundedCornerShape(16.dp))
                )
                Spacer(Modifier.height(12.dp))
                Text(url, color = Color(0xFF64B5F6), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("Сканируй с телефона (один Wi-Fi)", color = Color.Gray, fontSize = 13.sp)
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Настройки лаунчера", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)

                // Размер иконок
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Размер иконок: ${config.iconSizeDp}", color = Color.White, fontSize = 16.sp, modifier = Modifier.width(170.dp))
                    SettingsButton(" − ") { onChangeIconSize(-4) }
                    SettingsButton(" + ") { onChangeIconSize(4) }
                }

                // Количество иконок в доке
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Иконок в доке: ${config.maxDockApps}", color = Color.White, fontSize = 16.sp, modifier = Modifier.width(170.dp))
                    SettingsButton(" − ") { onChangeMaxDock(-1) }
                    SettingsButton(" + ") { onChangeMaxDock(1) }
                }

                SettingsButton("✏️ Порядок иконок в доке", onOpenDockEditor)

                SettingsButton(
                    text = if (config.fastMode) "🚀 Режим «Ракета»: ВКЛ" else "🚀 Режим «Ракета»: ВЫКЛ",
                    onClick = onToggleFastMode
                )

                SettingsButton("Закрыть", onClose)
            }
        }
    }
}

@Composable
fun DockEditorOverlay(
    dockPackages: List<String>,
    allApps: List<AppItem>,
    onUpdateDock: (List<String>) -> Unit,
    onClose: () -> Unit
) {
    val dockItems = dockPackages.mapNotNull { pkg -> allApps.find { it.packageName == pkg } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEB101016))
            .padding(40.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Порядок иконок в доке", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                SettingsButton("Готово", onClose)
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(dockItems) { index, app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1E1E28))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Image(
                                bitmap = app.icon.asImageBitmap(),
                                contentDescription = app.name,
                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                            )
                            Text(app.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (index > 0) {
                                SettingsButton("⬅️") {
                                    val mutable = dockPackages.toMutableList()
                                    Collections.swap(mutable, index, index - 1)
                                    onUpdateDock(mutable)
                                }
                            }
                            if (index < dockItems.lastIndex) {
                                SettingsButton("➡️") {
                                    val mutable = dockPackages.toMutableList()
                                    Collections.swap(mutable, index, index + 1)
                                    onUpdateDock(mutable)
                                }
                            }
                            SettingsButton("✕") {
                                val mutable = dockPackages.toMutableList()
                                mutable.removeAt(index)
                                onUpdateDock(mutable)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsButton(text: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color(0xFF0A84FF) else Color(0xFF2C2C3A))
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}
