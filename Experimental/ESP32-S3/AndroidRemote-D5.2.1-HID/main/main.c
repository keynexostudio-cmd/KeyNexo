#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "driver/uart.h"
#include "esp_err.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "tinyusb.h"
#include "class/hid/hid_device.h"

#include "hid_descriptors.h"
#include "uart_protocol.h"

static const char *TAG = "AR_HID";

/**
 * AndroidRemote Phase D.5.2.1 — ESP32-S3 USB Composite HID Bridge (Initial Safe Firmware)
 *
 * Safety invariants:
 * 1. Emits ZERO unsolicited keyboard or mouse events on boot, mount, or idle.
 * 2. All HID reports start strictly neutral (modifiers=0, keys=0, mouse buttons=0).
 * 3. Automatically releases all held keys/modifiers/buttons on USB unmount, suspend,
 *    UART framing overflow, or safety inactivity timeout (30s with held inputs).
 * 4. Accepts only strictly allowlisted UART0 commands via CH343 (115200 8N1).
 */

#define AR_UART_PORT             UART_NUM_0
#define AR_UART_BAUD_RATE        115200
#define AR_UART_RX_BUF_SIZE      512
#define AR_UART_TX_BUF_SIZE      256
#define AR_HELD_INPUT_TIMEOUT_US (30LL * 1000000LL) // 30 seconds safety auto-release if host disconnects

static SemaphoreHandle_t s_hid_mutex = NULL;
static uint8_t s_modifier_mask = 0;
static uint8_t s_pressed_keys[6] = {0};
static uint8_t s_mouse_buttons = 0;
static int64_t s_last_uart_activity_us = 0;

// ==================== TINYUSB DESCRIPTOR CALLBACKS ====================

uint8_t const *tud_hid_descriptor_report_cb(uint8_t instance)
{
    (void)instance;
    return androidremote_hid_report_descriptor;
}

uint16_t tud_hid_get_report_cb(
    uint8_t instance,
    uint8_t report_id,
    hid_report_type_t report_type,
    uint8_t *buffer,
    uint16_t reqlen)
{
    (void)instance;
    (void)report_id;
    (void)report_type;
    (void)buffer;
    (void)reqlen;
    return 0;
}

void tud_hid_set_report_cb(
    uint8_t instance,
    uint8_t report_id,
    hid_report_type_t report_type,
    uint8_t const *buffer,
    uint16_t bufsize)
{
    (void)instance;
    (void)report_id;
    (void)report_type;
    (void)buffer;
    (void)bufsize;
}

// ==================== HID STATE & SAFE TRANSMISSION ====================

static void send_keyboard_report_locked(void)
{
    if (!tud_mounted() || !tud_hid_ready()) {
        return;
    }
    tud_hid_keyboard_report(ANDROIDREMOTE_RID_KEYBOARD, s_modifier_mask, s_pressed_keys);
}

static void send_mouse_report_locked(int8_t dx, int8_t dy, int8_t wheel)
{
    if (!tud_mounted() || !tud_hid_ready()) {
        return;
    }
    tud_hid_mouse_report(ANDROIDREMOTE_RID_MOUSE, s_mouse_buttons, dx, dy, wheel, 0);
}

static void hid_release_all(void)
{
    if (!s_hid_mutex) return;
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) == pdTRUE) {
        s_modifier_mask = 0;
        memset(s_pressed_keys, 0, sizeof(s_pressed_keys));
        s_mouse_buttons = 0;
        if (tud_mounted() && tud_hid_ready()) {
            tud_hid_keyboard_report(ANDROIDREMOTE_RID_KEYBOARD, 0, s_pressed_keys);
            vTaskDelay(pdMS_TO_TICKS(2));
            tud_hid_mouse_report(ANDROIDREMOTE_RID_MOUSE, 0, 0, 0, 0, 0);
        }
        xSemaphoreGive(s_hid_mutex);
    }
}

static volatile bool s_usb_mounted = false;

static void reset_local_hid_state_nonblocking(void)
{
    if (s_hid_mutex && xSemaphoreTake(s_hid_mutex, 0) == pdTRUE) {
        s_modifier_mask = 0;
        memset(s_pressed_keys, 0, sizeof(s_pressed_keys));
        s_mouse_buttons = 0;
        xSemaphoreGive(s_hid_mutex);
    }
}

void tud_mount_cb(void)
{
    // Never block or call vTaskDelay inside TinyUSB callbacks during enumeration!
    s_usb_mounted = true;
    reset_local_hid_state_nonblocking();
    ESP_LOGW(TAG, "USB HID mounted by host (neutral idle state)");
}

