package com.example.jarvismobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class JarvisAutoStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val preferences = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val key = preferences.getString("picovoice_key", "").orEmpty().trim()
        if (key.isBlank() || !preferences.getBoolean("auto_wake_enabled", true)) return

        try {
            val serviceIntent = Intent(context, JarvisWakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Android blocked background wake-word startup", error)
        } catch (error: SecurityException) {
            Log.w(TAG, "Wake-word startup requires foreground microphone permission", error)
        }
    }

    companion object {
        private const val TAG = "JarvisAutoStart"
    }
}
