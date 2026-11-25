package com.androidremote.domain.hid

import com.androidremote.domain.model.MouseButton

/**
 * Standards-compliant USB HID 1.11 composite descriptor for native Bluetooth HID:
 * - Report ID 1: Relative Mouse (5 buttons: Left, Right, Middle, Back/X1, Forward/X2 + X + Y + Vertical Wheel)
 *   Payload length: 4 bytes [buttons, dx, dy, wheel]
 * - Report ID 2: Standard 6KRO Keyboard (8 modifier bits + reserved byte + 6 usage slots)
 *   Payload length: 8 bytes [modifiers, 0x00, k0..k5]
 */
object HidDescriptor {
    const val REPORT_ID_MOUSE: Int = 1
    const val REPORT_ID_KEYBOARD: Int = 2

    const val MOUSE_REPORT_LENGTH: Int = 4
    const val KEYBOARD_REPORT_LENGTH: Int = 8
    const val MAX_KEYBOARD_ROLLOVER: Int = 6

    const val MIN_SIGNED_AXIS: Int = -127
    const val MAX_SIGNED_AXIS: Int = 127

    const val MOUSE_BUTTON_LEFT: Int = 0x01
    const val MOUSE_BUTTON_RIGHT: Int = 0x02
    const val MOUSE_BUTTON_MIDDLE: Int = 0x04
    const val MOUSE_BUTTON_BACK: Int = 0x08
    const val MOUSE_BUTTON_FORWARD: Int = 0x10
    const val MOUSE_BUTTON_VALID_MASK: Int =
        MOUSE_BUTTON_LEFT or MOUSE_BUTTON_RIGHT or MOUSE_BUTTON_MIDDLE or MOUSE_BUTTON_BACK or MOUSE_BUTTON_FORWARD

    const val MOD_LEFT_CTRL: Int = 0x01
    const val MOD_LEFT_SHIFT: Int = 0x02
    const val MOD_LEFT_ALT: Int = 0x04
    const val MOD_LEFT_GUI: Int = 0x08
    const val MOD_RIGHT_CTRL: Int = 0x10
    const val MOD_RIGHT_SHIFT: Int = 0x20
    const val MOD_RIGHT_ALT: Int = 0x40
    const val MOD_RIGHT_GUI: Int = 0x80
    const val MOD_VALID_MASK: Int = 0xFF

    const val PROTOCOL_BOOT: Int = 0
    const val PROTOCOL_REPORT: Int = 1

    val COMPOSITE_DESCRIPTOR: ByteArray = byteArrayOf(
        // === Report ID 1: 5-Button Relative Mouse + Vertical Wheel ===
        0x05.toByte(), 0x01.toByte(),            // Usage Page (Generic Desktop)
        0x09.toByte(), 0x02.toByte(),            // Usage (Mouse)
        0xA1.toByte(), 0x01.toByte(),            // Collection (Application)
        0x85.toByte(), REPORT_ID_MOUSE.toByte(), // Report ID (1)
        0x09.toByte(), 0x01.toByte(),            //   Usage (Pointer)
        0xA1.toByte(), 0x00.toByte(),            //   Collection (Physical)
        0x05.toByte(), 0x09.toByte(),            //     Usage Page (Buttons)
        0x19.toByte(), 0x01.toByte(),            //     Usage Minimum (Button 1 - Left)
        0x29.toByte(), 0x05.toByte(),            //     Usage Maximum (Button 5 - Forward)
        0x15.toByte(), 0x00.toByte(),            //     Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(),            //     Logical Maximum (1)
        0x95.toByte(), 0x05.toByte(),            //     Report Count (5)
        0x75.toByte(), 0x01.toByte(),            //     Report Size (1)
        0x81.toByte(), 0x02.toByte(),            //     Input (Data, Variable, Absolute)
        0x95.toByte(), 0x01.toByte(),            //     Report Count (1)
        0x75.toByte(), 0x03.toByte(),            //     Report Size (3)
        0x81.toByte(), 0x01.toByte(),            //     Input (Constant) - 3 padding bits
        0x05.toByte(), 0x01.toByte(),            //     Usage Page (Generic Desktop)
        0x09.toByte(), 0x30.toByte(),            //     Usage (X)
        0x09.toByte(), 0x31.toByte(),            //     Usage (Y)
        0x09.toByte(), 0x38.toByte(),            //     Usage (Wheel)
        0x15.toByte(), 0x81.toByte(),            //     Logical Minimum (-127)
        0x25.toByte(), 0x7F.toByte(),            //     Logical Maximum (127)
        0x75.toByte(), 0x08.toByte(),            //     Report Size (8)
        0x95.toByte(), 0x03.toByte(),            //     Report Count (3)
        0x81.toByte(), 0x06.toByte(),            //     Input (Data, Variable, Relative)
        0xC0.toByte(),                           //   End Collection (Physical)
        0xC0.toByte(),                           // End Collection (Application)

        // === Report ID 2: Standard 6KRO Keyboard ===
        0x05.toByte(), 0x01.toByte(),               // Usage Page (Generic Desktop)
        0x09.toByte(), 0x06.toByte(),               // Usage (Keyboard)
        0xA1.toByte(), 0x01.toByte(),               // Collection (Application)
        0x85.toByte(), REPORT_ID_KEYBOARD.toByte(), // Report ID (2)
        0x05.toByte(), 0x07.toByte(),               //   Usage Page (Keyboard/Keypad)
        0x19.toByte(), 0xE0.toByte(),               //   Usage Minimum (Left Control)
        0x29.toByte(), 0xE7.toByte(),               //   Usage Maximum (Right GUI)
        0x15.toByte(), 0x00.toByte(),               //   Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(),               //   Logical Maximum (1)
        0x75.toByte(), 0x01.toByte(),               //   Report Size (1)
        0x95.toByte(), 0x08.toByte(),               //   Report Count (8)
        0x81.toByte(), 0x02.toByte(),               //   Input (Data, Variable, Absolute)
        0x95.toByte(), 0x01.toByte(),               //   Report Count (1)
        0x75.toByte(), 0x08.toByte(),               //   Report Size (8)
        0x81.toByte(), 0x01.toByte(),               //   Input (Constant) - Reserved byte
        0x95.toByte(), 0x06.toByte(),               //   Report Count (6)
        0x75.toByte(), 0x08.toByte(),               //   Report Size (8)
        0x15.toByte(), 0x00.toByte(),               //   Logical Minimum (0)
        0x25.toByte(), 0xE7.toByte(),               //   Logical Maximum (0xE7)
        0x05.toByte(), 0x07.toByte(),               //   Usage Page (Keyboard/Keypad)
        0x19.toByte(), 0x00.toByte(),               //   Usage Minimum (0x00)
        0x29.toByte(), 0xE7.toByte(),               //   Usage Maximum (0xE7)
        0x81.toByte(), 0x00.toByte(),               //   Input (Data, Array) - 6 key slots
        0xC0.toByte()                               // End Collection (Application)
    )

