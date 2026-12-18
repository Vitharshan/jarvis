package com.vitharshan.jarvis.core

import android.content.Context
import com.vitharshan.jarvis.ai.ToolHost
import com.vitharshan.jarvis.ai.ToolSpec
import com.vitharshan.jarvis.phone.PhoneActions
import com.vitharshan.jarvis.proactive.WeatherService
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.Date
import java.util.Locale

/** The tools Jarvis's brain can call to actually do things. */
class JarvisTools(private val ctx: Context, private val core: JarvisCore) : ToolHost {

    val phone = PhoneActions(ctx)

    private fun s(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun i(d: String) = JSONObject().put("type", "integer").put("description", d)
    private fun b(d: String) = JSONObject().put("type", "boolean").put("description", d)
    private fun e(d: String, vararg values: String) =
        JSONObject().put("type", "string").put("description", d).put("enum", JSONArray(values.toList()))

    private fun obj(props: Map<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
        val p = JSONObject()
        props.forEach { (k, v) -> p.put(k, v) }
        val o = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }

    override fun specs(): List<ToolSpec> {
        val list = mutableListOf(
            ToolSpec("set_reminder",
                "Set a reminder that Jarvis will speak aloud and show as a notification at the given time. " +
                    "Give either 'when' (local date-time) or 'in_minutes'.",
                obj(mapOf(
                    "text" to s("What to remind the user about, phrased naturally, e.g. 'call Amma'"),
                    "when" to s("Local date and time in ISO format, e.g. 2026-12-18T17:30, or just HH:mm for the next occurrence"),
                    "in_minutes" to i("Minutes from now, as an alternative to 'when'"),
                    "repeat" to e("Repeat schedule", "none", "daily", "weekly")
                ), listOf("text"))),
            ToolSpec("list_reminders", "List the user's upcoming reminders with their ids.", obj(emptyMap())),
            ToolSpec("cancel_reminder", "Cancel a reminder by id (get ids from list_reminders).",
                obj(mapOf("id" to i("Reminder id")), listOf("id"))),
            ToolSpec("set_alarm", "Set an alarm in the phone's Clock app.",
                obj(mapOf(
                    "hour" to i("Hour, 0-23"), "minute" to i("Minute, 0-59"),
                    "label" to s("Optional label"),
                    "repeat" to e("Repeat days", "none", "daily", "weekdays", "weekends")
                ), listOf("hour", "minute"))),
            ToolSpec("set_timer", "Start a countdown timer in the Clock app.",
                obj(mapOf("seconds" to i("Duration in seconds"), "label" to s("Optional label")), listOf("seconds"))),
            ToolSpec("get_weather",
                "Get current weather, the next 12 hours (rain chance per hour) and 3-day forecast. " +
                    "Leave 'place' empty for the user's current location.",
                obj(mapOf("place" to s("Optional city or place name")))),
            ToolSpec("open_app", "Open an installed app by name, e.g. 'Spotify', 'Camera', 'Samsung Health'.",
                obj(mapOf("name" to s("App name")), listOf("name"))),
            ToolSpec("call_contact", "Phone call a contact by name or a phone number.",
                obj(mapOf("who" to s("Contact name or phone number")), listOf("who"))),
            ToolSpec("send_message",
                "Prepare a text message (SMS) or WhatsApp message to a contact; the user taps send.",
                obj(mapOf(
                    "who" to s("Contact name or phone number"), "text" to s("Message text"),
                    "app" to e("Which app", "sms", "whatsapp")
                ), listOf("who", "text"))),
            ToolSpec("flashlight", "Turn the phone's flashlight on or off.",
                obj(mapOf("on" to b("true for on, false for off")), listOf("on"))),
            ToolSpec("play_youtube", "Search and play something on YouTube.",
                obj(mapOf("query" to s("What to search for")), listOf("query"))),
            ToolSpec("navigate", "Start Google Maps navigation to a destination.",
                obj(mapOf("destination" to s("Place or address")), listOf("destination"))),
            ToolSpec("get_calendar", "Read the user's calendar events for the next few days.",
                obj(mapOf("days" to i("How many days ahead, 1-14")))),
            ToolSpec("remember", "Save a short fact about the user to long-term memory (preferences, people, routines).",
                obj(mapOf("fact" to s("The fact, e.g. 'Prefers tea over coffee'")), listOf("fact"))),
            ToolSpec("forget", "Remove a fact from long-term memory.",
                obj(mapOf("fact" to s("Words from the fact to forget")), listOf("fact"))),
            ToolSpec("device_status", "Get the phone's battery level and charging state.", obj(emptyMap())),
        )
        if (core.prefs.brain == "gemini" && core.prefs.webSearch) {
            list += ToolSpec("web_search",
                "Search the web for current information (news, sports scores, prices, facts after your training).",
                obj(mapOf("query" to s("Search query")), listOf("query")))
        }
        return list
    }

    override suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
        "set_reminder" -> setReminder(args)
        "list_reminders" -> listReminders()
        "cancel_reminder" -> {
            val r = core.reminders.remove(args.optInt("id", -1))
            if (r != null) JSONObject().put("ok", true).put("cancelled", r.text)
            else JSONObject().put("ok", false).put("error", "No reminder with that id")
        }
        "set_alarm" -> phone.setAlarm(args.optInt("hour"), args.optInt("minute"), args.optString("label"), args.optString("repeat", "none"))
        "set_timer" -> phone.setTimer(args.optInt("seconds", 60), args.optString("label"))
        "get_weather" -> {
            val place = args.optString("place").trim()
            val w = if (place.isEmpty()) core.weather.current(10) else core.weather.forPlace(place)
            if (w == null) JSONObject().put("ok", false).put("error", "Weather unavailable")
            else WeatherService.toJson(w)
        }
        "open_app" -> phone.openApp(args.optString("name"))
        "call_contact" -> phone.call(args.optString("who"))
        "send_message" -> phone.message(args.optString("who"), args.optString("text"), args.optString("app", "sms"))
        "flashlight" -> phone.flashlight(args.optBoolean("on", true))
        "play_youtube" -> phone.youtube(args.optString("query"))
        "navigate" -> phone.navigate(args.optString("destination"))
        "get_calendar" -> phone.calendar(args.optInt("days", 1))
        "remember" -> {
            val fact = args.optString("fact").trim()
            if (fact.isNotEmpty()) core.prefs.memories = core.prefs.memories.filterNot { it.equals(fact, true) } + fact
            JSONObject().put("ok", true)
        }
        "forget" -> {
            val q = args.optString("fact").trim().lowercase()
            val before = core.prefs.memories
            val after = before.filterNot { q.isNotEmpty() && it.lowercase().contains(q) }
            core.prefs.memories = after
            JSONObject().put("ok", true).put("removed", before.size - after.size)
        }
        "device_status" -> {
            val (pct, charging) = phone.battery()
            JSONObject().put("battery_percent", pct).put("charging", charging)
        }
        "web_search" -> try {
            JSONObject().put("ok", true).put("answer", core.gemini.searchWeb(args.optString("query")))
        } catch (ex: Exception) {
            JSONObject().put("ok", false).put("error",
                "Web search isn't available on this Google key (it needs billing enabled in Google AI Studio).")
        }
        else -> JSONObject().put("ok", false).put("error", "Unknown tool $name")
    }

