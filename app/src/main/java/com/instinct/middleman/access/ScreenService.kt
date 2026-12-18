package com.instinct.middleman.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.instinct.middleman.core.CommandException
import com.instinct.middleman.core.State
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads the screen and performs actions on it. Two hard limits live here:
 * password fields are never returned as text, and there is no screenshot API in
 * this class at all.
 */
class ScreenService : AccessibilityService() {

    private val refs = ArrayList<AccessibilityNodeInfo>()

    @Volatile
    var lastPackage: String = ""
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        State.changed()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrEmpty()) lastPackage = pkg
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        releaseRefs()
        State.changed()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        releaseRefs()
        State.changed()
        super.onDestroy()
    }

    // ---------- reading ----------

    @Synchronized
    fun snapshot(maxDepth: Int, maxNodes: Int): JSONObject {
        val root = rootInActiveWindow ?: throw CommandException("no active window")
        releaseRefs()
        val depth = maxDepth.coerceIn(1, 30)
        val budget = intArrayOf(maxNodes.coerceIn(10, 1500))
        val tree = describe(root, 0, depth, budget)
        return JSONObject()
            .put("package", root.packageName?.toString() ?: "")
            .put("root", tree)
            .put("truncated", budget[0] <= 0)
            .put("nodeCount", refs.size)
    }

    fun currentPackage(): String = lastPackage

    private fun describe(
        node: AccessibilityNodeInfo,
        depth: Int,
        maxDepth: Int,
        budget: IntArray
    ): JSONObject {
        val ref = "n" + refs.size
        refs.add(node)
        budget[0] = budget[0] - 1

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val obj = JSONObject()
        obj.put("ref", ref)
        obj.put("class", node.className?.toString() ?: "")
        obj.put("id", node.viewIdResourceName ?: "")
        obj.put("text", if (node.isPassword) REDACTED else (node.text?.toString() ?: ""))
        obj.put("desc", node.contentDescription?.toString() ?: "")
        obj.put("bounds", JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom))
        obj.put("clickable", node.isClickable)
        obj.put("editable", node.isEditable)
        obj.put("scrollable", node.isScrollable)
        obj.put("checkable", node.isCheckable)
        obj.put("checked", node.isChecked)
        obj.put("enabled", node.isEnabled)
        obj.put("focused", node.isFocused)
        obj.put("password", node.isPassword)

        val children = JSONArray()
        if (depth < maxDepth && budget[0] > 0) {
            for (i in 0 until node.childCount) {
                if (budget[0] <= 0) break
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                children.put(describe(child, depth + 1, maxDepth, budget))
            }
        }
        obj.put("children", children)
        return obj
    }

    // ---------- acting ----------

    fun tap(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return gesture(path, durationMs)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return gesture(path, durationMs)
    }

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(1L, 60_000L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val latch = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                done.set(true)
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                done.set(false)
                latch.countDown()
            }
        }
        if (!dispatchGesture(gesture, callback, null)) return false
        latch.await(4, TimeUnit.SECONDS)
        return done.get()
    }

    @Synchronized
    fun clickNode(ref: String): Boolean {
        val node = nodeFor(ref)
        var current: AccessibilityNodeInfo? = node
        var guard = 0
        while (current != null && guard < 8) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            guard++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tap(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
        }
        return false
    }

    @Synchronized
    fun setTextNode(ref: String, text: String): Boolean {
        val node = nodeFor(ref)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            tap(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
            Thread.sleep(250)
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            return focused?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) ?: false
        }
        return false
    }

    @Synchronized
    fun scrollNode(ref: String?, forward: Boolean): Boolean {
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val start: AccessibilityNodeInfo? = if (ref == null) rootInActiveWindow else runCatching { nodeFor(ref) }.getOrNull()
        var node: AccessibilityNodeInfo? = start
        var guard = 0
        while (node != null && guard < 12) {
            if (node.isScrollable && node.performAction(action)) return true
            node = node.parent
            guard++
        }
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        val top = metrics.heightPixels * 0.30f
        val bottom = metrics.heightPixels * 0.70f
        return if (forward) {
            swipe(cx, bottom, cx, top, 300L)
        } else {
            swipe(cx, top, cx, bottom, 300L)
        }
    }

    fun globalAction(name: String): Boolean {
        val action = when (name) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> throw CommandException("unknown global action '$name'")
        }
        return performGlobalAction(action)
    }

    /** Plain text of what is on screen right now, for text-level commands. */
    @Synchronized
    fun textOfScreen(): String {
        val root = rootInActiveWindow ?: throw CommandException("no active window")
        val out = StringBuilder()
        collectText(root, out, 0)
        return out.toString().take(4000)
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        if (depth > 30 || out.length > 4000) return
        val text = if (node.isPassword) "" else (node.text?.toString() ?: "")
        val desc = node.contentDescription?.toString() ?: ""
        for (value in listOf(text, desc)) {
            if (value.isNotBlank() && !out.contains(value)) {
                out.append(value).append('\n')
            }
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectText(child, out, depth + 1)
        }
    }

    /** Tap the first thing on screen whose text or description contains [needle]. */
    @Synchronized
    fun tapByText(needle: String): Boolean {
        val root = rootInActiveWindow ?: throw CommandException("no active window")
        val target = findByText(root, needle.lowercase(), 0) ?: return false
        var current: AccessibilityNodeInfo? = target
        var guard = 0
        while (current != null && guard < 8) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            current = current.parent
            guard++
        }
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return if (rect.width() > 0 && rect.height() > 0) {
            tap(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
        } else {
            false
        }
    }

    private fun findByText(node: AccessibilityNodeInfo, needle: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        if (text.contains(needle) || desc.contains(needle)) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findByText(child, needle, depth + 1)?.let { return it }
        }
        return null
    }

    /** Type into a given field, or into whatever has the input focus. */
    @Synchronized
    fun typeText(ref: String?, text: String): Boolean {
        if (ref != null) return setTextNode(ref, text)
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw CommandException("مفيش خانة مفتوحة للكتابة")
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun screenSize(): IntArray {
        val metrics = resources.displayMetrics
        return intArrayOf(metrics.widthPixels, metrics.heightPixels)
    }

    private fun nodeFor(ref: String): AccessibilityNodeInfo {
        val index = ref.removePrefix("n").toIntOrNull()
            ?: throw CommandException("bad node reference '$ref'")
        if (index < 0 || index >= refs.size) {
            throw CommandException("stale node reference '$ref'; read the screen again")
        }
        val node = refs[index]
        if (!node.refresh()) throw CommandException("node '$ref' is gone; read the screen again")
        return node
    }

    @Suppress("DEPRECATION")
    private fun releaseRefs() {
        if (Build.VERSION.SDK_INT < 33) {
            for (n in refs) runCatching { n.recycle() }
        }
        refs.clear()
    }

    companion object {
        const val REDACTED = "••••"

        @Volatile
        var instance: ScreenService? = null
            private set
    }
}
