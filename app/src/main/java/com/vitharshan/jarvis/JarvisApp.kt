package com.vitharshan.jarvis

import android.app.Application
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Notifier

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        JarvisCore.get(this)
    }
}
