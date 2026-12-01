#pragma once

#include <stdint.h>
#include "tusb.h"
#include "class/hid/hid_device.h"

/**
 * AndroidRemote Phase D.5.2.1.1 — USB Composite HID Descriptors (Keyboard + Relative Mouse)
 *
 * Exposes a single USB HID interface with two distinct Report IDs:
 *   - RID_KEYBOARD (1): Standard 8-byte boot-compatible keyboard report
 *                       (8 modifier bits + reserved + 6-key rollover array).
 *   - RID_MOUSE    (2): Standard relative mouse report
 *                       (Left/Right/Middle buttons + signed int8 dx, dy, wheel).
 *
 * All string descriptors are strictly < 32 characters (esp_tinyusb MAX_DESC_BUF_SIZE = 32).
 * All reports are strictly neutral on startup. Zero unsolicited input is ever emitted.
 */

#define ANDROIDREMOTE_RID_KEYBOARD 1
#define ANDROIDREMOTE_RID_MOUSE    2

#define ANDROIDREMOTE_USB_VID      0x303A
#define ANDROIDREMOTE_USB_PID      0x4004

#define ANDROIDREMOTE_TUSB_DESC_TOTAL_LEN (TUD_CONFIG_DESC_LEN + TUD_HID_DESC_LEN)

static const tusb_desc_device_t androidremote_hid_device_descriptor = {
    .bLength            = sizeof(tusb_desc_device_t),
    .bDescriptorType    = TUSB_DESC_DEVICE,
    .bcdUSB             = 0x0200,
    .bDeviceClass       = 0x00, // Defined at interface level (HID)
    .bDeviceSubClass    = 0x00,
    .bDeviceProtocol    = 0x00,
    .bMaxPacketSize0    = CFG_TUD_ENDPOINT0_SIZE,
    .idVendor           = ANDROIDREMOTE_USB_VID,
    .idProduct          = ANDROIDREMOTE_USB_PID,
    .bcdDevice          = 0x0100,
    .iManufacturer      = 0x01,
    .iProduct           = 0x02,
    .iSerialNumber      = 0x03,
    .bNumConfigurations = 0x01
};

static const uint8_t androidremote_hid_report_descriptor[] = {
    TUD_HID_REPORT_DESC_KEYBOARD(HID_REPORT_ID(ANDROIDREMOTE_RID_KEYBOARD)),
    TUD_HID_REPORT_DESC_MOUSE(HID_REPORT_ID(ANDROIDREMOTE_RID_MOUSE))
};

static const char *androidremote_hid_string_descriptor[] = {
    (const char[]){0x09, 0x04}, // 0: English (US) 0x0409
    "AndroidRemote",            // 1: Manufacturer (13 chars)
    "AndroidRemote USB HID",    // 2: Product (21 chars)
    "AR-ESP32S3-D5211",         // 3: Serial Number (16 chars)
    "AR Keyboard+Mouse HID"     // 4: HID Interface (21 chars)
};

static const uint8_t androidremote_hid_configuration_descriptor[] = {
    // Config #1, 1 interface, string index 0, total length, remote wakeup, 100 mA max
    TUD_CONFIG_DESCRIPTOR(1, 1, 0, ANDROIDREMOTE_TUSB_DESC_TOTAL_LEN, TUSB_DESC_CONFIG_ATT_REMOTE_WAKEUP, 100),

    // Interface #0, string index 4, boot protocol=false (Report IDs), report desc len, EP IN 0x81, 16 bytes, 4 ms polling
    TUD_HID_DESCRIPTOR(0, 4, false, sizeof(androidremote_hid_report_descriptor), 0x81, 16, 4),
};
