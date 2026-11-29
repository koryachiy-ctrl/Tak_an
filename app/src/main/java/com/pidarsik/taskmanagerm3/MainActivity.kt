package com.pidarsik.taskmanagerm3

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = SystemMonitorEngine(this)
        setContent {
            val dark = isSystemInDarkTheme()
            val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else {
                if (dark) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = colorScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    TaskManagerScreen(engine = engine, lifecycleOwner = this@MainActivity)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskManagerScreen(engine: SystemMonitorEngine, lifecycleOwner: LifecycleOwner) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(engine.collectSystemSnapshot()) }
    var apps by remember { mutableStateOf<List<AppTaskInfo>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    var hasUsagePerm by remember { mutableStateOf(engine.hasUsageStatsPermission()) }
    var floatingRunning by remember { mutableStateOf(FloatingMonitorService.isRunning) }

    var autoRefresh by remember { mutableStateOf(true) }
    var showClosedApps by remember { mutableStateOf(false) }
    var showSystemApps by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        startFloatingMonitor(context)
        floatingRunning = true
    }

    fun refreshApps() {
        scope.launch {
            val reloaded = withContext(Dispatchers.IO) { engine.collectAppsInfo() }
            apps = reloaded
            isLoadingApps = false
        }
    }

    fun openAppInfo(packageName: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        context.startActivity(intent)
    }

    fun closeApp(app: AppTaskInfo) {
        engine.closeAppBackground(app.packageName)
        apps = apps.map { item ->
            if (item.packageName == app.packageName) {
                item.copy(
                    runState = AppRunState.CLOSED,
                    cpuLoadScore = 0,
                    heavyScore = 0
                )
            } else {
                item
            }
        }
        if (app.runState == AppRunState.OPEN) {
            Toast.makeText(
                context,
                "Для полного закрытия активного ${app.name} нажмите «Закрыть/Остановить»",
                Toast.LENGTH_LONG
            ).show()
            openAppInfo(app.packageName)
        } else {
            Toast.makeText(
                context,
                "${app.name} остановлено",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasUsagePerm = engine.hasUsageStatsPermission()
                floatingRunning = FloatingMonitorService.isRunning
                refreshApps()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        refreshApps()
    }

    LaunchedEffect(autoRefresh) {
        while (autoRefresh) {
            snapshot = engine.collectSystemSnapshot()
            hasUsagePerm = engine.hasUsageStatsPermission()
            floatingRunning = FloatingMonitorService.isRunning
            delay(1000L)
        }
    }

    val diagnostics = remember(snapshot, apps) {
        engine.buildDiagnostics(snapshot, apps)
    }

    val recommendedApps = remember(apps) {
        engine.getRecommendedToClose(apps, limit = 4)
    }

    val filteredApps = remember(apps, searchQuery, showClosedApps, showSystemApps) {
        val q = searchQuery.trim().lowercase()
        apps.filter { app ->
            val stateOk = showClosedApps || app.runState != AppRunState.CLOSED
            val sysOk = showSystemApps || !app.isSystem
            val queryOk = q.isEmpty() ||
                app.name.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            stateOk && sysOk && queryOk
        }
    }

    val activeCount = remember(apps, showSystemApps) {
        apps.count { (showSystemApps || !it.isSystem) && it.runState != AppRunState.CLOSED }
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки диспетчера", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Плавающий диспетчер (Топ-3)", fontWeight = FontWeight.Medium)
                            Text(
                                "Показывает 3 самые жрущие задачи поверх всех окон",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = floatingRunning,
                            onCheckedChange = { enable ->
                                if (!enable) {
                                    stopFloatingMonitor(context)
                                    floatingRunning = false
                                } else if (!Settings.canDrawOverlays(context)) {
                                    Toast.makeText(
                                        context,
                                        "Выдайте разрешение «Поверх других окон»",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } else if (
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    startFloatingMonitor(context)
                                    floatingRunning = true
                                }
                            }
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Показывать закрытые приложения", fontWeight = FontWeight.Medium)
                            Text(
                                "Если выключено — видны только открытые и фоновые",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = showClosedApps,
                            onCheckedChange = { showClosedApps = it }
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Показывать системные пакеты", fontWeight = FontWeight.Medium)
                            Text(
                                "Системные службы Android и HyperOS",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = showSystemApps,
                            onCheckedChange = { showSystemApps = it }
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Автообновление (1 сек)", fontWeight = FontWeight.Medium)
                            Text(
                                "Живые показатели CPU, ОЗУ и температуры",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoRefresh,
                            onCheckedChange = { autoRefresh = it }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) {
                    Text("Готово")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                navigationIcon = {
                    IconButton(onClick = { refreshApps() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                    }
                },
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Диспетчер MT3",
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "@pidar_sik × gemini🍄 • $activeCount актив.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Настройки")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                DiagnosticsBannerCard(diagnostics = diagnostics)
            }

            if (!hasUsagePerm) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Нет доступа к статистике использования",
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Выдайте разрешение, чтобы видеть точный расход батареи, время работы и недавние приложения.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Button(
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                }
                            ) {
                                Text("Выдать доступ")
                            }
                        }
                    }
                }
            }

            item {
                SystemMetricsCard(snapshot = snapshot)
            }

            if (recommendedApps.isNotEmpty()) {
                item {
                    RecommendationsCard(
                        recommendedApps = recommendedApps,
                        onCloseApp = { closeApp(it) },
                        onOpenInfo = { openAppInfo(it.packageName) }
                    )
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text("Поиск среди приложений...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Очистить")
                            }
                        }
                    }
                )
            }

            if (isLoadingApps) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
            } else {
                items(filteredApps, key = { it.packageName }) { app ->
                    AppTaskCard(
                        app = app,
                        onClose = { closeApp(app) },
                        onInfo = { openAppInfo(app.packageName) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsBannerCard(diagnostics: SystemDiagnostics) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (diagnostics.isBatteryHot) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Rounded.Thermostat,
                    contentDescription = null,
                    tint = if (diagnostics.isBatteryHot) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = diagnostics.batteryHeatTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = diagnostics.batteryHeatReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (diagnostics.isLagRisk) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = if (diagnostics.isLagRisk) Icons.Rounded.Warning else Icons.Rounded.Speed,
                    contentDescription = null,
                    tint = if (diagnostics.isLagRisk) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = diagnostics.lagTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = diagnostics.lagReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemMetricsCard(snapshot: SystemSnapshot) {
    val ramProgress = if (snapshot.ramTotalGb > 0f) {
        (snapshot.ramUsedGb / snapshot.ramTotalGb).coerceIn(0f, 1f)
    } else {
        0f
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = "CPU: ${snapshot.cpuLabel} (${snapshot.cpuCores} яд. • ${snapshot.cpuFreqMhz} МГц)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (snapshot.cpuPercent != null) {
                LinearProgressIndicator(
                    progress = { (snapshot.cpuPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "ОЗУ: %.2f / %.2f ГБ",
                        snapshot.ramUsedGb,
                        snapshot.ramTotalGb
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "GPU: ${snapshot.gpuLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            LinearProgressIndicator(
                progress = { ramProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Rounded.BatteryChargingFull,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Батарея: %d%% • %.0f мА (%.1f Вт) • %.1f°C%s",
                        snapshot.batteryLevel,
                        snapshot.batteryCurrentMa,
                        snapshot.batteryWatts,
                        snapshot.batteryTempC,
                        if (snapshot.isCharging) " • Зарядка" else ""
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RecommendationsCard(
    recommendedApps: List<AppTaskInfo>,
    onCloseApp: (AppTaskInfo) -> Unit,
    onOpenInfo: (AppTaskInfo) -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = "Рекомендации: что закрыть",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }

            recommendedApps.forEach { app ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val netStr = if (app.networkMb1h >= 0.1f) {
                            String.format(Locale.US, " • Сеть %.1f МБ", app.networkMb1h)
                        } else {
                            ""
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "%s • Нагрузка %d/100 • Батарея %.1f%%%s",
                                app.runState.label,
                                app.heavyScore,
                                app.batteryPercentShare,
                                netStr
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    FilledTonalButton(
                        onClick = { onCloseApp(app) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Закрыть", style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick = { onOpenInfo(app) }) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "О приложении"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppTaskCard(
    app: AppTaskInfo,
    onClose: () -> Unit,
    onInfo: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${app.runState.label} • ${app.categoryName} • v${app.version}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (app.runState != AppRunState.CLOSED) {
                    OutlinedButton(
                        onClick = onClose,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Закрыть", style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }

                IconButton(onClick = onInfo, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = "Инфо и остановка",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = app.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val ramPart = app.ramMb?.let { String.format(Locale.US, " • ОЗУ: %.0f МБ", it) } ?: ""
            val netPart = if (app.networkMb1h >= 0.1f) {
                String.format(Locale.US, " • Сеть(1ч): %.1f МБ", app.networkMb1h)
            } else {
                ""
            }
            Text(
                text = String.format(
                    Locale.US,
                    "Доля: %.1f%% • Нагрузка: %d/100%s%s • Экран: %dм (1ч: %dм)",
                    app.batteryPercentShare,
                    app.heavyScore,
                    ramPart,
                    netPart,
                    app.foregroundMinutes,
                    app.recentHourMinutes
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun startFloatingMonitor(context: Context) {
    val intent = Intent(context, FloatingMonitorService::class.java).apply {
        action = FloatingMonitorService.ACTION_START
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
    } else {
        context.startService(intent)
    }
}

private fun stopFloatingMonitor(context: Context) {
    val intent = Intent(context, FloatingMonitorService::class.java).apply {
        action = FloatingMonitorService.ACTION_STOP
    }
    context.startService(intent)
}
