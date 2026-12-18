package com.vitharshan.jarvis.service

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vitharshan.jarvis.R
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Notifier
import com.vitharshan.jarvis.proactive.BriefingScheduler
import com.vitharshan.jarvis.proactive.ProactiveMonitor
import com.vitharshan.jarvis.voice.WakeWordEngine
import kotlinx.coroutines.launch

/**
 * Keeps Jarvis running in the background: listens for "Hey Jarvis", watches the weather and
 * battery, and keeps the app alive so reminders can be spoken.
 */
class JarvisService : Service() {

    private lateinit var core: JarvisCore
    private lateinit var wake: WakeWordEngine
    private lateinit var monitor: ProactiveMonitor
    private var lastBatteryWarn = 101
    private var fullAnnounced = false
    private var firstBatteryEvent = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        core = JarvisCore.get(this)
        goForeground()
        wake = WakeWordEngine(this) { core.onWakeWord() }
        core.wakeStopHook = {
            wake.stop()
        }
        core.wakeStartHook = { startWake() }
        startWake()
        monitor = ProactiveMonitor(core)
        monitor.start(core.scope)
        BriefingScheduler.scheduleAll(this)
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        running = true
    }

    private fun micGranted() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startWake() {
        when {
            !core.prefs.wakeEnabled -> { wake.stop(); core.wakeStatus.value = "off" }
            !micGranted() -> core.wakeStatus.value = "no-mic"
            !wake.modelsPresent() -> core.wakeStatus.value = "missing"
            else -> {
                wake.threshold = WakeWordEngine.thresholdFor(core.prefs.wakeSensitivity)
                core.wakeStatus.value = if (wake.start()) "listening" else "missing"
            }
        }
    }

    private fun goForeground() {
        val talk = PendingIntent.getService(
            this, 1, Intent(this, JarvisService::class.java).setAction(ACTION_TALK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, Notifier.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis is standing by")
            .setContentText("Say \"Hey Jarvis\", or tap Talk")
            .setOngoing(true)
            .setLocalOnly(true)
            .setColor(0xFF2FE6FF.toInt())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(Notifier.openAppIntent(this))
            .addAction(0, "Talk", talk)
            .build()
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && micGranted()) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        try {
            ServiceCompat.startForeground(this, Notifier.SERVICE_ID, n, types)
        } catch (e: Exception) {
            // Some Android versions refuse a type when started from the background; fall back to no type.
            try { ServiceCompat.startForeground(this, Notifier.SERVICE_ID, n, 0) } catch (_: Exception) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TALK -> core.talk()
            ACTION_REFRESH -> {
                startWake()
                BriefingScheduler.scheduleAll(this)
            }
        }
        return START_STICKY
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            core.battery.value = pct to charging
            if (firstBatteryEvent) {
                firstBatteryEvent = false
                lastBatteryWarn = when { pct <= 10 -> 10; pct <= 20 -> 20; else -> 101 }
                fullAnnounced = charging && pct >= 100
                return
            }
            if (!core.prefs.batteryAlerts) return
            if (charging) {
                lastBatteryWarn = 101
                if (pct >= 100 && !fullAnnounced) {
                    fullAnnounced = true
                    core.scope.launch { core.announce("${core.hon()}, your phone is fully charged. You may unplug it.", title = "Battery") }
                }
            } else {
                fullAnnounced = false
                val threshold = when { pct <= 10 -> 10; pct <= 20 -> 20; else -> 101 }
                if (threshold < lastBatteryWarn) {
                    lastBatteryWarn = threshold
                    val line = if (threshold == 10) "${core.hon()}, battery is critically low at $pct percent. I'd plug in soon."
                    else "${core.hon()}, battery is at $pct percent. You may want to charge soon."
                    core.scope.launch { core.announce(line, title = "Battery") }
                }
            }
        }
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        monitor.stop()
        core.wakeStopHook = {}
        core.wakeStartHook = {}
        wake.stop()
        core.wakeStatus.value = "off"
        super.onDestroy()
    }

    companion object {
        const val ACTION_TALK = "com.vitharshan.jarvis.TALK"
        const val ACTION_REFRESH = "com.vitharshan.jarvis.REFRESH"
        @Volatile var running = false

        fun start(ctx: Context, action: String? = null) {
            val i = Intent(ctx, JarvisService::class.java)
            if (action != null) i.action = action
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (_: Exception) {}
        }
    }
}
