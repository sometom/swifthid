package com.example.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HidReportCodecTest {

    @Test
    fun `encodeMouseReport formats 5-byte report protocol payload with AC Pan`() {
        val report = HidReportAccumulator.encodeMouseReport(
            buttons = HidMouseDescriptor.BUTTON_LEFT or HidMouseDescriptor.BUTTON_RIGHT,
            dx = 12,
            dy = -8,
            wheel = -3,
            pan = 4,
            bootMode = false
        )
        assertArrayEquals(
            byteArrayOf(0x03, 12, (-8).toByte(), (-3).toByte(), 4),
            report
        )
    }

    @Test
    fun `encodeMouseReport formats 3-byte boot protocol payload`() {
        val report = HidReportAccumulator.encodeMouseReport(
            buttons = HidMouseDescriptor.BUTTON_LEFT,
            dx = 150,
            dy = -200,
            wheel = 5,
            pan = 2,
            bootMode = true
        )
        assertArrayEquals(
            byteArrayOf(0x01, 127, (-127).toByte()),
            report
        )
    }

    @Test
    fun `encodeConsumerReport encodes volume up, volume down, and play pause bits`() {
        assertArrayEquals(
            byteArrayOf(0x01),
            HidReportAccumulator.encodeConsumerReport(HidMouseDescriptor.CONSUMER_VOLUME_UP)
        )
        assertArrayEquals(
            byteArrayOf(0x02),
            HidReportAccumulator.encodeConsumerReport(HidMouseDescriptor.CONSUMER_VOLUME_DOWN)
        )
        assertArrayEquals(
            byteArrayOf(0x04),
            HidReportAccumulator.encodeConsumerReport(HidMouseDescriptor.CONSUMER_PLAY_PAUSE)
        )
        assertArrayEquals(
            byteArrayOf(0x07),
            HidReportAccumulator.encodeConsumerReport(0xFF)
        )
        assertArrayEquals(
            byteArrayOf(0x00),
            HidReportAccumulator.encodeConsumerReport(HidMouseDescriptor.CONSUMER_NONE)
        )
    }

    @Test
    fun `accumulator preserves sub-pixel fractional deltas`() {
        val accumulator = HidReportAccumulator()
        assertEquals(0 to 0, accumulator.consumeMove(0.4f, -0.4f))
        assertEquals(0 to 0, accumulator.consumeMove(0.4f, -0.4f))
        assertEquals(1 to -1, accumulator.consumeMove(0.4f, -0.4f))
        assertEquals(0 to 0, accumulator.consumeMove(0.2f, -0.2f))
    }

    @Test
    fun `buildChunkedMouseReports splits large motion into 127-bounded steps`() {
        val reports = HidReportAccumulator.buildChunkedMouseReports(
            buttons = HidMouseDescriptor.BUTTON_LEFT,
            dx = 300,
            dy = -140,
            wheel = 0,
            pan = 0,
            bootMode = false
        )
        assertEquals(3, reports.size)
        assertArrayEquals(byteArrayOf(0x01, 127, (-127).toByte(), 0, 0), reports[0])
        assertArrayEquals(byteArrayOf(0x01, 127, (-13).toByte(), 0, 0), reports[1])
        assertArrayEquals(byteArrayOf(0x01, 46, 0, 0, 0), reports[2])
    }

    @Test
    fun `zero-allocation step accumulator and in-place encoder match report format`() {
        val accumulator = HidReportAccumulator()
        assertEquals(false, accumulator.consumeMoveStep(0.3f, 0.3f))
        assertEquals(true, accumulator.consumeMoveStep(0.8f, -1.4f))
        assertEquals(1, accumulator.consumedX)
        assertEquals(-1, accumulator.consumedY)

        val buf5 = ByteArray(5)
        HidReportAccumulator.encodeMouseReportInto(
            out = buf5,
            buttons = HidMouseDescriptor.BUTTON_RIGHT,
            dx = accumulator.consumedX,
            dy = accumulator.consumedY,
            wheel = -2,
            pan = 1,
            bootMode = false
        )
        assertArrayEquals(byteArrayOf(0x02, 1, (-1).toByte(), (-2).toByte(), 1), buf5)
    }
}
