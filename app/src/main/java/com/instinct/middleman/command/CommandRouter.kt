package com.instinct.middleman.command

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.instinct.middleman.access.ScreenService
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.core.Arm
import com.instinct.middleman.overlay.OverlayBridge
import com.instinct.middleman.voice.AudioPlayer
import com.instinct.middleman.voice.Speaker
import com.instinct.middleman.core.CommandException
import com.instinct.middleman.core.Policy
import com.instinct.middleman.core.State
import com.instinct.middleman.notify.NotificationRelayService
import com.instinct.middleman.lock.Keyguard
import com.instinct.middleman.wake.WakeScreen
import com.instinct.middleman.wake.WorkTimeout
import com.instinct.middleman.shizuku.SecondaryDisplay
import com.instinct.middleman.shizuku.ShizukuClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * The complete command surface. Anything not listed here does not exist, which
 * is why "take a screenshot" or "record audio" cannot be requested: there is no
 * handler, no permission and no code path for them.
 */
class CommandRouter(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())

    fun dispatch(cmd: String, args: JSONObject): JSONObject {
        Policy.assertArmed()
        State.currentCommand = describe(cmd, args)
        State.lastCommandAt = System.currentTimeMillis()
        State.changed()

        return when (cmd) {
            "ping" -> JSONObject().put("pong", System.currentTimeMillis())

            "screen.dump" -> screen().snapshot(
                args.optInt("maxDepth", 12),
                args.optInt("maxNodes", 400)
            )

            "screen.current" -> {
                val s = screen()
                val size = s.screenSize()
                JSONObject()
                    .put("package", s.currentPackage())
                    .put("width", size[0])
                    .put("height", size[1])
            }

            "screen.tap" -> JSONObject().put(
                "done",
                screen().tap(
                    args.optDouble("x", 0.0).toFloat(),
                    args.optDouble("y", 0.0).toFloat(),
                    args.optLong("durationMs", 60L)
                )
            )

            "screen.longPress" -> JSONObject().put(
                "done",
                screen().tap(
                    args.optDouble("x", 0.0).toFloat(),
                    args.optDouble("y", 0.0).toFloat(),
                    args.optLong("durationMs", 800L)
                )
            )

            "screen.swipe" -> JSONObject().put(
                "done",
                screen().swipe(
                    args.optDouble("x1", 0.0).toFloat(),
                    args.optDouble("y1", 0.0).toFloat(),
                    args.optDouble("x2", 0.0).toFloat(),
                    args.optDouble("y2", 0.0).toFloat(),
                    args.optLong("durationMs", 300L)
                )
            )

            "screen.click" -> JSONObject().put("done", screen().clickNode(require(args, "ref")))

            "screen.setText" -> JSONObject().put(
                "done",
                screen().setTextNode(require(args, "ref"), args.optString("text", ""))
            )

            "screen.scroll" -> {
                val ref = if (args.has("ref")) args.optString("ref") else null
                JSONObject().put("done", screen().scrollNode(ref, args.optBoolean("forward", true)))
            }

            "screen.wait" -> {
                val ms = args.optLong("ms", 500L).coerceIn(0L, 10_000L)
                Thread.sleep(ms)
                JSONObject().put("waited", ms)
            }

            "system.global" -> JSONObject().put("done", screen().globalAction(require(args, "action")))

            // Text-level commands: what a person would say out loud.
            "ui.tap" -> {
                val label = args.optString("text", "")
                val done = if (label.isNotEmpty()) {
                    screen().tapByText(label)
                } else {
                    screen().tap(
                        args.optDouble("x", 0.0).toFloat(),
                        args.optDouble("y", 0.0).toFloat(),
                        args.optLong("durationMs", 60L)
                    )
                }
                JSONObject().put("done", done)
            }

            "ui.type" -> {
                val ref = if (args.has("ref")) args.optString("ref") else null
                JSONObject().put("done", screen().typeText(ref, args.optString("text", "")))
            }

            "ui.open" -> {
                val wanted = require(args, "app")
                val pkg = resolvePackage(wanted)
                Policy.assertPackageAllowed(pkg)
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: throw CommandException("مفيش برنامج بالاسم ده: $wanted")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                JSONObject().put("opened", pkg)
            }

            "ui.back" -> JSONObject().put("done", screen().globalAction("back"))

            "ui.home" -> JSONObject().put("done", screen().globalAction("home"))

            "screen.text" -> JSONObject().put("text", screen().textOfScreen())

            "say" -> {
                val text = args.optString("text", "")
                if (text.isEmpty()) throw CommandException("missing argument 'text'")
                OverlayBridge.showReply(text)
                Speaker.init(context)
                // The user's own switch decides, unless the command asks to speak anyway.
                Speaker.speak(text, force = args.optBoolean("speak", false))
                JSONObject().put("said", text)
            }

            // A voice clip sent in pieces from the other side. The last piece
            // answers only after it has been heard.
            "say.audio" -> {
                val id = require(args, "id")
                val index = args.optInt("index", 0)
                val total = args.optInt("total", 1)
                val data = require(args, "data")
                val played = AudioPlayer.receive(context, id, index, total, data)
                if (played == null) {
                    JSONObject().put("ok", true).put("received", index + 1).put("of", total)
                } else {
                    JSONObject()
                        .put("ok", true)
                        .put("played", true)
                        .put("ms", played.ms)
                        .put("bytes", played.bytes)
                }
            }

            "say.audio.cancel" -> {
                AudioPlayer.cleanup(args.optString("id", ""))
                JSONObject().put("ok", true)
            }

            "screen.unlock" -> {
                val result = Keyguard.request(context)
                JSONObject()
                    .put("done", result == Keyguard.DISMISSED || result == Keyguard.NO_LOCK)
                    .put("note", result)
            }

            // Wakes the screen through a full-screen notification, then tries to
            // dismiss a swipe-only keyguard. A locked phone stays locked.
            "wake.screen" -> {
                WakeScreen.wake(context)
                Thread.sleep(600)
                val result = Keyguard.request(context)
                JSONObject()
                    .put("woken", true)
                    .put("unlocked", result == Keyguard.DISMISSED || result == Keyguard.NO_LOCK)
                    .put("note", result)
            }

            "screen.timeout" -> {
                if (!WorkTimeout.canWrite(context)) {
                    JSONObject()
                        .put("done", false)
                        .put("note", "محتاج إذن تغيير إعدادات النظام — من الشاشة الرئيسية")
                } else {
                    val minutes = args.optInt("minutes", 30).coerceIn(1, 240)
                    val until = WorkTimeout.start(context, minutes)
                    JSONObject().put("done", true).put("until", until).put("minutes", minutes)
                }
            }

            "screen.timeout.restore" -> {
                WorkTimeout.restore(context)
                JSONObject().put("done", true)
            }

            // ---- Shizuku: a second screen, made the only way ADB is allowed to ----
            "shizuku.status" -> {
                val status = ShizukuClient.status(context)
                val out = JSONObject()
                for ((k, v) in status.asJson()) out.put(k, v)
                out
            }

            "display.secondary.open", "display.hidden" -> {
                val wanted = require(args, "app")
                val pkg = resolvePackage(wanted)
                Policy.assertPackageAllowed(pkg)
                val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: throw CommandException("مفيش برنامج بالاسم ده: $wanted")
                val component = launch.component
                    ?: throw CommandException("البرنامج $pkg مفيش له شاشة رئيسية")
                val width = args.optInt("width", 1280).coerceIn(320, 3840)
                val height = args.optInt("height", 720).coerceIn(320, 3840)
                val dpi = args.optInt("dpi", 240).coerceIn(120, 640)
                val id = SecondaryDisplay.open(
                    context,
                    component.packageName + "/" + component.className,
                    width,
                    height,
                    dpi
                )
                JSONObject().put("displayId", id).put("app", pkg)
            }

            "display.secondary.list" -> {
                val out = JSONArray()
                SecondaryDisplay.list(context).forEach { out.put(it) }
                JSONObject().put("displays", out)
            }

            "display.secondary.close" -> {
                SecondaryDisplay.close(context)
                JSONObject().put("done", true)
            }

            "display.secondary.shot", "display.hidden.shot" -> {
                val id = args.optInt("displayId", 0)
                val (shot, total) = SecondaryDisplay.shot(context, id)
                JSONObject()
                    .put("shot", shot)
                    .put("total", total)
                    .put("index", 0)
                    .put("data", SecondaryDisplay.chunk(shot, 0))
            }

            "display.secondary.chunk" -> {
                val shot = require(args, "shot")
                val index = args.optInt("index", 0)
                val total = args.optInt("total", -1)
                val data = SecondaryDisplay.chunk(shot, index)
                if (total > 0 && index >= total - 1) SecondaryDisplay.forget(shot)
                JSONObject().put("index", index).put("data", data)
            }

            "app.open" -> {
                val pkg = require(args, "package")
                Policy.assertPackageAllowed(pkg)
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: throw CommandException("no launchable app for '$pkg'")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                JSONObject().put("opened", pkg)
            }

            "app.list" -> listApps(args.optString("query", ""))

            "notif.list", "notify.list" -> {
                val relay = NotificationRelayService.instance
                    ?: throw CommandException("الوصول للإشعارات مش مفعّل — افتح البرنامج ونفّذ خطوة ٣")
                JSONObject().put(
                    "notifications",
                    relay.recent(args.optLong("sinceMs", 0L), args.optInt("limit", 30))
                )
            }

            "notify.dismiss" -> {
                val relay = NotificationRelayService.instance
                    ?: throw CommandException("الوصول للإشعارات مش مفعّل — افتح البرنامج ونفّذ خطوة ٣")
                JSONObject().put("done", relay.dismiss(require(args, "key")))
            }

            "dial" -> {
                val number = phoneNumber(require(args, "number"))
                val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                JSONObject().put("dialed", number)
            }

            "sms.compose" -> {
                val number = phoneNumber(require(args, "to"))
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number"))
                intent.putExtra("sms_body", args.optString("text", ""))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                JSONObject().put("composed", number)
            }

            "stop" -> {
                Arm.save(context, false)
                runCatching { com.instinct.middleman.keepalive.KeepAliveReceiver.cancel(context) }
                runCatching { com.instinct.middleman.access.ScreenService.instance?.disableSelf() }
                runCatching {
                    com.instinct.middleman.notify.NotificationRelayService.instance?.requestUnbind()
                }
                main.postDelayed({ runCatching { BridgeService.stop(context) } }, 400L)
                JSONObject().put("stopping", true)
            }

            else -> throw CommandException("unknown command '$cmd'")
        }
    }

    /** Accepts a package name or an app label the user would say out loud. */
    private fun resolvePackage(wanted: String): String {
        if (wanted.contains(".")) return wanted
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val needle = wanted.lowercase()
        for (info in context.packageManager.queryIntentActivities(intent, 0)) {
            val label = info.loadLabel(context.packageManager)?.toString() ?: ""
            if (label.lowercase().contains(needle)) {
                return info.activityInfo?.packageName ?: continue
            }
        }
        throw CommandException("مفيش برنامج اسمه '$wanted'")
    }

    private fun listApps(query: String): JSONObject {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = context.packageManager.queryIntentActivities(intent, 0)
        val needle = query.lowercase()
        val out = JSONArray()
        for (info in resolved) {
            val label = info.loadLabel(context.packageManager)?.toString() ?: ""
            val pkg = info.activityInfo?.packageName ?: ""
            if (pkg.isEmpty()) continue
            if (needle.isNotEmpty() && !label.lowercase().contains(needle) && !pkg.lowercase().contains(needle)) {
                continue
            }
            out.put(JSONObject().put("label", label).put("package", pkg))
        }
        return JSONObject().put("apps", out).put("count", out.length())
    }

    private fun phoneNumber(raw: String): String {
        val cleaned = raw.replace(" ", "").replace("-", "")
        if (!cleaned.matches(Regex("^[+*#0-9]{3,20}$"))) {
            throw CommandException("not a valid phone number")
        }
        return cleaned
    }

    private fun screen(): ScreenService = ScreenService.instance
        ?: throw CommandException("خدمة قراءة الشاشة مش مفعّلة — افتح البرنامج ونفّذ خطوة ٢")

    private fun require(args: JSONObject, name: String): String {
        val value = args.optString(name, "")
        if (value.isEmpty()) throw CommandException("missing argument '$name'")
        return value
    }

    private fun describe(cmd: String, args: JSONObject): String = when (cmd) {
        "screen.dump" -> "بقرا الشاشة"
        "screen.current" -> "بشوف البرنامج المفتوح"
        "screen.tap" -> "بدوس على الشاشة"
        "screen.longPress" -> "بدوس دوسة طويلة"
        "screen.swipe" -> "بعمل سحب على الشاشة"
        "screen.click" -> "بدوس على عنصر"
        "screen.setText" -> "بكتب في خانة"
        "screen.scroll" -> "بعمل تمرير"
        "screen.wait" -> "مستني شوية"
        "system.global" -> "بستخدم زرار النظام: " + args.optString("action", "")
        "app.open" -> "بفتح " + args.optString("package", "")
        "app.list" -> "بجيب قايمة البرامج"
        "notify.list" -> "بقرا الإشعارات"
        "notify.dismiss" -> "بقفل إشعار"
        "ui.tap" -> "بدوس على " + (args.optString("text", "").ifEmpty { "الشاشة" })
        "ui.type" -> "بكتب"
        "ui.open" -> "بفتح " + args.optString("app", "")
        "ui.back" -> "برجع"
        "ui.home" -> "بروح للشاشة الرئيسية"
        "screen.text" -> "بقرا نص الشاشة"
        "say" -> "برد صوتي (TTS)"
        "screen.unlock" -> "بفك قفل الشاشة"
        "wake.screen" -> "بصحّي الشاشة"
        "screen.timeout" -> "بطوّل مدة إطفاء الشاشة للشغل"
        "screen.timeout.restore" -> "برجّع مدة إطفاء الشاشة"
        "shizuku.status" -> "بسأل Shizuku"
        "display.secondary.open", "display.hidden" -> "بفتح شاشة تانية"
        "display.secondary.list" -> "بعرض الشاشات"
        "display.secondary.close" -> "بقفل الشاشة التانية"
        "display.secondary.shot", "display.hidden.shot" -> "بصوّر الشاشة التانية"
        "display.secondary.chunk" -> "بكمّل الصورة"
        "say.audio" -> "بشغّل رسالة صوتية"
        "say.audio.cancel" -> "بألغي الرسالة الصوتية"
        "dial" -> "بفتح لوحة الاتصال"
        "sms.compose" -> "بجهز رسالة"
        "stop" -> "إيقاف"
        else -> cmd
    }
}
