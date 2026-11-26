package com.androidremote.data.security

import android.content.Context
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile

interface BluetoothHostTrustRepository {
    fun getAuthorizedProfile(): SavedBluetoothProfile?
    fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout = getKeyboardLayout())
    fun clearAuthorizedProfile()
    fun getKeyboardLayout(): HidKeyboardLayout
    fun setKeyboardLayout(layout: HidKeyboardLayout)
    fun getReportFrequency(): HidReportFrequency = HidReportFrequency.DEFAULT
    fun setReportFrequency(frequency: HidReportFrequency) {}
    fun getSchedulingMode(): HidSchedulingMode = HidSchedulingMode.DEFAULT
    fun setSchedulingMode(mode: HidSchedulingMode) {}
    fun getQosMode(): HidQosMode = HidQosMode.DEFAULT
    fun setQosMode(mode: HidQosMode) {}
}

/**
 * Independent storage for explicitly authorized Bluetooth HID hosts and HID keyboard layout.
 * Kept strictly separate from Wi-Fi TLS/SPKI/ECDSA trust in TrustedReceiverStore.
 */
class TrustedBluetoothHostStore(context: Context) : BluetoothHostTrustRepository {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getAuthorizedProfile(): SavedBluetoothProfile? {
        val address = prefs.getString(KEY_HOST_ADDRESS, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = prefs.getString(KEY_HOST_NAME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: "Windows PC"
        return SavedBluetoothProfile(
            address = address.uppercase(),
            displayName = name,
            keyboardLayout = getKeyboardLayout()
        )
    }

    override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
        prefs.edit()
            .putString(KEY_HOST_ADDRESS, address.trim().uppercase())
            .putString(KEY_HOST_NAME, displayName.trim().ifEmpty { "Windows PC" })
            .putString(KEY_KEYBOARD_LAYOUT, layout.prefValue)
            .apply()
    }

    override fun clearAuthorizedProfile() {
        prefs.edit()
            .remove(KEY_HOST_ADDRESS)
            .remove(KEY_HOST_NAME)
            .apply()
    }

    override fun getKeyboardLayout(): HidKeyboardLayout =
        HidKeyboardLayout.fromPrefValue(prefs.getString(KEY_KEYBOARD_LAYOUT, HidKeyboardLayout.DEFAULT.prefValue))

    override fun setKeyboardLayout(layout: HidKeyboardLayout) {
        prefs.edit().putString(KEY_KEYBOARD_LAYOUT, layout.prefValue).apply()
    }

    override fun getReportFrequency(): HidReportFrequency =
        HidReportFrequency.fromHz(prefs.getInt(KEY_REPORT_FREQUENCY_HZ, HidReportFrequency.DEFAULT.hz))

    override fun setReportFrequency(frequency: HidReportFrequency) {
        prefs.edit().putInt(KEY_REPORT_FREQUENCY_HZ, frequency.hz).apply()
    }

    override fun getSchedulingMode(): HidSchedulingMode =
        HidSchedulingMode.fromPrefValue(prefs.getString(KEY_SCHEDULING_MODE, HidSchedulingMode.DEFAULT.prefValue))

    override fun setSchedulingMode(mode: HidSchedulingMode) {
        prefs.edit().putString(KEY_SCHEDULING_MODE, mode.prefValue).apply()
    }

    override fun getQosMode(): HidQosMode =
        HidQosMode.fromPrefValue(prefs.getString(KEY_QOS_MODE, HidQosMode.DEFAULT.prefValue))

    override fun setQosMode(mode: HidQosMode) {
        prefs.edit().putString(KEY_QOS_MODE, mode.prefValue).apply()
    }

    companion object {
        private const val PREFS_NAME = "android_remote_bt_trust_prefs"
        private const val KEY_HOST_ADDRESS = "bt_authorized_host_address"
        private const val KEY_HOST_NAME = "bt_authorized_host_name"
        private const val KEY_KEYBOARD_LAYOUT = "bt_hid_keyboard_layout"
        private const val KEY_REPORT_FREQUENCY_HZ = "bt_hid_report_frequency_hz"
        private const val KEY_SCHEDULING_MODE = "bt_hid_scheduling_mode"
        private const val KEY_QOS_MODE = "bt_hid_qos_mode"
    }
}
