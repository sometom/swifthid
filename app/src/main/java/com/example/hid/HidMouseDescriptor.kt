package com.example.hid

/**
 * Combined Bluetooth HID Report Descriptor (SUBCLASS1_MOUSE) for Windows 10/11 & Android:
 *
 * - Report ID 1 (5 bytes):
 *   Byte 0: Buttons bitmask (bit 0 = Left, bit 1 = Right, bit 2 = Middle)
 *   Byte 1: Relative X (-127..127)
 *   Byte 2: Relative Y (-127..127)
 *   Byte 3: Vertical Wheel (-127..127)
 *   Byte 4: Horizontal Scroll AC Pan (-127..127)
 *
 * - Report ID 2 (1 byte):
 *   Bit 0: Volume Increment (0xE9)
 *   Bit 1: Volume Decrement (0xEA)
 *   Bit 2: Play/Pause (0xCD)
 *   Bits 3..7: Constant padding
 */
object HidMouseDescriptor {
    const val REPORT_ID_BOOT = 0
    const val REPORT_ID_MOUSE = 1
    const val REPORT_ID_CONSUMER = 2

    const val BUTTON_LEFT = 0x01
    const val BUTTON_RIGHT = 0x02
    const val BUTTON_MIDDLE = 0x04

    const val CONSUMER_NONE = 0x00
    const val CONSUMER_VOLUME_UP = 0x01
    const val CONSUMER_VOLUME_DOWN = 0x02
    const val CONSUMER_PLAY_PAUSE = 0x04

    const val PROTOCOL_BOOT_MODE = 0x00
    const val PROTOCOL_REPORT_MODE = 0x01

    val REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        // Collection 1: Mouse (Report ID = 1)
        0x05.toByte(), 0x01.toByte(), // Usage Page (Generic Desktop)
        0x09.toByte(), 0x02.toByte(), // Usage (Mouse)
        0xA1.toByte(), 0x01.toByte(), // Collection (Application)
        0x85.toByte(), 0x01.toByte(), //   Report ID (1)
        0x09.toByte(), 0x01.toByte(), //   Usage (Pointer)
        0xA1.toByte(), 0x00.toByte(), //   Collection (Physical)

        // Buttons (3 bits + 5 padding bits)
        0x05.toByte(), 0x09.toByte(), //     Usage Page (Button)
        0x19.toByte(), 0x01.toByte(), //     Usage Minimum (Button 1)
        0x29.toByte(), 0x03.toByte(), //     Usage Maximum (Button 3)
        0x15.toByte(), 0x00.toByte(), //     Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(), //     Logical Maximum (1)
        0x75.toByte(), 0x01.toByte(), //     Report Size (1)
        0x95.toByte(), 0x03.toByte(), //     Report Count (3)
        0x81.toByte(), 0x02.toByte(), //     Input (Data, Var, Abs)
        0x75.toByte(), 0x05.toByte(), //     Report Size (5)
        0x95.toByte(), 0x01.toByte(), //     Report Count (1)
        0x81.toByte(), 0x03.toByte(), //     Input (Const, Var, Abs)

        // X, Y, Vertical Wheel
        0x05.toByte(), 0x01.toByte(), //     Usage Page (Generic Desktop)
        0x09.toByte(), 0x30.toByte(), //     Usage (X)
        0x09.toByte(), 0x31.toByte(), //     Usage (Y)
        0x09.toByte(), 0x38.toByte(), //     Usage (Wheel)
        0x15.toByte(), 0x81.toByte(), //     Logical Minimum (-127)
        0x25.toByte(), 0x7F.toByte(), //     Logical Maximum (127)
        0x75.toByte(), 0x08.toByte(), //     Report Size (8)
        0x95.toByte(), 0x03.toByte(), //     Report Count (3)
        0x81.toByte(), 0x06.toByte(), //     Input (Data, Var, Rel)

        // Horizontal Scroll (Consumer Page AC Pan)
        0x05.toByte(), 0x0C.toByte(), //     Usage Page (Consumer)
        0x0A.toByte(), 0x38.toByte(), 0x02.toByte(), // Usage (AC Pan)
        0x15.toByte(), 0x81.toByte(), //     Logical Minimum (-127)
        0x25.toByte(), 0x7F.toByte(), //     Logical Maximum (127)
        0x75.toByte(), 0x08.toByte(), //     Report Size (8)
        0x95.toByte(), 0x01.toByte(), //     Report Count (1)
        0x81.toByte(), 0x06.toByte(), //     Input (Data, Var, Rel)

        0xC0.toByte(),                //   End Collection (Physical)
        0xC0.toByte(),                // End Collection (Application)

        // Collection 2: Consumer Control Volume & Media Keys (Report ID = 2)
        0x05.toByte(), 0x0C.toByte(), // Usage Page (Consumer)
        0x09.toByte(), 0x01.toByte(), // Usage (Consumer Control)
        0xA1.toByte(), 0x01.toByte(), // Collection (Application)
        0x85.toByte(), 0x02.toByte(), //   Report ID (2)
        0x15.toByte(), 0x00.toByte(), //   Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(), //   Logical Maximum (1)
        0x75.toByte(), 0x01.toByte(), //   Report Size (1)
        0x95.toByte(), 0x03.toByte(), //   Report Count (3)
        0x09.toByte(), 0xE9.toByte(), //   Usage (Volume Increment)
        0x09.toByte(), 0xEA.toByte(), //   Usage (Volume Decrement)
        0x09.toByte(), 0xCD.toByte(), //   Usage (Play/Pause)
        0x81.toByte(), 0x02.toByte(), //   Input (Data, Var, Abs)
        0x75.toByte(), 0x05.toByte(), //   Report Size (5)
        0x95.toByte(), 0x01.toByte(), //   Report Count (1)
        0x81.toByte(), 0x03.toByte(), //   Input (Const, Var, Abs)
        0xC0.toByte()                 // End Collection (Application)
    )
}
