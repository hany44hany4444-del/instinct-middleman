package com.instinct.middleman.shizuku

import android.content.Context
import android.util.Base64

/**
 * A second screen, the only kind ADB is allowed to make.
 *
 * Android refuses a real `VirtualDisplay` to the shell identity (it wants
 * ADD_TRUSTED_DISPLAY, a signature permission), so this uses the same route a
 * developer uses from a computer: the `overlay_display_devices` secure setting
 * makes the system create a simulated secondary display, and apps are started on
 * it with `am start --display`. The system also draws that display as a window on
 * the phone's own screen, which is why it is called a second screen here and
 * never a hidden one.
 */
object SecondaryDisplay {

    private const val SETTING = "overlay_display_devices"

    /** PNG pieces waiting to be fetched, keyed by the id handed to the caller. */
    private val shots = HashMap<String, ByteArray>()

    class Failure(val arabic: String) : Exception(arabic)

    fun open(context: Context, component: String, width: Int, height: Int, dpi: Int): Int {
        val spec = "${width}x${height}/$dpi"
        val set = ShizukuClient.execText(
            context, listOf("settings", "put", "global", SETTING, spec)
        ) ?: throw Failure(notReady(context))

        if (set.startsWith("exit=")) {
            throw Failure("الشركة المصنّعة (أوبو) رفضت إنشاء شاشة تانية: $set")
        }

        val id = waitForDisplay(context)
        if (id <= 0) {
            ShizukuClient.execText(context, listOf("settings", "put", "global", SETTING, "none"))
            throw Failure("الشاشة التانية ما ظهرتش بعد الإعداد — الجهاز ده مش بيدعمها")
        }

        val start = ShizukuClient.execText(
            context, listOf("am", "start", "--display", id.toString(), "-n", component)
        ) ?: throw Failure(notReady(context))
        if (start.contains("Error") || start.contains("Exception")) {
            throw Failure("الشاشة اتفتحت (رقم $id) بس البرنامج مش عايز يشتغل عليها: $start")
        }
        return id
    }

    fun close(context: Context): String {
        val out = ShizukuClient.execText(
            context, listOf("settings", "put", "global", SETTING, "none")
        ) ?: throw Failure(notReady(context))
        shots.clear()
        return out
    }

    /** Display ids the system currently knows about, the phone's own screen included. */
    fun list(context: Context): List<Int> {
        val dump = ShizukuClient.execText(context, listOf("dumpsys", "display"))
            ?: throw Failure(notReady(context))
        return ids(dump)
    }

    private fun ids(dump: String): List<Int> {
        val found = sortedSetOf<Int>()
        Regex("mDisplayId=(\\d+)").findAll(dump).forEach { found.add(it.groupValues[1].toInt()) }
        Regex("uniqueId '([^']+)'").findAll(dump).forEach { match ->
            val raw = match.groupValues[1]
            Regex("(\\d+)$").find(raw)?.let { found.add(it.groupValues[1].toInt()) }
        }
        return found.toList()
    }

    private fun waitForDisplay(context: Context): Int {
        val before = runCatching { list(context) }.getOrDefault(listOf(0)).maxOrNull() ?: 0
        repeat(12) {
            Thread.sleep(500)
            val now = runCatching { list(context) }.getOrDefault(listOf(before))
            val newest = now.maxOrNull() ?: 0
            if (newest > before) return newest
        }
        return 0
    }

    /** Captures one display and keeps the PNG for chunked pickup. */
    fun shot(context: Context, displayId: Int): Pair<String, Int> {
        val bytes = ShizukuClient.execBytes(
            context, listOf("screencap", "-p", "-d", displayId.toString())
        ) ?: throw Failure(notReady(context))
        if (bytes.size < 8 || bytes[0] != 0x89.toByte() || bytes[1] != 'P'.code.toByte()) {
            throw Failure("مش قادر أصوّر الشاشة رقم $displayId — الجهاز رفض")
        }
        val id = java.util.UUID.randomUUID().toString().take(10)
        synchronized(shots) { shots[id] = bytes }
        return id to chunkCount(bytes.size)
    }

    fun chunk(shotId: String, index: Int): String {
        val bytes = synchronized(shots) { shots[shotId] }
            ?: throw Failure("الصورة دي مش موجودة — خدها من الأول")
        if (index < 0 || index >= chunkCount(bytes.size)) {
            throw Failure("جزء غلط: $index")
        }
        val from = index * CHUNK
        val to = minOf(bytes.size, from + CHUNK)
        return Base64.encodeToString(bytes.copyOfRange(from, to), Base64.NO_WRAP)
    }

    fun forget(shotId: String) {
        synchronized(shots) { shots.remove(shotId) }
    }

    fun chunkCount(size: Int): Int = (size + CHUNK - 1) / CHUNK

    private const val CHUNK = 12 * 1024

    private fun notReady(context: Context): String = ShizukuClient.status(context).message()
}
