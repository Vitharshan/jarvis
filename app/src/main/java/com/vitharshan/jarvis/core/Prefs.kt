package com.vitharshan.jarvis.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** All of Jarvis's settings, stored privately on the phone. */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.getSharedPreferences("jarvis_settings", Context.MODE_PRIVATE)

    // Brain
    var brain by str("brain", "gemini")                       // "gemini" or "claude"
    var geminiKey by str("gemini_key", "")
    var geminiModel by str("gemini_model", "gemini-3.8-flash")
    var anthropicKey by str("anthropic_key", "")
    var claudeModel by str("claude_model", "claude-haiku-5-5")
    var webSearch by bool("web_search", false)

    // Voice
    var voiceEngine by str("voice_engine", "gemini")          // "gemini" or "phone"
    var geminiTtsModel by str("gemini_tts_model", "gemini-3.8-flash-tts")
    var geminiVoice by str("gemini_voice", "Charon")
    var voiceStyle by str(
        "voice_style",
        "calm, composed and precise, like a refined English butler, with a hint of dry wit"
    )
    var ttsFormat by str("tts_format", "")                     // learned at runtime: "new" or "classic"
    var phoneVoice by str("phone_voice", "")
    var speechLang by str("speech_lang", "")                   // "" = phone default

    // You
    var userName by str("user_name", "Vitharshan")
    var honorific by str("honorific", "sir")
    var homeCity by str("home_city", "Colombo")
    var homeLat by float("home_lat", 6.9271f)
    var homeLon by float("home_lon", 79.8612f)

    // Wake word
    var wakeEnabled by bool("wake_enabled", true)
    var wakeSensitivity by float("wake_sensitivity", 0.5f)    // 0..1, higher = triggers more easily
    var followUp by bool("follow_up", true)

    // Proactive
    var rainAlerts by bool("rain_alerts", true)
    var morningBriefing by bool("morning_briefing", true)
    var morningTime by str("morning_time", "07:30")
    var eveningBriefing by bool("evening_briefing", false)
    var eveningTime by str("evening_time", "21:00")
    var batteryAlerts by bool("battery_alerts", true)
    var hydration by bool("hydration", false)
    var quietStart by str("quiet_start", "23:00")
    var quietEnd by str("quiet_end", "06:30")
    var lastRainAlert by long("last_rain_alert", 0L)
    var lastHydration by long("last_hydration", 0L)
    var setupDone by bool("setup_done", false)

    // Long-term memory: short facts about the user
    var memories: List<String>
        get() = try {
            val a = JSONArray(sp.getString("memories", "[]"))
            List(a.length()) { a.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
        set(v) {
            val a = JSONArray()
            v.takeLast(60).forEach { a.put(it) }
            sp.edit().putString("memories", a.toString()).apply()
        }

    val hasBrainKey: Boolean
        get() = if (brain == "claude") anthropicKey.isNotBlank() else geminiKey.isNotBlank()

    private fun str(key: String, def: String): ReadWriteProperty<Any, String> = object : ReadWriteProperty<Any, String> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = sp.getString(key, def) ?: def
        override fun setValue(thisRef: Any, property: KProperty<*>, value: String) {
            sp.edit().putString(key, value).apply()
        }
    }

    private fun bool(key: String, def: Boolean): ReadWriteProperty<Any, Boolean> = object : ReadWriteProperty<Any, Boolean> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = sp.getBoolean(key, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Boolean) {
            sp.edit().putBoolean(key, value).apply()
        }
    }

    private fun float(key: String, def: Float): ReadWriteProperty<Any, Float> = object : ReadWriteProperty<Any, Float> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = sp.getFloat(key, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Float) {
            sp.edit().putFloat(key, value).apply()
        }
    }

    private fun long(key: String, def: Long): ReadWriteProperty<Any, Long> = object : ReadWriteProperty<Any, Long> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = sp.getLong(key, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Long) {
            sp.edit().putLong(key, value).apply()
        }
    }

    companion object {
        /** Parses "HH:mm" into minutes after midnight, or null. */
        fun parseTime(s: String): Int? {
            val p = s.trim().split(":")
            if (p.size != 2) return null
            val h = p[0].toIntOrNull() ?: return null
            val m = p[1].toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return h * 60 + m
        }
    }
}