void tud_umount_cb(void)
{
    s_usb_mounted = false;
    reset_local_hid_state_nonblocking();
    ESP_LOGW(TAG, "USB HID unmounted");
}

void tud_suspend_cb(bool remote_wakeup_en)
{
    (void)remote_wakeup_en;
    s_usb_mounted = false;
    reset_local_hid_state_nonblocking();
    ESP_LOGW(TAG, "USB HID suspended");
}

void tud_resume_cb(void)
{
    s_usb_mounted = tud_mounted();
    ESP_LOGW(TAG, "USB HID resumed (mounted=%d)", s_usb_mounted ? 1 : 0);
}

// ==================== UART COMMAND DISPATCH HANDLERS ====================

static void handle_key_down(uint8_t usage_id)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    bool already_present = false;
    int empty_slot = -1;
    for (int i = 0; i < 6; i++) {
        if (s_pressed_keys[i] == usage_id) {
            already_present = true;
            break;
        }
        if (s_pressed_keys[i] == 0 && empty_slot < 0) {
            empty_slot = i;
        }
    }
    if (!already_present && empty_slot >= 0) {
        s_pressed_keys[empty_slot] = usage_id;
    }
    send_keyboard_report_locked();
    xSemaphoreGive(s_hid_mutex);
}

static void handle_key_up(uint8_t usage_id)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    for (int i = 0; i < 6; i++) {
        if (s_pressed_keys[i] == usage_id) {
            s_pressed_keys[i] = 0;
        }
    }
    send_keyboard_report_locked();
    xSemaphoreGive(s_hid_mutex);
}

static void handle_modifier_state(uint8_t modifier_mask)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    s_modifier_mask = modifier_mask;
    send_keyboard_report_locked();
    xSemaphoreGive(s_hid_mutex);
}

static void handle_mouse_move(int8_t dx, int8_t dy)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    send_mouse_report_locked(dx, dy, 0);
    xSemaphoreGive(s_hid_mutex);
}

static void handle_mouse_button(uint8_t button_bit, bool down)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    if (down) {
        s_mouse_buttons |= button_bit;
    } else {
        s_mouse_buttons &= (uint8_t)(~button_bit);
    }
    send_mouse_report_locked(0, 0, 0);
    xSemaphoreGive(s_hid_mutex);
}

static void handle_mouse_wheel(int8_t delta)
{
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) != pdTRUE) return;
    send_mouse_report_locked(0, 0, delta);
    xSemaphoreGive(s_hid_mutex);
}

static void handle_status(char *out_buf, size_t out_len)
{
    uint8_t mod = 0;
    uint8_t btns = 0;
    int key_count = 0;
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(50)) == pdTRUE) {
        mod = s_modifier_mask;
        btns = s_mouse_buttons;
        for (int i = 0; i < 6; i++) {
            if (s_pressed_keys[i] != 0) key_count++;
        }
        xSemaphoreGive(s_hid_mutex);
    }
    snprintf(
        out_buf,
        out_len,
        "STATUS|fw=D5.2.1|mounted=%d|mod=0x%02X|keys=%d|btns=0x%02X",
        tud_mounted() ? 1 : 0,
        mod,
        key_count,
        btns);
}

static void uart_write_line(const char *text)
{
    if (!text) return;
    uart_write_bytes(AR_UART_PORT, text, strlen(text));
    uart_write_bytes(AR_UART_PORT, "\r\n", 2);
}

static bool has_any_held_input(void)
{
    bool held = false;
    if (xSemaphoreTake(s_hid_mutex, pdMS_TO_TICKS(20)) == pdTRUE) {
        if (s_modifier_mask != 0 || s_mouse_buttons != 0) {
            held = true;
        } else {
            for (int i = 0; i < 6; i++) {
                if (s_pressed_keys[i] != 0) {
                    held = true;
                    break;
                }
            }
        }
        xSemaphoreGive(s_hid_mutex);
    }
    return held;
}

