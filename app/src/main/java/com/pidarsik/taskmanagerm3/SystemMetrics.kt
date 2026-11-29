package com.pidarsik.taskmanagerm3

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class AppRunState(val label: String, val sortOrder: Int) {
    OPEN("Открыто", 0),
    BACKGROUND("В фоне / Недавние", 1),
    CLOSED("Закрыто", 2)
}

data class SystemSnapshot(
    val cpuPercent: Float?,
    val cpuLabel: String,
    val cpuCores: Int,
    val cpuFreqMhz: Int,
    val gpuPercent: Float?,
    val gpuLabel: String,
    val batteryLevel: Int,
    val batteryCurrentMa: Float,
    val batteryWatts: Float,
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
    val recentHourMinutes: Long,
    val networkMb1h: Float,
    val ramMb: Float?,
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

    companion object {
        private val manuallyClosedAt = ConcurrentHashMap<String, Long>()
    }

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
        manuallyClosedAt[packageName] = System.currentTimeMillis()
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
        if ((snapshot.cpuPercent ?: 0f) >= 60f) {
            heatCauses.add("высокая частота/нагрузка CPU (${snapshot.cpuPercent?.toInt()}%)")
        }
        if (snapshot.batteryWatts >= 5.5f && !snapshot.isCharging) {
            heatCauses.add(String.format(Locale.US, "высокий ток разряда (%.1f Вт)", snapshot.batteryWatts))
        }
        if (activeUserApps.any { it.heavyScore >= 45 }) {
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
        if ((snapshot.cpuPercent ?: 0f) >= 75f) {
            lagCauses.add("загружен CPU (${snapshot.cpuPercent?.toInt()}%)")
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
                    it.heavyScore >= 15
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
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val freqMhz = readCpuFreqMhz()
        val (cpuPct, cpuLbl) = readRealCpuUsage(cores)
        val (gpuPct, gpuLabel) = readGpuUsage()

        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val rawLvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batLvl = if (rawLvl >= 0 && scale > 0) (rawLvl * 100) / scale else -1
        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawCurrent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val currentMa = if (abs(rawCurrent) > 10000) abs(rawCurrent) / 1000f else abs(rawCurrent).toFloat()
        val watts = if (voltageMv > 0) (currentMa * voltageMv) / 1_000_000f else 0f

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isPowerSave = pm?.isPowerSaveMode == true

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalGb = memInfo.totalMem / (1024f * 1024f * 1024f)
        val usedGb = (memInfo.totalMem - memInfo.availMem).coerceAtLeast(0L) / (1024f * 1024f * 1024f)

        return SystemSnapshot(
            cpuPercent = cpuPct,
            cpuLabel = cpuLbl,
            cpuCores = cores,
            cpuFreqMhz = freqMhz,
            gpuPercent = gpuPct,
            gpuLabel = gpuLabel,
            batteryLevel = batLvl,
            batteryCurrentMa = currentMa,
            batteryWatts = watts,
            batteryTempC = tempC,
            isCharging = isCharging,
            isPowerSave = isPowerSave,
            ramUsedGb = usedGb,
            ramTotalGb = totalGb
        )
    }

    private fun readRealCpuUsage(cores: Int): Pair<Float?, String> {
        // 1. Пробуем /proc/stat (работает на части устройств/прошивок)
        try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() }
            if (line != null && line.startsWith("cpu ")) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 5) {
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
                        return 0f to "0% (/proc/stat)"
                    }
                    val dTotal = total - prevTotal
                    val dIdle = idleAll - prevIdle
                    prevIdle = idleAll
                    prevTotal = total
                    val pct = if (dTotal <= 0L) 0f else min(100f, max(0f, ((dTotal - dIdle).toFloat() / dTotal) * 100f))
                    return pct to String.format(Locale.US, "%.0f%%", pct)
                }
            }
        } catch (_: Exception) {}

        // 2. Реальная загрузка по частотам всех ядер (если /proc/stat закрыт SELinux на Android 8+)
        var ratioSum = 0f
        var readableCores = 0
        for (i in 0 until cores) {
            try {
                val cur = File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq")
                    .readText().trim().toFloatOrNull() ?: continue
                val maxF = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                    .readText().trim().toFloatOrNull() ?: continue
                if (maxF > 0f) {
                    ratioSum += (cur / maxF).coerceIn(0f, 1f)
                    readableCores++
                }
            } catch (_: Exception) {}
        }
        if (readableCores > 0) {
            val pct = (ratioSum / readableCores) * 100f
            return pct to String.format(Locale.US, "%.0f%% (по частоте)", pct)
        }

        return null to "Скрыто SELinux"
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

    private fun readNetworkBytesLastHour(): Map<Int, Long> {
        val map = HashMap<Int, Long>()
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
            ?: return map
        val now = System.currentTimeMillis()
        val start = now - 60L * 60L * 1000L

        @Suppress("DEPRECATION")
        val types = intArrayOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)
        for (type in types) {
            try {
                val stats: NetworkStats = nsm.querySummary(type, null, start, now)
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val uid = bucket.uid
                    val bytes = bucket.rxBytes + bucket.txBytes
                    if (bytes > 0L) {
                        map[uid] = (map[uid] ?: 0L) + bytes
                    }
                }
                stats.close()
            } catch (_: Exception) {}
        }
        return map
    }

    private fun readRunningProcessMemoryMb(): Map<String, Float> {
        val ramMap = HashMap<String, Float>()
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ramMap
            val procs = am.runningAppProcesses ?: return ramMap
            if (procs.isEmpty()) return ramMap
            val pids = procs.map { it.pid }.toIntArray()
            val memInfos = am.getProcessMemoryInfo(pids)
            for (i in procs.indices) {
                val pssMb = (memInfos.getOrNull(i)?.totalPss ?: 0) / 1024f
                if (pssMb > 0f) {
                    procs[i].pkgList?.forEach { pkg ->
                        ramMap[pkg] = (ramMap[pkg] ?: 0f) + pssMb
                    }
                }
            }
        } catch (_: Exception) {}
        return ramMap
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
                val eventTs = lastEventTime[pkg] ?: 0L
                val closedTs = manuallyClosedAt[pkg] ?: 0L
                if (closedTs > eventTs) {
                    stateMap[pkg] = AppRunState.CLOSED
                    continue
                }
                val ageMs = now - eventTs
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
        val usage24hMap = mutableMapOf<String, Long>()
        val usage1hMap = mutableMapOf<String, Long>()
        val lastUsedMap = mutableMapOf<String, Long>()
        var totalFg24hMs = 0L
        var totalFg1hMs = 0L
        val hasPerm = hasUsageStatsPermission()
        val now = System.currentTimeMillis()

        if (hasPerm) {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            val stats24h = usm?.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 24L * 60L * 60L * 1000L,
                now
            ).orEmpty()
            for (s in stats24h) {
                val fg = s.totalTimeInForeground
                if (fg > 0L) {
                    usage24hMap[s.packageName] = (usage24hMap[s.packageName] ?: 0L) + fg
                    totalFg24hMs += fg
                }
                if (s.lastTimeUsed > (lastUsedMap[s.packageName] ?: 0L)) {
                    lastUsedMap[s.packageName] = s.lastTimeUsed
                }
            }

            val stats1h = usm?.queryUsageStats(
                UsageStatsManager.INTERVAL_BEST,
                now - 60L * 60L * 1000L,
                now
            ).orEmpty()
            for (s in stats1h) {
                val fg = s.totalTimeInForeground
                if (fg > 0L) {
                    usage1hMap[s.packageName] = (usage1hMap[s.packageName] ?: 0L) + fg
                    totalFg1hMs += fg
                }
            }
        }

        val stateMap = detectRunningStates(hasPerm)
        val netMap = if (hasPerm) readNetworkBytesLastHour() else emptyMap()
        val procRamMap = readRunningProcessMemoryMb()
        val packages = pm.getInstalledPackages(PackageManager.GET_META_DATA)
        val result = mutableListOf<AppTaskInfo>()

        for (pkg in packages) {
            val appInfo = pkg.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val fg24Ms = usage24hMap[pkg.packageName] ?: 0L
            val fg1hMs = usage1hMap[pkg.packageName] ?: 0L
            val lastUsed = lastUsedMap[pkg.packageName] ?: 0L
            val closedTs = manuallyClosedAt[pkg.packageName] ?: 0L

            val detectedState = when {
                closedTs > lastUsed && closedTs > 0L && pkg.packageName != context.packageName ->
                    AppRunState.CLOSED
                stateMap[pkg.packageName] != null -> stateMap[pkg.packageName]!!
                pkg.packageName == context.packageName -> AppRunState.OPEN
                lastUsed > 0L && (now - lastUsed) < 24L * 60L * 60L * 1000L -> AppRunState.BACKGROUND
                else -> AppRunState.CLOSED
            }

            if (isSystem && detectedState == AppRunState.CLOSED && fg24Ms <= 0L) continue

            val name = appInfo.loadLabel(pm).toString()
            val ver = pkg.versionName ?: "1.0"
            val (catName, desc, gpuHint) = describeCategory(appInfo)
            val fgMin = fg24Ms / 60000L
            val recentMin = fg1hMs / 60000L
            val netMb = (netMap[appInfo.uid] ?: 0L) / (1024f * 1024f)
            val ramMb = procRamMap[pkg.packageName]

            val batShare = if (totalFg1hMs > 0L && fg1hMs > 0L) {
                (fg1hMs.toFloat() / totalFg1hMs) * 100f
            } else if (totalFg24hMs > 0L) {
                (fg24Ms.toFloat() / totalFg24hMs) * 100f
            } else {
                0f
            }

            val netLoad = min(35f, netMb * 0.6f)
            val ramLoad = min(25f, (ramMb ?: 0f) / 20f)
            val stateLoad = when (detectedState) {
                AppRunState.OPEN -> 28f
                AppRunState.BACKGROUND -> 10f
                AppRunState.CLOSED -> 0f
            }
            val cpuScore = if (detectedState == AppRunState.CLOSED) {
                0
            } else {
                min(100, (batShare * 0.8f + netLoad + ramLoad + stateLoad * 0.5f).toInt())
            }
            val heavyScore = if (detectedState == AppRunState.CLOSED) {
                0
            } else {
                min(100, (batShare * 0.7f + netLoad + ramLoad + stateLoad).toInt())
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
                    recentHourMinutes = recentMin,
                    networkMb1h = netMb,
                    ramMb = ramMb,
                    isSystem = isSystem,
                    runState = detectedState,
                    heavyScore = heavyScore
                )
            )
        }

        return result.sortedWith(
            compareBy<AppTaskInfo> { it.runState.sortOrder }
                .thenByDescending { it.heavyScore }
                .thenByDescending { it.networkMb1h }
                .thenBy { it.name.lowercase() }
        )
    }

    private data class CatMeta(
        val name: String,
        val description: String,
        val gpuHint: String
    )

    private fun describeCategory(info: ApplicationInfo): CatMeta {
        return when (info.category) {
            ApplicationInfo.CATEGORY_GAME -> CatMeta(
                "Игра",
                "3D-графика, постоянный рендер кадров и высокий расход GPU/CPU.",
                "Высокая (3D/FPS)"
            )
            ApplicationInfo.CATEGORY_VIDEO -> CatMeta(
                "Видео",
                "Декодирование видеопотока, сеть и повышенная нагрузка на видеочип.",
                "Высокая (декодер)"
            )
            ApplicationInfo.CATEGORY_SOCIAL -> CatMeta(
                "Соцсети / Мессенджер",
                "Фоновые уведомления, сокеты, загрузка медиа и лента.",
                "Средняя (анимации)"
            )
            ApplicationInfo.CATEGORY_AUDIO -> CatMeta(
                "Аудио / Музыка",
                "Фовое воспроизведение звука и потоковая передача.",
                "Низкая"
            )
            ApplicationInfo.CATEGORY_MAPS -> CatMeta(
                "Навигация / Карты",
                "GPS-модуль, отрисовка карт и постоянное обновление геолокации.",
                "Средняя (вектор)"
            )
            ApplicationInfo.CATEGORY_IMAGE -> CatMeta(
                "Фото / Графика",
                "Обработка изображений, фильтры и работа с камерой/галереей.",
                "Средняя (рендер)"
            )
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> CatMeta(
                "Утилиты / Работа",
                "Документы, заметки или системные инструменты с низким фоном.",
                "Низкая"
            )
            else -> CatMeta(
                "Приложение",
                "Обычное Android-приложение; расход зависит от активности и сети.",
                "Низкая / Средняя"
            )
        }
    }
}
