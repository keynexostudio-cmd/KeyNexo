#include "uart_protocol.h"

#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define MOUSE_BTN_LEFT   0x01
#define MOUSE_BTN_RIGHT  0x02
#define MOUSE_BTN_MIDDLE 0x04

static bool parse_bounded_int(const char *s, int min_val, int max_val, int *out_val)
{
    if (!s || *s == '\0') {
        return false;
    }
    char *end = NULL;
    errno = 0;
    long v = strtol(s, &end, 0); // supports decimal (e.g. 4) or hex (e.g. 0x04)
    if (errno != 0 || end == s || *end != '\0') {
        return false;
    }
    if (v < min_val || v > max_val) {
        return false;
    }
    *out_val = (int)v;
    return true;
}

static bool parse_mouse_button(const char *s, uint8_t *out_bit)
{
    if (!s || s[0] == '\0' || s[1] != '\0') {
        return false;
    }
    switch (toupper((unsigned char)s[0])) {
        case 'L': *out_bit = MOUSE_BTN_LEFT; return true;
        case 'R': *out_bit = MOUSE_BTN_RIGHT; return true;
        case 'M': *out_bit = MOUSE_BTN_MIDDLE; return true;
        default: return false;
    }
}

bool ar_uart_process_line(
    const char *line,
    const ar_hid_dispatch_t *dispatch,
    char *reply_buf,
    size_t reply_buf_len)
{
    if (!line || !dispatch || !reply_buf || reply_buf_len == 0) {
        return false;
    }

    size_t len = strlen(line);
    if (len == 0 || len >= AR_UART_MAX_LINE_LEN) {
        snprintf(reply_buf, reply_buf_len, "ERR|INVALID_LENGTH");
        return false;
    }

    char copy[AR_UART_MAX_LINE_LEN];
    memcpy(copy, line, len + 1);

    // Split on '|' into at most 4 tokens
    char *tokens[4] = {0};
    int token_count = 0;
    char *p = copy;
    while (token_count < 4) {
        tokens[token_count++] = p;
        char *sep = strchr(p, '|');
        if (!sep) {
            break;
        }
        *sep = '\0';
        p = sep + 1;
    }

    const char *cmd = tokens[0];

    if (strcmp(cmd, "PING") == 0 && token_count == 1) {
        snprintf(reply_buf, reply_buf_len, "PONG");
        return true;
    }

    if (strcmp(cmd, "STATUS") == 0 && token_count == 1) {
        if (dispatch->on_status) {
            dispatch->on_status(reply_buf, reply_buf_len);
        } else {
            snprintf(reply_buf, reply_buf_len, "STATUS|ok");
        }
        return true;
    }

    if (strcmp(cmd, "RELEASE_ALL") == 0 && token_count == 1) {
        if (dispatch->on_release_all) {
            dispatch->on_release_all();
        }
        snprintf(reply_buf, reply_buf_len, "OK|RELEASE_ALL");
        return true;
    }

    if (strcmp(cmd, "MODIFIER_STATE") == 0 && token_count == 2) {
        int mask = 0;
        if (!parse_bounded_int(tokens[1], 0, 255, &mask)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_MODIFIER");
            return false;
        }
        if (dispatch->on_modifier_state) {
            dispatch->on_modifier_state((uint8_t)mask);
        }
        snprintf(reply_buf, reply_buf_len, "OK|MOD|%d", mask);
        return true;
    }

    if (strcmp(cmd, "KEY_DOWN") == 0 && token_count == 2) {
        int usage = 0;
        if (!parse_bounded_int(tokens[1], 0x04, 0xE7, &usage)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_USAGE");
            return false;
        }
        if (dispatch->on_key_down) {
            dispatch->on_key_down((uint8_t)usage);
        }
        snprintf(reply_buf, reply_buf_len, "OK|KEY_DOWN|%d", usage);
        return true;
    }

    if (strcmp(cmd, "KEY_UP") == 0 && token_count == 2) {
        int usage = 0;
        if (!parse_bounded_int(tokens[1], 0x04, 0xE7, &usage)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_USAGE");
            return false;
        }
        if (dispatch->on_key_up) {
            dispatch->on_key_up((uint8_t)usage);
        }
        snprintf(reply_buf, reply_buf_len, "OK|KEY_UP|%d", usage);
        return true;
    }

    if (strcmp(cmd, "MOUSE_MOVE") == 0 && token_count == 3) {
        int dx = 0;
        int dy = 0;
        if (!parse_bounded_int(tokens[1], -127, 127, &dx) ||
            !parse_bounded_int(tokens[2], -127, 127, &dy)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_MOVE");
            return false;
        }
        if (dispatch->on_mouse_move) {
            dispatch->on_mouse_move((int8_t)dx, (int8_t)dy);
        }
        snprintf(reply_buf, reply_buf_len, "OK|MOUSE_MOVE");
        return true;
    }

    if ((strcmp(cmd, "MOUSE_BUTTON_DOWN") == 0 || strcmp(cmd, "MOUSE_BUTTON_UP") == 0) && token_count == 2) {
        uint8_t btn_bit = 0;
        if (!parse_mouse_button(tokens[1], &btn_bit)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_BUTTON");
            return false;
        }
        bool down = (strcmp(cmd, "MOUSE_BUTTON_DOWN") == 0);
        if (dispatch->on_mouse_button) {
            dispatch->on_mouse_button(btn_bit, down);
        }
        snprintf(reply_buf, reply_buf_len, "OK|%s", cmd);
        return true;
    }

    if (strcmp(cmd, "MOUSE_WHEEL") == 0 && token_count == 2) {
        int delta = 0;
        if (!parse_bounded_int(tokens[1], -127, 127, &delta)) {
            snprintf(reply_buf, reply_buf_len, "ERR|INVALID_WHEEL");
            return false;
        }
        if (dispatch->on_mouse_wheel) {
            dispatch->on_mouse_wheel((int8_t)delta);
        }
        snprintf(reply_buf, reply_buf_len, "OK|MOUSE_WHEEL");
        return true;
    }

    snprintf(reply_buf, reply_buf_len, "ERR|UNKNOWN_CMD");
    return false;
}
