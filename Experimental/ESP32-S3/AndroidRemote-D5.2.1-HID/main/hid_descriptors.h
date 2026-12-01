#pragma once

#include <stdint.h>
#include "class/hid/hid_device.h"

/**
 * AndroidRemote Phase D.5.2.1 — USB Composite HID Descriptors (Keyboard + Relative Mouse)
 *
 * Exposes a single USB HID interface with two distinct Report IDs:
 *   - RID_KEYBOARD (1): Standard 8-byte boot-compatible keyboard report
 *                       (8 modifier bits + reserved + 6-key rollover array).
 *   - RID_MOUSE    (2): Standard relative mouse report
 *                       (Left/Right/Middle buttons + signed int8 dx, dy, wheel).
 *
 * All reports are strictly neutral on startup. Zero unsolicited input is ever emitted.
 */

#define ANDROIDREMOTE_RID_KEYBOARD 1
#define ANDROIDREMOTE_RID_MOUSE    2

#define ANDROIDREMOTE_TUSB_DESC_TOTAL_LEN (TUD_CONFIG_DESC_LEN + TUD_HID_DESC_LEN)

static const uint8_t androidremote_hid_report_descriptor[] = {
    TUD_HID_REPORT_DESC_KEYBOARD(HID_REPORT_ID(ANDROIDREMOTE_RID_KEYBOARD)),
    TUD_HID_REPORT_DESC_MOUSE(HID_REPORT_ID(ANDROIDREMOTE_RID_MOUSE))
};

static const char *androidremote_hid_string_descriptor[] = {
    (const char[]){0x09, 0x04},            // 0: English (US) 0x0409
    "AndroidRemote",                       // 1: Manufacturer
    "AndroidRemote USB HID Bridge D5.2.1", // 2: Product
    "AR-ESP32S3-D521",                     // 3: Serial Number
    "AndroidRemote Keyboard+Mouse HID"     // 4: HID Interface
};

static const uint8_t androidremote_hid_configuration_descriptor[] = {
    // Config #1, 1 interface, string index 0, total length, remote wakeup, 100 mA max
    TUD_CONFIG_DESCRIPTOR(1, 1, 0, ANDROIDREMOTE_TUSB_DESC_TOTAL_LEN, TUSB_DESC_CONFIG_ATT_REMOTE_WAKEUP, 100),

    // Interface #0, string index 4, boot protocol=false (Report IDs), report desc len, EP IN 0x81, 16 bytes, 4 ms polling
    TUD_HID_DESCRIPTOR(0, 4, false, sizeof(androidremote_hid_report_descriptor), 0x81, 16, 4),
};
