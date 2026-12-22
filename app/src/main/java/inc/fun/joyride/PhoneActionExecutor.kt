package inc.`fun`.joyride

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.graphics.Rect
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.graphics.Path
import android.accessibilityservice.GestureDescription
import android.view.accessibility.AccessibilityNodeInfo
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.SkydiveEditor
import org.json.JSONObject

/**
 * Shared, provider-independent phone action layer.
 * AI providers may request only these allow-listed actions; they never receive
 * direct Android APIs, shell access, or arbitrary code execution.
 */
internal object PhoneActionExecutor {
    private val confirmationWords = listOf(
        "send", "pay", "payment", "transfer", "purchase", "buy", "delete",
        "remove", "submit", "confirm", "place order", "install", "uninstall"
    )

    /** Captures a short-lived, downscaled JPEG through the user's enabled accessibility service. */
    fun captureScreenJpegBase64(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val service = SkydiveWindows.instance ?: return null
        val completed = CountDownLatch(1)
        var encoded: String? = null
        try {
            service.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var buffer: HardwareBuffer? = result.hardwareBuffer
                        try {
                            val hardwareBuffer = buffer ?: return
                            val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, result.colorSpace) ?: return
                            val maxWidth = 720
                            val scaled = if (bitmap.width > maxWidth) {
                                Bitmap.createScaledBitmap(bitmap, maxWidth,
                                    (bitmap.height.toFloat() * maxWidth / bitmap.width).toInt().coerceAtLeast(1), true)
                            } else bitmap
                            val bytes = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 62, bytes)
                            if (scaled !== bitmap) scaled.recycle()
                            bitmap.recycle()
                            encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                        } catch (_: Exception) {
                            encoded = null
                        } finally {
                            buffer?.close()
                            buffer = null
                            completed.countDown()
                        }
                    }
                    override fun onFailure(errorCode: Int) { completed.countDown() }
                })
            if (!completed.await(4, TimeUnit.SECONDS)) return null
            return encoded
        } catch (_: Exception) {
            return null
        }
    }

    fun execute(context: Context, name: String, args: JSONObject): String {
        val service = SkydiveWindows.instance
            ?: return "Phone control is not enabled. Enable Nexora Controls in Android Accessibility settings."
        return when (name) {
            "open_app" -> {
                val query = args.optString("app").trim()
                if (query.isEmpty()) return "App name is required."
                val normalized = query.lowercase().replace(Regex("[^a-z0-9]"), "")
                val aliases = mapOf(
                    "youtube" to "com.google.android.youtube",
                    "yt" to "com.google.android.youtube",
                    "googleyoutube" to "com.google.android.youtube",
                    "chrome" to "com.android.chrome",
                    "whatsapp" to "com.whatsapp"
                )
                val pm = context.packageManager
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val launchables = pm.queryIntentActivities(launcherIntent, 0)
                val aliasPackage = aliases[normalized]
                val match = launchables.firstOrNull { info ->
                    val packageName = info.activityInfo.packageName
                    val label = info.loadLabel(pm).toString()
                    packageName.equals(aliasPackage, true) ||
                        label.lowercase().replace(Regex("[^a-z0-9]"), "") == normalized ||
                        packageName.substringAfterLast('.').lowercase().replace(Regex("[^a-z0-9]"), "") == normalized
                } ?: return if (aliasPackage != null && pm.getLaunchIntentForPackage(aliasPackage) == null)
                    "$query is not installed or is disabled on this device. I checked launchable apps; I did not open anything."
                else "No launchable app matched '$query'. Try the app's exact name or check whether it is installed."
                val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(match.activityInfo.packageName, match.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                "Opened " + match.loadLabel(pm)
            }
            "press_back" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                "Went back." else "Back action was not available."
            "go_home" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
                "Went to the home screen." else "Home action was not available."
            "read_screen" -> readScreen(service)
            "ui_tree" -> uiTree(service)
            "tap_node" -> {
                val id = args.optString("node_id")
                val node = findNode(service, id) ?: return "Node not found. Refresh the UI tree first."
                val label = ((node.text ?: "") .toString() + " " + (node.contentDescription ?: "").toString()).trim()
                if (confirmationWords.any { label.contains(it, true) }) {
                    node.recycle()
                    return "CONFIRMATION_REQUIRED: '$label' may submit, send, pay, delete, or confirm something. Ask the user first."
                }
                val ok = node.isVisibleToUser && node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                node.recycle()
                if (ok) "Tapped node $id." else "Node $id could not be activated."
            }
            "tap_xy" -> {
                val x = args.optInt("x", -1); val y = args.optInt("y", -1)
                if (x < 0 || y < 0) return "Valid x and y coordinates are required."
                val purpose = args.optString("purpose").trim()
                if (purpose.isEmpty() || confirmationWords.any { purpose.contains(it, true) })
                    return "CONFIRMATION_REQUIRED: Coordinate taps require a clear, non-sensitive purpose. Ask the user before proceeding."
                val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
                val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build()
                if (service.dispatchGesture(gesture, null, null)) "Tapped screen coordinate ($x, $y)." else "Tap gesture was rejected."
            }
            "swipe" -> {
                val x1=args.optInt("x1",-1); val y1=args.optInt("y1",-1); val x2=args.optInt("x2",-1); val y2=args.optInt("y2",-1)
                if (listOf(x1,y1,x2,y2).any { it < 0 }) return "Four non-negative swipe coordinates are required."
                val path = Path().apply { moveTo(x1.toFloat(),y1.toFloat()); lineTo(x2.toFloat(),y2.toFloat()) }
                val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,450)).build()
                if (service.dispatchGesture(gesture,null,null)) "Swiped screen." else "Swipe gesture was rejected."
            }
            "tap_text" -> {
                val target = args.optString("text").trim()
                if (target.isEmpty()) return "Text to tap is required."
                if (confirmationWords.any { target.contains(it, true) })
                    return "CONFIRMATION_REQUIRED: Tapping '$target' may submit, send, pay, delete, or confirm something. Ask the user to explicitly confirm before trying again."
                val root = focusedRoot(service) ?: return "No accessible app window is focused."
                val nodes = runCatching { root.findAccessibilityNodeInfosByText(target) }.getOrNull().orEmpty()
                val node = nodes.firstOrNull { it.isVisibleToUser && it.isEnabled }
                    ?: return "Could not find visible text: $target"
                var candidate: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                repeat(5) {
                    val current = candidate ?: return@repeat
                    if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        candidate = null
                        return "Tapped '$target'."
                    }
                    val parent = current.parent
                    current.recycle()
                    candidate = parent
                }
                candidate?.recycle()
                "Found '$target' but could not activate it."
            }
            "type_text" -> {
                val value = args.optString("text")
                if (value.isEmpty()) return "Text to type is required."
                if (value.length > 4000) return "Text is too long (maximum 4000 characters)."
                val root = focusedRoot(service) ?: return "No accessible app window is focused."
                val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: return "No focused input field was found."
                if (field.isPassword || SkydiveEditor.sensitive(field.inputType) || (field.inputType and 0x0000000f) == 2)
                    return "Typing into password or numeric credential fields is blocked."
                val ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })
                field.recycle()
                if (ok) "Entered text into the focused field." else "The focused field rejected text input."
            }
            "scroll" -> {
                val direction = args.optString("direction", "down")
                if (direction !in listOf("up", "down")) return "Direction must be up or down."
                val root = focusedRoot(service) ?: return "No accessible app window is focused."
                val nodes = ArrayDeque<AccessibilityNodeInfo>()
                nodes.add(root)
                var moved = false
                var count = 0
                while (nodes.isNotEmpty() && count++ < 250 && !moved) {
                    val node = nodes.removeFirst()
                    if (node.isScrollable && node.isVisibleToUser) {
                        moved = node.performAction(if (direction == "down")
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    }
                    if (!moved) for (i in 0 until minOf(node.childCount, 50)) {
                        node.getChild(i)?.let(nodes::addLast)
                    }
                    node.recycle()
                }
                if (moved) "Scrolled $direction." else "No scrollable area was found."
            }
            else -> "Unsupported phone action: $name"
        }
    }

    private fun uiTree(service: SkydiveWindows): String {
        val root = focusedRoot(service) ?: return """{"nodes":[]}"""
        val out = org.json.JSONArray()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String>>()
        queue.add(root to "0")
        var count = 0
        while (queue.isNotEmpty() && count++ < 220) {
            val (node, id) = queue.removeFirst()
            if (node.isVisibleToUser && !node.isPassword && !SkydiveEditor.sensitive(node.inputType)) {
                val bounds = Rect(); node.getBoundsInScreen(bounds)
                out.put(JSONObject().put("node_id",id)
                    .put("text",(node.text ?: "").toString().take(240))
                    .put("desc",(node.contentDescription ?: "").toString().take(240))
                    .put("class",node.className?.toString().orEmpty())
                    .put("clickable",node.isClickable).put("editable",node.isEditable)
                    .put("bounds",JSONObject().put("left",bounds.left).put("top",bounds.top)
                        .put("right",bounds.right).put("bottom",bounds.bottom)))
            }
            if (!node.isPassword && !SkydiveEditor.sensitive(node.inputType)) for (i in 0 until minOf(node.childCount,40)) node.getChild(i)?.let { queue.addLast(it to "$id.$i") }
            node.recycle()
        }
        return JSONObject().put("nodes",out).toString()
    }

    private fun findNode(service: SkydiveWindows, id: String): AccessibilityNodeInfo? {
        if (!id.matches(Regex("0(\\.[0-9]+)*"))) return null
        var node = focusedRoot(service) ?: return null
        val parts = id.split(".").drop(1)
        for (part in parts) {
            val index = part.toIntOrNull() ?: run { node.recycle(); return null }
            val child = node.getChild(index)
            node.recycle()
            node = child ?: return null
        }
        return node
    }

    private fun focusedRoot(service: SkydiveWindows): AccessibilityNodeInfo? =
        runCatching { service.windows.firstOrNull { it.isFocused }?.root }.getOrNull()

    private fun readScreen(service: SkydiveWindows): String {
        val root = focusedRoot(service) ?: return "No accessible app window is focused."
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val output = StringBuilder()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count++ < 250 && output.length < 5000) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && !node.isPassword && !SkydiveEditor.sensitive(node.inputType)) {
                val value = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
                if (value.isNotEmpty() && value !in output.toString().lines())
                    output.append(value.take(300)).append('\n')
            }
            for (i in 0 until minOf(node.childCount, 50)) node.getChild(i)?.let(queue::addLast)
            node.recycle()
        }
        return output.toString().trim().ifEmpty { "No readable screen text is exposed by this app." }
    }
}
