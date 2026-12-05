package com.example.hid

import kotlin.math.roundToInt
import kotlin.math.truncate

/**
 * Encodes mouse button state, pointer deltas, vertical/horizontal scroll deltas, and consumer
 * control volume packets into valid HID payloads while preserving sub-pixel remainders.
 */
class HidReportAccumulator {
    private var remX = 0f
    private var remY = 0f
    private var remWheel = 0f
    private var remPan = 0f

    fun reset() {
        remX = 0f
        remY = 0f
        remWheel = 0f
        remPan = 0f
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

    fun consumeScroll(dWheel: Float, dPan: Float = 0f): Pair<Int, Int> {
        val totalW = dWheel + remWheel
        val totalP = dPan + remPan
        val intW = totalW.roundToInt()
        val intP = totalP.roundToInt()
        remWheel = totalW - intW
        remPan = totalP - intP
        return intW to intP
    }

    companion object {
        private const val MAX_DELTA = 127

        fun encodeMouseReport(
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            pan: Int = 0,
            bootMode: Boolean = false
        ): ByteArray {
            val btnByte = (buttons and 0x07).toByte()
            val cx = dx.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            val cy = dy.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            return if (bootMode) {
                byteArrayOf(btnByte, cx, cy)
            } else {
                val cw = wheel.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
                val cp = pan.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
                byteArrayOf(btnByte, cx, cy, cw, cp)
            }
        }

        fun encodeConsumerReport(consumerMask: Int): ByteArray {
            return byteArrayOf((consumerMask and 0x07).toByte())
        }

        /**
         * Splits large movement or scroll deltas (>127) into sequential clamped HID reports
         * so fast flick gestures never truncate cursor travel.
         */
        fun buildChunkedMouseReports(
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            pan: Int = 0,
            bootMode: Boolean = false
        ): List<ByteArray> {
            if (dx == 0 && dy == 0 && wheel == 0 && pan == 0) {
                return listOf(encodeMouseReport(buttons, 0, 0, 0, 0, bootMode))
            }

            val reports = mutableListOf<ByteArray>()
            var rx = dx
            var ry = dy
            var rw = wheel
            var rp = pan

            while (rx != 0 || ry != 0 || rw != 0 || rp != 0) {
                val stepX = rx.coerceIn(-MAX_DELTA, MAX_DELTA)
                val stepY = ry.coerceIn(-MAX_DELTA, MAX_DELTA)
                val stepW = rw.coerceIn(-MAX_DELTA, MAX_DELTA)
                val stepP = rp.coerceIn(-MAX_DELTA, MAX_DELTA)
                reports.add(encodeMouseReport(buttons, stepX, stepY, stepW, stepP, bootMode))
                rx -= stepX
                ry -= stepY
                rw -= stepW
                rp -= stepP
            }
            return reports
        }
    }
}
