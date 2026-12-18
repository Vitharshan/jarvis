package com.vitharshan.jarvis.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Notifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class Reminder(val id: Int, val text: String, val at: Long, val repeat: String = "none")

/** Reminders Jarvis sets for you, stored on the phone and fired with exact alarms. */
class ReminderStore(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("jarvis_reminders", Context.MODE_PRIVATE)
    val items = MutableStateFlow(load())

    private fun load(): List<Reminder> = try {
        val a = JSONArray(sp.getString("list", "[]"))
        List(a.length()) {
            val o = a.getJSONObject(it)
            Reminder(o.getInt("id"), o.getString("text"), o.getLong("at"), o.optString("repeat", "none"))
        }.sortedBy { it.at }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("repeat", it.repeat)) }
        sp.edit().putString("list", a.toString()).apply()
        items.value = list.sortedBy { it.at }
    }

    @Synchronized
    fun add(text: String, at: Long, repeat: String): Reminder {
        val id = sp.getInt("next_id", 1)
        sp.edit().putInt("next_id", id + 1).apply()
        val r = Reminder(id, text, at, repeat)
        save(items.value + r)
        schedule(r)
        return r
    }

    @Synchronized
    fun remove(id: Int): Reminder? {
        val r = items.value.firstOrNull { it.id == id } ?: return null
        save(items.value.filterNot { it.id == id })
        cancelAlarm(id)
        return r
    }

    fun get(id: Int) = items.value.firstOrNull { it.id == id }

    @Synchronized
    fun fired(id: Int) {
        val r = get(id) ?: return
        val next = nextTime(r)
        if (next == null) save(items.value.filterNot { it.id == id })
        else {
            val updated = r.copy(at = next)
            save(items.value.map { if (it.id == id) updated else it })
            schedule(updated)
        }
    }

    fun rescheduleAll() {
        val now = System.currentTimeMillis()
        items.value.forEach { r ->
            if (r.at > now) schedule(r)
            else {
                val next = nextTime(r)
                if (next == null && now - r.at < 6 * 3600_000L) schedule(r.copy(at = now + 5_000)) // missed while off
                else if (next != null) fired(r.id)
                else remove(r.id)
            }
        }
    }

    private fun nextTime(r: Reminder): Long? {
        val step = when (r.repeat) {
            "daily" -> Calendar.DAY_OF_YEAR
            "weekly" -> Calendar.WEEK_OF_YEAR
            else -> return null
        }
        val c = Calendar.getInstance().apply { timeInMillis = r.at }
        val now = System.currentTimeMillis()
        while (c.timeInMillis <= now) c.add(step, 1)
        return c.timeInMillis
    }

    private fun pending(id: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, id, Intent(ctx, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedule(r: Reminder) = scheduleExact(ctx, r.at, pending(r.id))

    private fun cancelAlarm(id: Int) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(id))
    }

    companion object {
        fun scheduleExact(ctx: Context, at: Long, pi: PendingIntent) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } catch (e: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        val core = JarvisCore.get(context)
        val r = core.reminders.get(id) ?: return
        Notifier.alert(context, "Reminder", r.text, Notifier.CH_REMINDERS)
        core.reminders.fired(id)
        // The always-on service keeps the app alive long enough to speak.
        core.scope.launch {
            core.announce("${core.hon()}, a reminder: ${r.text}", important = true, notify = false)
        }
    }
}
