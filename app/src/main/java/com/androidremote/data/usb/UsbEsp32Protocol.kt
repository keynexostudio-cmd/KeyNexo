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
    const val CDC_REQ_TYPE_INTERFACE_TO_HOST: Int = 0xA1
    const val CDC_SET_LINE_CODING: Int = 0x20
    const val CDC_GET_LINE_CODING: Int = 0x21
    const val CDC_SET_CONTROL_LINE_STATE: Int = 0x22
    const val CDC_CONTROL_LINE_DTR_RTS_OFF: Int = 0x0000
    const val CDC_CONTROL_TIMEOUT_MS: Int = 5000

    // USB Descriptor types for CDC functional descriptor parsing
    const val USB_DESC_TYPE_DEVICE: Int = 0x01
    const val USB_DESC_TYPE_CS_INTERFACE: Int = 0x24
    const val CDC_SUBTYPE_ACM: Int = 0x02
    const val CDC_SUBTYPE_UNION: Int = 0x06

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

    /**
     * Decodes a 7-byte USB CDC-ACM Line Coding buffer returned by GET_LINE_CODING (0xA1 / 0x21).
     */
    fun decodeCdcAcmLineCoding(bytes: ByteArray?): CdcLineCoding? {
        if (bytes == null || bytes.size < 7) return null
        val baud = (bytes[0].toInt() and 0xFF) or
            ((bytes[1].toInt() and 0xFF) shl 8) or
            ((bytes[2].toInt() and 0xFF) shl 16) or
            ((bytes[3].toInt() and 0xFF) shl 24)
        val stopBits = bytes[4].toInt() and 0xFF
        val parity = bytes[5].toInt() and 0xFF
        val dataBits = bytes[6].toInt() and 0xFF
        return CdcLineCoding(baudRate = baud, stopBits = stopBits, parity = parity, dataBits = dataBits)
    }

    /**
     * Parses raw USB descriptors (from UsbDeviceConnection.rawDescriptors) to extract:
     * - Device class/subclass/protocol and bcdDevice
     * - CDC ACM functional descriptor bmCapabilities (bit 1 = supports line coding & control line state)
     * - CDC Union functional descriptor (bControlInterface -> bSubordinateInterface0)
     */
    fun parseCdcAcmDescriptors(raw: ByteArray?): UsbCdcDescriptorInfo {
        if (raw == null || raw.isEmpty()) return UsbCdcDescriptorInfo()

        var deviceClass: Int? = null
        var deviceSubclass: Int? = null
        var deviceProtocol: Int? = null
        var bcdDevice: Int? = null
        var acmCapabilities: Int? = null
        var unionControlInterface: Int? = null
        var unionDataInterface: Int? = null

        var offset = 0
        while (offset + 2 <= raw.size) {
            val len = raw[offset].toInt() and 0xFF
            if (len < 2 || offset + len > raw.size) break
            val type = raw[offset + 1].toInt() and 0xFF

            if (type == USB_DESC_TYPE_DEVICE && len >= 14) {
                deviceClass = raw[offset + 4].toInt() and 0xFF
                deviceSubclass = raw[offset + 5].toInt() and 0xFF
                deviceProtocol = raw[offset + 6].toInt() and 0xFF
                bcdDevice = (raw[offset + 12].toInt() and 0xFF) or
                    ((raw[offset + 13].toInt() and 0xFF) shl 8)
            } else if (type == USB_DESC_TYPE_CS_INTERFACE && len >= 4) {
                val subtype = raw[offset + 2].toInt() and 0xFF
                if (subtype == CDC_SUBTYPE_ACM && len >= 4) {
                    acmCapabilities = raw[offset + 3].toInt() and 0xFF
                } else if (subtype == CDC_SUBTYPE_UNION && len >= 5) {
                    unionControlInterface = raw[offset + 3].toInt() and 0xFF
                    unionDataInterface = raw[offset + 4].toInt() and 0xFF
                }
            }

            offset += len
        }

        return UsbCdcDescriptorInfo(
            deviceClass = deviceClass,
            deviceSubclass = deviceSubclass,
            deviceProtocol = deviceProtocol,
            bcdDevice = bcdDevice,
            acmCapabilities = acmCapabilities,
            unionControlInterface = unionControlInterface,
            unionDataInterface = unionDataInterface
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

data class CdcLineCoding(
    val baudRate: Int,
    val stopBits: Int,
    val parity: Int,
    val dataBits: Int
) {
    fun formatShort(): String = "${baudRate}/${dataBits}${when (parity) { 0 -> "N"; 1 -> "O"; 2 -> "E"; else -> "?" }}${when (stopBits) { 0 -> "1"; 1 -> "1.5"; 2 -> "2"; else -> "?" }}"
}

data class UsbCdcDescriptorInfo(
    val deviceClass: Int? = null,
    val deviceSubclass: Int? = null,
    val deviceProtocol: Int? = null,
    val bcdDevice: Int? = null,
    val acmCapabilities: Int? = null,
    val unionControlInterface: Int? = null,
    val unionDataInterface: Int? = null
) {
    /** Per USB CDC PSTN 1.2 Table 4, bit 1 (0x02) indicates support for Line Coding & Control Line State. */
    val advertisesLineCodingSupport: Boolean?
        get() = acmCapabilities?.let { (it and 0x02) != 0 }

    fun formatSummary(): String {
        val devCls = deviceClass?.let { "0x%02X".format(it) } ?: "?"
        val bcd = bcdDevice?.let { "0x%04X".format(it) } ?: "?"
        val acm = acmCapabilities?.let { "0x%02X".format(it) } ?: "none"
        val union = if (unionControlInterface != null || unionDataInterface != null) {
            "${unionControlInterface ?: "?"}->${unionDataInterface ?: "?"}"
        } else {
            "none"
        }
        return "devCls=$devCls,bcd=$bcd,acmCap=$acm,union=$union"
    }
}
