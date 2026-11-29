package com.pidarsik.taskmanagerm3

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class FloatingMonitorService : Service() {

    companion object {
        const val ACTION_START = "com.pidarsik.taskmanagerm3.FLOATING_START"
        const val ACTION_STOP = "com.pidarsik.taskmanagerm3.FLOATING_STOP"
        private const val CHANNEL_ID = "tm3_floating_monitor"
        private const val NOTIFICATION_ID = 5201

        @Volatile
        var isRunning: Boolean = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var engine: SystemMonitorEngine
    private var overlayView: View? = null
    private lateinit var overlayParams: WindowManager.LayoutParams
    private var statsTextView: TextView? = null
    private var topListContainer: LinearLayout? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scheduler: ScheduledExecutorService? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        engine = SystemMonitorEngine(this)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        showOverlay()
        startMonitoringLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        scheduler?.shutdownNow()
        scheduler = null
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Плавающий диспетчер MT3",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Показывает 3 самые ресурсоёмкие задачи поверх окон"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, FloatingMonitorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Плавающий диспетчер MT3")
            .setContentText("Отображает Топ-3 нагрузки поверх экрана")
            .setContentIntent(openPending)
            .addAction(0, "Закрыть", stopPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun showOverlay() {
        val dm = resources.displayMetrics
        val widthPx = (dm.widthPixels * 0.70f).toInt().coerceIn(dp(230), dp(310))

        overlayParams = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(90)
        }

        val cardBg = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.parseColor("#EC181A20"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(8).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "Диспетчер MT3 • Топ-3"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor("#B8C0D0"))
            setPadding(dp(8), dp(2), dp(2), dp(2))
            setOnClickListener { stopSelf() }
        }

        header.addView(titleView)
        header.addView(closeBtn)
        root.addView(header)

        val stats = TextView(this).apply {
            text = "Загрузка метрик..."
            textSize = 11f
            setTextColor(Color.parseColor("#93C5FD"))
            setPadding(0, dp(4), 0, dp(6))
        }
        statsTextView = stats
        root.addView(stats)

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        topListContainer = listBox
        root.addView(listBox)

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = overlayParams.x
                    startY = overlayParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    overlayParams.x = (startX + (event.rawX - touchX).toInt())
                        .coerceIn(0, dm.widthPixels - dp(80))
                    overlayParams.y = (startY + (event.rawY - touchY).toInt())
                        .coerceIn(dp(20), dm.heightPixels - dp(80))
                    runCatching { windowManager.updateViewLayout(root, overlayParams) }
                    true
                }
                else -> false
            }
        }

        overlayView = root
        runCatching { windowManager.addView(root, overlayParams) }
    }

    private fun startMonitoringLoop() {
        scheduler = Executors.newSingleThreadScheduledExecutor().also { exec ->
            exec.scheduleWithFixedDelay(
                {
                    if (!isRunning) return@scheduleWithFixedDelay
                    val snap = engine.collectSystemSnapshot()
                    val apps = engine.collectAppsInfo()
                    val top3 = engine.getTop3HungryApps(apps)
                    mainHandler.post {
                        if (isRunning) updateOverlayUi(snap, top3)
                    }
                },
                0L,
                3L,
                TimeUnit.SECONDS
            )
        }
    }

    private fun updateOverlayUi(snap: SystemSnapshot, top3: List<AppTaskInfo>) {
        statsTextView?.text = String.format(
            Locale.US,
            "CPU %s • ОЗУ %.1f/%.1f ГБ • %.1f°C",
            snap.cpuLabel,
            snap.ramUsedGb,
            snap.ramTotalGb,
            snap.batteryTempC
        )

        val container = topListContainer ?: return
        container.removeAllViews()

        if (top3.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Нет активных тяжёлых задач"
                textSize = 11f
                setTextColor(Color.parseColor("#A0A6B4"))
            }
            container.addView(emptyTv)
            return
        }

        top3.forEachIndexed { idx, app ->
            val rowBg = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#14FFFFFF"))
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rowBg
                setPadding(dp(8), dp(5), dp(8), dp(5))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                if (idx < top3.lastIndex) lp.bottomMargin = dp(5)
                layoutParams = lp
            }

            val nameTv = TextView(this).apply {
                text = "${idx + 1}. ${app.name}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            val netText = if (app.networkMb1h >= 0.1f) {
                String.format(Locale.US, " • Сеть %.1f МБ", app.networkMb1h)
            } else {
                ""
            }
            val detailTv = TextView(this).apply {
                text = String.format(
                    Locale.US,
                    "%s • Доля %.1f%%%s",
                    app.runState.label,
                    app.batteryPercentShare,
                    netText
                )
                textSize = 10.5f
                setTextColor(Color.parseColor("#CBD5E1"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            row.addView(nameTv)
            row.addView(detailTv)
            container.addView(row)
        }
    }
}
