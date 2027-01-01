package com.example.jarvismobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager

class JarvisWakeWordService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var porcupineManager: PorcupineManager? = null
    private var receiverRegistered = false
    private var listening = false

    private val resumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_RESUME_WAKE_WORD) resumeListening()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerResumeReceiver()
        try {
            startForegroundCompat()
            isRunning = true
        } catch (error: Exception) {
            isRunning = false
            Log.e(TAG, "Android refused to start the microphone foreground service", error)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) return START_NOT_STICKY
        val key = getSharedPreferences("jarvis", MODE_PRIVATE)
            .getString("picovoice_key", "")
            .orEmpty()
            .trim()
        if (key.isBlank()) {
            Toast.makeText(this, "Add a Picovoice AccessKey to enable Driving Mode.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            if (porcupineManager == null) {
                porcupineManager = PorcupineManager.Builder()
                    .setAccessKey(key)
                    .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
                    .setSensitivity(0.65f)
                    .build(this) {
                        mainHandler.post { onWakeWordDetected() }
                    }
            }
            resumeListening()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not start wake-word listening: ${error.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun onWakeWordDetected() {
        if (!listening) return
        pauseListening()
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_AUTO_LISTEN, true)
        }
        startActivity(activityIntent)
    }

    private fun resumeListening() {
        if (listening) return
        try {
            porcupineManager?.start()
            listening = porcupineManager != null
        } catch (error: Exception) {
            Toast.makeText(this, "Wake-word listening stopped: ${error.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun pauseListening() {
        if (!listening) return
        try {
            porcupineManager?.stop()
        } catch (error: Exception) {
            Log.w(TAG, "Could not stop wake-word listening cleanly", error)
        } finally {
            listening = false
        }
    }

    private fun registerResumeReceiver() {
        val filter = IntentFilter(ACTION_RESUME_WAKE_WORD)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(resumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(resumeReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jarvis Driving Mode",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun startForegroundCompat() {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }.setContentTitle("Jarvis Driving Mode")
            .setContentText("Say 'Jarvis' to wake")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pauseListening()
        try {
            porcupineManager?.delete()
        } catch (error: Exception) {
            Log.w(TAG, "Could not release Porcupine cleanly", error)
        }
        porcupineManager = null
        if (receiverRegistered) unregisterReceiver(resumeReceiver)
        receiverRegistered = false
        isRunning = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_RESUME_WAKE_WORD = "com.example.jarvismobile.RESUME_WAKE_WORD"
        private const val CHANNEL_ID = "jarvis_driving"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "JarvisWakeWord"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
