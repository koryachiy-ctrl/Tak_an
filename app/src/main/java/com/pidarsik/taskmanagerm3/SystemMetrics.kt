package com.pidarsik.taskmanagerm3

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class AppRunState(val label: String, val sortOrder: Int) {
    OPEN("Открыто", 0),
    BACKGROUND("В фоне / Недавние", 1),
    CLOSED("Закрыто", 2)
}

data class SystemSnapshot(
    val cpuPercent: Float,
    val cpuCores: Int,
    val cpuFreqMhz: Int,
    val gpuPercent: Float?,
    val gpuLabel: String,
    val batteryLevel: Int,
    val batteryCurrentMa: Float,
    val batteryTempC: Float,
    val isCharging: Boolean,
    val isPowerSave: Boolean,
    val ramUsedGb: Float,
    val ramTotalGb: Float
)

data class AppTaskInfo(
    val packageName: String,
    val name: String,
    val version: String,
    val categoryName: String,
    val description: String,
    val batteryPercentShare: Float,
    val cpuLoadScore: Int,
    val gpuLoadLabel: String,
    val foregroundMinutes: Long,
    val isSystem: Boolean,
    val runState: AppRunState,
    val heavyScore: Int
)

data class SystemDiagnostics(
    val isBatteryHot: Boolean,
    val batteryHeatTitle: String,
    val batteryHeatReason: String,
    val isLagRisk: Boolean,
    val lagTitle: String,
    val lagReason: String
)

class SystemMonitorEngine(private val context: Context) {

