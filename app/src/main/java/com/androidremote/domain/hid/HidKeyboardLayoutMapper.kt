package com.androidremote.domain.hid

import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.ProductivityAction
import java.util.Locale

enum class HidKeyboardLayout(val prefValue: String) {
    ES_LATAM("ES_LATAM"),
    ES_ES("ES_ES"),
    EN_US("EN_US");

    companion object {
        val DEFAULT: HidKeyboardLayout = ES_LATAM

        fun fromPrefValue(value: String?): HidKeyboardLayout =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

data class HidKeyStroke(
    val modifierMask: Int,
    val usageId: Int
)

/**
 * Deterministic mapper from AndroidRemote virtual keys, productivity actions and Unicode text
 * into standard USB HID Usage Page 0x07 keystrokes for Spanish (ES-LATAM / ES-ES) and English (EN-US).
 */
object HidKeyboardLayoutMapper {

    fun toHidModifierMask(appModifierMask: Int): Int {
        var mask = 0
        if ((appModifierMask and KeyboardModifierMask.CTRL) != 0) mask = mask or HidDescriptor.MOD_LEFT_CTRL
        if ((appModifierMask and KeyboardModifierMask.ALT) != 0) mask = mask or HidDescriptor.MOD_LEFT_ALT
        if ((appModifierMask and KeyboardModifierMask.SHIFT) != 0) mask = mask or HidDescriptor.MOD_LEFT_SHIFT
        if ((appModifierMask and KeyboardModifierMask.WIN) != 0) mask = mask or HidDescriptor.MOD_LEFT_GUI
        return mask
    }

    fun mapProductivityAction(action: ProductivityAction): HidKeyStroke = when (action) {
        ProductivityAction.COPY -> HidKeyStroke(HidDescriptor.MOD_LEFT_CTRL, 0x06)          // Ctrl + C
        ProductivityAction.CUT -> HidKeyStroke(HidDescriptor.MOD_LEFT_CTRL, 0x1B)           // Ctrl + X
        ProductivityAction.PASTE -> HidKeyStroke(HidDescriptor.MOD_LEFT_CTRL, 0x19)         // Ctrl + V
        ProductivityAction.SWITCH_WINDOW -> HidKeyStroke(HidDescriptor.MOD_LEFT_ALT, 0x2B)  // Alt + Tab
        ProductivityAction.TASK_VIEW -> HidKeyStroke(HidDescriptor.MOD_LEFT_GUI, 0x2B)      // Win + Tab
    }

    fun mapVirtualKey(keyCode: String, appModifierMask: Int): List<HidKeyStroke> {
        val normalized = keyCode.trim().uppercase(Locale.ROOT)
        val hidMods = toHidModifierMask(appModifierMask)

        // Browser navigation falls back to standard Alt + Left/Right when sent as virtual key
        if (normalized == "BROWSER_BACK") {
            return listOf(HidKeyStroke(HidDescriptor.MOD_LEFT_ALT, 0x50))
        }
        if (normalized == "BROWSER_FORWARD") {
            return listOf(HidKeyStroke(HidDescriptor.MOD_LEFT_ALT, 0x4F))
        }

        val usage = VIRTUAL_KEY_TO_USAGE[normalized] ?: return emptyList()
        return listOf(HidKeyStroke(hidMods, usage))
    }

    fun mapUnicodeText(text: String, layout: HidKeyboardLayout): List<HidKeyStroke> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<HidKeyStroke>(text.length * 2)
        for (ch in text) {
            out.addAll(mapChar(ch, layout))
        }
        return out
    }

    private fun mapChar(ch: Char, layout: HidKeyboardLayout): List<HidKeyStroke> {
        // Basic ASCII letters A-Z / a-z (invariant across ES-LATAM, ES-ES, EN-US)
        if (ch in 'a'..'z') {
            return listOf(HidKeyStroke(0, 0x04 + (ch - 'a')))
        }
        if (ch in 'A'..'Z') {
            return listOf(HidKeyStroke(HidDescriptor.MOD_LEFT_SHIFT, 0x04 + (ch - 'A')))
        }
        // Digits 0-9
        if (ch in '1'..'9') {
            return listOf(HidKeyStroke(0, 0x1E + (ch - '1')))
        }
        if (ch == '0') {
            return listOf(HidKeyStroke(0, 0x27))
        }
        if (ch == ' ') return listOf(HidKeyStroke(0, 0x2C))
        if (ch == '\n') return listOf(HidKeyStroke(0, 0x28))
        if (ch == '\t') return listOf(HidKeyStroke(0, 0x2B))
        if (ch == ',') return listOf(HidKeyStroke(0, 0x36))
        if (ch == '.') return listOf(HidKeyStroke(0, 0x37))

        return when (layout) {
            HidKeyboardLayout.ES_LATAM -> mapSpanishChar(ch, deadAcuteUsage = 0x2F, isLatam = true)
            HidKeyboardLayout.ES_ES -> mapSpanishChar(ch, deadAcuteUsage = 0x34, isLatam = false)
            HidKeyboardLayout.EN_US -> mapUsEnglishChar(ch)
        }
    }

    private fun mapSpanishChar(ch: Char, deadAcuteUsage: Int, isLatam: Boolean): List<HidKeyStroke> {
        val sh = HidDescriptor.MOD_LEFT_SHIFT
        val altGr = HidDescriptor.MOD_RIGHT_ALT
        return when (ch) {
            'ñ' -> listOf(HidKeyStroke(0, 0x33))
            'Ñ' -> listOf(HidKeyStroke(sh, 0x33))
            'á' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(0, 0x04))
            'Á' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(sh, 0x04))
            'é' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(0, 0x08))
            'É' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(sh, 0x08))
            'í' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(0, 0x0C))
            'Í' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(sh, 0x0C))
            'ó' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(0, 0x12))
            'Ó' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(sh, 0x12))
            'ú' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(0, 0x18))
            'Ú' -> listOf(HidKeyStroke(0, deadAcuteUsage), HidKeyStroke(sh, 0x18))
            'ü' -> listOf(HidKeyStroke(sh, deadAcuteUsage), HidKeyStroke(0, 0x18))
            'Ü' -> listOf(HidKeyStroke(sh, deadAcuteUsage), HidKeyStroke(sh, 0x18))
            '¿' -> if (isLatam) listOf(HidKeyStroke(0, 0x2E)) else listOf(HidKeyStroke(sh, 0x2E))
            '¡' -> if (isLatam) listOf(HidKeyStroke(sh, 0x2E)) else listOf(HidKeyStroke(0, 0x2E))
            '!' -> listOf(HidKeyStroke(sh, 0x1E))
            '"' -> listOf(HidKeyStroke(sh, 0x1F))
            '#' -> if (isLatam) listOf(HidKeyStroke(sh, 0x20)) else listOf(HidKeyStroke(altGr, 0x20))
            '$' -> listOf(HidKeyStroke(sh, 0x21))
            '%' -> listOf(HidKeyStroke(sh, 0x22))
            '&' -> listOf(HidKeyStroke(sh, 0x23))
            '/' -> listOf(HidKeyStroke(sh, 0x24))
            '(' -> listOf(HidKeyStroke(sh, 0x25))
            ')' -> listOf(HidKeyStroke(sh, 0x26))
            '=' -> listOf(HidKeyStroke(sh, 0x27))
            '?' -> listOf(HidKeyStroke(sh, 0x2D))
            '\'' -> listOf(HidKeyStroke(0, 0x2D))
            ';' -> listOf(HidKeyStroke(sh, 0x36))
            ':' -> listOf(HidKeyStroke(sh, 0x37))
            '-' -> listOf(HidKeyStroke(0, 0x38))
            '_' -> listOf(HidKeyStroke(sh, 0x38))
            '+' -> if (isLatam) listOf(HidKeyStroke(0, 0x30)) else listOf(HidKeyStroke(0, 0x30))
            '*' -> listOf(HidKeyStroke(sh, 0x30))
            '@' -> if (isLatam) listOf(HidKeyStroke(altGr, 0x14)) else listOf(HidKeyStroke(altGr, 0x1F))
            else -> emptyList()
        }
    }

    private fun mapUsEnglishChar(ch: Char): List<HidKeyStroke> {
        val sh = HidDescriptor.MOD_LEFT_SHIFT
        return when (ch) {
            '!' -> listOf(HidKeyStroke(sh, 0x1E))
            '@' -> listOf(HidKeyStroke(sh, 0x1F))
            '#' -> listOf(HidKeyStroke(sh, 0x20))
            '$' -> listOf(HidKeyStroke(sh, 0x21))
            '%' -> listOf(HidKeyStroke(sh, 0x22))
            '^' -> listOf(HidKeyStroke(sh, 0x23))
            '&' -> listOf(HidKeyStroke(sh, 0x24))
            '*' -> listOf(HidKeyStroke(sh, 0x25))
            '(' -> listOf(HidKeyStroke(sh, 0x26))
            ')' -> listOf(HidKeyStroke(sh, 0x27))
            '-' -> listOf(HidKeyStroke(0, 0x2D))
            '_' -> listOf(HidKeyStroke(sh, 0x2D))
            '=' -> listOf(HidKeyStroke(0, 0x2E))
            '+' -> listOf(HidKeyStroke(sh, 0x2E))
            '[' -> listOf(HidKeyStroke(0, 0x2F))
            '{' -> listOf(HidKeyStroke(sh, 0x2F))
            ']' -> listOf(HidKeyStroke(0, 0x30))
            '}' -> listOf(HidKeyStroke(sh, 0x30))
            '\\' -> listOf(HidKeyStroke(0, 0x31))
            '|' -> listOf(HidKeyStroke(sh, 0x31))
            ';' -> listOf(HidKeyStroke(0, 0x33))
            ':' -> listOf(HidKeyStroke(sh, 0x33))
            '\'' -> listOf(HidKeyStroke(0, 0x34))
            '"' -> listOf(HidKeyStroke(sh, 0x34))
            '`' -> listOf(HidKeyStroke(0, 0x35))
            '~' -> listOf(HidKeyStroke(sh, 0x35))
            '<' -> listOf(HidKeyStroke(sh, 0x36))
            '>' -> listOf(HidKeyStroke(sh, 0x37))
            '/' -> listOf(HidKeyStroke(0, 0x38))
            '?' -> listOf(HidKeyStroke(sh, 0x38))
            else -> emptyList()
        }
    }

    private val VIRTUAL_KEY_TO_USAGE: Map<String, Int> = buildMap {
        for (i in 0 until 26) {
            val letter = ('A'.code + i).toChar().toString()
            put(letter, 0x04 + i)
            put("KEY_$letter", 0x04 + i)
        }
        for (d in 1..9) {
            put(d.toString(), 0x1E + (d - 1))
            put("DIGIT_$d", 0x1E + (d - 1))
        }
        put("0", 0x27)
        put("DIGIT_0", 0x27)

        put("ENTER", 0x28)
        put("RETURN", 0x28)
        put("ESC", 0x29)
        put("ESCAPE", 0x29)
        put("BACKSPACE", 0x2A)
        put("TAB", 0x2B)
        put("SPACE", 0x2C)

        for (f in 1..12) {
            put("F$f", 0x3A + (f - 1))
        }

        put("PRINT_SCREEN", 0x46)
        put("PRINTSCREEN", 0x46)
        put("PRTSC", 0x46)
        put("SCROLL_LOCK", 0x47)
        put("SCROLLLOCK", 0x47)
        put("PAUSE", 0x48)
        put("INSERT", 0x49)
        put("HOME", 0x4A)
        put("PAGE_UP", 0x4B)
        put("PAGEUP", 0x4B)
        put("PGUP", 0x4B)
        put("DELETE", 0x4C)
        put("DEL", 0x4C)
        put("END", 0x4D)
        put("PAGE_DOWN", 0x4E)
        put("PAGEDOWN", 0x4E)
        put("PGDN", 0x4E)
        put("RIGHT", 0x4F)
        put("ARROW_RIGHT", 0x4F)
        put("LEFT", 0x50)
        put("ARROW_LEFT", 0x50)
        put("DOWN", 0x51)
        put("ARROW_DOWN", 0x51)
        put("UP", 0x52)
        put("ARROW_UP", 0x52)

        put("NUM_LOCK", 0x53)
        put("NUMLOCK", 0x53)
        put("NUMPAD_DIVIDE", 0x54)
        put("NUMPAD_DIV", 0x54)
        put("NUMPAD_MULTIPLY", 0x55)
        put("NUMPAD_MUL", 0x55)
        put("NUMPAD_SUBTRACT", 0x56)
        put("NUMPAD_SUB", 0x56)
        put("NUMPAD_ADD", 0x57)
        put("NUMPAD_ENTER", 0x58)
        put("NUMPAD_1", 0x59)
        put("NUMPAD1", 0x59)
        put("NUMPAD_2", 0x5A)
        put("NUMPAD2", 0x5A)
        put("NUMPAD_3", 0x5B)
        put("NUMPAD3", 0x5B)
        put("NUMPAD_4", 0x5C)
        put("NUMPAD4", 0x5C)
        put("NUMPAD_5", 0x5D)
        put("NUMPAD5", 0x5D)
        put("NUMPAD_6", 0x5E)
        put("NUMPAD6", 0x5E)
        put("NUMPAD_7", 0x5F)
        put("NUMPAD7", 0x5F)
        put("NUMPAD_8", 0x60)
        put("NUMPAD8", 0x60)
        put("NUMPAD_9", 0x61)
        put("NUMPAD9", 0x61)
        put("NUMPAD_0", 0x62)
        put("NUMPAD0", 0x62)
        put("NUMPAD_DOT", 0x63)
        put("NUMPAD_DECIMAL", 0x63)
        put("NUMPAD_DEC", 0x63)
        put("APPS", 0x65)
        put("MENU", 0x65)
    }
}
