package com.pidarsik.taskmanagerm3

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                    TaskManagerScreen(engine)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskManagerScreen(engine: SystemMonitorEngine) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(engine.collectSystemSnapshot()) }
    var apps by remember { mutableStateOf<List<AppTaskInfo>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { engine.collectAppsInfo() }
        apps = loaded
        isLoadingApps = false
    }
    var hasUsagePerm by remember { mutableStateOf(engine.hasUsageStatsPermission()) }
    var autoRefresh by remember { mutableStateOf(true) }
    var showClosedApps by remember { mutableStateOf(false) }
    var showSystemApps by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(autoRefresh) {
        while (autoRefresh) {
            snapshot = engine.collectSystemSnapshot()
            hasUsagePerm = engine.hasUsageStatsPermission()
            delay(1000L)
        }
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
                            Text("Показывать закрытые приложения", fontWeight = FontWeight.Medium)
                            Text(
                                "Если выключено — видны только открытые и работающие в фоне",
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
                            Text("Показывать системные", fontWeight = FontWeight.Medium)
                            Text(
                                "Системные пакеты Android",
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
                            Text("Автообновление (1с)", fontWeight = FontWeight.Medium)
                            Text(
                                "Обновлять CPU, GPU и батарею каждую секунду",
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
                Button(onClick = { showSettingsDialog = false }) {
                    Text("Готово")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Диспетчер задач", fontWeight = FontWeight.Bold)
                        Text(
                            "Активных: $activeCount • @pidar_sik × gemini🍄",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Настройки")
                    }
                    IconButton(onClick = {
                        snapshot = engine.collectSystemSnapshot()
                        hasUsagePerm = engine.hasUsageStatsPermission()
                        scope.launch {
                            isLoadingApps = true
                            apps = withContext(Dispatchers.IO) { engine.collectAppsInfo() }
                            isLoadingApps = false
                        }
                    }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (!hasUsagePerm) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        ),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "Нужен доступ к статистике использования",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Без него Android скрывает, какие программы сейчас открыты или работают в фоне.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = {
                                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                            }) {
                                Text("Выдать доступ")
                            }
                        }
                    }
                }
            }

            item {
                SystemMetricsGrid(snapshot)
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Поиск приложения...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (showClosedApps) "Все приложения (${filteredApps.size})"
                        else "Открытые и в фоне (${filteredApps.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = showClosedApps,
                        onClick = { showClosedApps = !showClosedApps },
                        label = { Text(if (showClosedApps) "Скрыть закрытые" else "Показать закрытые") }
                    )
                }
            }

            if (isLoadingApps && apps.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }

            items(filteredApps, key = { it.packageName }) { app ->
                AppTaskCard(app = app, onOpenSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", app.packageName, null)
                    }
                    context.startActivity(intent)
                })
            }
        }
    }
}

@Composable
fun SystemMetricsGrid(s: SystemSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MetricCard(
            title = "1. Процессор (CPU)",
            badge = String.format("%.1f%%", s.cpuPercent),
            progress = (s.cpuPercent / 100f).coerceIn(0f, 1f),
            subtitle = "Ядер: ${s.cpuCores}" + if (s.cpuFreqMhz > 0) " • Частота: ${s.cpuFreqMhz} МГц" else ""
        )
        MetricCard(
            title = "2. Видеочип (GPU)",
            badge = s.gpuLabel,
            progress = ((s.gpuPercent ?: 0f) / 100f).coerceIn(0f, 1f),
            subtitle = if (s.gpuPercent != null) "Активная загрузка видеоядра" else "На этом Android доступ к sysfs GPU ограничен системой"
        )
        MetricCard(
            title = "3. Батарея и память (RAM)",
            badge = if (s.batteryLevel >= 0) "${s.batteryLevel}%" else "—",
            progress = if (s.batteryLevel >= 0) (s.batteryLevel / 100f).coerceIn(0f, 1f) else 0f,
            subtitle = String.format(
                "Ток: %.0f мА • %.1f°C • %s\nRAM: %.1f / %.1f ГБ",
                s.batteryCurrentMa,
                s.batteryTempC,
                if (s.isCharging) "Зарядка" else if (s.isPowerSave) "Эконом" else "От батареи",
                s.ramUsedGb,
                s.ramTotalGb
            )
        )
    }
}

@Composable
fun MetricCard(title: String, badge: String, progress: Float, subtitle: String) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                AssistChip(
                    onClick = {},
                    label = { Text(badge, fontWeight = FontWeight.Bold) }
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun AppTaskCard(app: AppTaskInfo, onOpenSettings: () -> Unit) {
    val badgeColor = when (app.runState) {
        AppRunState.OPEN -> MaterialTheme.colorScheme.primaryContainer
        AppRunState.BACKGROUND -> MaterialTheme.colorScheme.tertiaryContainer
        AppRunState.CLOSED -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeText = when (app.runState) {
        AppRunState.OPEN -> MaterialTheme.colorScheme.onPrimaryContainer
        AppRunState.BACKGROUND -> MaterialTheme.colorScheme.onTertiaryContainer
        AppRunState.CLOSED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${app.name} (${app.version})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${app.categoryName} • ${app.packageName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = badgeColor,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        app.runState.label,
                        color = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                TextButton(onClick = onOpenSettings) {
                    Text("Инфо")
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                app.description,
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Text(
                String.format(
                    "1. Батарея: %.1f%% (%d мин)  •  2. CPU: %d%%  •  3. GPU: %s",
                    app.batteryPercentShare,
                    app.foregroundMinutes,
                    app.cpuLoadScore,
                    app.gpuLoadLabel
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
