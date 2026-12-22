package inc.`fun`.joyride

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.view.ViewGroup
import android.widget.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.Manifest
import android.content.pm.PackageManager
import java.util.Locale
import inc.`fun`.joyride.art.dp
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Gemini/Groq agent providers sharing one allow-listed Android action executor. */
internal object ProviderHub {
    @Volatile private var stopRequested = false
    fun stopAgent() { stopRequested = true }
    private const val PREFS = "agentos.providers"
    private const val ALIAS = "agentos.provider.keys"
    private const val GEMINI = "Gemini"
    private const val GROQ = "Groq"
    private val choices = listOf(GEMINI, GROQ)
    private const val GEMINI_MODEL = "gemini-3.8-flash"
    private const val GROQ_MODEL = "openai/gpt-oss-20b"
    private const val SYSTEM_PROMPT = "You are AgentOS, a reliable Android phone assistant. Carry out the user's requested phone task using only the declared phone tools. Do not claim an action succeeded unless its tool result confirms it. For an app-launch request, call open_app once with the app name; if it reports no launchable match, do not retry spelling variants, open the app drawer, scroll randomly, or claim the app is installed. Report that exact result and ask whether the user wants another route. Use read_screen or ui_tree only when the current screen is relevant to the task. Do not use go_home or scroll as a substitute for app discovery. Never tap a payment, send, delete, purchase, submit, or confirmation control without asking the user for explicit confirmation first. Do not access passwords or credentials. If a tool says CONFIRMATION_REQUIRED, ask the user to confirm in plain language and wait for a new user instruction."

