package com.vitharshan.jarvis.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.service.JarvisService

class MainActivity : ComponentActivity() {

    private val resumeTick = mutableIntStateOf(0)
    private lateinit var core: JarvisCore

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        core.prefs.setupDone = true
        resumeTick.intValue++
        if (micGranted()) JarvisService.start(this, JarvisService.ACTION_REFRESH)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = JarvisCore.get(this)
        setContent {
            JarvisTheme {
                var screen by rememberSaveable { mutableStateOf("hud") }
                val tick = resumeTick.intValue
                BackHandler(enabled = screen != "hud") { leaveSettings(); screen = "hud" }
                if (screen == "hud") {
                    HudScreen(core, onSettings = { screen = "settings" })
                } else {
                    SettingsScreen(
                        core, tick,
                        onBack = { leaveSettings(); screen = "hud" },
                        requestPerms = { permLauncher.launch(it) },
                        openIntent = { i -> try { startActivity(i) } catch (_: Exception) {} }
                    )
                }
            }
        }
        if (!core.prefs.setupDone) {
            val perms = mutableListOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            permLauncher.launch(perms.toTypedArray())
        } else if (micGranted()) {
            JarvisService.start(this)
        }
        handleAssist(intent)
    }

    private fun leaveSettings() {
        // Apply changed settings (wake word on/off, briefing times) to the background service.
        if (micGranted()) JarvisService.start(this, JarvisService.ACTION_REFRESH)
    }

    private fun micGranted() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAssist(intent)
    }

    private fun handleAssist(i: Intent?) {
        if (i?.action == Intent.ACTION_ASSIST) core.talk()
    }

    override fun onResume() {
        super.onResume()
        JarvisCore.uiVisible = true
        resumeTick.intValue++
    }

    override fun onPause() {
        JarvisCore.uiVisible = false
        super.onPause()
    }
}