    private var prevIdle: Long = -1L
    private var prevTotal: Long = -1L

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun closeAppBackground(packageName: String): Boolean {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            am.killBackgroundProcesses(packageName)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun buildDiagnostics(snapshot: SystemSnapshot, apps: List<AppTaskInfo>): SystemDiagnostics {
        val activeUserApps = apps.filter {
            !it.isSystem && it.packageName != context.packageName && it.runState != AppRunState.CLOSED
        }
        val topActiveNames = activeUserApps.take(2).joinToString(", ") { it.name }

        val tempText = String.format(Locale.US, "%.1f°C", snapshot.batteryTempC)
        val heatCauses = mutableListOf<String>()
        if (snapshot.isCharging) heatCauses.add("идёт зарядка")
        if (snapshot.cpuPercent >= 55f) {
            heatCauses.add("высокая нагрузка CPU (${snapshot.cpuPercent.toInt()}%)")
        }
        if (activeUserApps.any { it.categoryName == "Игра" || it.categoryName == "Видео" || it.categoryName == "Навигация / Карты" }) {
            heatCauses.add("тяжёлые активные задачи")
        }
        if (topActiveNames.isNotEmpty() && snapshot.batteryTempC >= 36f) {
            heatCauses.add("активны: $topActiveNames")
        }

        val isHot = snapshot.batteryTempC >= 37.5f
        val heatTitle = when {
            snapshot.batteryTempC >= 41f -> "Сильный нагрев батареи ($tempText)"
            snapshot.batteryTempC >= 37.5f -> "Батарея нагревается ($tempText)"
            else -> "Температура батареи в норме ($tempText)"
        }
        val heatReason = when {
            isHot && heatCauses.isNotEmpty() ->
                "Причина: ${heatCauses.joinToString("; ")}. Закройте тяжёлые приложения или снимите с зарядки."
            isHot ->
                "Повышенная температура корпуса или экрана. Дайте устройству остыть и уменьшите яркость."
            snapshot.isCharging ->
                "Идёт зарядка без перегрева. Тяжёлые игры во время зарядки ускорят нагрев."
            else ->
                "Перегрева нет; текущие фоновые задачи не перегружают аккумулятор."
        }

        val ramPercent = if (snapshot.ramTotalGb > 0f) {
            ((snapshot.ramUsedGb / snapshot.ramTotalGb) * 100f).toInt()
        } else {
            0
        }
        val lagCauses = mutableListOf<String>()
        if (ramPercent >= 82) {
            lagCauses.add("занято $ramPercent% ОЗУ (мало свободной памяти)")
        }
        if (snapshot.batteryTempC >= 40f) {
            lagCauses.add("термо-троттлинг процессора при $tempText")
        }
        if (snapshot.cpuPercent >= 70f) {
            lagCauses.add("загружен CPU (${snapshot.cpuPercent.toInt()}%)")
        }
        if (activeUserApps.size >= 8) {
            lagCauses.add("${activeUserApps.size} активных приложений в фоне")
        }
        if (snapshot.isPowerSave) {
            lagCauses.add("включено энергосбережение (частота CPU урезана)")
        }

        val isLag = lagCauses.isNotEmpty()
        val lagTitle = if (isLag) {
            "Возможны подлагивания системы"
        } else {
            "Система работает плавно"
        }
        val lagReason = if (isLag) {
            "Почему тормозит: ${lagCauses.joinToString("; ")}."
        } else {
            "ОЗУ занята на $ramPercent%, процессор свободен — критических факторов лагов нет."
        }

        return SystemDiagnostics(
            isBatteryHot = isHot,
            batteryHeatTitle = heatTitle,
            batteryHeatReason = heatReason,
            isLagRisk = isLag,
            lagTitle = lagTitle,
            lagReason = lagReason
        )
    }

    fun getRecommendedToClose(apps: List<AppTaskInfo>, limit: Int = 4): List<AppTaskInfo> {
        return apps
            .filter {
                !it.isSystem &&
                    it.packageName != context.packageName &&
                    it.runState != AppRunState.CLOSED &&
                    it.heavyScore >= 18
            }
            .sortedByDescending { it.heavyScore }
            .take(limit)
    }

    fun getTop3HungryApps(apps: List<AppTaskInfo>): List<AppTaskInfo> {
        return apps
            .filter {
                it.packageName != context.packageName &&
                    it.runState != AppRunState.CLOSED
            }
            .sortedByDescending { it.heavyScore }
            .take(3)
    }

    fun collectSystemSnapshot(): SystemSnapshot {
        val cpuPct = readCpuUsagePercent()
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val freqMhz = readCpuFreqMhz()
        val (gpuPct, gpuLabel) = readGpuUsage()

        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val rawLvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batLvl = if (rawLvl >= 0 && scale > 0) (rawLvl * 100) / scale else -1
        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawCurrent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val currentMa = if (abs(rawCurrent) > 10000) abs(rawCurrent) / 1000f else abs(rawCurrent).toFloat()

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isPowerSave = pm?.isPowerSaveMode == true

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalGb = memInfo.totalMem / (1024f * 1024f * 1024f)
        val usedGb = (memInfo.totalMem - memInfo.availMem).coerceAtLeast(0L) / (1024f * 1024f * 1024f)

        return SystemSnapshot(
            cpuPercent = cpuPct,
            cpuCores = cores,
            cpuFreqMhz = freqMhz,
            gpuPercent = gpuPct,
            gpuLabel = gpuLabel,
            batteryLevel = batLvl,
            batteryCurrentMa = currentMa,
            batteryTempC = tempC,
            isCharging = isCharging,
            isPowerSave = isPowerSave,
            ramUsedGb = usedGb,
            ramTotalGb = totalGb
        )
    }

    private fun readCpuUsagePercent(): Float {
        return try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() } ?: return 0f
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 5) return 0f
            val user = parts[1].toLong()
            val nice = parts[2].toLong()
            val sys = parts[3].toLong()
            val idle = parts[4].toLong()
            val iowait = parts.getOrNull(5)?.toLongOrNull() ?: 0L
            val irq = parts.getOrNull(6)?.toLongOrNull() ?: 0L
            val softirq = parts.getOrNull(7)?.toLongOrNull() ?: 0L

