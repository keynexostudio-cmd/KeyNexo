package com.androidremote.domain.model

import com.androidremote.data.transport.ConnectionChannel

/**
 * Per-transport pointer & scroll calibration profile (Phase D.3.4.2).
 * Stored independently for Wi-Fi and Bluetooth HID so adjusting one transport
 * never modifies the other.
 */
data class TransportPointerCalibration(
    val sensitivity: Float = PointerMovementConfig.DEFAULT_SENSITIVITY,
    val accelerationFactor: Float = PointerMovementConfig.DEFAULT_ACCELERATION,
    val smoothingFactor: Float = PointerMovementConfig.DEFAULT_SMOOTHING,
    val scrollSpeed: Float = PointerMovementConfig.DEFAULT_SCROLL_SPEED,
    val inertia: PointerInertiaConfig = PointerInertiaConfig()
) {
    fun clamped(): TransportPointerCalibration = copy(
        sensitivity = sensitivity.coerceIn(PointerMovementConfig.SENSITIVITY_RANGE),
        accelerationFactor = accelerationFactor.coerceIn(PointerMovementConfig.ACCELERATION_RANGE),
        smoothingFactor = smoothingFactor.coerceIn(PointerMovementConfig.SMOOTHING_RANGE),
        scrollSpeed = scrollSpeed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE),
        inertia = inertia.copy(
            impulseIntensity = inertia.impulseIntensity.coerceIn(PointerInertiaConfig.IMPULSE_INTENSITY_RANGE),
            durationMs = inertia.durationMs.toFloat().coerceIn(PointerInertiaConfig.DURATION_MS_RANGE).toLong(),
            decelerationRate = inertia.decelerationRate.coerceIn(PointerInertiaConfig.DECELERATION_RANGE)
        )
    )

    companion object {
        fun fromConfig(config: PointerMovementConfig): TransportPointerCalibration =
            TransportPointerCalibration(
                sensitivity = config.sensitivity,
                accelerationFactor = config.accelerationFactor,
                smoothingFactor = config.smoothingFactor,
                scrollSpeed = config.scrollSpeed,
                inertia = config.inertia
            ).clamped()

        fun defaultCalibration(): TransportPointerCalibration = TransportPointerCalibration()
    }
}

/**
 * Deterministic manager holding independent Wi-Fi and Bluetooth HID calibrations,
 * safe first-run migration (copies effective Wi-Fi calibration to Bluetooth on first run
 * so existing Bluetooth displacement does not unexpectedly change), and scoped reset.
 */
class IndependentTransportCalibrationManager(
    initialWifi: TransportPointerCalibration,
    initialBluetooth: TransportPointerCalibration? = null
) {
    var wifiCalibration: TransportPointerCalibration = initialWifi.clamped()
        private set

    var bluetoothCalibration: TransportPointerCalibration = (initialBluetooth ?: initialWifi).clamped()
        private set

    fun calibrationFor(channel: ConnectionChannel): TransportPointerCalibration = when (channel) {
        ConnectionChannel.BLUETOOTH -> bluetoothCalibration
        else -> wifiCalibration
    }

    fun updateCalibration(channel: ConnectionChannel, updated: TransportPointerCalibration) {
        val safe = updated.clamped()
        if (channel == ConnectionChannel.BLUETOOTH) {
            bluetoothCalibration = safe
        } else {
            wifiCalibration = safe
        }
    }

    /**
     * Resets ONLY the specified transport's calibration to defaults without touching the other.
     */
    fun resetCalibrationFor(channel: ConnectionChannel): TransportPointerCalibration {
        val defaults = TransportPointerCalibration.defaultCalibration()
        updateCalibration(channel, defaults)
        return defaults
    }

    fun applyToConfig(channel: ConnectionChannel, base: PointerMovementConfig): PointerMovementConfig {
        val cal = calibrationFor(channel)
        return base.copy(
            sensitivity = cal.sensitivity,
            accelerationFactor = cal.accelerationFactor,
            smoothingFactor = cal.smoothingFactor,
            scrollSpeed = cal.scrollSpeed,
            inertia = cal.inertia
        )
    }
}
