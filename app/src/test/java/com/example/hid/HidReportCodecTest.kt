package com.example.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HidReportCodecTest {

    @Test
    fun `encodeReport formats 4-byte report protocol payload`() {
        val report = HidReportAccumulator.encodeReport(
            buttons = HidMouseDescriptor.BUTTON_LEFT or HidMouseDescriptor.BUTTON_RIGHT,
            dx = 12,
            dy = -8,
            wheel = -3,
            bootMode = false
        )
        assertArrayEquals(
            byteArrayOf(0x03, 12, (-8).toByte(), (-3).toByte()),
            report
        )
    }

    @Test
    fun `encodeReport formats 3-byte boot protocol payload`() {
        val report = HidReportAccumulator.encodeReport(
            buttons = HidMouseDescriptor.BUTTON_LEFT,
            dx = 150,
            dy = -200,
            wheel = 5,
            bootMode = true
        )
        assertArrayEquals(
            byteArrayOf(0x01, 127, (-127).toByte()),
            report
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
    fun `buildChunkedReports splits large motion into 127-bounded steps`() {
        val reports = HidReportAccumulator.buildChunkedReports(
            buttons = HidMouseDescriptor.BUTTON_LEFT,
            dx = 300,
            dy = -140,
            wheel = 0,
            bootMode = false
        )
        assertEquals(3, reports.size)
        assertArrayEquals(byteArrayOf(0x01, 127, (-127).toByte(), 0), reports[0])
        assertArrayEquals(byteArrayOf(0x01, 127, (-13).toByte(), 0), reports[1])
        assertArrayEquals(byteArrayOf(0x01, 46, 0, 0), reports[2])
    }
}
