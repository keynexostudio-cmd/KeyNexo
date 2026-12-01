#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/**
 * AndroidRemote Phase D.5.2.1 — Strictly Allowlisted UART0 Command Foundation
 *
 * Line-delimited ASCII over CH343 USB-UART (115200 8N1), max 128 bytes per line.
 * Supported commands:
 *   PING
 *   STATUS
 *   RELEASE_ALL
 *   MODIFIER_STATE|<0..255>
 *   KEY_DOWN|<usage_id>
 *   KEY_UP|<usage_id>
 *   MOUSE_MOVE|<dx>|<dy>
 *   MOUSE_BUTTON_DOWN|<L|R|M>
 *   MOUSE_BUTTON_UP|<L|R|M>
 *   MOUSE_WHEEL|<delta>
 *
 * Malformed, oversized, or unknown commands are rejected fail-closed without side effects.
 */

#define AR_UART_MAX_LINE_LEN 128

typedef struct {
    void (*on_key_down)(uint8_t usage_id);
    void (*on_key_up)(uint8_t usage_id);
    void (*on_modifier_state)(uint8_t modifier_mask);
    void (*on_mouse_move)(int8_t dx, int8_t dy);
    void (*on_mouse_button)(uint8_t button_bit, bool down);
    void (*on_mouse_wheel)(int8_t delta);
    void (*on_release_all)(void);
    void (*on_status)(char *out_buf, size_t out_len);
} ar_hid_dispatch_t;

/**
 * Parses and executes one complete ASCII command line (without trailing CR/LF).
 * Writes a single-line response into [reply_buf].
 * Returns true if the command was valid and executed, false if rejected.
 */
bool ar_uart_process_line(
    const char *line,
    const ar_hid_dispatch_t *dispatch,
    char *reply_buf,
    size_t reply_buf_len);