    private fun setReminder(a: JSONObject): JSONObject {
        val text = a.optString("text").trim()
        if (text.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing reminder text")
        val now = System.currentTimeMillis()
        val at: Long = when {
            a.has("in_minutes") && a.optInt("in_minutes", -1) >= 0 -> now + a.optInt("in_minutes") * 60_000L
            a.optString("when").isNotBlank() -> parseWhen(a.optString("when"))
                ?: return JSONObject().put("ok", false).put("error", "Could not understand the time '${a.optString("when")}'")
            else -> return JSONObject().put("ok", false).put("error", "Need 'when' or 'in_minutes'")
        }
        if (at < now - 60_000) return JSONObject().put("ok", false).put("error", "That time is in the past")
        val repeat = a.optString("repeat", "none").ifBlank { "none" }
        val r = core.reminders.add(text, maxOf(at, now + 5_000), repeat)
        return JSONObject().put("ok", true).put("id", r.id).put("time", fmt(r.at)).put("repeat", repeat)
    }

    private fun parseWhen(s: String): Long? {
        val zone = ZoneId.systemDefault()
        val t = s.trim().replace(" ", "T")
        return try {
            LocalDateTime.parse(t.take(19).let { if (it.length == 16) "$it:00" else it })
                .atZone(zone).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            try {
                val lt = LocalTime.parse(s.trim().let { if (it.length == 4) "0$it" else it })
                var dt = LocalDateTime.of(LocalDate.now(zone), lt)
                if (dt.atZone(zone).toInstant().toEpochMilli() < System.currentTimeMillis()) dt = dt.plusDays(1)
                dt.atZone(zone).toInstant().toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun listReminders(): JSONObject {
        val arr = JSONArray()
        core.reminders.items.value.forEach {
            arr.put(JSONObject().put("id", it.id).put("text", it.text).put("time", fmt(it.at)).put("repeat", it.repeat))
        }
        return JSONObject().put("reminders", arr)
    }

    private fun fmt(t: Long) = SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH).format(Date(t))
}