static void uart_command_task(void *arg)
{
    (void)arg;
    const ar_hid_dispatch_t dispatch = {
        .on_key_down = handle_key_down,
        .on_key_up = handle_key_up,
        .on_modifier_state = handle_modifier_state,
        .on_mouse_move = handle_mouse_move,
        .on_mouse_button = handle_mouse_button,
        .on_mouse_wheel = handle_mouse_wheel,
        .on_release_all = hid_release_all,
        .on_status = handle_status,
    };

    char line_buf[AR_UART_MAX_LINE_LEN];
    size_t line_pos = 0;
    bool line_overflow = false;
    uint8_t rx_chunk[64];
    char reply[128];

    while (1) {
        // Phase D.5.3.2: First-byte-then-drain receive strategy.
        // In ESP-IDF 5.4.4, uart_read_bytes(port, buf, 64, 100ms) loops until all 64 bytes arrive
        // or the full 100ms timeout expires, adding ~100ms latency to every short newline command.
        // Reading 1 byte with a 100ms timeout blocks cleanly with zero busy-wait when idle (keeping
        // the 30s held-input watchdog active) and wakes immediately when the first byte arrives;
        // then we drain any already-buffered bytes (bounded to rx_chunk) with a 0-tick timeout.
        int n = uart_read_bytes(AR_UART_PORT, rx_chunk, 1, pdMS_TO_TICKS(100));
        if (n > 0) {
            size_t buffered = 0;
            if (uart_get_buffered_data_len(AR_UART_PORT, &buffered) == ESP_OK && buffered > 0) {
                size_t extra_req = buffered;
                if (extra_req > (sizeof(rx_chunk) - (size_t)n)) {
                    extra_req = sizeof(rx_chunk) - (size_t)n;
                }
                int extra = uart_read_bytes(AR_UART_PORT, rx_chunk + n, extra_req, 0);
                if (extra > 0) {
                    n += extra;
                }
            }
            s_last_uart_activity_us = esp_timer_get_time();
            for (int i = 0; i < n; i++) {
                char c = (char)rx_chunk[i];
                if (c == '\r') {
                    continue;
                }
                if (c == '\n') {
                    if (line_overflow) {
                        hid_release_all();
                        uart_write_line("ERR|LINE_OVERFLOW");
                    } else if (line_pos > 0) {
                        line_buf[line_pos] = '\0';
                        ar_uart_process_line(line_buf, &dispatch, reply, sizeof(reply));
                        uart_write_line(reply);
                    }
                    line_pos = 0;
                    line_overflow = false;
                } else {
                    if (line_pos < (AR_UART_MAX_LINE_LEN - 1)) {
                        line_buf[line_pos++] = c;
                    } else {
                        line_overflow = true;
                    }
                }
            }
        } else {
            // Safety watchdog: release held keys/buttons if UART goes silent for 30s
            if (has_any_held_input() &&
                (esp_timer_get_time() - s_last_uart_activity_us) > AR_HELD_INPUT_TIMEOUT_US) {
                hid_release_all();
            }
        }
    }
}

void app_main(void)
{
    s_hid_mutex = xSemaphoreCreateMutex();
    s_last_uart_activity_us = esp_timer_get_time();

    // 1. Configure UART0 (CH343 USB-UART bridge)
    const uart_config_t uart_cfg = {
        .baud_rate = AR_UART_BAUD_RATE,
        .data_bits = UART_DATA_8_BITS,
        .parity = UART_PARITY_DISABLE,
        .stop_bits = UART_STOP_BITS_1,
        .flow_ctrl = UART_HW_FLOWCTRL_DISABLE,
        .source_clk = UART_SCLK_DEFAULT,
    };
    ESP_ERROR_CHECK(uart_driver_install(AR_UART_PORT, AR_UART_RX_BUF_SIZE, AR_UART_TX_BUF_SIZE, 0, NULL, 0));
    ESP_ERROR_CHECK(uart_param_config(AR_UART_PORT, &uart_cfg));

    // 2. Install TinyUSB composite HID device (Keyboard + Mouse, strictly neutral on boot)
    const tinyusb_config_t tusb_cfg = {
        .device_descriptor = &androidremote_hid_device_descriptor,
        .string_descriptor = androidremote_hid_string_descriptor,
        .string_descriptor_count = sizeof(androidremote_hid_string_descriptor) / sizeof(androidremote_hid_string_descriptor[0]),
        .external_phy = false,
        .configuration_descriptor = androidremote_hid_configuration_descriptor,
    };
    esp_err_t tusb_err = tinyusb_driver_install(&tusb_cfg);
    if (tusb_err != ESP_OK) {
        ESP_LOGE(TAG, "tinyusb_driver_install failed: %s (0x%x)", esp_err_to_name(tusb_err), tusb_err);
        ESP_ERROR_CHECK(tusb_err);
    }
    ESP_LOGW(TAG, "TinyUSB composite HID ready (VID=0x%04X PID=0x%04X, idle/neutral)",
             ANDROIDREMOTE_USB_VID, ANDROIDREMOTE_USB_PID);

    // 3. Start UART command parser task (idle until explicit command arrives)
    xTaskCreate(uart_command_task, "ar_uart_cmd", 4096, NULL, 5, NULL);
}