    val NEUTRAL_MOUSE_REPORT: ByteArray = byteArrayOf(0, 0, 0, 0)
    val NEUTRAL_KEYBOARD_REPORT: ByteArray = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)

    fun buttonBitFor(button: MouseButton): Int = when (button) {
        MouseButton.LEFT -> MOUSE_BUTTON_LEFT
        MouseButton.RIGHT -> MOUSE_BUTTON_RIGHT
        MouseButton.MIDDLE -> MOUSE_BUTTON_MIDDLE
    }

    fun encodeMouseReport(buttonMask: Int, dx: Int, dy: Int, wheel: Int): ByteArray {
        require((buttonMask and MOUSE_BUTTON_VALID_MASK.inv()) == 0) {
            "Invalid mouse button mask: 0x${buttonMask.toString(16)}"
        }
        require(dx in MIN_SIGNED_AXIS..MAX_SIGNED_AXIS) { "Mouse dx out of bounds: $dx" }
        require(dy in MIN_SIGNED_AXIS..MAX_SIGNED_AXIS) { "Mouse dy out of bounds: $dy" }
        require(wheel in MIN_SIGNED_AXIS..MAX_SIGNED_AXIS) { "Mouse wheel out of bounds: $wheel" }
        return byteArrayOf(
            buttonMask.toByte(),
            dx.toByte(),
            dy.toByte(),
            wheel.toByte()
        )
    }

    fun encodeKeyboardReport(modifierMask: Int, activeUsages: Collection<Int>): ByteArray {
        require((modifierMask and MOD_VALID_MASK.inv()) == 0) {
            "Invalid keyboard modifier mask: 0x${modifierMask.toString(16)}"
        }
        val report = ByteArray(KEYBOARD_REPORT_LENGTH)
        report[0] = (modifierMask and MOD_VALID_MASK).toByte()
        report[1] = 0x00
        var slot = 2
        for (usage in activeUsages) {
            if (slot >= KEYBOARD_REPORT_LENGTH) break
            require(usage in 0x01..0xE7) { "Keyboard usage out of bounds: 0x${usage.toString(16)}" }
            report[slot++] = usage.toByte()
        }
        return report
    }

    fun validateReport(reportId: Int, payload: ByteArray): Boolean = when (reportId) {
        REPORT_ID_MOUSE -> payload.size == MOUSE_REPORT_LENGTH &&
            ((payload[0].toInt() and 0xFF) and MOUSE_BUTTON_VALID_MASK.inv()) == 0 &&
            payload[1].toInt() != -128 &&
            payload[2].toInt() != -128 &&
            payload[3].toInt() != -128
        REPORT_ID_KEYBOARD -> payload.size == KEYBOARD_REPORT_LENGTH &&
            payload[1].toInt() == 0
        else -> false
    }
}
