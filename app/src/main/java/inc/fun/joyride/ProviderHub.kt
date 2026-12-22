package inc.`fun`.joyride

import android.app.AlertDialog
import android.content.Context
import android.util.Base64
import android.view.ViewGroup
import android.widget.*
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

/**
 * Gemini and Groq API-key support. Keys are encrypted with an Android Keystore AES key.
 * These providers currently power text chat; the existing ChatGPT screen/voice-control
 * session remains the only provider wired to the Skydive real-time voice transport.
 */
internal object ProviderHub {
    private const val PREFS = "nexora.providers"
    private const val ALIAS = "nexora.provider.keys"
    private const val CHATGPT = "ChatGPT"
    private const val GEMINI = "Gemini"
    private const val GROQ = "Groq"
    private val choices = listOf(CHATGPT, GEMINI, GROQ)

    fun selected(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("selected", CHATGPT) ?: CHATGPT

    fun isExternal(context: Context) = selected(context) != CHATGPT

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

    private fun readKey(context: Context, provider: String): String? {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("key.$provider", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    fun showSettings(context: MainActivity) {
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(22), context.dp(12), context.dp(22), 0)
        }
        val picker = Spinner(context)
        picker.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, choices)
        picker.setSelection(choices.indexOf(selected(context)).coerceAtLeast(0))
        val keyInput = EditText(context).apply {
            hint = "Paste API key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val info = TextView(context).apply {
            text = "Gemini and Groq keys are encrypted on this device. ChatGPT continues to use the existing sign-in."
            textSize = 13f
            setPadding(0, context.dp(12), 0, context.dp(8))
        }
        layout.addView(TextView(context).apply { text = "AI provider"; textSize = 14f })
        layout.addView(picker, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(keyInput, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(info)
        fun updateKeyField() {
            val provider = picker.selectedItem?.toString() ?: CHATGPT
            keyInput.visibility = if (provider == CHATGPT) android.view.View.GONE else android.view.View.VISIBLE
            keyInput.setText("")
            keyInput.hint = if (readKey(context, provider).isNullOrBlank()) "Paste $provider API key" else "$provider API key saved — enter new key to replace"
        }
        picker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) = updateKeyField()
        }
        updateKeyField()
        AlertDialog.Builder(context).setTitle("Nexora AI providers").setView(layout)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Save provider", null)
            .setPositiveButton("Open chat", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        val provider = picker.selectedItem.toString()
                        val value = keyInput.text.toString().trim()
                        if (provider != CHATGPT && value.isNotEmpty()) saveKey(context, provider, value)
                        if (provider != CHATGPT && readKey(context, provider).isNullOrBlank()) {
                            keyInput.error = "Enter your $provider API key"
                            return@setOnClickListener
                        }
                        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("selected", provider).apply()
                        Toast.makeText(context, "$provider selected", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val provider = picker.selectedItem.toString()
                        val value = keyInput.text.toString().trim()
                        if (provider != CHATGPT && value.isNotEmpty()) saveKey(context, provider, value)
                        if (provider != CHATGPT && readKey(context, provider).isNullOrBlank()) {
                            keyInput.error = "Enter your $provider API key"
                            return@setOnClickListener
                        }
                        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("selected", provider).apply()
                        dialog.dismiss()
                        openChat(context, provider)
                    }
                }
                dialog.show()
            }
    }

    fun openAssistant(context: MainActivity) = openChat(context, selected(context))

    private fun openChat(context: MainActivity, provider: String) {
        if (provider == CHATGPT) {
            Toast.makeText(context, "Use Start for the ChatGPT voice session.", Toast.LENGTH_LONG).show()
            return
        }
        val key = readKey(context, provider)
        if (key.isNullOrBlank()) {
            showSettings(context)
            return
        }
        val input = EditText(context).apply {
            hint = "Ask $provider something…"
            minLines = 2
            maxLines = 5
            setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(14))
        }
        val dialog = AlertDialog.Builder(context).setTitle("Nexora · $provider")
            .setView(input).setNegativeButton("Close", null)
            .setPositiveButton("Send", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val prompt = input.text.toString().trim()
                if (prompt.isEmpty()) { input.error = "Enter a message"; return@setOnClickListener }
                dialog.dismiss()
                val progress = AlertDialog.Builder(context).setTitle("$provider is thinking…")
                    .setMessage("Contacting the provider API").setCancelable(false).create()
                progress.show()
                CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                    val result = withContext(Dispatchers.IO) { runCatching { complete(provider, key, prompt) } }
                    progress.dismiss()
                    AlertDialog.Builder(context).setTitle("$provider response")
                        .setMessage(result.getOrElse { "Request failed: ${it.message ?: it.javaClass.simpleName}" })
                        .setPositiveButton("Ask again") { _, _ -> openChat(context, provider) }
                        .setNegativeButton("Close", null).show()
                }
            }
        }
        dialog.show()
    }

    private fun complete(provider: String, key: String, prompt: String): String {
        val connection: HttpURLConnection
        val payload: JSONObject
        if (provider == GEMINI) {
            connection = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${android.net.Uri.encode(key)}").openConnection() as HttpURLConnection
            payload = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        } else {
            connection = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
            payload = JSONObject().put("model", "llama-3.3-70b-versatile")
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        }
        connection.connectTimeout = 15000
        connection.readTimeout = 45000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (provider == GROQ) connection.setRequestProperty("Authorization", "Bearer $key")
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("HTTP $status: " + runCatching {
                JSONObject(raw).optJSONObject("error")?.optString("message")
            }.getOrNull().orEmpty().ifBlank { "Provider rejected the request" })
            val json = JSONObject(raw)
            return if (provider == GEMINI) json.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            else json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        } finally {
            connection.disconnect()
        }
    }
}
