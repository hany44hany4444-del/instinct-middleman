package com.instinct.middleman.notify

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.core.State
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps the last few hundred notifications in memory so the paired client can
 * ask "what came in since ...". Nothing is written to disk and nothing is sent
 * anywhere except the paired client, when it subscribed.
 */
class NotificationRelayService : NotificationListenerService() {

    private val buffer = ArrayDeque<JSONObject>()

    override fun onListenerConnected() {
        instance = this
        State.changed()
    }

    override fun onListenerDisconnected() {
        instance = null
        State.changed()
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbnSafe = sbn ?: return
        val record = toRecord(sbnSafe)
        synchronized(buffer) {
            buffer.addLast(record)
            while (buffer.size > MAX_KEPT) buffer.removeFirst()
        }
        BridgeService.broadcastEvent(JSONObject().put("event", "notification").put("data", record))
    }

    fun recent(sinceMs: Long, limit: Int): JSONArray {
        val out = JSONArray()
        val capped = limit.coerceIn(1, 200)
        synchronized(buffer) {
            for (i in buffer.indices.reversed()) {
                if (out.length() >= capped) break
                val item = buffer[i]
                if (item.optLong("time", 0L) < sinceMs) continue
                out.put(item)
            }
        }
        return out
    }

    fun dismiss(key: String): Boolean = runCatching { cancelNotification(key) }.isSuccess

    private fun toRecord(sbn: StatusBarNotification): JSONObject {
        val extras = sbn.notification?.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras?.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString() ?: ""
        return JSONObject()
            .put("key", sbn.key)
            .put("package", sbn.packageName)
            .put("title", title)
            .put("text", text)
            .put("time", sbn.postTime)
            .put("ongoing", sbn.isOngoing)
    }

    companion object {
        private const val MAX_KEPT = 300

        @Volatile
        var instance: NotificationRelayService? = null
            private set
    }
}
