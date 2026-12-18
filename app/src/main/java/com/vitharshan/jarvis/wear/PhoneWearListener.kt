package com.vitharshan.jarvis.wear

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.vitharshan.jarvis.core.JarvisCore
import kotlinx.coroutines.launch

/** Receives commands spoken into the Galaxy Watch app and answers them. */
class PhoneWearListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != PATH_COMMAND) return
        val text = String(event.data, Charsets.UTF_8).trim()
        if (text.isEmpty()) return
        val core = JarvisCore.get(applicationContext)
        val node = event.sourceNodeId
        core.scope.launch { core.handleWatchCommand(text, node) }
    }

    companion object {
        const val PATH_COMMAND = "/jarvis/command"
    }
}
