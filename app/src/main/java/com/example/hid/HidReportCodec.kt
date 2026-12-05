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

    var consumedX: Int = 0
        private set
    var consumedY: Int = 0
        private set
    var consumedWheel: Int = 0
        private set
    var consumedPan: Int = 0
        private set

    fun reset() {
        remX = 0f
        remY = 0f
        remWheel = 0f
        remPan = 0f
        consumedX = 0
        consumedY = 0
        consumedWheel = 0
        consumedPan = 0
    }

    fun consumeMoveStep(dx: Float, dy: Float): Boolean {
        val totalX = dx + remX
        val totalY = dy + remY
        val intX = truncate(totalX).toInt()
        val intY = truncate(totalY).toInt()
        remX = totalX - intX
        remY = totalY - intY
        consumedX = intX
        consumedY = intY
        return intX != 0 || intY != 0
    }

    fun consumeScrollStep(dWheel: Float, dPan: Float = 0f): Boolean {
        val totalW = dWheel + remWheel
        val totalP = dPan + remPan
        val intW = totalW.roundToInt()
        val intP = totalP.roundToInt()
        remWheel = totalW - intW
        remPan = totalP - intP
        consumedWheel = intW
        consumedPan = intP
        return intW != 0 || intP != 0
    }

    fun consumeMove(dx: Float, dy: Float): Pair<Int, Int> {
        consumeMoveStep(dx, dy)
        return consumedX to consumedY
    }

    fun consumeScroll(dWheel: Float, dPan: Float = 0f): Pair<Int, Int> {
        consumeScrollStep(dWheel, dPan)
        return consumedWheel to consumedPan
    }

    companion object {
        const val MAX_DELTA = 127

        fun encodeMouseReportInto(
            out: ByteArray,
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            pan: Int = 0,
            bootMode: Boolean = false
        ) {
            out[0] = (buttons and 0x07).toByte()
            out[1] = dx.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            out[2] = dy.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            if (!bootMode && out.size >= 5) {
                out[3] = wheel.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
                out[4] = pan.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            }
        }

        fun encodeConsumerReportInto(out: ByteArray, consumerMask: Int) {
            out[0] = (consumerMask and 0x07).toByte()
        }

        fun encodeMouseReport(
            buttons: Int,
            dx: Int,
            dy: Int,
            wheel: Int,
            pan: Int = 0,
            bootMode: Boolean = false
        ): ByteArray {
            val out = ByteArray(if (bootMode) 3 else 5)
            encodeMouseReportInto(out, buttons, dx, dy, wheel, pan, bootMode)
            return out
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
