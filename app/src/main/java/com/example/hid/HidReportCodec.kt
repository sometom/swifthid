package com.example.hid

import kotlin.math.roundToInt
import kotlin.math.truncate

/**
 * Encodes mouse button state, pointer deltas, and scroll deltas into valid HID payloads.
 * Preserves fractional sub-pixel remainders across frames so slow precision gestures remain smooth.
 */
class HidReportAccumulator {
    private var remX = 0f
    private var remY = 0f
    private var remWheel = 0f

    fun reset() {
        remX = 0f
        remY = 0f
        remWheel = 0f
    }

    fun consumeMove(dx: Float, dy: Float): Pair<Int, Int> {
        val totalX = dx + remX
        val totalY = dy + remY
        val intX = truncate(totalX).toInt()
        val intY = truncate(totalY).toInt()
        remX = totalX - intX
        remY = totalY - intY
        return intX to intY
    }

    fun consumeScroll(dWheel: Float): Int {
        val totalW = dWheel + remWheel
        val intW = totalW.roundToInt()
        remWheel = totalW - intW
        return intW
    }

    companion object {
        private const val MAX_DELTA = 127

        fun encodeReport(
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            bootMode: Boolean = false
        ): ByteArray {
            val btnByte = (buttons and 0x07).toByte()
            val cx = dx.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            val cy = dy.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            return if (bootMode) {
                byteArrayOf(btnByte, cx, cy)
            } else {
                val cw = wheel.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
                byteArrayOf(btnByte, cx, cy, cw)
            }
        }

        /**
         * Splits large movement or scroll deltas (>127) into sequential clamped HID reports
         * so fast flick gestures never truncate cursor travel.
         */
        fun buildChunkedReports(
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            bootMode: Boolean = false
        ): List<ByteArray> {
            if (dx == 0 && dy == 0 && wheel == 0) {
                return listOf(encodeReport(buttons, 0, 0, 0, bootMode))
            }

            val reports = mutableListOf<ByteArray>()
            var rx = dx
            var ry = dy
            var rw = wheel

            while (rx != 0 || ry != 0 || rw != 0) {
                val stepX = rx.coerceIn(-MAX_DELTA, MAX_DELTA)
                val stepY = ry.coerceIn(-MAX_DELTA, MAX_DELTA)
                val stepW = rw.coerceIn(-MAX_DELTA, MAX_DELTA)
                reports.add(encodeReport(buttons, stepX, stepY, stepW, bootMode))
                rx -= stepX
                ry -= stepY
                rw -= stepW
            }
            return reports
        }
    }
}