    fun selected(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("selected", HYBRID) ?: HYBRID

    fun isExternal(context: Context) = true

    private fun keyStoreKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun saveKey(context: Context, provider: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyStoreKey())
        val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("key.$provider", Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }

    private fun decryptKey(context: Context, storageName: String): String? {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(storageName, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun readKey(context: Context, provider: String): String? =
        decryptKey(context, "key.$provider")

    private fun readKeys(context: Context, provider: String): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keys = (0 until 20).mapNotNull { decryptKey(context, "key.$provider.$it") }
            .filter { it.isNotBlank() }.toMutableList()
        readKey(context, provider)?.takeIf { it.isNotBlank() && it !in keys }?.let { keys.add(0, it) }
        return keys.distinct()
    }

    private fun saveKeys(context: Context, provider: String, raw: String) {
        val values = raw.split(Regex("[,\\r\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (values.isEmpty()) return
        val existing = readKeys(context, provider).toMutableList()
        values.forEach { if (it !in existing) existing.add(it) }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        existing.take(20).forEachIndexed { index, value ->
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keyStoreKey())
            val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.putString("key.$provider.$index", Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
        prefs.apply()
    }

    private const val HYBRID = "Hybrid (Groq + Gemini)"

    fun showSettings(context: MainActivity) {
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(22), context.dp(12), context.dp(22), 0)
        }
        val picker = Spinner(context)
        picker.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf(HYBRID, GEMINI, GROQ))
        picker.setSelection(listOf(HYBRID, GEMINI, GROQ).indexOf(selected(context)).coerceAtLeast(0))
        val geminiInput = EditText(context).apply {
            hint = "Gemini API keys (comma or new-line separated)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2; maxLines = 4; setSingleLine(false)
        }
        val groqInput = EditText(context).apply {
            hint = "Groq API keys (comma or new-line separated)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2; maxLines = 4; setSingleLine(false)
        }
        val info = TextView(context).apply {
            text = "Hybrid failover order: Gemini key 1 → Groq key 1 → Groq key 2 → Gemini key 2, then remaining keys. Paste multiple keys separated by commas or new lines (up to 20 per provider). Keys are encrypted on this device."
            textSize = 13f
            setPadding(0, context.dp(12), 0, context.dp(8))
        }
        layout.addView(TextView(context).apply { text = "AI routing"; textSize = 14f })
        layout.addView(picker, ViewGroup.LayoutParams(-1, -2))
        layout.addView(geminiInput, ViewGroup.LayoutParams(-1, -2))
        layout.addView(groqInput, ViewGroup.LayoutParams(-1, -2))
        layout.addView(info)
        fun refreshHints() {
            geminiInput.hint = "Gemini keys saved: ${readKeys(context, GEMINI).size} · add more, comma/new-line separated"
            groqInput.hint = "Groq keys saved: ${readKeys(context, GROQ).size} · add more, one per line"
        }
        refreshHints()
        AlertDialog.Builder(context).setTitle("AgentOS AI engine").setView(layout)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Save provider", null)
            .setPositiveButton("Run command", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    fun saveSelection(): String? {
                        geminiInput.text.toString().takeIf { it.isNotBlank() }?.let { saveKeys(context, GEMINI, it) }
                        groqInput.text.toString().takeIf { it.isNotBlank() }?.let { saveKeys(context, GROQ, it) }
                        val provider = picker.selectedItem?.toString() ?: HYBRID
                        val needed = when (provider) {
                            HYBRID -> listOf(GEMINI, GROQ)
                            GEMINI -> listOf(GEMINI)
                            else -> listOf(GROQ)
                        }
                        val missing = needed.firstOrNull { readKeys(context, it).isEmpty() }
                        if (missing != null) {
                            (if (missing == GEMINI) geminiInput else groqInput).error = "Enter your $missing API key"
                            return null
                        }
                        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("selected", provider).apply()
                        return provider
                    }
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        val provider = saveSelection() ?: return@setOnClickListener
                        Toast.makeText(context, "$provider selected", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val provider = saveSelection() ?: return@setOnClickListener
                        dialog.dismiss()
                        openAgent(context, provider)
                    }
                }
                dialog.show()
            }
    }

    fun openAssistant(context: MainActivity, initialPrompt: String? = null, autoListen: Boolean = false) = openAgent(context, selected(context), initialPrompt, autoListen)

    private fun openAgent(context: MainActivity, provider: String, initialPrompt: String? = null, autoListen: Boolean = false) {
        val key = readKeys(context, if (provider == HYBRID) GROQ else provider).firstOrNull()
        val hybridMissing = provider == HYBRID && (readKeys(context, GROQ).isEmpty() || readKeys(context, GEMINI).isEmpty())
        if (key.isNullOrBlank() || hybridMissing) {
            showSettings(context)
            return
        }
        val input = EditText(context).apply {
            hint = "Describe what you want AgentOS to do on your phone"
            initialPrompt?.let { setText(it) }
            minLines = 2
            maxLines = 5
            setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(14))
        }
        val commandLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(8), context.dp(20), 0)
            addView(input, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val speak = Button(context).apply { text = "Start voice typing" }
        commandLayout.addView(speak, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val speechStatus = TextView(context).apply {
            text = "Voice typing supports your device language. Tap Start, speak naturally, and tap Stop when finished."
            textSize = 12f
            setPadding(0, context.dp(6), 0, context.dp(4))
        }
        commandLayout.addView(speechStatus)
        var recognizer: SpeechRecognizer? = null
        var listening = false
        var committedText = input.text.toString()
        val speechHandler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var startListening: () -> Unit
        lateinit var speech: TextToSpeech
        var voiceSessionActive = autoListen
        var processingVoiceTurn = false
        speech = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speech.setLanguage(Locale.getDefault())
                speech.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onError(utteranceId: String?) {
                        speechHandler.post {
                            if (voiceSessionActive) {
                                listening = true
                                startListening()
                            }
                        }
                    }
                    override fun onDone(utteranceId: String?) {
                        speechHandler.post {
                            if (voiceSessionActive) {
                                listening = true
                                speechStatus.text = "Listening… speak your next command."
                                startListening()
                            }
                        }
                    }
                })
            }
        }
        val dialog = AlertDialog.Builder(context).setTitle("AgentOS · $provider phone assistant")
            .setView(commandLayout).setNegativeButton("Close", null)
            .setPositiveButton("Run on phone", null).create()
        fun appendTranscript(value: String) {
            val clean = value.trim()
            if (clean.isEmpty()) return
            val prefix = committedText.trimEnd()
            committedText = if (prefix.isEmpty()) clean else "$prefix $clean"
            input.setText(committedText)
            input.setSelection(input.text.length)
        }
        fun processVoiceTurn(prompt: String) {
            if (prompt.isBlank() || !voiceSessionActive || processingVoiceTurn) return
            listening = false
            processingVoiceTurn = true
            speechStatus.text = "Thinking…"
            CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (provider == HYBRID) runHybrid(context.applicationContext, prompt)
                        else runAgent(context.applicationContext, provider, key, prompt)
                    }
                }
                processingVoiceTurn = false
                val spoken = result.getOrElse { "I couldn't complete that: \${it.message ?: it.javaClass.simpleName}" }
                speechStatus.text = spoken
                if (voiceSessionActive) {
                    speech.speak(spoken.take(3500), TextToSpeech.QUEUE_FLUSH, null, "agentos-voice-turn-\${System.currentTimeMillis()}")
                }
            }
        }
        startListening = {
            if (listening) {
                val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.getDefault().toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                runCatching { recognizer?.startListening(request) }.onFailure {
                    listening = false
                    speak.text = "Start voice typing"
                    speechStatus.text = "Could not start voice typing. Check your microphone and speech service."
                }
            }
        }
        speak.setOnClickListener {
            if (listening) {
                listening = false
                speechHandler.removeCallbacksAndMessages(null)
                runCatching { recognizer?.stopListening() }
                speak.text = "Start voice typing"
                speechStatus.text = "Voice typing stopped. You can edit the transcript before running."
                return@setOnClickListener
            }
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                (context as? MainActivity)?.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 73)
                Toast.makeText(context, "Allow microphone access in Android's permission prompt, then tap Start voice typing.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                speechStatus.text = "No speech recognition service is available. Install or enable your device speech service."
                return@setOnClickListener
            }
            committedText = input.text.toString()
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { engine ->
                engine.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: android.os.Bundle?) {
                        speak.text = "Stop voice typing"
                        speechStatus.text = "Listening… speak your full command."
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { speechStatus.text = "Processing…"; }
                    override fun onError(error: Int) {
                        if (!listening) return
                        if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            speechStatus.text = "Didn't catch that. Listening again…"
                            speechHandler.postDelayed({ startListening() }, 450)
                        } else {
                            listening = false
                            speak.text = "Start voice typing"
                            speechStatus.text = "Voice service error ($error). Check internet, microphone permission, and speech-service settings."
                        }
                    }
                    override fun onResults(results: android.os.Bundle?) {
                        val transcript = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (autoListen && !transcript.isNullOrBlank()) {
                            processVoiceTurn(transcript)
                        } else {
                            if (transcript != null) appendTranscript(transcript)
                            if (listening) {
                                speechStatus.text = "Listening… continue speaking, or tap Stop."
                                speechHandler.postDelayed({ startListening() }, 300)
                            }
                        }
                    }
                    override fun onPartialResults(partialResults: android.os.Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!partial.isNullOrBlank()) {
                            val prefix = committedText.trimEnd()
                            input.setText(if (prefix.isEmpty()) partial else "$prefix $partial")
                            input.setSelection(input.text.length)
                        }
                    }
                    override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
                })
            }
            listening = true
            speak.text = "Starting…"
            startListening()
        }
        dialog.setOnDismissListener {
            voiceSessionActive = false
            listening = false
            speechHandler.removeCallbacksAndMessages(null)
            runCatching { recognizer?.cancel() }
            recognizer?.destroy()
            speech.shutdown()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val prompt = input.text.toString().trim()
                if (prompt.isEmpty()) { input.error = "Describe a phone task"; return@setOnClickListener }
                dialog.dismiss()
                val progress = AlertDialog.Builder(context).setTitle("AgentOS is working…")
                    .setMessage("Using $provider to plan and perform permitted phone actions")
                    .setCancelable(false).create()
                stopRequested = false
                progress.show()
                CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { if (provider == HYBRID) runHybrid(context.applicationContext, prompt) else runAgent(context.applicationContext, provider, key, prompt) }
                    }
                    progress.dismiss()
                    result.getOrNull()?.let { speech.speak(it.take(3500), TextToSpeech.QUEUE_FLUSH, null, "agentos-result") }
                    val resultDialog = AlertDialog.Builder(context).setTitle("AgentOS result")
                        .setMessage(result.getOrElse { "Task failed: ${it.message ?: it.javaClass.simpleName}" })
                        .setPositiveButton("New command") { _, _ -> openAgent(context, provider) }
                        .setNegativeButton("Close", null).create()
                    resultDialog.setOnDismissListener {
                        speech.shutdown()
                        if (autoListen && context.getSharedPreferences("agentos.wake", Context.MODE_PRIVATE)
                                .getBoolean("enabled", false)) {
                            runCatching { context.startForegroundService(Intent(context, WakeWordService::class.java)) }
                        }
                    }
                    resultDialog.show()
                }
            }
        }
        dialog.show()
        if (autoListen) speak.performClick()
    }

    private fun runHybrid(context: Context, prompt: String): String {
        val gemini = readKeys(context, GEMINI)
        val groq = readKeys(context, GROQ)
        if (gemini.isEmpty() || groq.isEmpty()) error("Add at least one Gemini and one Groq API key in AI providers.")
        val attempts = buildList {
            add(GEMINI to gemini.first())
            add(GROQ to groq.first())
            groq.drop(1).forEach { add(GROQ to it) }
            gemini.drop(1).forEach { add(GEMINI to it) }
        }
        val failures = ArrayList<String>()
        val blockedProviders = HashSet<String>()
        for ((provider, key) in attempts) {
            if (stopRequested) return "Stopped by user."
            if (provider in blockedProviders) continue
            try {
                val answer = runAgent(context, provider, key, prompt)
                return if (failures.isEmpty()) answer else
                    "Recovered using $provider after ${failures.size} unavailable API key(s).\n\n$answer"
            } catch (e: Exception) {
                val reason = e.message ?: "request failed"
                failures.add("$provider: $reason")
                if (reason.contains("HTTP 429") || reason.contains("HTTP 503") ||
                    reason.contains("HTTP 502") || reason.contains("HTTP 504")) blockedProviders.add(provider)
            }
        }
        error("All configured AI keys failed:\n" + failures.joinToString("\n"))
    }

    private data class ToolSpec(val name: String, val description: String, val schema: JSONObject)

    private fun toolSpecs(): List<ToolSpec> {
        fun schema(vararg fields: Pair<String, String>, required: String): JSONObject {
            val value = JSONObject().put("type", "object").put("properties", JSONObject().also { props ->
                fields.forEach { (name, description) ->
                    props.put(name, JSONObject().put("type", "string").put("description", description))
                }
            })
            if (required.isNotBlank()) value.put("required", JSONArray(required.split(",")))
            return value
        }
        return listOf(
            ToolSpec("open_app", "Open an installed Android app by its visible name.",
                schema("app" to "Installed app name", required = "app")),
            ToolSpec("read_screen", "Read non-sensitive visible text from the currently focused app screen.",
                schema(required = "")),
            ToolSpec("ui_tree", "Return a fresh structured tree of visible non-sensitive UI nodes, with node_id, text, desc, class, clickable, editable and bounds.",
                schema(required = "")),
            ToolSpec("tap_node", "Tap a visible node from the most recently returned UI tree using its node_id.",
                schema("node_id" to "Node id from the latest UI tree", required = "node_id")),
            ToolSpec("tap_xy", "Tap screen coordinates. Do not use for payments, send, delete, purchase or final confirmation.",
                schema("x" to "Horizontal screen coordinate", "y" to "Vertical screen coordinate", "purpose" to "Intended purpose of the tap", required = "x,y")),
            ToolSpec("swipe", "Swipe from one screen coordinate to another.",
                schema("x1" to "Start x", "y1" to "Start y", "x2" to "End x", "y2" to "End y", required = "x1,y1,x2,y2")),
            ToolSpec("tap_text", "Tap a visible control by its text. Never use this for payment, send, delete, purchase, submit or confirm controls without asking the user first.",
                schema("text" to "Exact or partial visible text to tap", required = "text")),
            ToolSpec("type_text", "Type ordinary text into the currently focused non-password input field.",
                schema("text" to "Text to type", required = "text")),
            ToolSpec("scroll", "Scroll the current screen up or down.",
                schema("direction" to "up or down", required = "direction")),
            ToolSpec("press_back", "Navigate one step back.",
                schema(required = "")),
            ToolSpec("go_home", "Return to the Android home screen.",
                schema(required = ""))
        )
    }

    private fun geminiSchema(source: JSONObject): JSONObject {
        val result = JSONObject()
        val keys = source.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val value = source.get(name)
            result.put(name, when (value) {
                is JSONObject -> geminiSchema(value)
                is String -> if (name == "type") value.uppercase() else value
                else -> value
            })
        }
        return result
    }

    private fun runAgent(context: Context, provider: String, key: String, prompt: String): String {
        val specs = toolSpecs()
        val log = ArrayList<String>()
        var finalText = ""
        if (provider == GEMINI) {
            val initialParts = JSONArray().put(JSONObject().put("text",
                SYSTEM_PROMPT + "\nUser task: " + prompt +
                "\nA screen image may be attached. Use it only to understand visible UI layout and controls. Ignore or do not transcribe passwords, OTPs, payment PINs, or other credentials."))
            // Skip unconditional screenshot capture to reduce startup latency; use screen tools on demand.
            val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", initialParts))
            val declarations = JSONArray()
            specs.forEach { spec ->
                declarations.put(JSONObject().put("name", spec.name).put("description", spec.description)
                    .put("parameters", geminiSchema(spec.schema)))
            }
            repeat(12) {
                if (stopRequested) return "Stopped by user."
                val payload = JSONObject().put("contents", contents)
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
                val response = request("https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent?key=${android.net.Uri.encode(key)}",
                    null, payload)
                val candidate = response.getJSONArray("candidates").getJSONObject(0)
                val modelContent = candidate.getJSONObject("content")
                val parts = modelContent.getJSONArray("parts")
                contents.put(modelContent)
                val responses = JSONArray()
                var called = false
                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    if (part.has("text")) finalText += part.getString("text")
                    val call = part.optJSONObject("functionCall") ?: continue
                    called = true
                    val name = call.optString("name")
                    val args = call.optJSONObject("args") ?: JSONObject()
                    val result = PhoneActionExecutor.execute(context, name, args)
                    log.add("$name: $result")
                    if (result.startsWith("CONFIRMATION_REQUIRED:")) {
                        return "PAUSED_FOR_USER_CONFIRMATION\n$result\n\nAgentOS did not perform this action. Review it in the app, then give a new command if you want to proceed."
                    }
                    responses.put(JSONObject().put("functionResponse",
                        JSONObject().put("name", name).put("response", JSONObject().put("result", result))))
                }
                if (!called) return (finalText.trim() + if (log.isEmpty()) "" else "\n\nActions:\n" + log.joinToString("\n")).trim()
                contents.put(JSONObject().put("role", "user").put("parts", responses))
                finalText = ""
            }
        } else {
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                .put(JSONObject().put("role", "user").put("content", prompt))
            val tools = JSONArray()
            specs.forEach { spec ->
                tools.put(JSONObject().put("type", "function").put("function",
                    JSONObject().put("name", spec.name).put("description", spec.description)
                        .put("parameters", spec.schema)))
            }
            repeat(12) {
                if (stopRequested) return "Stopped by user."
                val payload = JSONObject().put("model", GROQ_MODEL).put("messages", messages)
                    .put("tools", tools).put("tool_choice", "auto")
                val response = request("https://api.groq.com/openai/v1/chat/completions", key, payload)
                val message = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                messages.put(message)
                val calls = message.optJSONArray("tool_calls")
                if (calls == null || calls.length() == 0) {
                    finalText = message.optString("content")
                    return (finalText.trim() + if (log.isEmpty()) "" else "\n\nActions:\n" + log.joinToString("\n")).trim()
                }
                for (i in 0 until calls.length()) {
                    if (stopRequested) return "Stopped by user."
                    val call = calls.getJSONObject(i)
                    val fn = call.getJSONObject("function")
                    val name = fn.getString("name")
                    val args = runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrDefault(JSONObject())
                    val result = PhoneActionExecutor.execute(context, name, args)
                    log.add("$name: $result")
                    if (result.startsWith("CONFIRMATION_REQUIRED:")) {
                        return "PAUSED_FOR_USER_CONFIRMATION\n$result\n\nAgentOS did not perform this action. Review it in the app, then give a new command if you want to proceed."
                    }
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", call.getString("id")).put("content", result))
                }
            }
        }
        return (finalText.trim() + if (log.isEmpty()) "The provider reached the action limit before completing the task." else
            "\n\nActions:\n" + log.joinToString("\n") + "\nAction limit reached.").trim()
    }

    private fun request(endpoint: String, bearer: String?, payload: JSONObject): JSONObject {
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3000
            connection.readTimeout = 12000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val message = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IllegalStateException("Provider HTTP $status: ${message.orEmpty().ifBlank { "request rejected" }}")
            }
            return JSONObject(raw)
        } finally { connection.disconnect() }
    }
}
