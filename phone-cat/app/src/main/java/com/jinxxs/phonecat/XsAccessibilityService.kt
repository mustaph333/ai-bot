package com.jinxxs.phonecat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale
import kotlin.math.abs

/**
 * Bro phone control (accessibility service; class name kept
 * for migration so an already-enabled service stays on).
 *
 * The user turns this on once in Settings. It lets Bro tap,
 * type, scroll and read the screen in other apps.
 *
 * Privacy rules, enforced here:
 *  - Screen text is read on the phone only; "read screen"
 *    is answered locally. Nothing here sends screen content
 *    anywhere.
 *  - Password fields are never read and never typed into.
 *  - Dangerous taps (send/delete/pay/post/install) are
 *    confirmed by OverlayService before any tap.
 */
class XsAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No screen-content collection and no usage watching.
        // Bro only looks at the screen when the user gives a
        // phone-control command.
        if (instance == null) instance = this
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

    /**
     * Select the nth visible tappable labelled item (1-based),
     * in screen order. Password fields are never candidates.
     * Returns the selected label, or null.
     */
    fun clickOrdinal(index: Int): String? {
        if (index < 1) return null
        val root = rootInActiveWindow ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        val seen = mutableSetOf<String>()
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        for (node in nodes) {
            if (node.isPassword || !node.isVisibleToUser) continue
            if (!node.isClickable) continue
            val label = (node.text?.toString()
                ?: node.contentDescription?.toString() ?: "").trim()
            if (label.isEmpty()) continue
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            val key = label.lowercase(Locale.US) + "@" +
                rect.left + "," + rect.top
            if (!seen.add(key)) continue
            candidates.add(node to label)
        }
        candidates.sortWith(
            compareBy<Pair<AccessibilityNodeInfo, String>> {
                val rect = Rect()
                it.first.getBoundsInScreen(rect)
                rect.top
            }.thenBy {
                val rect = Rect()
                it.first.getBoundsInScreen(rect)
                rect.left
            }
        )
        val target = candidates.getOrNull(index - 1) ?: return null
        return if (clickNodeOrParent(target.first)) {
            target.second
        } else null
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * Type [text] into the focused field (or the first
     * visible text field). Refuses password fields — Bro
     * never enters passwords, PINs or codes.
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

    /** Scroll the screen (gesture swipe). [down] = see more
     *  below. Full centre-screen swipe (Reels needs this,
     *  not a scroll node). dispatchGesture only means
     *  "accepted" — use scrollAsync for real completion. */
    fun scroll(down: Boolean): Boolean =
        swipe(down, horizontal = false, strong = false, null)

    /** Swipe with completion callback: [done] gets true only
     *  when Android reports the gesture completed, false if
     *  cancelled/rejected. [strong] = longer, slower swipe
     *  for the retry when the screen did not move. */
    /** .13 fallback: ACTION_SCROLL on the largest visible
     *  scrollable node (Instagram feed RecyclerView). Gesture
     *  can be eaten/snap back; node scroll is deterministic.
     *  Returns true only if Android accepted the action. */
    fun scrollNode(down: Boolean): Boolean {
        val root = activeAppRoot() ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val screenH = resources.displayMetrics.heightPixels
        fun walk(n: AccessibilityNodeInfo) {
            if (n.isVisibleToUser && n.isScrollable && !n.isPassword) {
                val r = Rect(); n.getBoundsInScreen(r)
                val area = r.width().toLong() * r.height()
                // Claude guards: tall list only — skip the
                // stories tray (rowCount 1) and the
                // horizontal tab pager, either of which
                // would "scroll" the wrong thing.
                if (r.height() > screenH / 2 && area > bestArea &&
                    n.className?.toString() !=
                    "androidx.viewpager.widget.ViewPager" &&
                    n.collectionInfo?.rowCount != 1
                ) { bestArea = area; best = n }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it) }
        }
        walk(root)
        val node = best ?: return false
        return try {
            node.performAction(
                if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        } catch (_: Exception) { false }
    }

    fun scrollAsync(
        down: Boolean, horizontal: Boolean, strong: Boolean,
        done: (Boolean) -> Unit
    ) {
        if (!swipe(down, horizontal, strong, done)) done(false)
    }

    private fun swipe(
        down: Boolean, horizontal: Boolean, strong: Boolean,
        done: ((Boolean) -> Unit)?
    ): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        // Centre column, clear of the edge-snapped orb and of
        // Instagram's right-side action rail / bottom nav.
        val path = Path()
        if (horizontal) {
            val y = h * 0.52f
            val startX = w * if (down) 0.84f else 0.16f
            val endX = w * if (down) 0.16f else 0.84f
            path.moveTo(startX, y)
            path.lineTo((startX + endX) / 2f, y)
            path.lineTo(endX, y)
        } else {
            val x = w * 0.50f
            val startY = h * if (down) {
                if (strong) 0.86f else 0.78f
            } else if (strong) 0.18f else 0.26f
            val endY = h * if (down) {
                if (strong) 0.16f else 0.24f
            } else if (strong) 0.84f else 0.76f
            path.moveTo(x, startY)
            path.lineTo(x, (startY + endY) / 2f)
            path.lineTo(x, endY)
        }
        // 280ms normal / 360ms strong (was 420/520): a slow
        // drag can end as a press-and-hold or snap back in
        // Reels instead of paging. Strong keeps a little
        // more time because its path is longer, so it does
        // not fling past a Reel.
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(
                path, 0, if (strong) 300 else 220))
            .build()
        val callback = done?.let {
            object : GestureResultCallback() {
                override fun onCompleted(
                    g: GestureDescription?
                ) = it(true)
                override fun onCancelled(
                    g: GestureDescription?
                ) = it(false)
            }
        }
        return try {
            dispatchGesture(gesture, callback, null)
        } catch (_: Exception) { false }
    }

    /** Three-state scroll verdict. UNKNOWN means the
     *  accessibility tree is too sparse or the evidence is
     *  mixed — Bro must say he cannot confirm and must NOT
     *  swipe again (a second swipe could skip a Reel). */
    enum class ScrollVerdict { MOVED, NOT_MOVED, UNKNOWN }

    /** Local-only screen fingerprint: package + normalized
     *  visible labels with their vertical position. Counters
     *  and playback times are excluded/normalized so a
     *  ticking timer can never fake a MOVED verdict.
     *  Labels stay on the phone; only counts/hash are logged. */
    class ScreenFingerprint(
        val pkg: String,
        val items: List<Pair<String, Int>>
    ) {
        val labelled: Int get() = items.size
        val hash: Int get() = items.hashCode()
    }

    /**
     * Root of the active application window, optionally
     * requiring a package match. Queried fresh every call —
     * never cached (a cached root/flag is the classic
     * open-after-close failure). Falls back to
     * rootInActiveWindow when the window list is empty
     * (some OEM builds), still package-checked.
     */
    fun activeAppRoot(
        expectedPkg: String? = null
    ): AccessibilityNodeInfo? {
        val fromWindows = try {
            windows.firstOrNull {
                it.type ==
                    AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.isActive
            }?.root
        } catch (_: Exception) { null }
        val root = fromWindows ?: rootInActiveWindow
            ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (expectedPkg != null && pkg != expectedPkg) {
            return null
        }
        return root
    }

    /** Visible labelled-node count under [root] (passwords
     *  excluded, counters/times do not count as content). */
    fun labelledNodeCount(root: AccessibilityNodeInfo): Int {
        var count = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (count >= 40 || node.isPassword) return
            if (node.isVisibleToUser) {
                val label = (node.text?.toString()?.trim()
                    ?: node.contentDescription?.toString()
                        ?.trim() ?: "")
                if (label.isNotEmpty() &&
                    !isCounterOrTime(label)
                ) count++
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child)
                if (count >= 40) return
            }
        }
        walk(root)
        return count
    }

    /**
     * True only when [pkg] is the active application window
     * AND real content is on screen. A splash screen (logo,
     * almost no labelled nodes) is not "ready" — swiping or
     * tapping then is how false "done" happens.
     */
    fun isAppReady(pkg: String): Boolean {
        val root = activeAppRoot(pkg) ?: return false
        return labelledNodeCount(root) >= MIN_READY_LABELS
    }

    fun screenFingerprint(): ScreenFingerprint {
        val root = activeAppRoot()
            ?: return ScreenFingerprint("", emptyList())
        val items = mutableListOf<Pair<String, Int>>()
        collectFingerprint(root, items, 80)
        return ScreenFingerprint(
            root.packageName?.toString() ?: "", items)
    }

    private fun collectFingerprint(
        node: AccessibilityNodeInfo,
        out: MutableList<Pair<String, Int>>, limit: Int
    ) {
        if (out.size >= limit || node.isPassword) return
        if (node.isVisibleToUser) {
            val label = (node.text?.toString()?.trim()
                ?: node.contentDescription?.toString()?.trim()
                ?: "")
            if (label.isNotEmpty() && !isCounterOrTime(label)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                out.add(normalizeLabel(label) to rect.top)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectFingerprint(child, out, limit)
            if (out.size >= limit) return
        }
    }

    /**
     * Compare fingerprints from before/after one swipe.
     * MOVED: most content replaced, or matching items
     * shifted by over 15% of screen height. NOT_MOVED: a
     * rich fingerprint is essentially unchanged. UNKNOWN:
     * sparse tree, package changed, or mixed evidence.
     */
    fun scrollVerdict(
        before: ScreenFingerprint,
        after: ScreenFingerprint
    ): ScrollVerdict {
        if (before.pkg.isEmpty() || after.pkg.isEmpty() ||
            before.pkg != after.pkg
        ) return ScrollVerdict.UNKNOWN
        if (before.labelled < MIN_READY_LABELS ||
            after.labelled < MIN_READY_LABELS
        ) return ScrollVerdict.UNKNOWN
        val beforeLabels = before.items.map { it.first }
        val afterLabels = after.items.map { it.first }
        val common = beforeLabels.toSet()
            .intersect(afterLabels.toSet())
        val replaced = 1.0 - common.size.toDouble() /
            maxOf(beforeLabels.size, afterLabels.size)
        if (replaced >= 0.5) return ScrollVerdict.MOVED
        // Same items, but did they physically shift up/down?
        val screenH = resources.displayMetrics.heightPixels
            .coerceAtLeast(1)
        val shifts = common.mapNotNull { label ->
            val b = before.items.firstOrNull {
                it.first == label }?.second
            val a = after.items.firstOrNull {
                it.first == label }?.second
            if (b == null || a == null) null else abs(a - b)
        }.sorted()
        val medianShift = if (shifts.isEmpty()) 0
            else shifts[shifts.size / 2]
        if (medianShift > screenH * 0.15) {
            return ScrollVerdict.MOVED
        }
        if (replaced <= 0.2) return ScrollVerdict.NOT_MOVED
        return ScrollVerdict.UNKNOWN
    }

    /** Back-compat string signature (hash + count only). */
    fun screenSignature(): String {
        val fp = screenFingerprint()
        return if (fp.pkg.isEmpty()) ""
            else fp.hash.toString() + ":" + fp.labelled
    }

    /** Horizontal swipe. [right] = move content right-to-left
     *  to reveal the next page/panel. */
    fun scrollHorizontal(right: Boolean): Boolean =
        swipe(right, horizontal = true, strong = false, null)

    /** True when any visible password field is on screen.
     *  Dictation/edit refuse to run then. */
    fun hasPasswordField(): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        return nodes.any { it.isPassword && it.isVisibleToUser }
    }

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
        /** Labelled nodes needed before a screen counts as
         *  real content (not splash / not too sparse to
         *  judge a scroll). */
        const val MIN_READY_LABELS = 3

        private val PURE_NUMBER_OR_TIME = Regex(
            """^[\d\s.,:%/+\-]+$""")
        private val COUNTER = Regex(
            """(?i)^[\d.,]+\s*[kmb]?\s*(likes?|views?|""" +
                """comments?|shares?|followers?|following|""" +
                """posts?|reels?)?$""")
        private val RELATIVE_TIME = Regex(
            """(?i)^\d+\s*(s|sec|secs|m|min|mins|h|hr|hrs|""" +
                """d|day|days|w|week|weeks|mo|month|months|""" +
                """y|year|years)(\s+ago)?$""")
        private val CLOCK_TIME = Regex(
            """^\d{1,2}:\d{2}(:\d{2})?\s*(?i)(am|pm)?$""")

        /**
         * True for labels that change on their own without
         * any scroll: like/view counters, playback times,
         * clocks, relative times. These must never count as
         * screen content or fake a MOVED verdict.
         */
        fun isCounterOrTime(label: String): Boolean {
            val t = label.trim()
            if (t.isEmpty()) return true
            return PURE_NUMBER_OR_TIME.matches(t) ||
                COUNTER.matches(t) ||
                RELATIVE_TIME.matches(t) ||
                CLOCK_TIME.matches(t)
        }

        /** Label identity with digit runs masked, so an
         *  embedded count ("12 comments" inside a longer
         *  label, a username's numbers) cannot change the
         *  fingerprint by itself. */
        fun normalizeLabel(label: String): String =
            label.trim().lowercase(Locale.US)
                .replace(Regex("""\d+"""), "#")
                .take(40)

        @Volatile
        var instance: XsAccessibilityService? = null
            private set

        /** True when the user has switched Bro phone control on. */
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
