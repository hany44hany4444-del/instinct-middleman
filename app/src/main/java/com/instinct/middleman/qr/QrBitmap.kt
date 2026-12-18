package com.instinct.middleman.qr

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Draws a QR grid as a bitmap with the four-module quiet zone scanners expect.
 * Nothing here leaves the phone: the code is drawn, not uploaded.
 */
object QrBitmap {

    fun render(grid: Array<BooleanArray>, pixels: Int = 720): Bitmap {
        val modules = grid.size
        val quiet = 4
        val total = modules + quiet * 2
        val scale = maxOf(2, pixels / total)
        val side = total * scale
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (y in 0 until modules) {
            for (x in 0 until modules) {
                if (!grid[y][x]) continue
                val left = (x + quiet) * scale
                val top = (y + quiet) * scale
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        bitmap.setPixel(left + dx, top + dy, Color.BLACK)
                    }
                }
            }
        }
        return bitmap
    }
}
