package com.jinxxs.phonecat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.abs

/**
 * Claude CommandFlow (2026-12-25), adapted to Bro:
 *  - runs on XsAccessibilityService (instance checked by
 *    the caller; never cached across commands),
 *  - passThrough(true) sets FLAG_NOT_TOUCHABLE on the orb
 *    window during the swipe so the orb cannot eat the
 *    gesture, restored on finish/cancel,
 *  - say() is OverlayService.say (Edge Andrew), onDone()
 *    lets the caller caption/record/back-to-idle,
 *  - command-ID guard: cancel() invalidates every pending
 *    callback, so a stale flow can neither speak nor swipe.
 *
 * Open is verified (package in front), ready-wait needs
 * stable content (splash != ready), scroll is verified by
 * shifted/replaced labels before any "Done." — no fake
 * done. Password/editable nodes are never read.
 */
class CommandFlow(
    private val s: AccessibilityService,
    private val passThrough: (Boolean) -> Unit,
    private val say: (String) -> Unit,
    private val onDone: (String) -> Unit
) {
    private val h = Handler(Looper.getMainLooper())
    private var id = 0

    private fun now() = SystemClock.elapsedRealtime()
    private fun log(m: String) {
        Log.d("BroFlow", "flow #$id t=${now()} $m")
    }

    fun cancel() {
        id++
        h.removeCallbacksAndMessages(null)
        passThrough(false)
    }

    private fun finish(line: String) {
        log("SPEAK $line")
        cancel()
        say(line)
        onDone(line)
    }

    private fun later(ms: Long, block: () -> Unit) {
        val mine = id
        h.postDelayed({ if (mine == id) block() }, ms)
    }

    private fun root(): AccessibilityNodeInfo? = try {
        s.windows
            .filter {
                it.type ==
                    AccessibilityWindowInfo.TYPE_APPLICATION
            }
            .let { w ->
                w.firstOrNull { it.isActive }
                    ?: w.maxByOrNull { it.layer }
            }
            ?.root
    } catch (_: Exception) {
        null
    }

    fun run(cmd: BroHeard.Run) {
        cancel()
        log("RUN $cmd")
        later(15000) { finish("That took too long.") }
        val pkg = cmd.app ?: root()?.packageName?.toString()
            ?: return finish("I can't see the screen.")
        if (cmd.app != null &&
            root()?.packageName?.toString() != pkg &&
            !launch(pkg, cmd.label)
        ) return
        waitFront(pkg, cmd.label, cmd.scrollUp, now() + 4000, false)
    }

    private fun launch(pkg: String, label: String): Boolean {
        val i = s.packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) {
            finish("That app isn't installed.")
            return false
        }
        s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        log("LAUNCH $label $pkg")
        return true
    }

    private fun waitFront(
        pkg: String, label: String, up: Boolean?,
        end: Long, retried: Boolean
    ) {
        if (root()?.packageName?.toString() == pkg) {
            log("FRONT")
            if (up == null) {
                finish(
                    if (label.isBlank()) "It's open."
                    else "$label is open.")
            } else {
                waitReady(pkg, label, up, emptyMap(), now())
            }
        } else if (now() < end) {
            later(150) { waitFront(pkg, label, up, end, retried) }
        } else if (!retried) {
            if (launch(pkg, label)) {
                waitFront(pkg, label, up, now() + 4000, true)
            }
        } else {
            finish(
                if (label.isBlank()) "It didn't open."
                else "$label didn't open.")
        }
    }

    // Ready = enough content, mostly the same twice.
    // Video feeds never fully settle, hence the age escape.
    private fun waitReady(
        pkg: String, label: String, up: Boolean,
        last: Map<String, Int>, start: Long
    ) {
        val cur = snapshot(pkg)
        val same = cur.keys.count { it in last }
        val age = now() - start
        when {
            cur.size >= 4 &&
                (same >= cur.size * 0.6 || age > 2500) -> {
                log("READY ${cur.size}")
                swipe(pkg, label, up, 1)
            }
            age < 5000 -> later(300) {
                waitReady(pkg, label, up, cur, start)
            }
            // Sparse tree: swipe once anyway; the verdict
            // will not claim success.
            else -> {
                log("SPARSE ${cur.size}")
                swipe(pkg, label, up, 2)
            }
        }
    }

    private fun swipe(
        pkg: String, label: String, up: Boolean, attempt: Int
    ) {
        // Orb stops eating touches for the gesture window.
        passThrough(true)
        later(100) {
            val r = root()
            if (r?.packageName?.toString() != pkg) {
                return@later finish("The app closed.")
            }
            val before = snapshot(pkg)
            val b = Rect().also { r.getBoundsInScreen(it) }
            // x=0.45: clear of the edge orb and of
            // Instagram's right-side action rail.
            val x = b.left + b.width() * 0.45f
            val from = b.top + b.height() *
                if (up) 0.30f else 0.75f
            val to = b.top + b.height() *
                if (up) 0.75f else 0.30f
            val path = Path().apply {
                moveTo(x, from); lineTo(x, to)
            }
            val g = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        path, 0, 280))
                .build()
            val mine = id
            val sent = try {
                s.dispatchGesture(
                    g, object : GestureResultCallback() {
                        override fun onCompleted(
                            d: GestureDescription?
                        ) {
                            if (mine == id) later(500) {
                                verify(
                                    pkg, label, up, attempt,
                                    before, b.height(),
                                    now() + 1200)
                            }
                        }

                        override fun onCancelled(
                            d: GestureDescription?
                        ) {
                            if (mine == id) {
                                finish("I couldn't swipe.")
                            }
                        }
                    }, h)
            } catch (_: Exception) {
                false
            }
            log("SWIPE $attempt sent=$sent x=$x $from->$to")
            if (!sent) finish("I couldn't swipe.")
        }
    }

    private fun verify(
        pkg: String, label: String, up: Boolean, attempt: Int,
        before: Map<String, Int>, height: Int, end: Long
    ) {
        val after = snapshot(pkg)
        val common = before.keys.filter { it in after }
        val shifted = common.count {
            val d = before.getValue(it) - after.getValue(it)
            (if (up) -d else d) > height * 0.15
        }
        val still = common.count {
            abs(before.getValue(it) - after.getValue(it)) <
                height * 0.02
        }
        val rich = before.size >= 4 && after.size >= 4
        val moved = rich &&
            (shifted >= 2 || common.size < before.size * 0.4)
        val notMoved = rich && still > before.size * 0.85
        log(
            "VERIFY n=${before.size}/${after.size} " +
                "shifted=$shifted still=$still")
        when {
            moved -> finish(
                if (label.isBlank()) {
                    if (up) "Scrolled up." else "Scrolled down."
                } else {
                    "$label open. " +
                        if (up) "Scrolled up."
                        else "Scrolled down."
                })
            now() < end -> later(250) {
                verify(pkg, label, up, attempt, before, height, end)
            }
            notMoved && attempt == 1 ->
                if (nodeScroll(up)) later(600) {
                    verify(
                        pkg, label, up, 2, before, height,
                        now() + 1200)
                } else swipe(pkg, label, up, 2)
            notMoved -> finish("The screen didn't move.")
            else -> finish("I swiped, but can't confirm.")
        }
    }

    private fun walk(
        n: AccessibilityNodeInfo?, depth: Int,
        f: (AccessibilityNodeInfo) -> Unit
    ) {
        if (n == null || depth > 40 || !n.isVisibleToUser) return
        f(n)
        for (i in 0 until n.childCount) {
            walk(n.getChild(i), depth + 1, f)
        }
    }

    /** Middle of the screen only, so fixed bars don't
     *  count. Never reads passwords or editable fields.
     *  Digits stripped so counters/timers can't fake a
     *  moved verdict. */
    private fun snapshot(pkg: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        val r = root()?.takeIf {
            it.packageName?.toString() == pkg
        } ?: return out
        val screen = Rect().also { r.getBoundsInScreen(it) }
        if (screen.height() <= 0) return out
        walk(r, 0) { n ->
            if (n.isPassword || n.isEditable) return@walk
            val label = "${n.text ?: ""}|" +
                "${n.contentDescription ?: ""}"
                .replace(Regex("\\d+"), "")
            val b = Rect().also { n.getBoundsInScreen(it) }
            val rel = (b.centerY() - screen.top).toFloat() /
                screen.height()
            if (label.length > 3 && rel in 0.12f..0.88f) {
                out["${n.viewIdResourceName}|$label"] = b.top
            }
        }
        return out
    }

    /** Fallback: largest tall list. Skips the stories
     *  tray (rowCount 1) and horizontal tab pager. */
    private fun nodeScroll(up: Boolean): Boolean {
        val svc = s as? XsAccessibilityService
        if (svc != null) {
            // Shared implementation with the same guards.
            val ok = svc.scrollNode(down = !up)
            log("NODE_SCROLL $ok")
            return ok
        }
        val action = if (up) {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        var best: AccessibilityNodeInfo? = null
        var area = 0L
        val screenH = s.resources.displayMetrics.heightPixels
        walk(root(), 0) { n ->
            val b = Rect().also { n.getBoundsInScreen(it) }
            val a = b.width().toLong() * b.height()
            if (n.isScrollable && b.height() > screenH / 2 &&
                a > area &&
                n.className?.toString() !=
                "androidx.viewpager.widget.ViewPager" &&
                n.collectionInfo?.rowCount != 1
            ) {
                best = n; area = a
            }
        }
        val ok = best?.performAction(action) == true
        log("NODE_SCROLL $ok ${best?.className}")
        return ok
    }
}
