package com.androidremote.data.security

import android.content.Context
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.SavedBluetoothProfile

interface BluetoothHostTrustRepository {
    fun getAuthorizedProfile(): SavedBluetoothProfile?
    fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout = getKeyboardLayout())
    fun clearAuthorizedProfile()
    fun getKeyboardLayout(): HidKeyboardLayout
    fun setKeyboardLayout(layout: HidKeyboardLayout)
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

    companion object {
        private const val PREFS_NAME = "android_remote_bt_trust_prefs"
        private const val KEY_HOST_ADDRESS = "bt_authorized_host_address"
        private const val KEY_HOST_NAME = "bt_authorized_host_name"
        private const val KEY_KEYBOARD_LAYOUT = "bt_hid_keyboard_layout"
    }
}
