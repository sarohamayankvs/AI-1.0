package com.example.jarvismobile

import android.Manifest
import android.app.Activity
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.graphics.Color
import android.view.Gravity
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var aiKey: EditText
    private lateinit var message: EditText
    private lateinit var transcript: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var geminiStatus: TextView
    private lateinit var verifyKeyProgress: ProgressBar
    private lateinit var verifyKeyButton: Button
    private lateinit var fullControlButton: Button
    private lateinit var drivingButton: Button
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var pendingVoiceInput = false
    private var pendingPhoneAction: Pair<String, String>? = null
    private var verifyingKey = false
    private val chatHistory = mutableListOf<Pair<String, String>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        val preferences = getSharedPreferences("jarvis", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 18, 20, 12)
        }
        root.addView(TextView(this).apply {
            text = "Jarvis Mobile"
            textSize = 24f
        })
        status = TextView(this).apply {
            text = "Add an AI key for cloud replies, or use offline commands"
            textSize = 14f
            setPadding(0, 4, 0, 10)
        }
        root.addView(status)

        aiKey = EditText(this).apply {
            hint = "Groq or Gemini API key (including AQ. keys)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(preferences.getString("ai_key", ""))
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        persistEditText(aiKey, "ai_key") {
            preferences.edit().putBoolean("gemini_connected", false).apply()
            if (aiKey.text.toString().trim().isEmpty()) {
                showGeminiStatus("● Not Configured", Color.GRAY)
            } else {
                showGeminiStatus("● Gemini key not verified", Color.GRAY)
            }
        }
        root.addView(aiKey)

        val verifyControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        verifyKeyButton = Button(this).apply {
            text = "Save & Verify Key"
            setOnClickListener { verifyGeminiKey() }
        }
        verifyControls.addView(verifyKeyButton)
        verifyKeyProgress = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = ProgressBar.GONE
        }
        verifyControls.addView(verifyKeyProgress)
        root.addView(verifyControls)
        geminiStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 3, 0, 8)
        }
        root.addView(geminiStatus)
        renderSavedGeminiStatus()

        val topControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fullControlButton = Button(this).apply {
            setOnClickListener { openAccessibilitySettings() }
        }
        topControls.addView(fullControlButton, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ))
        drivingButton = Button(this).apply {
            setOnClickListener { toggleDrivingMode() }
        }
        topControls.addView(drivingButton, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ))
        root.addView(topControls)

        transcript = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 12, 0, 12)
        }
        scroll = ScrollView(this).apply {
            addView(transcript)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        message = EditText(this).apply {
            hint = "Ask Jarvis"
            minLines = 1
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        message.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage()
                true
            } else {
                false
            }
        }
        root.addView(message)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        controls.addView(Button(this).apply {
            text = "Speak"
            setOnClickListener { startVoiceInput() }
        })
        controls.addView(Button(this).apply {
            text = "Send"
            setOnClickListener { sendMessage() }
        })
        root.addView(controls)
        setContentView(root)
        updateFullControlButton()
        updateDrivingButton()
        updateWakeStatus("Offline wake-word service; add sherpa-onnx models to enable")
        addMessage("Jarvis", "Ready. Ask me by voice or text; cloud replies need an API key.")
        if (!intent.getBooleanExtra(EXTRA_AUTO_LISTEN, false) &&
            shouldStartWakeWordAutomatically()
        ) {
            startWakeWordService()
        }
        if (!intent.getBooleanExtra(EXTRA_AUTO_LISTEN, false)) {
            requestBatteryOptimizationExemptionOnce()
        }
        handleWakeIntent(intent)
    }

    override fun onInit(result: Int) {
        ttsReady = result == TextToSpeech.SUCCESS
        if (ttsReady) {
            val australianLocale = Locale("en", "AU")
            val languageResult = tts.setLanguage(australianLocale)
            if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                languageResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                tts.setLanguage(Locale.getDefault())
            }
            tts.setPitch(0.92f)
            tts.setSpeechRate(1.02f)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = resumeWakeWord()
                @Deprecated("Required for older Android versions")
                override fun onError(utteranceId: String?) = resumeWakeWord()
                override fun onError(utteranceId: String?, errorCode: Int) = resumeWakeWord()
                override fun onStop(utteranceId: String?, interrupted: Boolean) = resumeWakeWord()
            })
        } else {
            resumeWakeWord()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateFullControlButton()
        updateDrivingButton()
        updateWakeStatus(
            if (JarvisWakeWordService.isRunning) "Wake-word service active" else "Wake-word service stopped"
        )
        renderSavedGeminiStatus()
    }

    private fun persistEditText(
        field: EditText,
        preferenceKey: String,
        onChange: (() -> Unit)? = null
    ) {
        val preferences = getSharedPreferences("jarvis", MODE_PRIVATE)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                preferences.edit().putString(preferenceKey, s?.toString()?.trim().orEmpty()).apply()
                onChange?.invoke()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun renderSavedGeminiStatus() {
        val preferences = getSharedPreferences("jarvis", MODE_PRIVATE)
        val key = preferences.getString("ai_key", "").orEmpty().trim()
        if (key.isBlank()) {
            showGeminiStatus("● Not Configured", Color.GRAY)
        } else if (preferences.getBoolean("gemini_connected", false)) {
            showGeminiStatus("● Gemini Connected & Ready", Color.rgb(25, 135, 84))
        } else {
            showGeminiStatus("● Gemini key not verified", Color.GRAY)
        }
    }

    private fun showGeminiStatus(text: String, color: Int) {
        if (!::geminiStatus.isInitialized) return
        geminiStatus.text = text
        geminiStatus.setTextColor(color)
    }

    private fun verifyGeminiKey() {
        val key = aiKey.text.toString().trim()
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
            .putString("ai_key", key)
            .putBoolean("gemini_connected", false)
            .apply()
        if (key.isEmpty()) {
            showGeminiStatus("● Not Configured — enter a Gemini API key", Color.RED)
            return
        }
        verifyingKey = true
        verifyKeyButton.isEnabled = false
        aiKey.isEnabled = false
        verifyKeyProgress.visibility = ProgressBar.VISIBLE
        showGeminiStatus("Testing Gemini connection...", Color.DKGRAY)

        val testBody = JSONObject()
            .put("contents", org.json.JSONArray().put(
                JSONObject().put("parts", org.json.JSONArray().put(
                    JSONObject().put("text", "Reply with OK")
                ))
            ))
        worker.execute {
            try {
                postJson(
                    "https://generativelanguage.googleapis.com/v1beta/models/" +
                        "gemini-2.5-flash:generateContent",
                    testBody,
                    mapOf("x-goog-api-key" to key)
                )
                getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                    .putBoolean("gemini_connected", true)
                    .apply()
                runOnUiThread {
                    showGeminiStatus("● Gemini Connected & Ready", Color.rgb(25, 135, 84))
                    finishKeyVerification()
                }
            } catch (error: Exception) {
                getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                    .putBoolean("gemini_connected", false)
                    .apply()
                runOnUiThread {
                    val message = when (error) {
                        is HttpRequestException -> {
                            val reason = when (error.statusCode) {
                                400 -> "Bad request: check the API key and request"
                                401 -> "Unauthorized: invalid API key"
                                403 -> "Invalid key or API not enabled"
                                else -> error.reason
                            }
                            "● Connection Failed (${error.statusCode}): $reason"
                        }
                        else -> "● Connection Failed: ${error.message ?: "Network unavailable"}"
                    }
                    showGeminiStatus(message, Color.RED)
                    finishKeyVerification()
                }
            }
        }
    }

    private fun finishKeyVerification() {
        verifyingKey = false
        verifyKeyButton.isEnabled = true
        aiKey.isEnabled = true
        verifyKeyProgress.visibility = ProgressBar.GONE
    }

    private fun updateWakeStatus(text: String) {
        if (::status.isInitialized) status.text = text
    }

    private fun startVoiceInput() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceInput = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech recognition is not available on this device", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Jarvis")
        }
        try {
            startActivityForResult(intent, REQUEST_SPEECH)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "No speech recognition app is installed", Toast.LENGTH_LONG).show()
            resumeWakeWord()
        }
    }

    @Deprecated("Uses the platform speech-recognition activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SPEECH) {
            if (resultCode == RESULT_OK) {
                val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    message.setText(spoken)
                    sendMessage()
                } else {
                    resumeWakeWord()
                }
            } else {
                resumeWakeWord()
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                val voiceInputWasPending = pendingVoiceInput
                if (voiceInputWasPending) {
                    pendingVoiceInput = false
                    startVoiceInput()
                }
                if (!voiceInputWasPending && shouldStartWakeWordAutomatically()) {
                    startWakeWordService()
                }
            } else {
                resumeWakeWord()
            }
        } else if (requestCode == REQUEST_DRIVING_PERMISSIONS) {
            if (hasDrivingPermissions()) startWakeWordService()
            else Toast.makeText(this, "Microphone and notification permissions are needed for Driving Mode.", Toast.LENGTH_LONG).show()
        } else if (requestCode == REQUEST_PHONE_PERMISSIONS) {
            pendingPhoneAction?.let { (action, contact) ->
                pendingPhoneAction = null
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    performPhoneAction(action, contact)
                } else {
                    speakReply("Contacts permission is needed to find $contact.")
                }
            }
        } else if (requestCode == REQUEST_CALL_PERMISSION) {
            val pending = pendingPhoneAction
            pendingPhoneAction = null
            if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
                pending != null
            ) {
                performPhoneAction(pending.first, pending.second)
            } else {
                speakReply("Phone permission is needed to place that call.")
            }
        }
    }

    private fun sendMessage() {
        val text = message.text.toString().trim()
        if (text.isEmpty()) return
        if (text.contains("shut off", ignoreCase = true) ||
            text.contains("shut up", ignoreCase = true)
        ) {
            tts.stop()
            message.text.clear()
            addMessage("You", text)
            resumeWakeWord()
            return
        }
        message.text.clear()
        addMessage("You", text)
        status.text = "Thinking..."
        val apiKey = getSharedPreferences("jarvis", MODE_PRIVATE)
            .getString("ai_key", "")
            .orEmpty()
            .trim()
        worker.execute {
            val decision = decide(text, apiKey)
            runOnUiThread {
                status.text = if (apiKey.isBlank()) "Offline mode" else "Ready"
                when (decision.optString("type")) {
                    "speech" -> speakReply(decision.optString("reply", "I didn't get a response."))
                    "action" -> executeAction(
                        decision.optString("tool"),
                        decision.optJSONObject("args") ?: JSONObject()
                    )
                    else -> speakReply("I couldn't understand that request.")
                }
            }
        }
    }

    private fun decide(text: String, apiKey: String): JSONObject {
        chatHistory.add("user" to text)
        trimChatHistory()
        val response = try {
            when {
                apiKey.startsWith("gsk_") -> callGroq(apiKey)
                apiKey.isNotBlank() -> callGemini(apiKey)
                else -> offlineDecision(text)
            }
        } catch (_: Exception) {
            offlineDecision(text)
        }
        chatHistory.add("assistant" to response.toString())
        trimChatHistory()
        return response
    }

    private fun trimChatHistory() {
        while (chatHistory.size > MAX_CHAT_MESSAGES) chatHistory.removeAt(0)
    }

    private fun callGroq(apiKey: String): JSONObject {
        val messages = org.json.JSONArray().put(
            JSONObject().put("role", "system").put("content", SYSTEM_PROMPT)
        )
        chatHistory.forEach { (role, content) ->
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        val payload = JSONObject()
            .put("model", "llama-3.3-70b-versatile")
            .put("messages", messages)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("temperature", 0.1)
        val result = postJson(
            "https://api.groq.com/openai/v1/chat/completions",
            payload,
            mapOf("Authorization" to "Bearer $apiKey")
        )
        return JSONObject(result.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content"))
    }

    private fun callGemini(apiKey: String): JSONObject {
        val contents = org.json.JSONArray()
        chatHistory.filter { it.first != "system" }.forEach { (role, content) ->
            val geminiRole = if (role == "assistant") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", geminiRole)
                    .put("parts", org.json.JSONArray().put(JSONObject().put("text", content)))
            )
        }
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put(
                "parts",
                org.json.JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))
            ))
            .put("contents", contents)
            .put("generationConfig", JSONObject()
                .put("responseMimeType", "application/json")
                .put("temperature", 0.1))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/" +
            "gemini-2.5-flash:generateContent"
        val result = postJson(url, payload, mapOf("x-goog-api-key" to apiKey))
        return JSONObject(result.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text"))
    }

    private fun postJson(
        url: String,
        payload: JSONObject,
        headers: Map<String, String> = emptyMap()
    ): JSONObject {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }
        try {
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val reason = try {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                        ?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
                throw HttpRequestException(code, reason ?: body.take(240).ifBlank { "Request failed" })
            }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun offlineDecision(text: String): JSONObject {
        val query = text.trim()
        val lower = query.lowercase(Locale.ROOT)
        val args = JSONObject()
        return when {
            "time" in lower -> JSONObject()
                .put("type", "speech")
                .put("reply", "The current time is ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))}.")
            "date" in lower || "today" in lower -> JSONObject()
                .put("type", "speech")
                .put("reply", "Today is ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH))}.")
            lower.startsWith("open ") -> JSONObject()
                .put("type", "action")
                .put("tool", "open_app")
                .put("args", args.put("app_name", query.drop(5).trim()))
            "youtube" in lower || lower.startsWith("play ") -> {
                val topic = query.replace(Regex("(?i)play|on youtube|youtube"), "").trim().ifBlank { "music" }
                JSONObject()
                    .put("type", "action")
                    .put("tool", "play_youtube")
                    .put("args", args.put("topic", topic))
            }
            lower.startsWith("call ") -> JSONObject()
                .put("type", "action")
                .put("tool", "make_call")
                .put("args", args.put("contact_name", query.drop(5).trim()))
            else -> JSONObject()
                .put("type", "speech")
                .put("reply", "I can tell you the time or date, open apps, play YouTube, or call a contact. Add a Groq or Gemini key for conversation.")
        }
    }

    private fun speakReply(reply: String) {
        addMessage("Jarvis", reply)
        if (ttsReady && reply.isNotBlank()) {
            val result = tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
            if (result == TextToSpeech.ERROR) resumeWakeWord()
        } else {
            resumeWakeWord()
        }
    }

    private fun resumeWakeWord() {
        if (JarvisWakeWordService.isRunning) {
            sendBroadcast(Intent(JarvisWakeWordService.ACTION_RESUME_WAKE_WORD).setPackage(packageName))
        } else if (shouldStartWakeWordAutomatically()) {
            startWakeWordService()
        }
    }

    private fun handleWakeIntent(launchIntent: Intent?) {
        if (launchIntent?.hasExtra(EXTRA_WAKE_COMMAND) == true) {
            val command = launchIntent.getStringExtra(EXTRA_WAKE_COMMAND).orEmpty()
            message.post {
                message.setText(command)
                sendMessage()
            }
        } else if (launchIntent?.getBooleanExtra(EXTRA_AUTO_LISTEN, false) == true) {
            message.post { startVoiceInput() }
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun updateFullControlButton() {
        if (::fullControlButton.isInitialized) {
            fullControlButton.text = if (JarvisAccessibilityService.instance == null) {
                "Enable Full Control"
            } else {
                "Full Control: On"
            }
        }
    }

    private fun updateDrivingButton() {
        if (::drivingButton.isInitialized) {
            drivingButton.text = if (JarvisWakeWordService.isRunning) {
                "Stop Driving Mode"
            } else {
                "Driving Mode (Wake Word)"
            }
        }
    }

    private fun toggleDrivingMode() {
        if (JarvisWakeWordService.isRunning) {
            stopService(Intent(this, JarvisWakeWordService::class.java))
            getSharedPreferences("jarvis", MODE_PRIVATE)
                .edit().putBoolean("auto_wake_enabled", false).apply()
            updateDrivingButton()
            return
        }
        if (!hasDrivingPermissions()) {
            val required = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                required.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermissions(required.toTypedArray(), REQUEST_DRIVING_PERMISSIONS)
            return
        }
        getSharedPreferences("jarvis", MODE_PRIVATE)
            .edit().putBoolean("auto_wake_enabled", true).apply()
        startWakeWordService()
    }

    private fun hasDrivingPermissions(): Boolean {
        val hasMicrophone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasNotifications = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return hasMicrophone && hasNotifications
    }

    private fun shouldStartWakeWordAutomatically(): Boolean {
        val preferences = getSharedPreferences("jarvis", MODE_PRIVATE)
        return preferences.getBoolean("auto_wake_enabled", true) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun startWakeWordService() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        try {
            val serviceIntent = Intent(this, JarvisWakeWordService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            updateDrivingButton()
        } catch (error: Exception) {
            status.text = "Driving Mode could not start: ${error.message}"
        }
    }

    private fun requestBatteryOptimizationExemptionOnce() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        val preferences = getSharedPreferences("jarvis", MODE_PRIVATE)
        if (preferences.getBoolean("battery_optimization_prompted", false)) return
        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            preferences.edit().putBoolean("battery_optimization_prompted", true).apply()
            return
        }
        preferences.edit().putBoolean("battery_optimization_prompted", true).apply()
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: ActivityNotFoundException) {
            status.text = "Battery optimization settings are unavailable on this device."
        }
    }

    private fun executeAction(tool: String, args: JSONObject) {
        val reply = try {
            when (tool) {
                "play_youtube" -> {
                    val topic = args.optString("topic")
                    val intent = youtubeSearchIntent(topic)
                    JarvisAccessibilityService.instance
                        ?.queueTask("play_media", topic, "com.google.android.youtube")
                    startActivity(intent)
                    "Searching YouTube for $topic."
                }
                "make_call" -> {
                    val contactName = args.optString("contact_name")
                    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                        pendingPhoneAction = "call" to contactName
                        requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_PHONE_PERMISSIONS)
                        return
                    }
                    performPhoneAction("call", contactName)
                    return
                }
                "send_whatsapp" -> {
                    val contactName = args.optString("contact_name")
                    pendingPhoneAction = "whatsapp:${args.optString("message")}" to contactName
                    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_PHONE_PERMISSIONS)
                        return
                    }
                    performPhoneAction(pendingPhoneAction!!.first, contactName)
                    return
                }
                "open_app" -> {
                    val appName = args.optString("app_name")
                    launchApp(appName) ?: "I couldn't find an installed app named $appName."
                }
                "do_in_app" -> {
                    val appName = args.optString("app_name")
                    val actionType = args.optString("action_type")
                    val targetText = args.optString("target_text")
                    val application = findInstalledApplication(appName)
                        ?: return speakReply("I couldn't find an installed app named $appName.")
                    val launchIntent = packageManager.getLaunchIntentForPackage(application.packageName)
                        ?: return speakReply("I couldn't open $appName.")
                    if (actionType in listOf("type_text", "search", "play_media")) {
                        JarvisAccessibilityService.instance
                            ?.queueTask(actionType, targetText, application.packageName)
                    }
                    startActivity(launchIntent)
                    if (actionType == "press_shortcut") {
                        "Android does not allow Jarvis to inject arbitrary keyboard shortcuts."
                    } else {
                        "Opening $appName."
                    }
                }
                else -> "I can't run the requested action: $tool."
            }
        } catch (_: ActivityNotFoundException) {
            "I couldn't open the app needed for $tool."
        } catch (_: SecurityException) {
            "Android denied permission to run $tool."
        }
        speakReply(reply)
    }

    private fun youtubeSearchIntent(topic: String): Intent =
        Intent(Intent.ACTION_SEARCH)
            .setPackage("com.google.android.youtube")
            .putExtra(SearchManager.QUERY, topic)

    private fun launchApp(appName: String): String? {
        val application = findInstalledApplication(appName) ?: return null
        val launchIntent = packageManager.getLaunchIntentForPackage(application.packageName) ?: return null
        startActivity(launchIntent)
        return "Opening $appName."
    }

    private fun findInstalledApplication(appName: String) =
        packageManager.getInstalledApplications(0).firstOrNull {
            packageManager.getApplicationLabel(it).toString()
                .equals(appName.trim(), ignoreCase = true)
        }

    private fun performPhoneAction(action: String, contactName: String) {
        val number = findContactNumber(contactName)
        if (number.isNullOrBlank()) {
            speakReply("I couldn't find a phone number for $contactName.")
            return
        }
        try {
            if (action == "call") {
                if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                    pendingPhoneAction = "call" to contactName
                    requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQUEST_CALL_PERMISSION)
                    return
                }
                startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", normalizePhone(number), null)))
                speakReply("Calling $contactName.")
            } else if (action.startsWith("whatsapp")) {
                val text = action.substringAfter(':', "")
                JarvisAccessibilityService.instance?.queueTask("whatsapp_send", text, "com.whatsapp")
                val uri = Uri.parse("https://api.whatsapp.com/send")
                    .buildUpon()
                    .appendQueryParameter("phone", normalizePhone(number).filter { it.isDigit() })
                    .appendQueryParameter("text", text)
                    .build()
                startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp"))
                speakReply("Opening WhatsApp for $contactName.")
            }
        } catch (_: ActivityNotFoundException) {
            speakReply("I couldn't open the app needed for that action.")
        } catch (_: SecurityException) {
            speakReply("Android denied permission to run that action.")
        }
    }

    private fun normalizePhone(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length == 10) "+91$digits" else number.trim()
    }

    private fun findContactNumber(name: String): String? {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        )
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$name%"),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getString(cursor.getColumnIndexOrThrow(
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ))
            }
        }
        return null
    }

    private fun addMessage(sender: String, text: String) {
        val item = TextView(this).apply {
            this.text = "$sender: $text"
            textSize = 16f
            setPadding(0, 8, 0, 8)
        }
        transcript.addView(item)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        if (::tts.isInitialized) tts.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_AUTO_LISTEN = "AUTO_LISTEN"
        const val EXTRA_WAKE_COMMAND = "WAKE_COMMAND"
        private const val MAX_CHAT_MESSAGES = 6
        private const val UTTERANCE_ID = "jarvis-reply"
        private const val REQUEST_AUDIO = 100
        private const val REQUEST_SPEECH = 101
        private const val REQUEST_DRIVING_PERMISSIONS = 102
        private const val REQUEST_PHONE_PERMISSIONS = 103
        private const val REQUEST_CALL_PERMISSION = 104
        private const val SYSTEM_PROMPT = """You are JARVIS, Mr. Mayank's AI assistant.
Reply ONLY with valid JSON using ONE of these formats:
{"type":"action","tool":"open_app","args":{"app_name":"Chrome"}}
{"type":"action","tool":"do_in_app","args":{"app_name":"YouTube","action_type":"search","target_text":"news"}}
{"type":"action","tool":"play_youtube","args":{"topic":"Kesariya song"}}
{"type":"action","tool":"send_whatsapp","args":{"contact_name":"Mom","message":"Hello"}}
{"type":"action","tool":"make_call","args":{"contact_name":"Mom"}}
{"type":"speech","reply":"Your short reply here."}
Use an action only when requested; otherwise return a short speech reply."""
    }
}

private class HttpRequestException(
    val statusCode: Int,
    val reason: String
) : Exception(reason)
