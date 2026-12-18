package com.vitharshan.jarvis.phone

import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Notifier
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Things Jarvis can do on the phone itself. Each returns a JSON result for the AI. */
class PhoneActions(private val ctx: Context) {

    private fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private fun ok(msg: String) = JSONObject().put("ok", true).put("result", msg)
    private fun fail(msg: String) = JSONObject().put("ok", false).put("error", msg)

    /**
     * Opens another app's screen. Android blocks this from the background unless Jarvis has
     * "Display over other apps"; otherwise we post a notification to tap.
     */
    fun launch(intent: Intent, label: String): JSONObject {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val canOpen = JarvisCore.uiVisible || Settings.canDrawOverlays(ctx)
        return try {
            if (canOpen) {
                ctx.startActivity(intent)
                ok("Opened: $label")
            } else {
                val pi = PendingIntent.getActivity(
                    ctx, label.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                Notifier.alert(ctx, "Tap to continue", label, tap = pi)
                ok("Android needs a tap for this: a notification '$label' was posted for the user to tap. " +
                    "(Granting 'Display over other apps' to Jarvis in settings removes this step.)")
            }
        } catch (e: ActivityNotFoundException) {
            fail("No app on this phone can do that.")
        } catch (e: Exception) {
            fail(e.message ?: "Could not open it.")
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String, repeat: String): JSONObject {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        val days = when (repeat) {
            "weekdays" -> listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)
            "weekends" -> listOf(Calendar.SATURDAY, Calendar.SUNDAY)
            "daily" -> listOf(Calendar.SUNDAY, Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
                Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY)
            else -> emptyList()
        }
        if (days.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        return launch(i, "Set alarm for %02d:%02d".format(hour, minute))
    }

    fun setTimer(seconds: Int, label: String): JSONObject {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return launch(i, "Start a ${seconds / 60} min timer")
    }

    fun openApp(name: String): JSONObject {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val q = name.trim().lowercase()
        val match = apps.firstOrNull { it.first.lowercase() == q }
            ?: apps.firstOrNull { it.first.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) }
            ?: apps.firstOrNull { q.contains(it.first.lowercase()) && it.first.length > 2 }
            ?: return fail("No app called '$name' is installed.")
        val intent = pm.getLaunchIntentForPackage(match.second) ?: return fail("Can't open ${match.first}.")
        return launch(intent, "Open ${match.first}")
    }

    data class Contact(val name: String, val number: String)

    fun findContacts(query: String): List<Contact> {
        if (!granted(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = mutableListOf<Contact>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%${query.trim()}%"), null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                out += Contact(n, num)
            }
        }
        val exact = out.filter { it.name.equals(query.trim(), ignoreCase = true) }
        return (exact.ifEmpty { out }).distinctBy { it.number.filter { ch -> ch.isDigit() }.takeLast(9) }
    }

    /** Resolves a name or number to one phone number, or returns an error/choices. */
    private fun resolve(who: String): Pair<Contact?, JSONObject?> {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 7) return Contact(who, digits) to null
        if (!granted(Manifest.permission.READ_CONTACTS))
            return null to fail("Jarvis needs the Contacts permission (Settings > Permissions).")
        val found = findContacts(who)
        if (found.isEmpty()) return null to fail("No contact matching '$who'.")
        val names = found.map { it.name }.distinct()
        if (names.size > 1) {
            return null to JSONObject().put("ok", false)
                .put("error", "Several contacts match; ask the user which one.")
                .put("choices", JSONArray(names.take(6)))
        }
        return found.first() to null
    }

    fun call(who: String): JSONObject {
        val (c, err) = resolve(who)
        if (c == null) return err!!
        val uri = Uri.parse("tel:" + Uri.encode(c.number))
        val intent = if (granted(Manifest.permission.CALL_PHONE)) Intent(Intent.ACTION_CALL, uri) else Intent(Intent.ACTION_DIAL, uri)
        return launch(intent, "Call ${c.name}")
    }

    fun message(who: String, text: String, app: String): JSONObject {
        val (c, err) = resolve(who)
        if (c == null) return err!!
        return if (app == "whatsapp") {
            var d = c.number.filter { it.isDigit() || it == '+' }
            d = when {
                d.startsWith("+") -> d.drop(1)
                d.startsWith("00") -> d.drop(2)
                d.startsWith("0") -> "94" + d.drop(1)   // Sri Lankan local number
                else -> d
            }
            val uri = Uri.parse("https://wa.me/$d?text=" + URLEncoder.encode(text, "UTF-8"))
            val r = launch(Intent(Intent.ACTION_VIEW, uri), "WhatsApp ${c.name}")
            r.put("note", "The message is typed in WhatsApp; the user taps send.")
        } else {
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.number))).putExtra("sms_body", text)
            val r = launch(i, "Text ${c.name}")
            r.put("note", "The message is typed in Messages; the user taps send.")
        }
    }

    fun flashlight(on: Boolean): JSONObject = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return fail("No flashlight found.")
        cm.setTorchMode(id, on)
        ok(if (on) "Flashlight on" else "Flashlight off")
    } catch (e: Exception) {
        fail(e.message ?: "Flashlight unavailable")
    }

    fun youtube(query: String): JSONObject {
        val yt = Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query)
        return if (yt.resolveActivity(ctx.packageManager) != null) launch(yt, "YouTube: $query")
        else launch(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8"))),
            "YouTube: $query"
        )
    }

    fun navigate(dest: String): JSONObject {
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest)))
            .setPackage("com.google.android.apps.maps")
        return if (maps.resolveActivity(ctx.packageManager) != null) launch(maps, "Navigate to $dest")
        else launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(dest))), "Map: $dest")
    }

    fun calendar(days: Int): JSONObject {
        if (!granted(Manifest.permission.READ_CALENDAR)) return fail("Jarvis needs the Calendar permission.")
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val end = start + days.coerceIn(1, 14) * 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, start)
            android.content.ContentUris.appendId(it, end)
        }.build()
        val fmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH)
        val dayFmt = SimpleDateFormat("EEE d MMM", Locale.ENGLISH)
        val events = JSONArray()
        ctx.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, "${CalendarContract.Instances.BEGIN} ASC"
        )?.use { c ->
            while (c.moveToNext() && events.length() < 30) {
                val o = JSONObject().put("title", c.getString(0) ?: "(no title)")
                    .put("when", if (c.getInt(2) == 1) "all day " + dayFmt.format(Date(c.getLong(1)))
                    else fmt.format(Date(c.getLong(1))))
                c.getString(3)?.takeIf { it.isNotBlank() }?.let { o.put("location", it) }
                events.put(o)
            }
        }
        return JSONObject().put("ok", true).put("events", events)
    }

    fun battery(): Pair<Int, Boolean> {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to bm.isCharging
    }
}