            val idleAll = idle + iowait
            val total = user + nice + sys + idleAll + irq + softirq
            if (prevTotal < 0L) {
                prevIdle = idleAll
                prevTotal = total
                return 0f
            }
            val dTotal = total - prevTotal
            val dIdle = idleAll - prevIdle
            prevIdle = idleAll
            prevTotal = total
            if (dTotal <= 0L) 0f else min(100f, max(0f, ((dTotal - dIdle).toFloat() / dTotal) * 100f))
        } catch (_: Exception) {
            0f
        }
    }

    private fun readCpuFreqMhz(): Int {
        return try {
            val khz = File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
                .readText().trim().toIntOrNull() ?: 0
            khz / 1000
        } catch (_: Exception) {
            0
        }
    }

    private fun readGpuUsage(): Pair<Float?, String> {
        try {
            val adreno = File("/sys/class/kgsl/kgsl-3d0/gpubusy")
            if (adreno.canRead()) {
                val parts = adreno.readText().trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val busy = parts[0].toFloatOrNull() ?: 0f
                    val total = parts[1].toFloatOrNull() ?: 0f
                    if (total > 0f) {
                        val pct = min(100f, (busy / total) * 100f)
                        return pct to String.format(Locale.US, "%.1f%% (Adreno)", pct)
                    }
                }
            }
        } catch (_: Exception) {}

        val maliPaths = listOf(
            "/sys/class/misc/mali0/device/utilization",
            "/sys/kernel/gpu/gpu_busy"
        )
        for (p in maliPaths) {
            try {
                val f = File(p)
                if (f.canRead()) {
                    val v = f.readText().trim().replace("%", "").toFloatOrNull()
                    if (v != null) {
                        val pct = min(100f, max(0f, v))
                        return pct to String.format(Locale.US, "%.1f%%", pct)
                    }
                }
            } catch (_: Exception) {}
        }

        return null to "Закрыто SELinux"
    }

    private fun detectRunningStates(hasUsagePerm: Boolean): Map<String, AppRunState> {
        val stateMap = mutableMapOf<String, AppRunState>()
        val now = System.currentTimeMillis()

        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.runningAppProcesses?.forEach { proc ->
                val isFg = proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                val st = if (proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                    AppRunState.OPEN
                } else {
                    AppRunState.BACKGROUND
                }
                proc.pkgList?.forEach { pkg ->
                    val cur = stateMap[pkg]
                    if (cur == null || st.sortOrder < cur.sortOrder) {
                        stateMap[pkg] = if (isFg) st else AppRunState.BACKGROUND
                    }
                }
            }
        } catch (_: Exception) {}

        if (!hasUsagePerm) return stateMap

        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return stateMap
            val events = usm.queryEvents(now - 30L * 60L * 1000L, now)
            val ev = UsageEvents.Event()
            val lastEventType = mutableMapOf<String, Int>()
            val lastEventTime = mutableMapOf<String, Long>()

            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val pkg = ev.packageName ?: continue
                val t = ev.eventType
                if (t == UsageEvents.Event.ACTIVITY_RESUMED ||
                    t == UsageEvents.Event.ACTIVITY_PAUSED ||
                    t == UsageEvents.Event.ACTIVITY_STOPPED ||
                    t == UsageEvents.Event.FOREGROUND_SERVICE_START ||
                    t == UsageEvents.Event.FOREGROUND_SERVICE_STOP
                ) {
                    lastEventType[pkg] = t
                    lastEventTime[pkg] = ev.timeStamp
                }
            }

            for ((pkg, t) in lastEventType) {
                val ageMs = now - (lastEventTime[pkg] ?: 0L)
                val detected = when {
                    t == UsageEvents.Event.ACTIVITY_RESUMED && ageMs < 15L * 60L * 1000L -> AppRunState.OPEN
                    t == UsageEvents.Event.FOREGROUND_SERVICE_START -> AppRunState.BACKGROUND
                    ageMs < 20L * 60L * 1000L -> AppRunState.BACKGROUND
                    else -> AppRunState.CLOSED
                }
                val cur = stateMap[pkg]
                if (cur == null || detected.sortOrder < cur.sortOrder) {
                    stateMap[pkg] = detected
                }
            }
        } catch (_: Exception) {}

        return stateMap
    }

    fun collectAppsInfo(): List<AppTaskInfo> {
        val pm = context.packageManager
        val usageMap = mutableMapOf<String, Long>()
        val lastUsedMap = mutableMapOf<String, Long>()
        var totalFgMs = 0L
        val hasPerm = hasUsageStatsPermission()
        val now = System.currentTimeMillis()

        if (hasPerm) {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            val stats = usm?.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 24L * 60L * 60L * 1000L,
                now
            ).orEmpty()
            for (s in stats) {
                val fg = s.totalTimeInForeground
                if (fg > 0L) {
                    usageMap[s.packageName] = (usageMap[s.packageName] ?: 0L) + fg
                    totalFgMs += fg
                }
                if (s.lastTimeUsed > (lastUsedMap[s.packageName] ?: 0L)) {
                    lastUsedMap[s.packageName] = s.lastTimeUsed
                }
            }
        }

        val stateMap = detectRunningStates(hasPerm)
        val packages = pm.getInstalledPackages(PackageManager.GET_META_DATA)
        val result = mutableListOf<AppTaskInfo>()

        for (pkg in packages) {
            val appInfo = pkg.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val fgMs = usageMap[pkg.packageName] ?: 0L
            val lastUsed = lastUsedMap[pkg.packageName] ?: 0L

            val detectedState = stateMap[pkg.packageName] ?: when {
                pkg.packageName == context.packageName -> AppRunState.OPEN
                lastUsed > 0L && (now - lastUsed) < 24L * 60L * 60L * 1000L -> AppRunState.BACKGROUND
                else -> AppRunState.CLOSED
            }

            if (isSystem && detectedState == AppRunState.CLOSED && fgMs <= 0L) continue

            val name = appInfo.loadLabel(pm).toString()
            val ver = pkg.versionName ?: "1.0"
            val (catName, desc, gpuHint, baseCpu) = describeCategory(appInfo)
            val fgMin = fgMs / 60000L
            val batShare = if (totalFgMs > 0L) (fgMs.toFloat() / totalFgMs) * 100f else 0f
            val cpuScore = if (detectedState == AppRunState.CLOSED) {
                0
            } else {
                min(100, baseCpu + (batShare * 1.4f).toInt())
            }
            val stateBonus = when (detectedState) {
                AppRunState.OPEN -> 30
                AppRunState.BACKGROUND -> 12
                AppRunState.CLOSED -> 0
            }
            val heavyScore = if (detectedState == AppRunState.CLOSED) {
                0
            } else {
                min(100, (cpuScore * 0.6f + batShare * 0.8f + stateBonus).toInt())
            }

            result.add(
                AppTaskInfo(
                    packageName = pkg.packageName,
                    name = name,
                    version = ver,
                    categoryName = catName,
                    description = desc,
                    batteryPercentShare = batShare,
                    cpuLoadScore = cpuScore,
                    gpuLoadLabel = if (detectedState == AppRunState.CLOSED) "0% (спит)" else gpuHint,
                    foregroundMinutes = fgMin,
                    isSystem = isSystem,
                    runState = detectedState,
                    heavyScore = heavyScore
                )
            )
        }

        return result.sortedWith(
            compareBy<AppTaskInfo> { it.runState.sortOrder }
                .thenByDescending { it.heavyScore }
                .thenByDescending { it.batteryPercentShare }
                .thenBy { it.name.lowercase() }
        )
    }

    private data class CatMeta(
        val name: String,
        val description: String,
        val gpuHint: String,
        val baseCpu: Int
    )

    private fun describeCategory(info: ApplicationInfo): CatMeta {
        return when (info.category) {
            ApplicationInfo.CATEGORY_GAME -> CatMeta(
                "Игра",
                "3D-графика, постоянный рендер кадров и высокий расход GPU/CPU.",
                "Высокая (3D/FPS)",
                55
            )
            ApplicationInfo.CATEGORY_VIDEO -> CatMeta(
                "Видео",
                "Декодирование видеопотока, сеть и повышенная нагрузка на видеочип.",
                "Высокая (декодер)",
                40
            )
            ApplicationInfo.CATEGORY_SOCIAL -> CatMeta(
                "Соцсети / Мессенджер",
                "Фоновые уведомления, сокеты, загрузка медиа и лента.",
                "Средняя (анимации)",
                32
            )
            ApplicationInfo.CATEGORY_AUDIO -> CatMeta(
                "Аудио / Музыка",
                "Фоновое воспроизведение звука и потоковая передача.",
                "Низкая",
                22
            )
            ApplicationInfo.CATEGORY_MAPS -> CatMeta(
                "Навигация / Карты",
                "GPS-модуль, отрисовка карт и постоянное обновление геолокации.",
                "Средняя (вектор)",
                38
            )
            ApplicationInfo.CATEGORY_IMAGE -> CatMeta(
                "Фото / Графика",
                "Обработка изображений, фильтры и работа с камерой/галереей.",
                "Средняя (рендер)",
                28
            )
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> CatMeta(
                "Утилиты / Работа",
                "Документы, заметки или системные инструменты с низким фоном.",
                "Низкая",
                14
            )
            else -> CatMeta(
                "Приложение",
                "Обычное Android-приложение; расход зависит от времени на экране.",
                "Низкая / Средняя",
                16
            )
        }
    }
}
