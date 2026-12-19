package com.jinxxs.phonecat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Phone control for xs (Isaac approved 2026-12-18).
 *
 * This is the Android AccessibilityService Isaac turns on once in
 * Settings. It lets xs tap/type/scroll/read the screen in other
 * apps — the same kind of permission Siri-like helpers use.
 *
 * Privacy rules, enforced here:
 *  - Screen text is read on the phone only. Nothing in this file
 *    sends screen content anywhere; "read screen" is answered
 *    locally by OverlayService. The one exception is his own
 *    "explain this screen" eyes command: OverlayService then
 *    sends masked text (and, Android 11+, an in-memory
 *    screenshot) to Gemini — never when a password field is
 *    on screen, and settings can switch it off.
 *  - Password fields are never read and never typed into.
 *  - Dangerous taps (send/delete/pay/install…) are confirmed by
 *    OverlayService before this service is asked to tap.
 */
class XsAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No screen-content collection. xs only looks at the
        // screen when Isaac gives a phone-control command
        // ("tap …", "read screen", WhatsApp flow).
        // Usage patterns (Isaac asked 2026-12-19): window-state
        // events tell UsagePatterns which app came forward, so
        // he learns routines. Package name only — no screen
        // text, nothing leaves the phone, banking/password
        // apps excluded there, switchable in settings.
        if (instance == null) instance = this
        try {
            if (event?.eventType ==
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            ) {
                UsagePatterns.onForegroundSeen(
                    this, event.packageName?.toString())
            } else {
                UsagePatterns.confirmPending(this)
            }
        } catch (_: Exception) { }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------- primitives (called by OverlayService) ----------

    /** Visible texts on screen, passwords excluded, deduped. */
    fun readScreenTexts(limit: Int = 30): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<String>()
        collectTexts(root, out, limit)
        return out
    }

    private fun collectTexts(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        limit: Int
    ) {
        if (out.size >= limit) return
        if (node.isPassword) return // never read password fields
        if (node.isVisibleToUser) {
            val label = (node.text?.toString()?.trim()
                ?: node.contentDescription?.toString()?.trim()
                ?: "")
            if (label.length in 1..120 && label !in out) out.add(label)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectTexts(child, out, limit)
            if (out.size >= limit) return
        }
    }

    /**
     * Tap the best on-screen element matching [query] (exact text
     * first, then starts-with, then contains; clickable nodes and
     * their clickable parents preferred). Returns the tapped
     * label, or null when nothing matches.
     */
    fun clickText(query: String): String? {
        val q = query.lowercase(Locale.US).trim()
        if (q.isEmpty()) return null
        val root = rootInActiveWindow ?: return null
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, candidates)
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestLabel = ""
        for (node in candidates) {
            if (node.isPassword || !node.isVisibleToUser) continue
            val label = (node.text?.toString()
                ?: node.contentDescription?.toString() ?: "").trim()
            if (label.isEmpty()) continue
            val lower = label.lowercase(Locale.US)
            var score = when {
                lower == q -> 100
                lower.startsWith(q) -> 80
                q.startsWith(lower) && lower.length >= 3 -> 70
                lower.contains(q) -> 60
                else -> 0
            }
            if (score == 0) continue
            // Prefer real buttons over plain labels, and avoid
            // tapping the search/message box that merely contains
            // the typed query.
            if (node.isClickable) score += 15
            if (node.className?.toString()?.contains("EditText") == true) {
                score -= 40
            }
            if (score > bestScore) {
                bestScore = score
                best = node
                bestLabel = label
            }
        }
        val target = best ?: return null
        return if (clickNodeOrParent(target)) bestLabel else null
    }

    /** Tap by content description (e.g. WhatsApp "Send", "Search"). */
    fun clickDescription(description: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        val q = description.lowercase(Locale.US)
        val target = nodes.firstOrNull { node ->
            !node.isPassword && node.isVisibleToUser &&
                node.contentDescription?.toString()
                    ?.lowercase(Locale.US)?.contains(q) == true
        } ?: return false
        return clickNodeOrParent(target)
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (out.size >= 600) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, out)
            if (out.size >= 600) return
        }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable &&
                current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) return true
            current = current.parent
            hops++
        }
        // Fallback: tap the centre of the element with a gesture.
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * Type [text] into the focused field (or the first visible
     * text field). Refuses password fields — xs never enters
     * passwords, PINs or codes for Isaac.
     * Returns: "ok", "password", or "nofield".
     */
    fun typeText(text: String): String {
        val root = rootInActiveWindow ?: return "nofield"
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val field = focused?.takeIf { it.isEditable }
            ?: firstEditable(root)
            ?: return "nofield"
        if (field.isPassword) return "password"
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        val ok = field.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT, args
        )
        return if (ok) "ok" else "nofield"
    }

    private fun firstEditable(
        node: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser && !node.isPassword) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            firstEditable(child)?.let { return it }
        }
        return null
    }

    /** True when the focused field is a password field. */
    fun focusedIsPassword(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return focused?.isPassword == true
    }

    /** Scroll the screen (gesture swipe). [down] = see more below. */
    fun scroll(down: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = metrics.heightPixels * if (down) 0.75f else 0.30f
        val endY = metrics.heightPixels * if (down) 0.30f else 0.75f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** True when any visible password field is on screen.
     *  Screen vision refuses screenshots then — dots or a
     *  shown password must never reach Gemini. */
    fun hasPasswordField(): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        return nodes.any { it.isPassword && it.isVisibleToUser }
    }

    /**
     * Screenshot for "explain this screen" eyes. Android 11+
     * (API 30) accessibility takeScreenshot only — Isaac's S9
     * on Android 10 gets null and OverlayService falls back to
     * masked screen text. The bitmap lives in memory only,
     * never written to a file. Callback on a background thread.
     */
    fun takeScreenshotBitmap(onDone: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            onDone(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                { runnable -> Thread(runnable).start() },
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        var bitmap: Bitmap? = null
                        try {
                            val buffer = result.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(
                                buffer, result.colorSpace
                            )
                            bitmap = wrapped?.copy(
                                Bitmap.Config.ARGB_8888, false
                            )
                            buffer.close()
                        } catch (_: Exception) {
                            bitmap = null
                        }
                        onDone(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        onDone(null)
                    }
                }
            )
        } catch (_: Exception) {
            onDone(null)
        }
    }

    /** Package of the app currently in front, or null. */
    fun foregroundPackage(): String? =
        try { rootInActiveWindow?.packageName?.toString() }
        catch (_: Exception) { null }

    fun pressBack(): Boolean =
        performGlobalAction(GLOBAL_ACTION_BACK)

    fun pressHome(): Boolean =
        performGlobalAction(GLOBAL_ACTION_HOME)

    fun pressRecents(): Boolean =
        performGlobalAction(GLOBAL_ACTION_RECENTS)

    /** Lock the screen (Android 9+ global action). */
    fun lockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else false

    /** System screenshot (Android 9+ global action). */
    fun systemScreenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else false

    /** Open the notification shade (for clear-all). */
    fun openNotifications(): Boolean =
        performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    /** Split-screen / multi-window toggle (Android 7+). */
    fun toggleSplitScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= 24) {
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        } else false

    /** Clipboard action on the focused field:
     *  copy / paste / select_all. Password fields refused. */
    fun clipboardAction(action: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: firstEditable(root) ?: return false
        if (focused.isPassword) return false
        val code = when (action) {
            "copy" -> AccessibilityNodeInfo.ACTION_COPY
            "paste" -> AccessibilityNodeInfo.ACTION_PASTE
            "select_all" -> {
                val args = Bundle().apply {
                    putInt(
                        AccessibilityNodeInfo
                            .ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(
                        AccessibilityNodeInfo
                            .ACTION_ARGUMENT_SELECTION_END_INT,
                        focused.text?.length ?: 0)
                }
                return focused.performAction(
                    AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            }
            else -> return false
        }
        return focused.performAction(code)
    }

    companion object {
        @Volatile
        var instance: XsAccessibilityService? = null
            private set

        /** True when Isaac has switched xs phone control on. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val mine = ComponentName(
                context, XsAccessibilityService::class.java
            ).flattenToString()
            val mineShort = ComponentName(
                context, XsAccessibilityService::class.java
            ).flattenToShortString()
            return enabled.split(':').any {
                it.equals(mine, ignoreCase = true) ||
                    it.equals(mineShort, ignoreCase = true)
            }
        }
    }
}
