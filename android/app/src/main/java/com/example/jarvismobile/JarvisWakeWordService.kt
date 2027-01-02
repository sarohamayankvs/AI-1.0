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
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class JarvisWakeWordService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioRecord: AudioRecord? = null
    private var keywordSpotter: KeywordSpotter? = null
    private var keywordStream: OnlineStream? = null
    private var vad: Vad? = null
    private var recognizer: OnlineRecognizer? = null
    private var recognizerStream: OnlineStream? = null
    private var audioThread: Thread? = null
    private var receiverRegistered = false
    private val initializing = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val commandSamples = ArrayList<Float>(SAMPLE_RATE * MAX_COMMAND_SECONDS)
    @Volatile private var captureCommand = false
    @Volatile private var speechStarted = false
    @Volatile private var commandCaptureStartedAt = 0L
    @Volatile private var lastSpeechAt = 0L
    @Volatile private var commandDispatched = false

    private val resumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_RESUME_WAKE_WORD) resumeAfterCommand()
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
        if (initializing.compareAndSet(false, true)) {
            thread(name = "JarvisSherpaInit") {
                try {
                    initializeModels()
                    startAudioLoop()
                } catch (error: Exception) {
                    Log.e(TAG, "Could not start offline wake-word detection", error)
                    mainHandler.post {
                        Toast.makeText(
                            this,
                            error.message ?: "Could not load sherpa-onnx voice models.",
                            Toast.LENGTH_LONG
                        ).show()
                        stopSelf()
                    }
                } finally {
                    initializing.set(false)
                }
            }
        }
        return START_STICKY
    }

    private fun initializeModels() {
        if (keywordSpotter != null) return

        val kwsDir = copyAssetTree("kws")
        val encoder = File(kwsDir, "encoder.onnx")
        val decoder = File(kwsDir, "decoder.onnx")
        val joiner = File(kwsDir, "joiner.onnx")
        val tokens = File(kwsDir, "tokens.txt")
        val keywords = File(kwsDir, "keywords.txt")
        listOf(encoder, decoder, joiner, tokens, keywords).forEach {
            check(it.isFile) { "Required KWS asset is missing: ${it.name}" }
        }

        val modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = encoder.absolutePath,
                decoder = decoder.absolutePath,
                joiner = joiner.absolutePath
            ),
            tokens = tokens.absolutePath,
            modelType = "zipformer2"
        )
        keywordSpotter = KeywordSpotter(
            config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = modelConfig,
                keywordsFile = keywords.absolutePath
            )
        )
        val vadModel = File(copyAssetTree("vad"), "silero_vad.onnx")
        check(vadModel.isFile) { "Required VAD asset is missing: silero_vad.onnx" }
        vad = Vad(
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadModel.absolutePath,
                    minSilenceDuration = END_OF_SPEECH_SECONDS,
                    minSpeechDuration = 0.2f,
                    windowSize = VAD_WINDOW_SIZE
                )
            )
        )

        val asrDir = copyAssetTreeIfPresent("asr")
        if (asrDir != null) {
            val asrEncoder = File(asrDir, "encoder.onnx")
            val asrDecoder = File(asrDir, "decoder.onnx")
            val asrJoiner = File(asrDir, "joiner.onnx")
            val asrTokens = File(asrDir, "tokens.txt")
            if (listOf(asrEncoder, asrDecoder, asrJoiner, asrTokens).all { it.isFile }) {
                val asrConfig = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = asrEncoder.absolutePath,
                            decoder = asrDecoder.absolutePath,
                            joiner = asrJoiner.absolutePath
                        ),
                        tokens = asrTokens.absolutePath,
                        modelType = "zipformer2"
                    )
                )
                recognizer = OnlineRecognizer(config = asrConfig)
                recognizerStream = recognizer!!.createStream()
            }
        }
    }

    private fun startAudioLoop() {
        if (running.get()) return
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBytes > 0) { "AudioRecord returned invalid buffer size: $minBytes" }
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, SAMPLE_RATE * 2 / 5)
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) {
            record.release()
            "Could not initialize microphone"
        }
        audioRecord = record
        keywordStream?.let { keywordSpotter?.reset(it) }
            ?: run { keywordStream = keywordSpotter!!.createStream() }
        running.set(true)
        record.startRecording()
        audioThread = thread(name = "JarvisSherpaAudio") { processAudio(record) }
    }

    private fun processAudio(record: AudioRecord) {
        val pcm = ShortArray(FRAME_SAMPLES)
        try {
            while (running.get()) {
                val count = record.read(pcm, 0, pcm.size)
                if (count <= 0) continue
                val samples = FloatArray(count) { pcm[it] / 32768.0f }
                if (captureCommand) {
                    processCommandAudio(samples)
                } else {
                    processKeywordAudio(samples)
                }
            }
        } catch (error: Exception) {
            if (running.get()) Log.e(TAG, "Audio capture failed", error)
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            } catch (error: IllegalStateException) {
                Log.w(TAG, "AudioRecord already stopped", error)
            }
            record.release()
            if (audioRecord === record) audioRecord = null
        }
    }

    private fun processKeywordAudio(samples: FloatArray) {
        val spotter = keywordSpotter ?: return
        val stream = keywordStream ?: return
        try {
            stream.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                val keyword = spotter.getResult(stream).keyword
                if (keyword.equals("HEY_JARVIS", ignoreCase = true) ||
                    keyword.equals("JARVIS", ignoreCase = true)
                ) {
                    spotter.reset(stream)
                    if (recognizer == null) {
                        pauseAudioCapture()
                        openAssistantForSpeechRecognition()
                    } else {
                        beginCommandCapture()
                    }
                    return
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "Keyword spotter failed", error)
            running.set(false)
        }
    }

    private fun beginCommandCapture() {
        commandSamples.clear()
        speechStarted = false
        commandDispatched = false
        lastSpeechAt = 0L
        commandCaptureStartedAt = System.currentTimeMillis()
        vad?.reset()
        captureCommand = true
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, "Listening for command…"))
    }

    private fun processCommandAudio(samples: FloatArray) {
        val detector = vad ?: return
        detector.acceptWaveform(samples)
        val detected = detector.isSpeechDetected()
        val now = System.currentTimeMillis()
        if (detected) {
            speechStarted = true
            lastSpeechAt = now
            if (commandSamples.size + samples.size <= SAMPLE_RATE * MAX_COMMAND_SECONDS) {
                for (sample in samples) commandSamples.add(sample)
            }
        } else if (!speechStarted && now - commandCaptureStartedAt >= COMMAND_START_TIMEOUT_MILLIS) {
            resetToKeywordSpotting()
        } else if (speechStarted && now - lastSpeechAt >= END_OF_SPEECH_MILLIS) {
            if (commandDispatched) return
            commandDispatched = true
            captureCommand = false
            val captured = commandSamples.toFloatArray()
            commandSamples.clear()
            thread(name = "JarvisSherpaDecode") {
                val text = recognizeCommand(captured)
                pauseAudioCapture()
                if (text.isNotBlank()) {
                    openAssistantWithCommand(text)
                } else {
                    openAssistantForSpeechRecognition()
                }
            }
        }
    }

    private fun openAssistantWithCommand(command: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_WAKE_COMMAND, command)
        }
        try {
            startActivity(intent)
        } catch (error: Exception) {
            Log.e(TAG, "Android blocked opening Jarvis for the recognized command", error)
            resumeAfterCommand()
        }
    }

    private fun pauseAudioCapture() {
        running.set(false)
        audioRecord?.let { record ->
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            } catch (error: IllegalStateException) {
                Log.w(TAG, "Microphone capture was already stopped", error)
            }
        }
    }

    private fun resumeAfterCommand() {
        if (!isRunning) return
        if (running.get()) {
            resetToKeywordSpotting()
            return
        }
        thread(name = "JarvisSherpaResume") {
            try {
                audioThread?.join(1_000)
                if (!running.get()) {
                    initializeModels()
                    startAudioLoop()
                }
            } catch (error: Exception) {
                Log.e(TAG, "Could not resume offline keyword spotting", error)
                mainHandler.post { stopSelf() }
            }
        }
    }

    private fun openAssistantForSpeechRecognition() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_AUTO_LISTEN, true)
        }
        try {
            startActivity(intent)
        } catch (error: Exception) {
            Log.e(TAG, "Android blocked opening speech recognition after wake word", error)
            resumeAfterCommand()
        }
    }

    private fun recognizeCommand(samples: FloatArray): String {
        val onlineRecognizer = recognizer ?: return ""
        val stream = recognizerStream ?: return ""
        onlineRecognizer.reset(stream)
        stream.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
        stream.inputFinished()
        while (onlineRecognizer.isReady(stream)) onlineRecognizer.decode(stream)
        return onlineRecognizer.getResult(stream).text.trim()
    }

    private fun resetToKeywordSpotting() {
        if (!running.get()) return
        captureCommand = false
        speechStarted = false
        commandDispatched = false
        commandSamples.clear()
        vad?.reset()
        keywordStream?.let { stream ->
            try {
                keywordSpotter?.reset(stream)
            } catch (error: Exception) {
                Log.w(TAG, "Could not reset keyword spotting stream", error)
            }
        }
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, "Wake word ready"))
    }

    private fun copyAssetTreeIfPresent(assetPath: String): File? {
        if (assets.list(assetPath).isNullOrEmpty()) return null
        return copyAssetTree(assetPath)
    }

    private fun copyAssetTree(assetPath: String): File {
        val target = File(filesDir, assetPath)
        fun copy(path: String, destination: File) {
            val children = assets.list(path) ?: emptyArray()
            if (children.isNotEmpty()) {
                check(destination.isDirectory || destination.mkdirs()) {
                    "Could not create model directory ${destination.absolutePath}"
                }
                children.forEach { child -> copy("$path/$child", File(destination, child)) }
            } else {
                check(destination.parentFile?.isDirectory == true || destination.parentFile?.mkdirs() == true) {
                    "Could not create model directory for $path"
                }
                val assetSize = assets.open(path).use { it.available().toLong() }
                if (!destination.isFile || destination.length() != assetSize) {
                    assets.open(path).use { input ->
                        destination.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
        check(assets.list(assetPath)?.isNotEmpty() == true) { "Missing assets/$assetPath model files" }
        copy(assetPath, target)
        return target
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
        running.set(false)
        audioRecord?.let { record ->
            try {
                record.stop()
            } catch (_: IllegalStateException) {
                // The capture thread already stopped it.
            }
        }
        audioThread?.interrupt()
        try {
            audioThread?.join(1_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        audioThread = null
        keywordStream?.release()
        keywordStream = null
        keywordSpotter?.release()
        keywordSpotter = null
        recognizerStream?.release()
        recognizerStream = null
        recognizer?.release()
        recognizer = null
        vad?.release()
        vad = null
        if (receiverRegistered) unregisterReceiver(resumeReceiver)
        receiverRegistered = false
        isRunning = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_RESUME_WAKE_WORD = "com.example.jarvismobile.RESUME_WAKE_WORD"
        const val ACTION_STATUS = "com.example.jarvismobile.WAKE_STATUS"
        const val EXTRA_STATUS = "status"
        private const val CHANNEL_ID = "jarvis_driving"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "JarvisSherpaWake"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600
        private const val VAD_WINDOW_SIZE = 512
        private const val END_OF_SPEECH_SECONDS = 1.2f
        private const val END_OF_SPEECH_MILLIS = 1_200L
        private const val COMMAND_START_TIMEOUT_MILLIS = 8_000L
        private const val MAX_COMMAND_SECONDS = 15

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
