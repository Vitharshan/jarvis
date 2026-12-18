package com.vitharshan.jarvis.proactive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Prefs
import com.vitharshan.jarvis.reminders.ReminderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar

/** Things Jarvis tells you without being asked: rain on the way, drink some water, etc. */
class ProactiveMonitor(private val core: JarvisCore) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            delay(5_000)
            core.warmUp()
            while (isActive) {
                try {
                    checkRain()
                    checkHydration()
                } catch (_: Exception) {}
                delay(15 * 60_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun checkRain() {
        val p = core.prefs
        val w = core.weather.current(10) ?: return
        if (!p.rainAlerts) return
        val minutes = WeatherService.minutesUntilRain(w) ?: return
        if (minutes > 120) return
        val now = System.currentTimeMillis()
        if (now - p.lastRainAlert < 3 * 3600_000L) return
        p.lastRainAlert = now
        core.announce(rainLine(minutes), title = "Rain alert")
    }

    private fun rainLine(m: Int): String {
        val p = core.prefs
        val whenText = when {
            m < 10 -> "any minute now"
            m < 45 -> "in about ${((m + 2) / 5) * 5} minutes"
            m < 75 -> "in about an hour"
            m < 105 -> "in about an hour and a half"
            else -> "in about two hours"
        }
        val tip = listOf(
            "An umbrella would be wise.",
            "If you're heading out, take an umbrella.",
            "You may want to bring the laundry in.",
            "Best keep an umbrella handy."
        ).random()
        return if (Math.random() < 0.5) "Rain is likely to start $whenText, ${p.userName}. $tip"
        else "${core.hon()}, rain is likely to start $whenText. $tip"
    }

    private suspend fun checkHydration() {
        val p = core.prefs
        if (!p.hydration) return
        val c = Calendar.getInstance()
        val hour = c.get(Calendar.HOUR_OF_DAY)
        if (hour < 9 || hour >= 21) return
        val now = System.currentTimeMillis()
        if (now - p.lastHydration < 2 * 3600_000L) return
        p.lastHydration = now
        val line = listOf(
            "A gentle reminder, ${p.honorific}: a glass of water wouldn't go amiss.",
            "Time for some water, ${p.honorific}. Hydration is cheaper than coffee.",
            "${core.hon()}, you've been at it a while. Water, and perhaps a quick stretch?",
            "Hydration check, ${p.honorific}. A few sips now will help you focus."
        ).random()
        core.announce(line, title = "Wellbeing")
    }
}

/** Schedules the daily morning and evening briefings. */
object BriefingScheduler {
    private const val MORNING = 501
    private const val EVENING = 502

    fun scheduleAll(ctx: Context) {
        val p = JarvisCore.get(ctx).prefs
        schedule(ctx, MORNING, p.morningBriefing, p.morningTime)
        schedule(ctx, EVENING, p.eveningBriefing, p.eveningTime)
    }

    private fun schedule(ctx: Context, code: Int, enabled: Boolean, time: String) {
        val pi = PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, BriefingReceiver::class.java).putExtra("morning", code == MORNING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi)
        if (!enabled) return
        val mins = Prefs.parseTime(time) ?: return
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, mins / 60); set(Calendar.MINUTE, mins % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 30_000) add(Calendar.DAY_OF_YEAR, 1)
        }
        ReminderStore.scheduleExact(ctx, c.timeInMillis, pi)
    }
}

class BriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val morning = intent.getBooleanExtra("morning", true)
        val core = JarvisCore.get(context)
        BriefingScheduler.scheduleAll(context)   // queue tomorrow's
        core.scope.launch { core.briefing(morning) }
    }
}
