package com.vitharshan.jarvis.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.proactive.BriefingScheduler

/** After a restart or app update: re-arm reminders and briefings, and start Jarvis again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val core = JarvisCore.get(context)
        core.reminders.rescheduleAll()
        BriefingScheduler.scheduleAll(context)
        if (core.prefs.setupDone) JarvisService.start(context)
    }
}
