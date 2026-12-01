package com.androidremote.data.usb

/**
 * Pure protocol constants, CDC-ACM line-coding builder, and strict read-only parser
 * for the ESP32-S3 CH343 USB-UART diagnostic phase (Phase D.5.3.1).
 *
 * Strictly read-only: only PING and STATUS are defined here.
 * Zero HID keyboard, mouse, button, or scroll commands exist in D.5.3.1.
 */
object UsbEsp32Protocol {
    const val CH343_VENDOR_ID: Int = 0x1A86
    const val CH343_PRODUCT_ID: Int = 0x55D3
    const val DEFAULT_BAUD_RATE: Int = 115200

    // USB CDC-ACM PSTN 1.2 standard control requests
    const val CDC_REQ_TYPE_HOST_TO_INTERFACE: Int = 0x21
    const val CDC_SET_LINE_CODING: Int = 0x20
    const val CDC_SET_CONTROL_LINE_STATE: Int = 0x22
    const val CDC_CONTROL_LINE_DTR_RTS_OFF: Int = 0x0000

    const val PING_COMMAND: String = "PING"
    const val EXPECTED_PONG: String = "PONG"
    const val STATUS_COMMAND: String = "STATUS"
    const val MAX_LINE_BYTES: Int = 256

    /**
     * Builds the 7-byte USB CDC-ACM Line Coding structure (little-endian baud rate,
     * stop bits: 0=1 stop bit, parity: 0=None, data bits: 8).
     */
    fun buildCdcAcmLineCoding(
        baudRate: Int = DEFAULT_BAUD_RATE,
        stopBits: Int = 0,
        parity: Int = 0,
        dataBits: Int = 8
    ): ByteArray {
        require(baudRate > 0) { "Baud rate must be positive." }
        return byteArrayOf(
            (baudRate and 0xFF).toByte(),
            ((baudRate ushr 8) and 0xFF).toByte(),
            ((baudRate ushr 16) and 0xFF).toByte(),
            ((baudRate ushr 24) and 0xFF).toByte(),
            (stopBits and 0xFF).toByte(),
            (parity and 0xFF).toByte(),
            (dataBits and 0xFF).toByte()
        )
    }

    fun isPongResponse(line: String?): Boolean = line?.trim() == EXPECTED_PONG

    fun parseStatusLine(line: String?): StatusParseResult {
        if (line.isNullOrBlank()) {
            return StatusParseResult.Failure("Respuesta STATUS vacía.")
        }

        val trimmed = line.trim()
        val parts = trimmed.split('|')
        if (parts.size < 6 || parts[0] != "STATUS") {
            return StatusParseResult.Failure("Prefijo o campos STATUS inesperados: '$trimmed'.")
        }

        var fw: String? = null
        var mounted: Boolean? = null
        var mod: Int? = null
        var keys: Int? = null
        var btns: Int? = null

        for (i in 1 until parts.size) {
            val token = parts[i]
            val eq = token.indexOf('=')
            if (eq <= 0 || eq >= token.length - 1) {
                return StatusParseResult.Failure("Token clave=valor malformado: '$token'.")
            }

            val key = token.substring(0, eq)
            val value = token.substring(eq + 1)

            when (key) {
                "fw" -> {
                    if (value.isBlank()) return StatusParseResult.Failure("Campo fw vacío.")
                    fw = value
                }
                "mounted" -> {
                    mounted = when (value) {
                        "1" -> true
                        "0" -> false
                        else -> return StatusParseResult.Failure("Valor mounted inválido: '$value'.")
                    }
                }
                "mod" -> {
                    mod = parseHexByte(value)
                        ?: return StatusParseResult.Failure("Byte hexadecimal mod inválido: '$value'.")
                }
                "keys" -> {
                    val parsed = value.toIntOrNull()
                    if (parsed == null || parsed < 0 || parsed > 6) {
                        return StatusParseResult.Failure("Valor keys inválido: '$value' (esperado 0..6).")
                    }
                    keys = parsed
                }
                "btns" -> {
                    btns = parseHexByte(value)
                        ?: return StatusParseResult.Failure("Byte hexadecimal btns inválido: '$value'.")
                }
                else -> {
                    // Forward-compatible extension fields ignored safely
                }
            }
        }

        if (fw == null || mounted == null || mod == null || keys == null || btns == null) {
            return StatusParseResult.Failure("Faltan campos requeridos en STATUS: '$trimmed'.")
        }

        return StatusParseResult.Success(
            Esp32StatusSnapshot(
                firmwareVersion = fw,
                isMounted = mounted,
                modifierMask = mod,
                pressedKeyCount = keys,
                mouseButtonsMask = btns,
                rawLine = trimmed
            )
        )
    }

    private fun parseHexByte(raw: String): Int? {
        if (!raw.startsWith("0x", ignoreCase = true) || raw.length !in 3..4) return null
        val parsed = raw.substring(2).toIntOrNull(16) ?: return null
        return if (parsed in 0..0xFF) parsed else null
    }
}

data class Esp32StatusSnapshot(
    val firmwareVersion: String,
    val isMounted: Boolean,
    val modifierMask: Int,
    val pressedKeyCount: Int,
    val mouseButtonsMask: Int,
    val rawLine: String
) {
    val isNeutralHidState: Boolean
        get() = modifierMask == 0 && pressedKeyCount == 0 && mouseButtonsMask == 0
}

sealed interface StatusParseResult {
    data class Success(val snapshot: Esp32StatusSnapshot) : StatusParseResult
    data class Failure(val reason: String) : StatusParseResult
}
