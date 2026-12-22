package inc.`fun`.joyride

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** User-started floating command panel. Android's overlay permission is always granted in Settings. */
class AgentOverlayService : Service() {
    private var window: WindowManager? = null
    private var panel: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Display over other apps for AgentOS, then start the floating panel again.", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        window = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(0xFF171923.toInt())
        }
        val heading = TextView(this).apply {
            text = "AgentOS · Floating assistant"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            setPadding(4, 2, 4, 10)
        }
        val command = EditText(this).apply {
            hint = "Tell AgentOS what to do…"
            setSingleLine(false)
            minLines = 2
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFB8BBC8.toInt())
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val run = Button(this).apply { text = "Run" }
        val stop = Button(this).apply { text = "STOP" }
        actions.addView(run, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(stop, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(heading)
        root.addView(command)
        root.addView(actions)
        params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.88f).toInt().coerceAtMost(420),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 100 }
        heading.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = params.x; downY = params.y; rawX = event.rawX; rawY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x = downX + (event.rawX - rawX).toInt()
                    params.y = downY + (event.rawY - rawY).toInt()
                    runCatching { window?.updateViewLayout(root, params) }
                    true
                }
                else -> true
            }
        }
        run.setOnClickListener {
            val text = command.text.toString().trim()
            if (text.isEmpty()) { command.error = "Enter a command"; return@setOnClickListener }
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("agentos_command", text))
        }
        stop.setOnClickListener { stopSelf() }
        panel = root
        window?.addView(root, params)
    }

    private var downX = 0
    private var downY = 0
    private var rawX = 0f
    private var rawY = 0f

    override fun onDestroy() {
        panel?.let { view -> runCatching { window?.removeView(view) } }
        panel = null
        super.onDestroy()
    }
}
