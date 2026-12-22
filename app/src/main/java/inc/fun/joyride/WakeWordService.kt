package inc.`fun`.joyride

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * User-enabled wake phrase listener. Android requires a visible foreground-service
 * notification and microphone permission; this is not a privileged DSP hotword engine.
 */
class WakeWordService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var triggered = false
    private var restartCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale.getDefault()
        }
        startRecognizer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun wakePhrase(): String =
        getSharedPreferences("agentos.wake", MODE_PRIVATE)
            .getString("phrase", "Hey Sandeep").orEmpty().trim()

    private fun startRecognizer() {
        if (triggered) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { engine ->
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) { listening = true }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listening = false }
                override fun onError(error: Int) {
                    listening = false
                    if (!triggered) {
                        val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 650L
                        main.postDelayed({ startRecognizer() }, delay)
                    }
                }
                override fun onResults(results: android.os.Bundle?) {
                    listening = false
                    val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (alternatives.any { matchesWakePhrase(it, wakePhrase()) }) triggerWake()
                    else main.postDelayed({ startRecognizer() }, 250)
                }
                override fun onPartialResults(partialResults: android.os.Bundle?) {
                    val alternatives = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (alternatives.any { matchesWakePhrase(it, wakePhrase()) }) triggerWake()
                }
                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })
        }
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        runCatching { recognizer?.startListening(request) }
            .onFailure { main.postDelayed({ startRecognizer() }, 1000) }
    }

    private fun matchesWakePhrase(spoken: String, phrase: String): Boolean {
        fun normalize(value: String) = value.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val expected = normalize(phrase)
        val heard = normalize(spoken)
        return expected.isNotBlank() && (heard == expected || heard.startsWith("$expected "))
    }

    private fun triggerWake() {
        if (triggered) return
        triggered = true
        listening = false
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null

        // A wake phrase must never bring the app to the foreground or start another
        // microphone session automatically. Notify silently and wait for an explicit tap.
        val open = Intent(this, MainActivity::class.java)
            .putExtra("agentos_wake_word", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = android.app.PendingIntent.getActivity(
            this, 8292, open,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("AgentOS heard your wake phrase")
            .setContentText("Tap to open AgentOS when you're ready.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        getSystemService(NotificationManager::class.java).notify(WAKE_DETECTED_NOTIFICATION_ID, notification)
        stopSelf()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "AgentOS wake listening", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Shows while AgentOS is listening for your chosen wake phrase."
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("AgentOS is listening")
            .setContentText("Say “${wakePhrase()}” to wake your assistant.")
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        triggered = true
        main.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel() }
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "agentos.wake"
        private const val NOTIFICATION_ID = 8291
        private const val WAKE_DETECTED_NOTIFICATION_ID = 8292
        const val ACTION_STOP = "inc.fun.joyride.action.STOP_WAKE"
    }
}
